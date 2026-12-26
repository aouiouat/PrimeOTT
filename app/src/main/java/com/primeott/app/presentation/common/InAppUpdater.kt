package com.primeott.app.presentation.common

import android.app.Activity
import android.app.Dialog
import android.content.Context
import android.content.Intent
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.ColorDrawable
import android.graphics.drawable.GradientDrawable
import android.net.Uri
import android.os.Build
import android.provider.Settings
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.view.Window
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.TextView
import android.widget.Toast
import androidx.core.content.FileProvider
import androidx.core.content.res.ResourcesCompat
import com.primeott.app.BuildConfig
import com.primeott.app.R
import com.primeott.app.data.remote.SessionManager
import com.primeott.app.data.repository.OttRepository
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import okhttp3.Request
import org.json.JSONObject
import java.io.File
import java.io.FileOutputStream
import java.util.Locale

/**
 * InAppUpdater — تنزيل وتثبيت تحديثات REYZO مباشرة من داخل التطبيق:
 * 1. المسار الذكي السريع (Delta Patch): يتحقق من رقم النسخة وبصمة SHA-256 للـ APK المثبّت،
 *    يحمّل ملف الفرق الصغير (.patch)، يدمجه محلياً عبر Native C++ bspatch (libreyzopatch.so)،
 *    ويتحقق من مطابقة SHA-256 للـ APK الناتج قبل التثبيت.
 * 2. المسار الاحتياطي التلقائي (Silent Full-APK Fallback): عند أي اختلاف أو فشل، يمسح الملفات
 *    المؤقتة ويحمّل الـ APK الكامل تلقائياً بدون إزعاج المستخدم.
 */
object InAppUpdater {

    private const val UPDATES_DIR_NAME = "updates"
    private const val MIN_PATCH_FREE_BYTES = 140L * 1024L * 1024L

    private var activeDialog: Dialog? = null
    private var activeStatusView: TextView? = null
    private var downloadJob: Job? = null
    private var pendingInstallApk: File? = null
    private var pendingInstallUrl: String = ""

    @Volatile
    var isUpdateDialogShowing: Boolean = false
        private set

    @Volatile
    var isDownloadingUpdate: Boolean = false
        private set

    @Volatile
    var isAwaitingInstallPermission: Boolean = false
        private set

    @Volatile
    private var isForceFlow: Boolean = false

    fun isUpdateFlowActive(): Boolean {
        val dialogAlive = isUpdateDialogShowing && activeDialog?.isShowing == true
        return dialogAlive || isDownloadingUpdate || isAwaitingInstallPermission
    }

    fun isForceFlowActive(): Boolean = isForceFlow && isUpdateFlowActive()

    /**
     * Removes temporary .patch / .apk files from cacheDir/updates when no update is active.
     * Safe to call on app startup (after a successful update) or after failures.
     */
    fun cleanupTempUpdateFiles(context: Context, keepFile: File? = null) {
        if (isUpdateFlowActive() && keepFile == null) return
        runCatching {
            val updatesDir = File(context.cacheDir, UPDATES_DIR_NAME)
            if (updatesDir.exists() && updatesDir.isDirectory) {
                updatesDir.listFiles()?.forEach { f ->
                    if (keepFile == null || f.absolutePath != keepFile.absolutePath) {
                        runCatching { f.delete() }
                    }
                }
            }
        }
    }

