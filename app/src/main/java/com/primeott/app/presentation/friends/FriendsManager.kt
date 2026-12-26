package com.primeott.app.presentation.friends

import android.content.Context
import com.primeott.app.core.AppConfig
import com.primeott.app.data.remote.SessionManager
import com.primeott.app.data.repository.OttRepository
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONArray
import org.json.JSONObject
import java.net.URLEncoder
import java.util.Locale

data class FriendEntry(
    val username: String,
    val email: String = "",
    val displayName: String = username,
    val isOnline: Boolean = false,
    val lastSeenAt: Long = 0L,
    val activeRoomCode: String = "",
    val activeRoomTitle: String = "",
    val avatarBase64: String = ""
)

data class FriendRequestEntry(
    val fromUsername: String,
    val fromEmail: String = "",
    val fromDisplayName: String = fromUsername,
    val createdAt: Long = 0L
)

data class RoomInviteEntry(
    val inviteId: String,
    val fromUsername: String,
    val fromDisplayName: String,
    val roomCode: String,
    val roomName: String,
    val streamTitle: String,
    val createdAt: Long = 0L
)

data class FriendsSnapshot(
    val friends: List<FriendEntry> = emptyList(),
    val incomingRequests: List<FriendRequestEntry> = emptyList(),
    val roomInvites: List<RoomInviteEntry> = emptyList(),
    val serverSupported: Boolean = true
)

/**
 * FriendsManager - إدارة نظام الأصدقاء (إضافة، قبول/رفض، حالة الاتصال المباشر Online، ودعوات الغرف).
 */
object FriendsManager {

    private val jsonMedia = "application/json; charset=utf-8".toMediaType()
    private val baseUrl: String get() = AppConfig.SOCIAL_API_URL.trimEnd('/')

    fun getCurrentUserKey(context: Context): String {
        val prefs = context.getSharedPreferences("royal_auth_prefs", Context.MODE_PRIVATE)
        val user = prefs.getString("current_user", "")?.trim().orEmpty()
        if (user.isNotEmpty() && !user.equals("زائر", true)) {
            return user.lowercase(Locale.US)
        }
        val email = prefs.getString("current_account_email", "")?.trim().orEmpty()
        if (email.isNotEmpty()) return email.lowercase(Locale.US)
        val fallback = SessionManager.getUserName(context).trim()
        return if (fallback.isNotEmpty() && fallback != "Prime User") fallback.lowercase(Locale.US)
        else "user_${SessionManager.getDeviceId(context).takeLast(6).lowercase(Locale.US)}"
    }

    fun getCurrentDisplayName(context: Context): String {
        val prefs = context.getSharedPreferences("royal_auth_prefs", Context.MODE_PRIVATE)
        val display = prefs.getString("current_display_name", "")?.trim().orEmpty()
        if (display.isNotEmpty() && !display.equals("Prime User", true)) return display
        val user = prefs.getString("current_user", "")?.trim().orEmpty()
        if (user.isNotEmpty() && !user.equals("Prime User", true)) return user
        return SessionManager.getUserName(context)
    }

    fun getCurrentEmail(context: Context): String {
        val prefs = context.getSharedPreferences("royal_auth_prefs", Context.MODE_PRIVATE)
        return prefs.getString("current_account_email", "")?.trim()?.lowercase(Locale.US).orEmpty()
    }

    data class LivePulseResult(
        val invites: List<RoomInviteEntry> = emptyList(),
        val notifications: List<com.primeott.app.presentation.common.InAppNotificationItem> = emptyList(),
        val friendRequests: List<FriendRequestEntry> = emptyList()
    )

