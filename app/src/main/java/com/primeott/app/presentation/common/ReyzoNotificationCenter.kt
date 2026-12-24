package com.primeott.app.presentation.common

import android.Manifest
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Color
import android.net.Uri
import android.os.Build
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.core.content.ContextCompat
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.ExistingWorkPolicy
import androidx.work.NetworkType
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import com.primeott.app.MainActivity
import com.primeott.app.R
import com.primeott.app.core.AppConfig
import com.primeott.app.data.remote.SessionManager
import com.primeott.app.data.repository.OttRepository
import com.primeott.app.presentation.friends.FriendsManager
import com.primeott.app.presentation.watch.WatchRoomActivity
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONObject
import java.util.concurrent.TimeUnit

/**
 * ReyzoNotificationCenter — نظام الإشعارات الخارجية (خارج التطبيق) في شريط إشعارات أندرويد
 * يدعم 3 قنوات مخصّصة، تفضيلات دقيقة في الإعدادات، ترجمة كاملة (AR/EN/FR)، وفحص خلفي عبر WorkManager.
 */
object ReyzoNotificationCenter {

    private const val PREF_NAME = "reyzo_notif_prefs"
    private const val KEY_MASTER = "notif_master_enabled"
    private const val KEY_ADMIN = "notif_admin_enabled"
    private const val KEY_INVITES = "notif_invites_enabled"
    private const val KEY_FRIENDS = "notif_friends_enabled"
    private const val KEY_SOUND = "notif_sound_enabled"
    private const val KEY_VIBRATE = "notif_vibrate_enabled"

    private const val KEY_SEEN_ADMIN_IDS = "seen_sys_admin_ids"
    private const val KEY_SEEN_INVITE_IDS = "seen_sys_invite_ids"
    private const val KEY_SEEN_FRIEND_KEYS = "seen_sys_friend_keys"

    const val CHANNEL_ADMIN = "reyzo_channel_admin"
    const val CHANNEL_INVITES = "reyzo_channel_invites"
    const val CHANNEL_FRIENDS = "reyzo_channel_friends"

    private const val PERIODIC_WORK_NAME = "reyzo_bg_notif_periodic"
    private const val QUICK_WORK_NAME = "reyzo_bg_notif_quick"

    const val EXTRA_OPEN_FRIENDS = "extra_open_friends"

    private fun prefs(ctx: Context) = ctx.getSharedPreferences(PREF_NAME, Context.MODE_PRIVATE)

    fun isMasterEnabled(ctx: Context): Boolean = prefs(ctx).getBoolean(KEY_MASTER, true)
    fun setMasterEnabled(ctx: Context, enabled: Boolean) {
        prefs(ctx).edit().putBoolean(KEY_MASTER, enabled).apply()
        if (enabled) schedulePeriodicWorker(ctx) else cancelAllWorkers(ctx)
    }

    fun isAdminAlertsEnabled(ctx: Context): Boolean = prefs(ctx).getBoolean(KEY_ADMIN, true)
    fun setAdminAlertsEnabled(ctx: Context, enabled: Boolean) =
        prefs(ctx).edit().putBoolean(KEY_ADMIN, enabled).apply()

    fun isRoomInvitesEnabled(ctx: Context): Boolean = prefs(ctx).getBoolean(KEY_INVITES, true)
    fun setRoomInvitesEnabled(ctx: Context, enabled: Boolean) =
        prefs(ctx).edit().putBoolean(KEY_INVITES, enabled).apply()

    fun isFriendRequestsEnabled(ctx: Context): Boolean = prefs(ctx).getBoolean(KEY_FRIENDS, true)
    fun setFriendRequestsEnabled(ctx: Context, enabled: Boolean) =
        prefs(ctx).edit().putBoolean(KEY_FRIENDS, enabled).apply()

    fun isSoundEnabled(ctx: Context): Boolean = prefs(ctx).getBoolean(KEY_SOUND, true)
    fun setSoundEnabled(ctx: Context, enabled: Boolean) =
        prefs(ctx).edit().putBoolean(KEY_SOUND, enabled).apply()

    fun isVibrateEnabled(ctx: Context): Boolean = prefs(ctx).getBoolean(KEY_VIBRATE, true)
    fun setVibrateEnabled(ctx: Context, enabled: Boolean) =
        prefs(ctx).edit().putBoolean(KEY_VIBRATE, enabled).apply()

