package com.primeott.app.presentation.auth

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.net.Uri
import android.os.Handler
import android.os.Looper
import android.util.Base64
import android.view.View
import android.widget.ImageView
import android.widget.TextView
import com.primeott.app.core.AppConfig
import com.primeott.app.data.repository.OttRepository
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.FileOutputStream
import java.net.URLEncoder
import java.util.Locale

/**
 * AvatarStorageHelper - حفظ وضغط صور البروفايل بشكل دائم وخفيف جداً:
 * - يقص الصورة إلى مربع 160×160 ويضغطها بصيغة JPEG 65% (حجمها فقط ~6-12 KB!)
 * - يحفظها محلياً في filesDir حتى لا تختفي أبداً عند إعادة فتح التطبيق
 * - يزامنها تلقائياً مع Cloudflare KV (/user/avatar) دون استهلاك مساحة في قاعدة البيانات
 */
object AvatarStorageHelper {

    private const val AVATAR_SIZE_PX = 160
    private const val JPEG_QUALITY = 65
    private val mainHandler = Handler(Looper.getMainLooper())
    private val jsonMedia = "application/json; charset=utf-8".toMediaType()

    private fun sanitizeKey(userKey: String): String =
        userKey.lowercase(Locale.US).replace(Regex("[^a-z0-9_@.-]"), "_").ifEmpty { "default" }

    fun getLocalAvatarFile(context: Context, userKey: String): File =
        File(context.filesDir, "reyzo_avatar_${sanitizeKey(userKey)}.jpg")

    /**
     * يضغط الصورة المختارة إلى 160×160 (~8KB)، يحفظها محلياً بشكل دائم، ويرفعها للسحابة.
     * يُرجع المسار المحلي للملف المحفوظ أو null عند الفشل.
     */
    fun compressSaveAndUpload(context: Context, userKey: String, sourceUri: Uri): File? {
        return try {
            // 1. قراءة الأبعاد أولاً لتفادي استهلاك الذاكرة
            val boundsOpts = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            context.contentResolver.openInputStream(sourceUri)?.use {
                BitmapFactory.decodeStream(it, null, boundsOpts)
            }
            val srcW = boundsOpts.outWidth.coerceAtLeast(1)
            val srcH = boundsOpts.outHeight.coerceAtLeast(1)
            var sample = 1
            while ((srcW / sample) > AVATAR_SIZE_PX * 3 && (srcH / sample) > AVATAR_SIZE_PX * 3) {
                sample *= 2
            }

            // 2. فك التشفير المصغّر
            val decodeOpts = BitmapFactory.Options().apply { inSampleSize = sample }
            val rawBmp = context.contentResolver.openInputStream(sourceUri)?.use {
                BitmapFactory.decodeStream(it, null, decodeOpts)
            } ?: return null

            // 3. قص مركزي مربع ثم تصغير إلى 160×160
            val side = minOf(rawBmp.width, rawBmp.height)
            val startX = (rawBmp.width - side) / 2
            val startY = (rawBmp.height - side) / 2
            val cropped = Bitmap.createBitmap(rawBmp, startX, startY, side, side)
            if (cropped !== rawBmp) rawBmp.recycle()

            val scaled = Bitmap.createScaledBitmap(cropped, AVATAR_SIZE_PX, AVATAR_SIZE_PX, true)
            if (scaled !== cropped) cropped.recycle()

            // 4. ضغط JPEG 65% (~6-12 KB فقط)
            val baos = ByteArrayOutputStream()
            scaled.compress(Bitmap.CompressFormat.JPEG, JPEG_QUALITY, baos)
            scaled.recycle()
            val jpegBytes = baos.toByteArray()

            // 5. حفظ دائم في الذاكرة الداخلية للتطبيق
            val outFile = getLocalAvatarFile(context, userKey)
            FileOutputStream(outFile).use { it.write(jpegBytes) }

            // 6. رفع النسخة المضغوطة للسحابة في الخلفية
            val b64 = Base64.encodeToString(jpegBytes, Base64.NO_WRAP)
            Thread {
                try {
                    val payload = JSONObject().apply {
                        put("username", userKey)
                        put("avatarBase64", b64)
                    }
                    val req = Request.Builder()
                        .url("${AppConfig.SOCIAL_API_URL.trimEnd('/')}/user/avatar")
                        .post(payload.toString().toRequestBody(jsonMedia))
                        .build()
                    OttRepository.okHttpClient.newCall(req).execute().close()
                } catch (_: Exception) {}
            }.start()

            outFile
        } catch (_: Exception) {
            null
        }
    }