    suspend fun sendLivePulse(
        context: Context,
        activeRoomCode: String = "",
        activeRoomTitle: String = ""
    ): LivePulseResult = withContext(Dispatchers.IO) {
        try {
            val authPrefs = context.getSharedPreferences("royal_auth_prefs", Context.MODE_PRIVATE)
            val isGuest = authPrefs.getBoolean("is_guest", false)
            val jwt = authPrefs.getString("auth_jwt_token", "").orEmpty()
            val lang = SessionManager.getLanguage(context)
            val payload = JSONObject().apply {
                put("username", if (isGuest) "" else getCurrentUserKey(context))
                put("displayName", getCurrentDisplayName(context))
                put("email", if (isGuest) "" else getCurrentEmail(context))
                put("deviceId", SessionManager.getDeviceId(context))
                put("isGuest", isGuest)
                put("lang", lang)
                put("activeRoomCode", activeRoomCode)
                put("activeRoomTitle", activeRoomTitle)
            }
            val reqBuilder = Request.Builder()
                .url("$baseUrl/friends/heartbeat")
                .post(payload.toString().toRequestBody(jsonMedia))
            if (jwt.isNotBlank()) {
                reqBuilder.header("Authorization", "Bearer $jwt")
            }
            OttRepository.okHttpClient.newCall(reqBuilder.build()).execute().use { res ->
                val raw = res.body?.string() ?: return@withContext LivePulseResult()
                val json = runCatching { JSONObject(raw) }.getOrNull() ?: return@withContext LivePulseResult()
                if (res.code == 403 && json.optBoolean("banned", false)) {
                    SessionManager.ACCOUNT_BANNED = true
                    SessionManager.ACCOUNT_BAN_REASON = json.optString("banReason", "")
                    return@withContext LivePulseResult()
                }
                if (!res.isSuccessful) return@withContext LivePulseResult()
                val role = json.optString("role", "")
                if (role.isNotBlank()) {
                    SessionManager.CURRENT_USER_ROLE = role
                    authPrefs.edit().putString("current_role", role).apply()
                }
                SessionManager.applyLiveConfigJson(json.optJSONObject("liveConfig"))
                val invites = parseInvites(json.optJSONArray("invites"))
                val notifications = com.primeott.app.presentation.common.InAppNotificationManager
                    .parseNotificationsArray(json.optJSONArray("notifications"))
                val friendRequests = parseRequests(json.optJSONArray("friendRequests"))
                LivePulseResult(invites = invites, notifications = notifications, friendRequests = friendRequests)
            }
        } catch (_: Exception) {
            LivePulseResult()
        }
    }

    suspend fun sendHeartbeat(
        context: Context,
        activeRoomCode: String = "",
        activeRoomTitle: String = ""
    ): List<RoomInviteEntry> = sendLivePulse(context, activeRoomCode, activeRoomTitle).invites

    fun sendOfflineAsync(context: Context) {
        val appCtx = context.applicationContext
        val authPrefs = appCtx.getSharedPreferences("royal_auth_prefs", Context.MODE_PRIVATE)
        if (authPrefs.getBoolean("is_guest", false)) return
        val uKey = getCurrentUserKey(appCtx)
        val email = getCurrentEmail(appCtx)
        if (uKey.isBlank() && email.isBlank()) return
        kotlinx.coroutines.CoroutineScope(Dispatchers.IO).launch {
            try {
                val payload = JSONObject().apply {
                    put("username", uKey)
                    put("email", email)
                }
                val req = Request.Builder()
                    .url("$baseUrl/friends/offline")
                    .post(payload.toString().toRequestBody(jsonMedia))
                    .build()
                OttRepository.okHttpClient.newCall(req).execute().close()
            } catch (_: Exception) {}
        }
    }