    fun resumePendingInstallIfAllowed(activity: Activity): Boolean {
        if (activity.isFinishing || activity.isDestroyed) return false
        if (!isAwaitingInstallPermission) {
            return isUpdateFlowActive()
        }
        val file = pendingInstallApk
        if (file == null || !file.exists() || file.length() < 100_000L) {
            isAwaitingInstallPermission = false
            pendingInstallApk = null
            pendingInstallUrl = ""
            return isUpdateFlowActive()
        }
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O || activity.packageManager.canRequestPackageInstalls()) {
            isAwaitingInstallPermission = false
            activeStatusView?.text = activity.getString(R.string.updater_ready_install)
            launchApkInstaller(activity, file)
            return true
        }
        isAwaitingInstallPermission = false
        return isUpdateFlowActive()
    }

    fun startUpdate(
        activity: Activity,
        rawUrl: String,
        versionLabel: String = "",
        isForce: Boolean = false,
        onDismissOrCancel: (() -> Unit)? = null
    ) {
        if (activity.isFinishing || activity.isDestroyed) return
        val cleanUrl = rawUrl.trim()
        if (cleanUrl.isEmpty()) {
            Toast.makeText(activity, activity.getString(R.string.updater_err_failed), Toast.LENGTH_SHORT).show()
            onDismissOrCancel?.invoke()
            return
        }

        if (isAwaitingInstallPermission) {
            resumePendingInstallIfAllowed(activity)
            return
        }
        if (isDownloadingUpdate && activeDialog?.isShowing == true) {
            return
        }
        if (isUpdateDialogShowing && activeDialog?.isShowing == true) {
            return
        }

        runCatching { activeDialog?.dismiss() }
        activeDialog = null
        activeStatusView = null
        isUpdateDialogShowing = true
        isForceFlow = isForce

        val d = activity.resources.displayMetrics.density
        fun dp(v: Int) = (v * d).toInt()
        val fontBold = runCatching { ResourcesCompat.getFont(activity, R.font.product_sans_bold) }.getOrNull()
        val fontReg = runCatching { ResourcesCompat.getFont(activity, R.font.product_sans_egular) }.getOrNull()
        val accentColor = Color.parseColor("#38BDF8")

        val dialog = Dialog(activity)
        dialog.requestWindowFeature(Window.FEATURE_NO_TITLE)
        dialog.setCancelable(!isForce)
        dialog.setCanceledOnTouchOutside(!isForce)
        dialog.window?.setBackgroundDrawable(ColorDrawable(Color.TRANSPARENT))

        val card = LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
            layoutDirection = LocaleHelper.layoutDirection(activity)
            setBackgroundResource(R.drawable.wt_bg_dialog_card)
            setPadding(dp(24), dp(26), dp(24), dp(22))
            gravity = Gravity.CENTER_HORIZONTAL
        }

        val iconCircle = FrameLayout(activity).apply {
            background = GradientDrawable().apply {
                shape = GradientDrawable.OVAL
                setColor(Color.argb(42, Color.red(accentColor), Color.green(accentColor), Color.blue(accentColor)))
                setStroke(dp(1), Color.argb(115, Color.red(accentColor), Color.green(accentColor), Color.blue(accentColor)))
            }
            layoutParams = LinearLayout.LayoutParams(dp(60), dp(60)).apply { bottomMargin = dp(14) }
        }
        iconCircle.addView(ImageView(activity).apply {
            setImageResource(R.drawable.ic_download_cloud)
            setColorFilter(accentColor)
            layoutParams = FrameLayout.LayoutParams(dp(28), dp(28), Gravity.CENTER)
        })
        card.addView(iconCircle)

        val titleText = if (versionLabel.isNotBlank()) {
            activity.getString(R.string.updater_title_ver, versionLabel)
        } else {
            activity.getString(R.string.updater_title)
        }
        val tvTitle = TextView(activity).apply {
            text = titleText
            setTextColor(Color.WHITE)
            textSize = 18.5f
            typeface = fontBold ?: Typeface.DEFAULT_BOLD
            gravity = Gravity.CENTER
            layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)
        }
        card.addView(tvTitle)

        // Smart Delta Patch pill (shown only when eligible for tiny delta download)
        val tvDeltaPill = TextView(activity).apply {
            visibility = View.GONE
            setTextColor(Color.parseColor("#34D399"))
            textSize = 11.5f
            typeface = fontBold ?: Typeface.DEFAULT_BOLD
            gravity = Gravity.CENTER
            background = GradientDrawable().apply {
                setColor(Color.parseColor("#2210B981"))
                cornerRadius = dp(999).toFloat()
                setStroke(dp(1), Color.parseColor("#6610B981"))
            }
            setPadding(dp(12), dp(5), dp(12), dp(5))
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply {
                topMargin = dp(8)
            }
        }
        card.addView(tvDeltaPill)

        val changelogText = SessionManager.REMOTE_UPDATE_CHANGELOG.trim()
        if (changelogText.isNotEmpty()) {
            val tvChangelog = TextView(activity).apply {
                text = changelogText
                setTextColor(Color.parseColor("#E2E8F0"))
                textSize = 12.5f
                typeface = fontReg ?: Typeface.DEFAULT
                gravity = Gravity.START
                setLineSpacing(dp(2).toFloat(), 1f)
                background = GradientDrawable().apply {
                    setColor(Color.parseColor("#1AFFFFFF"))
                    cornerRadius = dp(10).toFloat()
                    setStroke(dp(1), Color.parseColor("#2AFFFFFF"))
                }
                setPadding(dp(12), dp(10), dp(12), dp(10))
                layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                    topMargin = dp(10)
                    bottomMargin = dp(4)
                }
            }
            card.addView(tvChangelog)
        }

        val tvStatus = TextView(activity).apply {
            text = activity.getString(R.string.updater_preparing)
            setTextColor(Color.parseColor("#CBD5E1"))
            textSize = 13.5f
            typeface = fontReg ?: Typeface.DEFAULT
            gravity = Gravity.CENTER
            setPadding(dp(4), dp(10), dp(4), dp(14))
            layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)
        }
        activeStatusView = tvStatus
        card.addView(tvStatus)

        val progressBar = ProgressBar(activity, null, android.R.attr.progressBarStyleHorizontal).apply {
            max = 100
            progress = 0
            isIndeterminate = true
            progressDrawable?.setTint(Color.parseColor("#E50914"))
            indeterminateDrawable?.setTint(Color.parseColor("#E50914"))
            layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(10)).apply {
                bottomMargin = dp(8)
            }
        }
        card.addView(progressBar)

        val tvDetails = TextView(activity).apply {
            text = "0%"
            setTextColor(Color.parseColor("#94A3B8"))
            textSize = 12f
            typeface = fontBold ?: Typeface.DEFAULT_BOLD
            gravity = Gravity.CENTER
            layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                bottomMargin = dp(18)
            }
        }
        card.addView(tvDetails)

        val btnPrimary = TextView(activity).apply {
            text = activity.getString(R.string.updater_install_now)
            setTextColor(Color.WHITE)
            textSize = 14.5f
            typeface = fontBold ?: Typeface.DEFAULT_BOLD
            gravity = Gravity.CENTER
            setBackgroundResource(R.drawable.wt_bg_btn_crimson)
            visibility = View.GONE
            layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(46)).apply {
                bottomMargin = dp(10)
            }
            DeviceDisplayUtils.attachTvFocusEffect(this, scaleOnFocus = 1.03f, cornerRadiusDp = 12f, makeFocusable = true)
        }
        card.addView(btnPrimary)

        val btnBrowser = TextView(activity).apply {
            text = activity.getString(R.string.updater_open_browser)
            setTextColor(Color.parseColor("#93C5FD"))
            textSize = 13.5f
            typeface = fontBold ?: Typeface.DEFAULT_BOLD
            gravity = Gravity.CENTER
            setBackgroundResource(R.drawable.wt_bg_btn_glass)
            visibility = View.GONE
            layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(44)).apply {
                bottomMargin = dp(8)
            }
            DeviceDisplayUtils.attachTvFocusEffect(this, scaleOnFocus = 1.03f, cornerRadiusDp = 12f, makeFocusable = true)
            setOnClickListener {
                openInBrowser(activity, cleanUrl)
            }
        }
        card.addView(btnBrowser)

        val btnCancel = TextView(activity).apply {
            text = activity.getString(if (isForce) R.string.gate_close_app else R.string.common_cancel)
            setTextColor(Color.parseColor("#CBD5E1"))
            textSize = 13.5f
            typeface = fontBold ?: Typeface.DEFAULT_BOLD
            gravity = Gravity.CENTER
            setBackgroundResource(R.drawable.wt_bg_btn_glass)
            layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(44))
            DeviceDisplayUtils.attachTvFocusEffect(this, scaleOnFocus = 1.03f, cornerRadiusDp = 12f, makeFocusable = true)
            setOnClickListener {
                downloadJob?.cancel()
                downloadJob = null
                isDownloadingUpdate = false
                isAwaitingInstallPermission = false
                cleanupTempUpdateFiles(activity)
                dialog.dismiss()
                if (isForce) {
                    activity.finishAffinity()
                }
            }
        }
        card.addView(btnCancel)

        dialog.setContentView(card)
        val dialogWidth = minOf(
            (activity.resources.displayMetrics.widthPixels * 0.88).toInt(),
            dp(460)
        )
        dialog.window?.setLayout(dialogWidth, ViewGroup.LayoutParams.WRAP_CONTENT)
        dialog.setOnCancelListener {
            downloadJob?.cancel()
            downloadJob = null
            isDownloadingUpdate = false
        }
        dialog.setOnDismissListener {
            if (activeDialog === dialog) {
                activeDialog = null
                activeStatusView = null
                isUpdateDialogShowing = false
                isForceFlow = false
                if (isDownloadingUpdate) {
                    downloadJob?.cancel()
                    downloadJob = null
                    isDownloadingUpdate = false
                }
                onDismissOrCancel?.invoke()
            }
        }
        activeDialog = dialog
        dialog.show()

        fun showReadyToInstall(apkFile: File, triggerImmediately: Boolean) {
            pendingInstallApk = apkFile
            pendingInstallUrl = cleanUrl
            isDownloadingUpdate = false
            progressBar.visibility = View.VISIBLE
            progressBar.isIndeterminate = false
            progressBar.progress = 100
            tvStatus.text = activity.getString(R.string.updater_ready_install)
            tvDetails.text = String.format(Locale.US, "100%%  •  %.1f MB", apkFile.length() / (1024.0 * 1024.0))

            btnPrimary.visibility = View.VISIBLE
            btnPrimary.text = activity.getString(R.string.updater_install_now)
            btnPrimary.setOnClickListener {
                requestInstallOrLaunch(activity, apkFile, tvStatus)
            }
            if (triggerImmediately) {
                requestInstallOrLaunch(activity, apkFile, tvStatus)
            }
        }

        // Reuse already-verified valid APK for the same URL without re-downloading!
        val cachedApk = pendingInstallApk
        if (cachedApk != null && cachedApk.exists() && cachedApk.length() >= 100_000L && pendingInstallUrl == cleanUrl) {
            showReadyToInstall(cachedApk, triggerImmediately = true)
            return
        }

        fun beginDownload() {
            if (isDownloadingUpdate) return
            isDownloadingUpdate = true
            btnPrimary.visibility = View.GONE
            btnBrowser.visibility = View.GONE
            tvDeltaPill.visibility = View.GONE
            progressBar.visibility = View.VISIBLE
            progressBar.isIndeterminate = true
            tvStatus.text = activity.getString(R.string.updater_preparing)
            tvDetails.text = "..."

            downloadJob?.cancel()
            downloadJob = CoroutineScope(Dispatchers.Main).launch {
                try {
                    // ==================== 1. FAST PATH: DELTA PATCH UPDATE ====================
                    val deltaPlan = withContext(Dispatchers.IO) { checkDeltaEligibility(activity) }
                    if (!isActive || activity.isFinishing || activity.isDestroyed) {
                        isDownloadingUpdate = false
                        return@launch
                    }

                    if (deltaPlan != null) {
                        val patchMb = if (deltaPlan.expectedSizeBytes > 0L) {
                            deltaPlan.expectedSizeBytes / (1024.0 * 1024.0)
                        } else 0.0
                        tvDeltaPill.visibility = View.VISIBLE
                        tvDeltaPill.text = if (patchMb > 0.0) {
                            activity.getString(R.string.updater_delta_badge_size, String.format(Locale.US, "%.1f", patchMb))
                        } else {
                            activity.getString(R.string.updater_delta_badge)
                        }
                        tvStatus.text = activity.getString(R.string.updater_downloading_patch)

                        val patchedApk = executeDeltaPatchFlow(
                            activity = activity,
                            plan = deltaPlan,
                            onDownloadProgress = { pct, dlMb, totMb ->
                                if (activity.isFinishing || activity.isDestroyed) return@executeDeltaPatchFlow
                                if (pct >= 0) {
                                    progressBar.isIndeterminate = false
                                    progressBar.progress = pct
                                    tvDetails.text = String.format(Locale.US, "%d%%  •  %.1f / %.1f MB", pct, dlMb, totMb)
                                } else {
                                    progressBar.isIndeterminate = true
                                    tvDetails.text = String.format(Locale.US, "%.1f MB", dlMb)
                                }
                            },
                            onApplyingPatch = {
                                if (activity.isFinishing || activity.isDestroyed) return@executeDeltaPatchFlow
                                progressBar.isIndeterminate = true
                                tvStatus.text = activity.getString(R.string.updater_applying_patch)
                                tvDetails.text = activity.getString(R.string.updater_verifying_sha)
                            }
                        )

                        if (!isActive || activity.isFinishing || activity.isDestroyed) {
                            isDownloadingUpdate = false
                            cleanupTempUpdateFiles(activity)
                            return@launch
                        }

                        if (patchedApk != null && patchedApk.exists() && patchedApk.length() >= 100_000L) {
                            showReadyToInstall(patchedApk, triggerImmediately = true)
                            return@launch
                        }

                        // Silent automatic fallback to Full APK after wiping any temporary patch artifacts
                        cleanupTempUpdateFiles(activity)
                        tvDeltaPill.visibility = View.GONE
                        progressBar.isIndeterminate = true
                        tvStatus.text = activity.getString(R.string.updater_preparing)
                        tvDetails.text = "..."
                    }

                    // ==================== 2. FULL-APK DOWNLOAD / AUTOMATIC FALLBACK ====================
                    val resolvedApkUrl = withContext(Dispatchers.IO) { resolveDirectApkUrl(cleanUrl) }
                    if (!isActive || activity.isFinishing || activity.isDestroyed) {
                        isDownloadingUpdate = false
                        return@launch
                    }

                    if (resolvedApkUrl == null) {
                        isDownloadingUpdate = false
                        progressBar.visibility = View.GONE
                        tvStatus.text = activity.getString(R.string.updater_not_direct_apk)
                        tvDetails.text = ""
                        btnBrowser.visibility = View.VISIBLE
                        btnPrimary.visibility = View.VISIBLE
                        btnPrimary.text = activity.getString(R.string.gate_retry)
                        btnPrimary.setOnClickListener { beginDownload() }
                        return@launch
                    }

                    tvStatus.text = activity.getString(R.string.updater_downloading)
                    val updatesDir = File(activity.cacheDir, UPDATES_DIR_NAME).apply { mkdirs() }
                    updatesDir.listFiles()?.forEach { runCatching { it.delete() } }
                    val fullOutFile = File(updatesDir, "reyzo_update.apk")

                    val downloadedFile = downloadFileWithProgress(
                        url = resolvedApkUrl,
                        outFile = fullOutFile,
                        onProgress = { pct, downloadedMb, totalMb ->
                            if (activity.isFinishing || activity.isDestroyed) return@downloadFileWithProgress
                            if (pct >= 0) {
                                progressBar.isIndeterminate = false
                                progressBar.progress = pct
                                tvDetails.text = String.format(
                                    Locale.US,
                                    "%d%%  •  %.1f / %.1f MB",
                                    pct, downloadedMb, totalMb
                                )
                            } else {
                                progressBar.isIndeterminate = true
                                tvDetails.text = String.format(Locale.US, "%.1f MB", downloadedMb)
                            }
                        }
                    )

                    if (!isActive || activity.isFinishing || activity.isDestroyed) {
                        isDownloadingUpdate = false
                        cleanupTempUpdateFiles(activity)
                        return@launch
                    }

                    // Verify full APK SHA-256 if provided by server
                    val expectedFullSha = SessionManager.FULL_APK_SHA256.trim().lowercase(Locale.US)
                    val shaValid = if (downloadedFile != null && downloadedFile.exists() && downloadedFile.length() >= 100_000L) {
                        if (expectedFullSha.length == 64) {
                            tvStatus.text = activity.getString(R.string.updater_verifying_sha)
                            val actualSha = withContext(Dispatchers.IO) { DeltaPatchEngine.computeFileSha256(downloadedFile) }
                            actualSha.equals(expectedFullSha, ignoreCase = true)
                        } else {
                            true
                        }
                    } else {
                        false
                    }

                    if (!shaValid || downloadedFile == null) {
                        cleanupTempUpdateFiles(activity)
                        isDownloadingUpdate = false
                        progressBar.visibility = View.GONE
                        tvStatus.text = activity.getString(R.string.updater_err_failed)
                        tvDetails.text = ""
                        btnPrimary.visibility = View.VISIBLE
                        btnPrimary.text = activity.getString(R.string.gate_retry)
                        btnPrimary.setOnClickListener { beginDownload() }
                        btnBrowser.visibility = View.VISIBLE
                        return@launch
                    }

                    showReadyToInstall(downloadedFile, triggerImmediately = true)
                } catch (_: Exception) {
                    cleanupTempUpdateFiles(activity)
                    isDownloadingUpdate = false
                }
            }
        }

        beginDownload()
    }

    private data class DeltaPlan(
        val baseApkFile: File,
        val patchUrl: String,
        val patchSha256: String,
        val fullApkSha256: String,
        val expectedSizeBytes: Long
    )

    private fun checkDeltaEligibility(context: Context): DeltaPlan? {
        return try {
            val patchUrl = SessionManager.PATCH_URL.trim()
            val fromCode = SessionManager.PATCH_FROM_VERSION_CODE
            val patchSha = SessionManager.PATCH_SHA256.trim().lowercase(Locale.US)
            val baseSha = SessionManager.PATCH_BASE_SHA256.trim().lowercase(Locale.US)
            val fullSha = SessionManager.FULL_APK_SHA256.trim().lowercase(Locale.US)
            val patchSize = SessionManager.PATCH_SIZE_BYTES

            if (patchUrl.isEmpty() || !patchUrl.startsWith("http")) return null
            if (fromCode <= 0 || BuildConfig.VERSION_CODE != fromCode) return null
            if (patchSha.length != 64 || baseSha.length != 64 || fullSha.length != 64) return null

            val sourcePath = context.applicationInfo?.sourceDir ?: return null
            val baseApk = File(sourcePath)
            if (!baseApk.exists() || !baseApk.canRead() || baseApk.length() < 100_000L) return null

            // Check storage space in cacheDir (need room for patch + reconstructed APK + margin)
            val requiredSpace = maxOf(
                MIN_PATCH_FREE_BYTES,
                baseApk.length() * 2L + patchSize + (20L * 1024L * 1024L)
            )
            if (context.cacheDir.usableSpace < requiredSpace) return null

            // Verify installed APK matches exact base SHA-256 bit-for-bit
            val installedSha = DeltaPatchEngine.computeFileSha256(baseApk)
            if (!installedSha.equals(baseSha, ignoreCase = true)) return null

            DeltaPlan(
                baseApkFile = baseApk,
                patchUrl = patchUrl,
                patchSha256 = patchSha,
                fullApkSha256 = fullSha,
                expectedSizeBytes = patchSize
            )
        } catch (_: Exception) {
            null
        }
    }

    private suspend fun executeDeltaPatchFlow(
        activity: Activity,
        plan: DeltaPlan,
        onDownloadProgress: (percent: Int, downloadedMb: Double, totalMb: Double) -> Unit,
        onApplyingPatch: () -> Unit
    ): File? = withContext(Dispatchers.IO) {
        val updatesDir = File(activity.cacheDir, UPDATES_DIR_NAME).apply { mkdirs() }
        updatesDir.listFiles()?.forEach { runCatching { it.delete() } }

        val patchFile = File(updatesDir, "reyzo_delta.patch")
        val patchedApk = File(updatesDir, "update-patched.apk")

        try {
            // 1. Download small .patch file
            val dl = downloadFileWithProgress(
                url = plan.patchUrl,
                outFile = patchFile,
                onProgress = onDownloadProgress
            ) ?: return@withContext null

            if (!dl.exists() || dl.length() < 32L) {
                runCatching { patchFile.delete() }
                return@withContext null
            }

            // 2. Verify patch SHA-256
            withContext(Dispatchers.Main) { onApplyingPatch() }
            val actualPatchSha = DeltaPatchEngine.computeFileSha256(patchFile)
            if (!actualPatchSha.equals(plan.patchSha256, ignoreCase = true)) {
                runCatching { patchFile.delete() }
                return@withContext null
            }

            // 3. Apply binary BSDIFF40 patch onto installed sourceDir APK
            val applied = DeltaPatchEngine.applyPatch(plan.baseApkFile, patchFile, patchedApk)
            runCatching { patchFile.delete() }
            if (!applied || !patchedApk.exists() || patchedApk.length() < 100_000L) {
                runCatching { patchedApk.delete() }
                return@withContext null
            }

            // 4. Verify reconstructed APK matches full_apk_sha256 bit-for-bit!
            val actualFullSha = DeltaPatchEngine.computeFileSha256(patchedApk)
            if (!actualFullSha.equals(plan.fullApkSha256, ignoreCase = true)) {
                runCatching { patchedApk.delete() }
                return@withContext null
            }

            patchedApk
        } catch (_: Exception) {
            runCatching { patchFile.delete() }
            runCatching { patchedApk.delete() }
            null
        }
    }

    private fun requestInstallOrLaunch(activity: Activity, apkFile: File, tvStatus: TextView) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O && !activity.packageManager.canRequestPackageInstalls()) {
            pendingInstallApk = apkFile
            isAwaitingInstallPermission = true
            tvStatus.text = activity.getString(R.string.updater_allow_unknown_sources)
            Toast.makeText(activity, activity.getString(R.string.updater_allow_unknown_sources), Toast.LENGTH_LONG).show()
            runCatching {
                val intent = Intent(
                    Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES,
                    Uri.parse("package:${activity.packageName}")
                )
                activity.startActivity(intent)
            }.onFailure {
                isAwaitingInstallPermission = false
            }
            return
        }
        isAwaitingInstallPermission = false
        launchApkInstaller(activity, apkFile)
    }

    private fun launchApkInstaller(activity: Activity, apkFile: File) {
        try {
            val uri = FileProvider.getUriForFile(
                activity,
                "${activity.packageName}.fileprovider",
                apkFile
            )
            val intent = Intent(Intent.ACTION_VIEW).apply {
                setDataAndType(uri, "application/vnd.android.package-archive")
                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
            activity.startActivity(intent)
        } catch (_: Exception) {
            Toast.makeText(activity, activity.getString(R.string.updater_err_failed), Toast.LENGTH_LONG).show()
        }
    }

    private fun openInBrowser(activity: Activity, url: String) {
        runCatching {
            activity.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url)))
        }
    }

    private fun resolveDirectApkUrl(rawUrl: String): String? {
        val lower = rawUrl.lowercase(Locale.US)
        if (lower.endsWith(".apk") || lower.contains(".apk?")) {
            return rawUrl
        }
        val ghRegex = Regex("https?://github\\.com/([^/]+)/([^/]+)/releases(?:/tag/([^/?#]+)|/latest)?", RegexOption.IGNORE_CASE)
        val match = ghRegex.find(rawUrl)
        if (match != null) {
            val owner = match.groupValues[1]
            val repo = match.groupValues[2]
            val tag = match.groupValues.getOrNull(3).orEmpty().trim()
            val apiUrl = if (tag.isNotEmpty()) {
                "https://api.github.com/repos/$owner/$repo/releases/tags/$tag"
            } else {
                "https://api.github.com/repos/$owner/$repo/releases/latest"
            }
            try {
                val req = Request.Builder()
                    .url(apiUrl)
                    .header("Accept", "application/vnd.github+json")
                    .header("User-Agent", "REYZO-Android-Updater")
                    .build()
                OttRepository.okHttpClient.newCall(req).execute().use { res ->
                    if (res.isSuccessful) {
                        val json = JSONObject(res.body?.string().orEmpty())
                        val assets = json.optJSONArray("assets")
                        if (assets != null) {
                            for (i in 0 until assets.length()) {
                                val a = assets.optJSONObject(i) ?: continue
                                val dl = a.optString("browser_download_url", "")
                                if (dl.lowercase(Locale.US).endsWith(".apk")) {
                                    return dl
                                }
                            }
                        }
                        val releaseTag = json.optString("tag_name", tag).trim()
                        if (releaseTag.isNotEmpty()) {
                            return "https://github.com/$owner/$repo/raw/$releaseTag/REYZO-$releaseTag.apk"
                        }
                    }
                }
            } catch (_: Exception) {}
        }
        return null
    }

    private suspend fun downloadFileWithProgress(
        url: String,
        outFile: File,
        onProgress: (percent: Int, downloadedMb: Double, totalMb: Double) -> Unit
    ): File? = withContext(Dispatchers.IO) {
        try {
            val req = Request.Builder()
                .url(url)
                .header("User-Agent", "REYZO-Android-Updater")
                .build()

            OttRepository.okHttpClient.newCall(req).execute().use { res ->
                if (!res.isSuccessful) return@withContext null
                val body = res.body ?: return@withContext null
                val totalBytes = body.contentLength()
                val contentType = (res.header("Content-Type") ?: "").lowercase(Locale.US)
                if (contentType.contains("text/html")) {
                    return@withContext null
                }

                body.byteStream().use { input ->
                    FileOutputStream(outFile).use { output ->
                        val buf = ByteArray(16 * 1024)
                        var downloaded = 0L
                        var lastUiUpdate = 0L
                        while (true) {
                            if (!isActive) {
                                runCatching { outFile.delete() }
                                return@withContext null
                            }
                            val read = input.read(buf)
                            if (read == -1) break
                            output.write(buf, 0, read)
                            downloaded += read

                            val now = System.currentTimeMillis()
                            if (now - lastUiUpdate >= 120L || (totalBytes > 0 && downloaded >= totalBytes)) {
                                lastUiUpdate = now
                                val dlMb = downloaded / (1024.0 * 1024.0)
                                val totMb = if (totalBytes > 0) totalBytes / (1024.0 * 1024.0) else 0.0
                                val pct = if (totalBytes > 0) ((downloaded * 100L) / totalBytes).toInt().coerceIn(0, 100) else -1
                                withContext(Dispatchers.Main) {
                                    onProgress(pct, dlMb, totMb)
                                }
                            }
                        }
                        output.flush()
                    }
                }
            }
            outFile
        } catch (_: Exception) {
            runCatching { outFile.delete() }
            null
        }
    }

    fun dismissDialog() {
        downloadJob?.cancel()
        downloadJob = null
        isDownloadingUpdate = false
        isAwaitingInstallPermission = false
        isUpdateDialogShowing = false
        isForceFlow = false
        activeStatusView = null
        val d = activeDialog
        activeDialog = null
        runCatching { d?.dismiss() }
    }
}