    /**
     * تحميل صورة البروفايل: من الملف المحلي الدائم فوراً، أو جلبها من السحابة إن لم تكن محفوظة محلياً.
     */
    fun loadAvatarInto(
        context: Context,
        userKey: String,
        ivPhoto: ImageView?,
        tvFallback: TextView?,
        fallbackText: String
    ) {
        if (ivPhoto == null) return
        val localFile = getLocalAvatarFile(context, userKey)
        if (localFile.exists() && localFile.length() > 100) {
            val bmp = runCatching { BitmapFactory.decodeFile(localFile.absolutePath) }.getOrNull()
            if (bmp != null) {
                ivPhoto.setImageBitmap(bmp)
                ivPhoto.visibility = View.VISIBLE
                tvFallback?.visibility = View.GONE
                return
            }
        }

        // عرض الحرف الافتراضي مؤقتاً ثم محاولة الجلب من السحابة
        ivPhoto.visibility = View.GONE
        tvFallback?.visibility = View.VISIBLE
        tvFallback?.text = fallbackText

        Thread {
            try {
                val enc = URLEncoder.encode(userKey, "UTF-8")
                val req = Request.Builder()
                    .url("${AppConfig.SOCIAL_API_URL.trimEnd('/')}/user/avatar?user=$enc")
                    .get()
                    .build()
                OttRepository.okHttpClient.newCall(req).execute().use { res ->
                    if (!res.isSuccessful) return@Thread
                    val raw = res.body?.string().orEmpty()
                    val b64 = JSONObject(raw).optString("avatarBase64", "")
                    if (b64.isNotEmpty()) {
                        val bytes = Base64.decode(b64, Base64.NO_WRAP)
                        FileOutputStream(localFile).use { it.write(bytes) }
                        val bmp = BitmapFactory.decodeByteArray(bytes, 0, bytes.size)
                        if (bmp != null) {
                            mainHandler.post {
                                ivPhoto.setImageBitmap(bmp)
                                ivPhoto.visibility = View.VISIBLE
                                tvFallback?.visibility = View.GONE
                            }
                        }
                    }
                }
            } catch (_: Exception) {}
        }.start()
    }

    /**
     * عرض صورة صديق من Base64 (القادمة مع قائمة الأصدقاء) أو من الكاش المحلي / السحابة.
     */
    fun loadBase64OrRemoteAvatar(
        context: Context,
        userKey: String,
        avatarBase64: String,
        ivPhoto: ImageView?,
        tvFallback: TextView?,
        fallbackText: String
    ) {
        if (ivPhoto == null) return
        if (avatarBase64.isNotEmpty()) {
            val bmp = runCatching {
                val bytes = Base64.decode(avatarBase64, Base64.NO_WRAP)
                runCatching { FileOutputStream(getLocalAvatarFile(context, userKey)).use { it.write(bytes) } }
                BitmapFactory.decodeByteArray(bytes, 0, bytes.size)
            }.getOrNull()
            if (bmp != null) {
                ivPhoto.setImageBitmap(bmp)
                ivPhoto.visibility = View.VISIBLE
                tvFallback?.visibility = View.GONE
                return
            }
        }
        loadAvatarInto(context, userKey, ivPhoto, tvFallback, fallbackText)
    }

    /**
     * نقل صورة البروفايل محلياً وسحابياً عند تغيير اسم المستخدم حتى لا تختفي الصورة أبداً.
     */
    fun migrateAvatar(context: Context, oldUserKey: String, newUserKey: String, email: String = "") {
        val oldClean = sanitizeKey(oldUserKey)
        val newClean = sanitizeKey(newUserKey)
        if (oldClean == newClean) return

        val oldFile = getLocalAvatarFile(context, oldUserKey)
        val newFile = getLocalAvatarFile(context, newUserKey)
        var localBytes: ByteArray? = null
        if (oldFile.exists() && oldFile.length() > 100) {
            runCatching {
                localBytes = oldFile.readBytes()
                FileOutputStream(newFile).use { it.write(localBytes!!) }
            }
        }

        Thread {
            try {
                // 1. ترحيل السحابة (الصورة + الأصدقاء + خريطة البريد)
                val migPayload = JSONObject().apply {
                    put("oldUsername", oldUserKey)
                    put("newUsername", newUserKey)
                    put("email", email)
                }
                val migReq = Request.Builder()
                    .url("${AppConfig.SOCIAL_API_URL.trimEnd('/')}/user/avatar/migrate")
                    .post(migPayload.toString().toRequestBody(jsonMedia))
                    .build()
                OttRepository.okHttpClient.newCall(migReq).execute().close()

                // 2. إذا كانت الصورة محفوظة محلياً فقط، نرفعها أيضاً تحت الاسم الجديد لضمان ظهورها للأصدقاء
                if (localBytes != null && localBytes!!.isNotEmpty()) {
                    val b64 = Base64.encodeToString(localBytes, Base64.NO_WRAP)
                    val upPayload = JSONObject().apply {
                        put("username", newUserKey)
                        put("avatarBase64", b64)
                    }
                    val upReq = Request.Builder()
                        .url("${AppConfig.SOCIAL_API_URL.trimEnd('/')}/user/avatar")
                        .post(upPayload.toString().toRequestBody(jsonMedia))
                        .build()
                    OttRepository.okHttpClient.newCall(upReq).execute().close()
                }
            } catch (_: Exception) {}
        }.start()
    }

    fun clearAvatar(context: Context, userKey: String) {
        runCatching { getLocalAvatarFile(context, userKey).delete() }
        Thread {
            try {
                val payload = JSONObject().apply {
                    put("username", userKey)
                    put("avatarBase64", "")
                }
                val req = Request.Builder()
                    .url("${AppConfig.SOCIAL_API_URL.trimEnd('/')}/user/avatar")
                    .post(payload.toString().toRequestBody(jsonMedia))
                    .build()
                OttRepository.okHttpClient.newCall(req).execute().close()
            } catch (_: Exception) {}
        }.start()
    }
}