    suspend fun fetchFriendsData(context: Context): FriendsSnapshot = withContext(Dispatchers.IO) {
        val cachePrefs = context.getSharedPreferences("reyzo_friends_cache", Context.MODE_PRIVATE)
        val rawUserKey = getCurrentUserKey(context)
        val rawEmail = getCurrentEmail(context)
        try {
            val userKey = URLEncoder.encode(rawUserKey, "UTF-8")
            val emailParam = if (rawEmail.isNotEmpty()) "&email=${URLEncoder.encode(rawEmail, "UTF-8")}" else ""
            val req = Request.Builder()
                .url("$baseUrl/friends/list?user=$userKey$emailParam")
                .get()
                .build()
            OttRepository.okHttpClient.newCall(req).execute().use { res ->
                val raw = res.body?.string().orEmpty()
                if (!res.isSuccessful || !raw.trim().startsWith("{")) {
                    return@withContext loadCachedSnapshot(cachePrefs, rawUserKey)
                }
                val json = JSONObject(raw)
                val friends = parseFriends(json.optJSONArray("friends"))
                    .sortedWith(compareByDescending<FriendEntry> { it.isOnline }.thenBy { it.displayName.lowercase(Locale.US) })
                val requests = parseRequests(json.optJSONArray("requests"))
                val invites = parseInvites(json.optJSONArray("invites"))
                cachePrefs.edit().putString("snap_$rawUserKey", raw).apply()
                FriendsSnapshot(friends, requests, invites, serverSupported = true)
            }
        } catch (_: Exception) {
            loadCachedSnapshot(cachePrefs, rawUserKey)
        }
    }

    private fun loadCachedSnapshot(cachePrefs: android.content.SharedPreferences, userKey: String): FriendsSnapshot {
        val cached = cachePrefs.getString("snap_$userKey", "").orEmpty()
        if (cached.startsWith("{")) {
            val json = runCatching { JSONObject(cached) }.getOrNull()
            if (json != null) {
                val friends = parseFriends(json.optJSONArray("friends"))
                    .map { it.copy(isOnline = false) }
                    .sortedBy { it.displayName.lowercase(Locale.US) }
                return FriendsSnapshot(friends, emptyList(), emptyList(), serverSupported = true)
            }
        }
        return FriendsSnapshot(serverSupported = false)
    }

    data class UserSearchResult(
        val id: Long,
        val name: String,
        val username: String,
        val avatarUrl: String = "",
        val avatarBase64: String = "",
        val status: String = "none", // "none" | "pending" | "friend"
        val pendingDirection: String = ""
    )

    suspend fun searchUsers(context: Context, query: String): List<UserSearchResult> = withContext(Dispatchers.IO) {
        val cleanQ = query.trim().removePrefix("@").trim()
        if (cleanQ.length < 2) return@withContext emptyList()
        try {
            val authPrefs = context.getSharedPreferences("royal_auth_prefs", Context.MODE_PRIVATE)
            val jwt = authPrefs.getString("auth_jwt_token", "").orEmpty()
            val rawUserKey = getCurrentUserKey(context)
            val rawEmail = getCurrentEmail(context)
            val qEnc = URLEncoder.encode(cleanQ, "UTF-8")
            val userEnc = URLEncoder.encode(rawUserKey, "UTF-8")
            val emailParam = if (rawEmail.isNotEmpty()) "&email=${URLEncoder.encode(rawEmail, "UTF-8")}" else ""

            val reqBuilder = Request.Builder()
                .url("$baseUrl/api/friends/search?q=$qEnc&user=$userEnc$emailParam")
                .get()
            if (jwt.isNotBlank()) {
                reqBuilder.header("Authorization", "Bearer $jwt")
            }

            OttRepository.okHttpClient.newCall(reqBuilder.build()).execute().use { res ->
                val raw = res.body?.string().orEmpty()
                if (!res.isSuccessful || !raw.trim().startsWith("{")) return@withContext emptyList()
                val arr = JSONObject(raw).optJSONArray("users") ?: return@withContext emptyList()
                val out = mutableListOf<UserSearchResult>()
                for (i in 0 until arr.length()) {
                    val o = arr.optJSONObject(i) ?: continue
                    val uname = o.optString("username", "").trim()
                    if (uname.isEmpty()) continue
                    out.add(
                        UserSearchResult(
                            id = o.optLong("id", 0L),
                            name = o.optString("name", uname).ifBlank { uname },
                            username = uname,
                            avatarUrl = o.optString("avatar_url", ""),
                            avatarBase64 = o.optString("avatar_base64", ""),
                            status = o.optString("status", "none"),
                            pendingDirection = o.optString("pending_direction", "")
                        )
                    )
                }
                out
            }
        } catch (_: Exception) {
            emptyList()
        }
    }