    fun hasSystemPermission(ctx: Context): Boolean {
        val osAllowed = NotificationManagerCompat.from(ctx).areNotificationsEnabled()
        if (!osAllowed) return false
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            ContextCompat.checkSelfPermission(ctx, Manifest.permission.POST_NOTIFICATIONS) == PackageManager.PERMISSION_GRANTED
        } else {
            true
        }
    }

    fun localizedContext(ctx: Context): Context = LocaleHelper.applyLocale(ctx)

    fun ensureChannels(ctx: Context) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O) return
        val lCtx = localizedContext(ctx)
        val nm = ctx.getSystemService(Context.NOTIFICATION_SERVICE) as? NotificationManager ?: return

        val chAdmin = NotificationChannel(
            CHANNEL_ADMIN,
            lCtx.getString(R.string.notif_ch_admin_name),
            NotificationManager.IMPORTANCE_HIGH
        ).apply {
            description = lCtx.getString(R.string.notif_ch_admin_desc)
            enableLights(true)
            lightColor = Color.parseColor("#E50914")
            enableVibration(true)
        }

        val chInvites = NotificationChannel(
            CHANNEL_INVITES,
            lCtx.getString(R.string.notif_ch_invites_name),
            NotificationManager.IMPORTANCE_HIGH
        ).apply {
            description = lCtx.getString(R.string.notif_ch_invites_desc)
            enableLights(true)
            lightColor = Color.parseColor("#E50914")
            enableVibration(true)
        }

        val chFriends = NotificationChannel(
            CHANNEL_FRIENDS,
            lCtx.getString(R.string.notif_ch_friends_name),
            NotificationManager.IMPORTANCE_DEFAULT
        ).apply {
            description = lCtx.getString(R.string.notif_ch_friends_desc)
            enableVibration(true)
        }

        nm.createNotificationChannel(chAdmin)
        nm.createNotificationChannel(chInvites)
        nm.createNotificationChannel(chFriends)
    }

    fun schedulePeriodicWorker(ctx: Context) {
        if (!isMasterEnabled(ctx)) return
        runCatching {
            val constraints = Constraints.Builder()
                .setRequiredNetworkType(NetworkType.CONNECTED)
                .build()
            val req = PeriodicWorkRequestBuilder<ReyzoBackgroundNotifWorker>(15, TimeUnit.MINUTES)
                .setConstraints(constraints)
                .build()
            WorkManager.getInstance(ctx.applicationContext).enqueueUniquePeriodicWork(
                PERIODIC_WORK_NAME,
                ExistingPeriodicWorkPolicy.KEEP,
                req
            )
        }
    }

    fun scheduleQuickBackgroundCheck(ctx: Context, delaySeconds: Long = 35L) {
        if (!isMasterEnabled(ctx)) return
        runCatching {
            val constraints = Constraints.Builder()
                .setRequiredNetworkType(NetworkType.CONNECTED)
                .build()
            val req = OneTimeWorkRequestBuilder<ReyzoBackgroundNotifWorker>()
                .setInitialDelay(delaySeconds, TimeUnit.SECONDS)
                .setConstraints(constraints)
                .build()
            WorkManager.getInstance(ctx.applicationContext).enqueueUniqueWork(
                QUICK_WORK_NAME,
                ExistingWorkPolicy.REPLACE,
                req
            )
        }
    }

    fun cancelAllWorkers(ctx: Context) {
        runCatching {
            val wm = WorkManager.getInstance(ctx.applicationContext)
            wm.cancelUniqueWork(PERIODIC_WORK_NAME)
            wm.cancelUniqueWork(QUICK_WORK_NAME)
        }
    }

    private fun markSeenIfNew(ctx: Context, key: String, itemId: String): Boolean {
        val p = prefs(ctx)
        val set = (p.getStringSet(key, emptySet()) ?: emptySet()).toMutableSet()
        if (set.contains(itemId)) return false
        set.add(itemId)
        val trimmed = if (set.size > 80) set.toList().takeLast(60).toSet() else set
        p.edit().putStringSet(key, trimmed).apply()
        return true
    }

    fun markAdminNotifSeen(ctx: Context, id: Int) {
        markSeenIfNew(ctx, KEY_SEEN_ADMIN_IDS, id.toString())
    }

    fun markInviteSeen(ctx: Context, inviteId: String) {
        markSeenIfNew(ctx, KEY_SEEN_INVITE_IDS, inviteId)
    }

    private fun postSystemNotification(
        ctx: Context,
        channelId: String,
        notifId: Int,
        title: String,
        body: String,
        pendingIntent: PendingIntent
    ) {
        if (!isMasterEnabled(ctx) || !hasSystemPermission(ctx)) return
        ensureChannels(ctx)

        val builder = NotificationCompat.Builder(ctx, channelId)
            .setSmallIcon(R.drawable.ic_auth_bell)
            .setColor(Color.parseColor("#E50914"))
            .setContentTitle(title)
            .setContentText(body)
            .setStyle(NotificationCompat.BigTextStyle().bigText(body))
            .setAutoCancel(true)
            .setContentIntent(pendingIntent)
            .setPriority(NotificationCompat.PRIORITY_HIGH)

        val sound = isSoundEnabled(ctx)
        val vib = isVibrateEnabled(ctx)
        if (!sound && !vib) {
            builder.setSilent(true)
        } else {
            var defaults = 0
            if (sound) defaults = defaults or NotificationCompat.DEFAULT_SOUND
            if (vib) defaults = defaults or NotificationCompat.DEFAULT_VIBRATE
            builder.setDefaults(defaults)
        }

        runCatching {
            NotificationManagerCompat.from(ctx).notify(notifId, builder.build())
        }
    }

    fun postAdminNotificationIfNew(
        ctx: Context,
        id: Int,
        title: String,
        body: String,
        actionUrl: String
    ) {
        if (!isMasterEnabled(ctx) || !isAdminAlertsEnabled(ctx)) return
        if (!markSeenIfNew(ctx, KEY_SEEN_ADMIN_IDS, id.toString())) return

        val intent = if (actionUrl.startsWith("http://") || actionUrl.startsWith("https://")) {
            Intent(Intent.ACTION_VIEW, Uri.parse(actionUrl))
        } else {
            Intent(ctx, MainActivity::class.java).apply {
                flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP
            }
        }
        val pi = PendingIntent.getActivity(
            ctx,
            10_000 + id,
            intent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        postSystemNotification(ctx, CHANNEL_ADMIN, 10_000 + id, title, body, pi)
    }

    fun postRoomInviteIfNew(
        ctx: Context,
        inviteId: String,
        fromDisplayName: String,
        roomCode: String,
        roomName: String,
        streamTitle: String
    ) {
        if (!isMasterEnabled(ctx) || !isRoomInvitesEnabled(ctx)) return
        if (!markSeenIfNew(ctx, KEY_SEEN_INVITE_IDS, inviteId)) return

        val lCtx = localizedContext(ctx)
        val title = lCtx.getString(R.string.notif_sys_invite_title, fromDisplayName)
        val roomLabel = roomName.ifBlank { "#$roomCode" }
        val body = if (streamTitle.isNotBlank()) {
            lCtx.getString(R.string.notif_sys_invite_body_media, roomLabel, streamTitle)
        } else {
            lCtx.getString(R.string.notif_sys_invite_body_simple, roomLabel, roomCode)
        }
        val intent = Intent(ctx, WatchRoomActivity::class.java).apply {
            flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP
            putExtra(WatchRoomActivity.EXTRA_ROOM_CODE, roomCode)
        }
        val reqCode = 20_000 + (inviteId.hashCode() and 0x1FFF)
        val pi = PendingIntent.getActivity(
            ctx,
            reqCode,
            intent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        postSystemNotification(ctx, CHANNEL_INVITES, reqCode, title, body, pi)
    }

    fun postFriendRequestIfNew(
        ctx: Context,
        fromUsername: String,
        fromDisplayName: String,
        createdAt: Long
    ) {
        if (!isMasterEnabled(ctx) || !isFriendRequestsEnabled(ctx)) return
        val dedupeKey = "${fromUsername}_$createdAt"
        if (!markSeenIfNew(ctx, KEY_SEEN_FRIEND_KEYS, dedupeKey)) return

        val lCtx = localizedContext(ctx)
        val title = lCtx.getString(R.string.notif_sys_friend_title)
        val body = lCtx.getString(R.string.notif_sys_friend_body, fromDisplayName.ifBlank { fromUsername })
        val intent = Intent(ctx, MainActivity::class.java).apply {
            flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP
            putExtra(EXTRA_OPEN_FRIENDS, true)
        }
        val reqCode = 30_000 + (dedupeKey.hashCode() and 0x1FFF)
        val pi = PendingIntent.getActivity(
            ctx,
            reqCode,
            intent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        postSystemNotification(ctx, CHANNEL_FRIENDS, reqCode, title, body, pi)
    }

    fun postTestNotification(ctx: Context): Boolean {
        if (!hasSystemPermission(ctx)) return false
        ensureChannels(ctx)
        val lCtx = localizedContext(ctx)
        val intent = Intent(ctx, MainActivity::class.java).apply {
            flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP
        }
        val pi = PendingIntent.getActivity(
            ctx,
            99_001,
            intent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        val prevMaster = isMasterEnabled(ctx)
        if (!prevMaster) prefs(ctx).edit().putBoolean(KEY_MASTER, true).apply()
        postSystemNotification(
            ctx = ctx,
            channelId = CHANNEL_ADMIN,
            notifId = 99_001,
            title = lCtx.getString(R.string.notif_test_title),
            body = lCtx.getString(R.string.notif_test_body),
            pendingIntent = pi
        )
        if (!prevMaster) prefs(ctx).edit().putBoolean(KEY_MASTER, false).apply()
        return true
    }
}

class ReyzoBackgroundNotifWorker(
    appContext: Context,
    params: WorkerParameters
) : CoroutineWorker(appContext, params) {

    override suspend fun doWork(): Result {
        val ctx = applicationContext
        if (!ReyzoNotificationCenter.isMasterEnabled(ctx) || !ReyzoNotificationCenter.hasSystemPermission(ctx)) {
            return Result.success()
        }
        try {
            val authPrefs = ctx.getSharedPreferences("royal_auth_prefs", Context.MODE_PRIVATE)
            if (!authPrefs.getBoolean("session_active", false)) return Result.success()

            val isGuest = authPrefs.getBoolean("is_guest", false)
            val lang = SessionManager.getLanguage(ctx)
            val payload = JSONObject().apply {
                put("username", if (isGuest) "" else FriendsManager.getCurrentUserKey(ctx))
                put("displayName", FriendsManager.getCurrentDisplayName(ctx))
                put("email", if (isGuest) "" else FriendsManager.getCurrentEmail(ctx))
                put("deviceId", SessionManager.getDeviceId(ctx))
                put("isGuest", isGuest)
                put("lang", lang)
                put("backgroundPoll", true)
            }
            val url = "${AppConfig.REYZO_API_URL.trimEnd('/')}/friends/heartbeat"
            val req = Request.Builder()
                .url(url)
                .post(payload.toString().toRequestBody("application/json; charset=utf-8".toMediaType()))
                .build()

            OttRepository.okHttpClient.newCall(req).execute().use { res ->
                if (!res.isSuccessful) return Result.success()
                val raw = res.body?.string().orEmpty()
                if (!raw.trim().startsWith("{")) return Result.success()
                val json = JSONObject(raw)

                // 1. Admin / Global Notifications
                val notifArr = json.optJSONArray("notifications")
                if (notifArr != null) {
                    for (i in 0 until notifArr.length()) {
                        val o = notifArr.optJSONObject(i) ?: continue
                        val id = o.optInt("id", 0)
                        val title = o.optString("title", "").trim()
                        val body = o.optString("body", "").trim()
                        val actionUrl = o.optString("actionUrl", "").trim()
                        if (id > 0 && title.isNotEmpty() && body.isNotEmpty()) {
                            ReyzoNotificationCenter.postAdminNotificationIfNew(ctx, id, title, body, actionUrl)
                        }
                    }
                }

                // 2. Watch Together Room Invites
                val invArr = json.optJSONArray("invites")
                if (invArr != null) {
                    for (i in 0 until invArr.length()) {
                        val o = invArr.optJSONObject(i) ?: continue
                        val invId = o.optString("inviteId", "").trim()
                        val code = o.optString("roomCode", "").trim()
                        if (invId.isNotEmpty() && code.isNotEmpty()) {
                            ReyzoNotificationCenter.postRoomInviteIfNew(
                                ctx = ctx,
                                inviteId = invId,
                                fromDisplayName = o.optString("fromDisplayName", o.optString("fromUsername", "REYZO")),
                                roomCode = code,
                                roomName = o.optString("roomName", ""),
                                streamTitle = o.optString("streamTitle", "")
                            )
                        }
                    }
                }

                // 3. Incoming Friend Requests
                val reqArr = json.optJSONArray("friendRequests")
                if (reqArr != null) {
                    for (i in 0 until reqArr.length()) {
                        val o = reqArr.optJSONObject(i) ?: continue
                        val fromUser = o.optString("fromUsername", "").trim()
                        if (fromUser.isNotEmpty()) {
                            ReyzoNotificationCenter.postFriendRequestIfNew(
                                ctx = ctx,
                                fromUsername = fromUser,
                                fromDisplayName = o.optString("fromDisplayName", fromUser),
                                createdAt = o.optLong("createdAt", 0L)
                            )
                        }
                    }
                }
            }
        } catch (_: Exception) {}
        return Result.success()
    }
}
