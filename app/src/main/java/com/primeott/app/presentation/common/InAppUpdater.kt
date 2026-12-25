package com.primeott.app.presentation.common

import android.app.Activity
import android.app.Dialog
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
import com.primeott.app.R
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
 * InAppUpdater — تنزيل وتثبيت تحديثات REYZO APK مباشرة من داخل التطبيق
 * مع شريط تقدم حي، دعم حل روابط GitHub Releases تلقائياً، وطلب إذن التثبيت على أندرويد 8+ بأمان.
 */
object InAppUpdater {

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

    /**
     * True whenever the updater owns an active UI dialog, download, or pending install permission flow.
     * Callers (such as MainActivity's force-update gate) MUST check this before opening another dialog.
     */
    fun isUpdateFlowActive(): Boolean {
        val dialogAlive = isUpdateDialogShowing && activeDialog?.isShowing == true
        return dialogAlive || isDownloadingUpdate || isAwaitingInstallPermission
    }

    fun isForceFlowActive(): Boolean = isForceFlow && isUpdateFlowActive()

    /**
     * Called from Activity.onResume().
     * When returning from Settings (ACTION_MANAGE_UNKNOWN_APP_SOURCES), automatically launches the
     * APK installer for the already-downloaded file without restarting the download or opening a new dialog.
     *
     * @return true if an update flow is active or just resumed installation.
     */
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
        // User returned from Settings without enabling install permission: keep existing dialog ready.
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

        // Prevent duplicate dialogs or restarting an active download/permission flow.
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

        // Clean up any stale non-showing dialog reference without wiping a valid pre-downloaded APK.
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

        val changelogText = com.primeott.app.data.remote.SessionManager.REMOTE_UPDATE_CHANGELOG.trim()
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

        // Reuse already-downloaded valid APK for the same URL without re-downloading!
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
            progressBar.visibility = View.VISIBLE
            progressBar.isIndeterminate = true
            tvStatus.text = activity.getString(R.string.updater_preparing)
            tvDetails.text = "..."

            downloadJob?.cancel()
            downloadJob = CoroutineScope(Dispatchers.Main).launch {
                try {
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
                    val downloadedFile = downloadApkWithProgress(
                        activity = activity,
                        apkUrl = resolvedApkUrl,
                        onProgress = { pct, downloadedMb, totalMb ->
                            if (activity.isFinishing || activity.isDestroyed) return@downloadApkWithProgress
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
                        return@launch
                    }

                    if (downloadedFile == null || !downloadedFile.exists() || downloadedFile.length() < 100_000L) {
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
                    isDownloadingUpdate = false
                }
            }
        }

        beginDownload()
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
        // Automatically resolve GitHub releases page -> direct .apk asset download URL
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

    private suspend fun downloadApkWithProgress(
        activity: Activity,
        apkUrl: String,
        onProgress: (percent: Int, downloadedMb: Double, totalMb: Double) -> Unit
    ): File? = withContext(Dispatchers.IO) {
        try {
            val updatesDir = File(activity.cacheDir, "updates").apply { mkdirs() }
            updatesDir.listFiles()?.forEach { runCatching { it.delete() } }
            val outFile = File(updatesDir, "reyzo_update.apk")

            val req = Request.Builder()
                .url(apkUrl)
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