    suspend fun sendFriendRequest(context: Context, targetIdentifier: String): Pair<Boolean, String> = withContext(Dispatchers.IO) {
        val cleanTarget = targetIdentifier.trim().lowercase(Locale.US)
        val me = getCurrentUserKey(context)
        if (cleanTarget.isEmpty()) return@withContext false to context.getString(com.primeott.app.R.string.friends_err_enter_target)
        if (cleanTarget == me || cleanTarget == getCurrentEmail(context)) {
            return@withContext false to context.getString(com.primeott.app.R.string.friends_err_self)
        }
        try {
            val payload = JSONObject().apply {
                put("fromUsername", me)
                put("fromDisplayName", getCurrentDisplayName(context))
                put("fromEmail", getCurrentEmail(context))
                put("target", cleanTarget)
                put("lang", SessionManager.getLanguage(context))
            }
            val req = Request.Builder()
                .url("$baseUrl/friends/request")
                .post(payload.toString().toRequestBody(jsonMedia))
                .build()
            OttRepository.okHttpClient.newCall(req).execute().use { res ->
                val raw = res.body?.string().orEmpty()
                val json = runCatching { JSONObject(raw) }.getOrNull()
                if (res.isSuccessful && json?.optBoolean("success", false) == true) {
                    return@withContext true to (json.optString("message").ifEmpty { context.getString(com.primeott.app.R.string.friends_ok_req_sent) })
                }
                val msg = json?.optString("message").orEmpty().ifEmpty { context.getString(com.primeott.app.R.string.friends_err_req_failed) }
                false to msg
            }
        } catch (_: Exception) {
            false to context.getString(com.primeott.app.R.string.friends_err_network)
        }
    }

    suspend fun respondToRequest(context: Context, fromUsername: String, accept: Boolean): Pair<Boolean, String> = withContext(Dispatchers.IO) {
        try {
            val payload = JSONObject().apply {
                put("username", getCurrentUserKey(context))
                put("displayName", getCurrentDisplayName(context))
                put("fromUsername", fromUsername.trim().lowercase(Locale.US))
                put("accept", accept)
                put("lang", SessionManager.getLanguage(context))
            }
            val req = Request.Builder()
                .url("$baseUrl/friends/respond")
                .post(payload.toString().toRequestBody(jsonMedia))
                .build()
            OttRepository.okHttpClient.newCall(req).execute().use { res ->
                val raw = res.body?.string().orEmpty()
                val json = runCatching { JSONObject(raw) }.getOrNull()
                val ok = res.isSuccessful && json?.optBoolean("success", false) == true
                val defaultMsg = context.getString(if (accept) com.primeott.app.R.string.friends_ok_accepted else com.primeott.app.R.string.friends_ok_declined)
                ok to (json?.optString("message").orEmpty().ifEmpty { if (ok) defaultMsg else context.getString(com.primeott.app.R.string.friends_err_op_failed) })
            }
        } catch (_: Exception) {
            false to context.getString(com.primeott.app.R.string.friends_err_network)
        }
    }

    suspend fun removeFriend(context: Context, friendUsername: String): Boolean = withContext(Dispatchers.IO) {
        try {
            val payload = JSONObject().apply {
                put("username", getCurrentUserKey(context))
                put("friendUsername", friendUsername.trim().lowercase(Locale.US))
            }
            val req = Request.Builder()
                .url("$baseUrl/friends/remove")
                .post(payload.toString().toRequestBody(jsonMedia))
                .build()
            OttRepository.okHttpClient.newCall(req).execute().use { it.isSuccessful }
        } catch (_: Exception) {
            false
        }
    }

    suspend fun sendRoomInvite(
        context: Context,
        toUsername: String,
        roomCode: String,
        roomName: String,
        streamTitle: String
    ): Pair<Boolean, String> = withContext(Dispatchers.IO) {
        try {
            val payload = JSONObject().apply {
                put("fromUsername", getCurrentUserKey(context))
                put("fromDisplayName", getCurrentDisplayName(context))
                put("toUsername", toUsername.trim().lowercase(Locale.US))
                put("roomCode", roomCode.uppercase(Locale.US))
                put("roomName", roomName)
                put("streamTitle", streamTitle)
                put("lang", SessionManager.getLanguage(context))
            }
            val req = Request.Builder()
                .url("$baseUrl/friends/invite")
                .post(payload.toString().toRequestBody(jsonMedia))
                .build()
            OttRepository.okHttpClient.newCall(req).execute().use { res ->
                val raw = res.body?.string().orEmpty()
                val json = runCatching { JSONObject(raw) }.getOrNull()
                val ok = res.isSuccessful && json?.optBoolean("success", false) == true
                ok to (json?.optString("message").orEmpty().ifEmpty {
                    context.getString(if (ok) com.primeott.app.R.string.friends_ok_invite_sent else com.primeott.app.R.string.friends_err_invite_failed)
                })
            }
        } catch (_: Exception) {
            false to context.getString(com.primeott.app.R.string.friends_err_network)
        }
    }

    suspend fun dismissRoomInvite(context: Context, inviteId: String) = withContext(Dispatchers.IO) {
        try {
            val payload = JSONObject().apply {
                put("username", getCurrentUserKey(context))
                put("inviteId", inviteId)
            }
            val req = Request.Builder()
                .url("$baseUrl/friends/invite/dismiss")
                .post(payload.toString().toRequestBody(jsonMedia))
                .build()
            OttRepository.okHttpClient.newCall(req).execute().close()
        } catch (_: Exception) {}
    }

    private fun parseFriends(arr: JSONArray?): List<FriendEntry> {
        if (arr == null) return emptyList()
        val list = ArrayList<FriendEntry>(arr.length())
        for (i in 0 until arr.length()) {
            val o = arr.optJSONObject(i) ?: continue
            list.add(
                FriendEntry(
                    username = o.optString("username"),
                    email = o.optString("email"),
                    displayName = o.optString("displayName").ifEmpty { o.optString("username") },
                    isOnline = o.optBoolean("isOnline", false),
                    lastSeenAt = o.optLong("lastSeenAt", 0L),
                    activeRoomCode = o.optString("activeRoomCode"),
                    activeRoomTitle = o.optString("activeRoomTitle"),
                    avatarBase64 = o.optString("avatarBase64")
                )
            )
        }
        return list
    }

    private fun parseRequests(arr: JSONArray?): List<FriendRequestEntry> {
        if (arr == null) return emptyList()
        val list = ArrayList<FriendRequestEntry>(arr.length())
        for (i in 0 until arr.length()) {
            val o = arr.optJSONObject(i) ?: continue
            list.add(
                FriendRequestEntry(
                    fromUsername = o.optString("fromUsername"),
                    fromEmail = o.optString("fromEmail"),
                    fromDisplayName = o.optString("fromDisplayName").ifEmpty { o.optString("fromUsername") },
                    createdAt = o.optLong("createdAt", 0L)
                )
            )
        }
        return list
    }

    private fun parseInvites(arr: JSONArray?): List<RoomInviteEntry> {
        if (arr == null) return emptyList()
        val list = ArrayList<RoomInviteEntry>(arr.length())
        for (i in 0 until arr.length()) {
            val o = arr.optJSONObject(i) ?: continue
            list.add(
                RoomInviteEntry(
                    inviteId = o.optString("inviteId"),
                    fromUsername = o.optString("fromUsername"),
                    fromDisplayName = o.optString("fromDisplayName").ifEmpty { o.optString("fromUsername") },
                    roomCode = o.optString("roomCode"),
                    roomName = o.optString("roomName"),
                    streamTitle = o.optString("streamTitle"),
                    createdAt = o.optLong("createdAt", 0L)
                )
            )
        }
        return list
    }
}
