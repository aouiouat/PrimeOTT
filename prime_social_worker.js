/**
 * REYZO - Unified Real-Time Cloud Core (Cloudflare Workers + Durable Objects + KV)
 * 1. RoomHubDO (Durable Object):
 *    - Binary WebSocket frames: Zero-lag 8kHz G.711 u-law voice chat (<40ms)
 *    - Text WebSocket frames: Instant PLAYBACK_SYNC, CHAT_MSG, EMOJI, VOICE_SPEAKING, MUTE_ALL, ROOM_CLOSED
 *    - Auto-deletes the Watch Room from KV the instant the last viewer disconnects!
 * 2. Watch Rooms API (/api/watch/*):
 *    - /api/watch/rooms, /api/watch/create, /api/watch/join, /api/watch/sync, /api/watch/message, /api/watch/manage
 *    - Strict auto-cleanup: 0 participants OR inactive > 35s => deleted immediately.
 * 3. Social & Friends API (/friends/*) + Micro-Avatars (/user/avatar)
 */

const CORS_HEADERS = {
  "Access-Control-Allow-Origin": "*",
  "Access-Control-Allow-Methods": "GET, POST, OPTIONS",
  "Access-Control-Allow-Headers": "Content-Type, Authorization"
};

function jsonResp(obj, status = 200) {
  return new Response(JSON.stringify(obj), {
    status,
    headers: { ...CORS_HEADERS, "Content-Type": "application/json; charset=utf-8" }
  });
}

function cleanKey(raw) {
  return (raw || "").toString().replace(/^@/, "").toLowerCase().trim();
}

function genRoomCode() {
  const chars = "ABCDEFGHJKLMNPQRSTUVWXYZ23456789";
  let out = "";
  for (let i = 0; i < 6; i++) out += chars[Math.floor(Math.random() * chars.length)];
  return out;
}

async function notifyRegistryDeleteRoom(env, code) {
  const c = (code || "").toUpperCase().trim();
  if (!c || !env.ROOM_HUB) return;
  try {
    const id = env.ROOM_HUB.idFromName("__ROOMS_REGISTRY__");
    const stub = env.ROOM_HUB.get(id);
    await stub.fetch("https://internal/internal/delete-room?code=" + encodeURIComponent(c), { method: "POST" });
  } catch (_) {}
}

async function getSocialState(env, uKey) {
  const k = cleanKey(uKey);
  if (!k || !env.PRIME_SOCIAL_KV) return { friends: [], requests: [], invites: [] };
  const raw = await env.PRIME_SOCIAL_KV.get("social:" + k);
  if (!raw) return { friends: [], requests: [], invites: [] };
  try {
    const parsed = JSON.parse(raw);
    return {
      friends: Array.isArray(parsed.friends) ? parsed.friends : [],
      requests: Array.isArray(parsed.requests) ? parsed.requests : [],
      invites: Array.isArray(parsed.invites) ? parsed.invites : []
    };
  } catch (_) {
    return { friends: [], requests: [], invites: [] };
  }
}

async function saveSocialState(env, uKey, state) {
  const k = cleanKey(uKey);
  if (!k || !env.PRIME_SOCIAL_KV) return;
  await env.PRIME_SOCIAL_KV.put("social:" + k, JSON.stringify(state));
}

async function getPresence(env, uKey) {
  const k = cleanKey(uKey);
  if (!k || !env.PRIME_SOCIAL_KV) return null;
  const raw = await env.PRIME_SOCIAL_KV.get("presence:" + k);
  if (!raw) return null;
  try {
    return JSON.parse(raw);
  } catch (_) {
    return null;
  }
}

/**
 * Durable Object:
 * 1) Per-room WebSocket Hub (zero-lag 8kHz G.711 u-law audio + real-time sync)
 *    Auto-deletes the room from __ROOMS_REGISTRY__ the instant the last viewer disconnects!
 * 2) Global strongly-consistent Watch Rooms Registry (__ROOMS_REGISTRY__)
 *    Zero KV propagation delay: when the last viewer leaves, the room vanishes immediately.
 */
export class RoomHubDO {
  constructor(state, env) {
    this.state = state;
    this.env = env;
    this.sessions = new Map(); // WebSocket -> { userId, userName, roomId }
    this.roomCode = "";
    this.rooms = null; // Lazy-loaded Map<code, roomObj> for __ROOMS_REGISTRY__
  }

  async ensureRoomsLoaded() {
    if (this.rooms !== null) return;
    this.rooms = new Map();
    try {
      const saved = await this.state.storage.list({ prefix: "room:" });
      for (const [key, val] of saved.entries()) {
        if (val && val.room_code) {
          this.rooms.set(val.room_code, val);
        }
      }
    } catch (_) {}
  }

  async putRoom(room) {
    await this.ensureRoomsLoaded();
    this.rooms.set(room.room_code, room);
    await this.state.storage.put("room:" + room.room_code, room);
  }

  async removeRoom(code) {
    await this.ensureRoomsLoaded();
    const c = (code || "").toUpperCase().trim();
    if (!c) return;
    this.rooms.delete(c);
    await this.state.storage.delete("room:" + c);
  }

  async fetch(request) {
    const url = new URL(request.url);
    const path = url.pathname;
    const upgradeHeader = request.headers.get("Upgrade");

    // ---- Mode A: Strongly-Consistent Watch Rooms Registry ----
    if (path === "/internal/delete-room") {
      const code = (url.searchParams.get("code") || "").toUpperCase().trim();
      await this.removeRoom(code);
      return jsonResp({ status: "success", deleted: code });
    }

    if (path.startsWith("/api/watch/")) {
      return this.handleWatchApi(request, path);
    }

    // ---- Mode B: Per-Room WebSocket Hub ----
    if (!upgradeHeader || upgradeHeader.toLowerCase() !== "websocket") {
      return jsonResp({ online: this.sessions.size });
    }

    const roomId = (url.searchParams.get("roomId") || "").toUpperCase().trim();
    if (roomId) this.roomCode = roomId;
    const userId = url.searchParams.get("userId") || ("u_" + Math.floor(Math.random() * 100000));
    const userName = url.searchParams.get("userName") || "مشاهد";

    const pair = new WebSocketPair();
    const [client, server] = Object.values(pair);

    server.accept();
    this.sessions.set(server, { userId, userName, roomId: this.roomCode });

    this.broadcastText(server, JSON.stringify({
      type: "USER_JOINED",
      senderId: userId,
      senderName: userName,
      sentAt: Date.now(),
      data: { onlineCount: this.sessions.size }
    }));

    server.addEventListener("message", (event) => {
      const payload = event.data;
      if (payload instanceof ArrayBuffer || ArrayBuffer.isView(payload)) {
        for (const [peer] of this.sessions.entries()) {
          if (peer !== server) {
            try { peer.send(payload); } catch (_) { this.sessions.delete(peer); }
          }
        }
        return;
      }

      if (typeof payload === "string") {
        if (payload.includes('"type":"PING"')) {
          try { server.send(JSON.stringify({ type: "PONG", ts: Date.now() })); } catch (_) {}
          return;
        }
        this.broadcastText(server, payload);
      }
    });

    const onDisconnect = () => {
      if (this.sessions.delete(server)) {
        const remaining = this.sessions.size;
        if (remaining > 0) {
          this.broadcastText(server, JSON.stringify({
            type: "USER_LEFT",
            senderId: userId,
            senderName: userName,
            sentAt: Date.now(),
            data: { onlineCount: remaining }
          }));
        } else if (this.roomCode) {
          // آخر مشاهد خرج من الغرفة -> حذف الغرفة فوراً من السجل المركزي
          notifyRegistryDeleteRoom(this.env, this.roomCode);
        }
      }
    };

    server.addEventListener("close", onDisconnect);
    server.addEventListener("error", onDisconnect);

    return new Response(null, { status: 101, webSocket: client });
  }

  async handleWatchApi(request, path) {
    await this.ensureRoomsLoaded();
    const now = Date.now();

    if (path === "/api/watch/rooms" && request.method === "GET") {
      const activeRooms = [];
      const toDelete = [];

      for (const [code, r] of this.rooms.entries()) {
        const parts = (r.participants || []).filter(p => (now - (p.last_seen || 0)) < 35000);
        if (parts.length === 0 || (now - (r.last_active_at || r.created_at || 0)) > 45000) {
          toDelete.push(code);
          continue;
        }
        activeRooms.push({
          room_id: r.room_code,
          room_code: r.room_code,
          room_name: r.room_name,
          room_icon: r.room_icon || "🎬",
          host_name: r.host_name,
          is_private: !!r.is_private,
          is_locked: !!r.is_locked,
          content_type: r.content_type || "VOD",
          stream_id: r.stream_id || "0",
          content_title: r.content_title || "بث مشترك",
          content_poster: r.content_poster || "",
          participant_count: parts.length,
          invite_url: "https://prime-ott-friends.adilougm.workers.dev/join/" + r.room_code
        });
      }

      for (const code of toDelete) {
        await this.removeRoom(code);
      }

      activeRooms.sort((a, b) => (b.participant_count || 0) - (a.participant_count || 0));
      return jsonResp({ status: "success", rooms: activeRooms });
    }

    if (path === "/api/watch/create" && request.method === "POST") {
      try {
        const body = await request.json();
        const code = genRoomCode();
        const deviceId = (body.device_id || "").toString().trim();
        const userName = (body.user_name || body.host_name || "مضيف").toString().trim();

        const room = {
          room_id: code,
          room_code: code,
          room_name: (body.room_name || body.title || ("غرفة " + userName)).toString().trim(),
          room_icon: body.room_icon || "🎬",
          host_id: deviceId,
          host_name: userName,
          is_private: !!body.is_private,
          password: (body.password || "").toString().trim(),
          is_locked: false,
          allow_guests_control: !!body.allow_guests_control,
          content_type: body.content_type || "VOD",
          stream_id: (body.stream_id || "0").toString(),
          content_title: (body.content_title || "اختر فيلماً أو قناة للبدء").toString(),
          content_poster: (body.content_poster || "").toString(),
          stream_url: (body.stream_url || "").toString(),
          is_playing: false,
          playback_position_ms: 0,
          sync_seq: 1,
          created_at: now,
          last_active_at: now,
          participants: [
            { device_id: deviceId, user_name: userName, role: "HOST", is_muted: 1, in_voice: 1, last_seen: now }
          ],
          messages: [],
          next_msg_id: 1
        };

        await this.putRoom(room);
        return jsonResp({ status: "success", room_code: code, room_id: code });
      } catch (e) {
        return jsonResp({ status: "error", message: e.message }, 400);
      }
    }

    if (path === "/api/watch/join" && request.method === "POST") {
      try {
        const body = await request.json();
        const code = (body.room_code || body.room_id || "").toString().toUpperCase().trim();
        const deviceId = (body.device_id || "").toString().trim();
        const userName = (body.user_name || "مشاهد").toString().trim();
        const password = (body.password || "").toString().trim();

        const room = this.rooms.get(code);
        if (!room) return jsonResp({ status: "not_found", message: "لم يتم العثور على الغرفة" }, 404);

        const isHost = room.host_id === deviceId;
        if (room.is_private && room.password && !isHost && room.password !== password) {
          return jsonResp({ status: "password_required", require_password: true, message: "كلمة مرور مطلوبة" }, 403);
        }

        room.participants = (room.participants || []).filter(p => (now - (p.last_seen || 0)) < 35000);
        const existing = room.participants.find(p => p.device_id === deviceId);
        if (existing) {
          existing.user_name = userName;
          existing.last_seen = now;
        } else {
          room.participants.push({
            device_id: deviceId,
            user_name: userName,
            role: isHost ? "HOST" : "MEMBER",
            is_muted: 1,
            in_voice: 1,
            last_seen: now
          });
        }
        room.last_active_at = now;
        await this.putRoom(room);

        return jsonResp({
          status: "success",
          room: { ...room, is_host: isHost, invite_url: "https://prime-ott-friends.adilougm.workers.dev/join/" + code },
          participants: room.participants,
          messages: (room.messages || []).slice(-30)
        });
      } catch (e) {
        return jsonResp({ status: "error", message: e.message }, 400);
      }
    }

    if (path === "/api/watch/sync" && request.method === "POST") {
      try {
        const body = await request.json();
        const code = (body.room_id || body.room_code || "").toString().toUpperCase().trim();
        const deviceId = (body.device_id || "").toString().trim();
        const lastMsgId = Number(body.last_message_id || 0);

        const room = this.rooms.get(code);
        if (!room) return jsonResp({ status: "closed", message: "تم إغلاق الغرفة" }, 404);

        room.participants = (room.participants || []).filter(p => (now - (p.last_seen || 0)) < 35000);
        const me = room.participants.find(p => p.device_id === deviceId);
        if (me) {
          me.last_seen = now;
          me.is_muted = body.is_muted ? 1 : 0;
          me.in_voice = body.in_voice ? 1 : 0;
        }

        if (room.participants.length === 0) {
          await this.removeRoom(code);
          return jsonResp({ status: "closed", message: "تم إغلاق الغرفة" }, 404);
        }

        const isHost = room.host_id === deviceId;
        if (isHost && body.playback_update) {
          const pu = body.playback_update;
          if (pu.stream_id !== undefined) room.stream_id = pu.stream_id.toString();
          if (pu.stream_url !== undefined) room.stream_url = pu.stream_url.toString();
          if (pu.content_title !== undefined) room.content_title = pu.content_title.toString();
          if (pu.is_playing !== undefined) room.is_playing = !!pu.is_playing;
          const pos = pu.playback_position_ms ?? pu.position_ms;
          if (pos !== undefined) room.playback_position_ms = Number(pos) || 0;
          room.sync_seq = (room.sync_seq || 1) + 1;
        }

        room.last_active_at = now;
        await this.putRoom(room);

        const newMessages = (room.messages || []).filter(m => Number(m.id) > lastMsgId);
        return jsonResp({
          status: "success",
          room: { ...room, is_host: isHost, invite_url: "https://prime-ott-friends.adilougm.workers.dev/join/" + code },
          participants: room.participants,
          messages: newMessages
        });
      } catch (e) {
        return jsonResp({ status: "error", message: e.message }, 400);
      }
    }

    if (path === "/api/watch/message" && request.method === "POST") {
      try {
        const body = await request.json();
        const code = (body.room_id || body.room_code || "").toString().toUpperCase().trim();
        const deviceId = (body.device_id || "").toString().trim();
        const room = this.rooms.get(code);
        if (!room) return jsonResp({ status: "closed" }, 404);

        const sender = (room.participants || []).find(p => p.device_id === deviceId);
        const msgId = room.next_msg_id || 1;
        room.next_msg_id = msgId + 1;
        room.messages = room.messages || [];
        room.messages.push({
          id: msgId,
          sender_id: deviceId,
          sender_name: (sender && sender.user_name) || "مشاهد",
          message_type: body.message_type || "TEXT",
          content: (body.content || "").toString(),
          created_at: now
        });
        if (room.messages.length > 60) room.messages = room.messages.slice(-60);
        room.last_active_at = now;
        await this.putRoom(room);
        return jsonResp({ status: "success", id: msgId });
      } catch (e) {
        return jsonResp({ status: "error", message: e.message }, 400);
      }
    }

    if (path === "/api/watch/manage" && request.method === "POST") {
      try {
        const body = await request.json();
        const code = (body.room_id || body.room_code || "").toString().toUpperCase().trim();
        const deviceId = (body.device_id || "").toString().trim();
        const action = (body.action || "").toString().toUpperCase().trim();
        const targetId = (body.target_device_id || "").toString().trim();

        const room = this.rooms.get(code);
        if (!room) return jsonResp({ status: "success", closed: true });

        if (action === "CLOSE_ROOM") {
          await this.removeRoom(code);
          return jsonResp({ status: "success", closed: true });
        }

        if (action === "LEAVE") {
          room.participants = (room.participants || []).filter(p => p.device_id !== deviceId);
          if (room.participants.length === 0) {
            // آخر مشاهد خرج -> حذف الغرفة فوراً
            await this.removeRoom(code);
            return jsonResp({ status: "success", closed: true });
          }
          // إذا خرج المضيف وبقي مشاهدون، نقل القيادة لأول مشاهد متبقٍ
          if (room.host_id === deviceId) {
            room.host_id = room.participants[0].device_id;
            room.host_name = room.participants[0].user_name;
            room.participants[0].role = "HOST";
          }
          room.last_active_at = now;
          await this.putRoom(room);
          return jsonResp({ status: "success", remaining: room.participants.length });
        }

        if (action === "KICK" && room.host_id === deviceId && targetId) {
          room.participants = (room.participants || []).filter(p => p.device_id !== targetId);
          if (room.participants.length === 0) {
            await this.removeRoom(code);
          } else {
            await this.putRoom(room);
          }
          return jsonResp({ status: "success" });
        }

        if (action === "MUTE_ALL" && room.host_id === deviceId) {
          for (const p of (room.participants || [])) {
            if (p.device_id !== deviceId) p.is_muted = 1;
          }
          await this.putRoom(room);
          return jsonResp({ status: "success" });
        }

        return jsonResp({ status: "success" });
      } catch (e) {
        return jsonResp({ status: "error", message: e.message }, 400);
      }
    }

    return jsonResp({ status: "not_found" }, 404);
  }

  broadcastText(senderWs, text) {
    for (const [peer] of this.sessions.entries()) {
      if (peer !== senderWs) {
        try {
          peer.send(text);
        } catch (_) {
          this.sessions.delete(peer);
        }
      }
    }
  }
}

export default {
  async fetch(request, env) {
    if (request.method === "OPTIONS") {
      return new Response(null, { headers: CORS_HEADERS });
    }

    const url = new URL(request.url);
    const path = url.pathname;

    if (path === "/health" || path === "/") {
      return jsonResp({ status: "OK", service: "reyzo-realtime-hub", timestamp: Date.now() });
    }

    // ==================== 0. WEBSOCKET ROOM HUB ====================
    if (path === "/ws/room") {
      const roomId = (url.searchParams.get("roomId") || "DEFAULT").toUpperCase().trim();
      if (!env.ROOM_HUB) return jsonResp({ success: false, message: "ROOM_HUB missing" }, 500);
      const id = env.ROOM_HUB.idFromName("room:" + roomId);
      const stub = env.ROOM_HUB.get(id);
      return stub.fetch(request);
    }

    // ==================== 1. WATCH TOGETHER ROOMS API (Strongly Consistent DO) ====================
    if (path.startsWith("/api/watch/")) {
      if (!env.ROOM_HUB) return jsonResp({ status: "error", message: "ROOM_HUB missing" }, 500);
      const id = env.ROOM_HUB.idFromName("__ROOMS_REGISTRY__");
      const stub = env.ROOM_HUB.get(id);
      return stub.fetch(request);
    }

    // ==================== 2. COMPRESSED MICRO-AVATARS ====================
    if (path === "/user/avatar" && request.method === "POST") {
      try {
        const body = await request.json();
        const uKey = cleanKey(body.username);
        const avatarB64 = (body.avatarBase64 || "").toString().trim();
        if (!uKey) return jsonResp({ success: false, message: "username required" }, 400);
        if (avatarB64.length > 45000) return jsonResp({ success: false, message: "Avatar too large" }, 413);
        if (env.PRIME_SOCIAL_KV) {
          if (avatarB64.length === 0) await env.PRIME_SOCIAL_KV.delete("avatar:" + uKey);
          else await env.PRIME_SOCIAL_KV.put("avatar:" + uKey, avatarB64);
        }
        return jsonResp({ success: true, sizeBytes: avatarB64.length });
      } catch (e) {
        return jsonResp({ success: false, message: e.message }, 400);
      }
    }

    if (path === "/user/avatar" && request.method === "GET") {
      const uKey = cleanKey(url.searchParams.get("user"));
      if (!uKey || !env.PRIME_SOCIAL_KV) return jsonResp({ success: false, avatarBase64: "" }, 404);
      const b64 = await env.PRIME_SOCIAL_KV.get("avatar:" + uKey);
      return jsonResp({ success: !!b64, avatarBase64: b64 || "" });
    }

    if (path === "/user/avatar/migrate" && request.method === "POST") {
      try {
        const body = await request.json();
        const oldKey = cleanKey(body.oldUsername);
        const newKey = cleanKey(body.newUsername);
        const email = cleanKey(body.email);
        if (!oldKey || !newKey || oldKey === newKey || !env.PRIME_SOCIAL_KV) {
          return jsonResp({ success: true, migrated: false });
        }
        const b64 = await env.PRIME_SOCIAL_KV.get("avatar:" + oldKey);
        if (b64) {
          await env.PRIME_SOCIAL_KV.put("avatar:" + newKey, b64);
        }
        const oldSocial = await getSocialState(env, oldKey);
        const newSocial = await getSocialState(env, newKey);
        if (newSocial.friends.length === 0 && (oldSocial.friends.length > 0 || oldSocial.requests.length > 0)) {
          await saveSocialState(env, newKey, oldSocial);
        }
        if (email && email.includes("@")) {
          await env.PRIME_SOCIAL_KV.put("email_map:" + email, newKey);
        }
        return jsonResp({ success: true, migrated: !!b64 });
      } catch (e) {
        return jsonResp({ success: false, message: e.message }, 400);
      }
    }

    // ==================== 3. FRIENDS & PRESENCE API ====================
    if (path === "/friends/heartbeat" && request.method === "POST") {
      try {
        const body = await request.json();
        const uKey = cleanKey(body.username);
        if (!uKey) return jsonResp({ success: false }, 400);

        const now = Date.now();
        const email = cleanKey(body.email);
        const pData = {
          username: uKey,
          displayName: (body.displayName || uKey).toString().trim(),
          email,
          lastSeenAt: now,
          activeRoomCode: (body.activeRoomCode || "").toString().toUpperCase().trim(),
          activeRoomTitle: (body.activeRoomTitle || "").toString().trim()
        };

        if (env.PRIME_SOCIAL_KV) {
          await env.PRIME_SOCIAL_KV.put("presence:" + uKey, JSON.stringify(pData), { expirationTtl: 180 });
          if (email && email.includes("@")) {
            await env.PRIME_SOCIAL_KV.put("email_map:" + email, uKey);
          }
        }

        const social = await getSocialState(env, uKey);
        const freshInvites = social.invites.filter(i => (now - (i.createdAt || 0)) < 15 * 60 * 1000);
        return jsonResp({ success: true, invites: freshInvites });
      } catch (e) {
        return jsonResp({ success: false, message: e.message }, 400);
      }
    }

    if (path === "/friends/list" && request.method === "GET") {
      let uKey = cleanKey(url.searchParams.get("user"));
      const emailParam = cleanKey(url.searchParams.get("email"));
      if (!uKey && emailParam && env.PRIME_SOCIAL_KV) {
        uKey = cleanKey(await env.PRIME_SOCIAL_KV.get("email_map:" + emailParam));
      }
      if (!uKey) return jsonResp({ success: false, friends: [], requests: [], invites: [] }, 400);

      const now = Date.now();
      let social = await getSocialState(env, uKey);
      // إذا لم يوجد أصدقاء تحت الاسم الحالي، نتحقق عبر الإيميل لعدم ضياع الأصدقاء أبداً عند تحديث النسخة أو تغيير الاسم
      if (social.friends.length === 0 && emailParam && env.PRIME_SOCIAL_KV) {
        const mapped = cleanKey(await env.PRIME_SOCIAL_KV.get("email_map:" + emailParam));
        if (mapped && mapped !== uKey) {
          const oldSocial = await getSocialState(env, mapped);
          if (oldSocial.friends.length > 0 || oldSocial.requests.length > 0) {
            social = oldSocial;
            await saveSocialState(env, uKey, social);
          }
        }
      }

      const enrichedFriends = [];
      for (const f of social.friends) {
        const p = await getPresence(env, f.username);
        const isOnline = !!(p && (now - (p.lastSeenAt || 0)) < 65000);
        let avatarB64 = "";
        if (env.PRIME_SOCIAL_KV) {
          avatarB64 = (await env.PRIME_SOCIAL_KV.get("avatar:" + cleanKey(f.username))) || "";
        }
        enrichedFriends.push({
          username: f.username,
          displayName: (p && p.displayName) || f.displayName || f.username,
          email: (p && p.email) || f.email || "",
          isOnline,
          lastSeenAt: (p && p.lastSeenAt) || 0,
          activeRoomCode: isOnline ? ((p && p.activeRoomCode) || "") : "",
          activeRoomTitle: isOnline ? ((p && p.activeRoomTitle) || "") : "",
          avatarBase64: avatarB64
        });
      }

      const freshInvites = social.invites.filter(i => (now - (i.createdAt || 0)) < 15 * 60 * 1000);
      return jsonResp({
        success: true,
        friends: enrichedFriends,
        requests: social.requests,
        invites: freshInvites
      });
    }

    if (path === "/friends/request" && request.method === "POST") {
      try {
        const body = await request.json();
        const fromUser = cleanKey(body.fromUsername);
        const fromName = (body.fromDisplayName || fromUser).toString().trim();
        const fromEmail = cleanKey(body.fromEmail);
        let targetKey = cleanKey(body.target);

        if (!fromUser || !targetKey) {
          return jsonResp({ success: false, message: "يرجى إدخال اسم المستخدم أو البريد الإلكتروني" }, 400);
        }
        if (targetKey.includes("@") && env.PRIME_SOCIAL_KV) {
          const mapped = await env.PRIME_SOCIAL_KV.get("email_map:" + targetKey);
          if (mapped) targetKey = cleanKey(mapped);
        }
        if (targetKey === fromUser) {
          return jsonResp({ success: false, message: "لا يمكنك إضافة نفسك كصديق" }, 400);
        }

        const targetSocial = await getSocialState(env, targetKey);
        if (targetSocial.friends.some(f => f.username === fromUser)) {
          return jsonResp({ success: false, message: "أنتما صديقان بالفعل" }, 409);
        }
        if (!targetSocial.requests.some(r => r.fromUsername === fromUser)) {
          targetSocial.requests.unshift({
            fromUsername: fromUser,
            fromDisplayName: fromName,
            fromEmail,
            createdAt: Date.now()
          });
          if (targetSocial.requests.length > 50) targetSocial.requests.length = 50;
          await saveSocialState(env, targetKey, targetSocial);
        }
        return jsonResp({ success: true, message: "تم إرسال طلب الصداقة إلى @" + targetKey });
      } catch (e) {
        return jsonResp({ success: false, message: e.message }, 400);
      }
    }

    if (path === "/friends/respond" && request.method === "POST") {
      try {
        const body = await request.json();
        const me = cleanKey(body.username);
        const myName = (body.displayName || me).toString().trim();
        const fromUser = cleanKey(body.fromUsername);
        const accept = !!body.accept;
        if (!me || !fromUser) return jsonResp({ success: false, message: "بيانات ناقصة" }, 400);

        const mySocial = await getSocialState(env, me);
        const reqObj = mySocial.requests.find(r => r.fromUsername === fromUser);
        mySocial.requests = mySocial.requests.filter(r => r.fromUsername !== fromUser);

        if (accept) {
          if (!mySocial.friends.some(f => f.username === fromUser)) {
            mySocial.friends.push({
              username: fromUser,
              displayName: (reqObj && reqObj.fromDisplayName) || fromUser,
              email: (reqObj && reqObj.fromEmail) || ""
            });
          }
          const otherSocial = await getSocialState(env, fromUser);
          if (!otherSocial.friends.some(f => f.username === me)) {
            otherSocial.friends.push({ username: me, displayName: myName, email: "" });
          }
          await saveSocialState(env, fromUser, otherSocial);
        }
        await saveSocialState(env, me, mySocial);
        return jsonResp({ success: true, message: accept ? "تم قبول طلب الصداقة بنجاح" : "تم رفض الطلب" });
      } catch (e) {
        return jsonResp({ success: false, message: e.message }, 400);
      }
    }

    if (path === "/friends/remove" && request.method === "POST") {
      try {
        const body = await request.json();
        const me = cleanKey(body.username);
        const friend = cleanKey(body.friendUsername);
        if (!me || !friend) return jsonResp({ success: false }, 400);

        const mySocial = await getSocialState(env, me);
        mySocial.friends = mySocial.friends.filter(f => f.username !== friend);
        await saveSocialState(env, me, mySocial);

        const otherSocial = await getSocialState(env, friend);
        otherSocial.friends = otherSocial.friends.filter(f => f.username !== me);
        await saveSocialState(env, friend, otherSocial);
        return jsonResp({ success: true });
      } catch (e) {
        return jsonResp({ success: false, message: e.message }, 400);
      }
    }

    if (path === "/friends/invite" && request.method === "POST") {
      try {
        const body = await request.json();
        const toUser = cleanKey(body.toUsername);
        const fromUser = cleanKey(body.fromUsername);
        const roomCode = (body.roomCode || "").toString().toUpperCase().trim();
        if (!toUser || !roomCode) return jsonResp({ success: false, message: "بيانات ناقصة" }, 400);

        const targetSocial = await getSocialState(env, toUser);
        targetSocial.invites = targetSocial.invites.filter(i => i.roomCode !== roomCode);
        targetSocial.invites.unshift({
          inviteId: "INV_" + Date.now() + "_" + Math.floor(Math.random() * 1000),
          fromUsername: fromUser,
          fromDisplayName: (body.fromDisplayName || fromUser).toString().trim(),
          roomCode,
          roomName: (body.roomName || ("غرفة #" + roomCode)).toString().trim(),
          streamTitle: (body.streamTitle || "").toString().trim(),
          createdAt: Date.now()
        });
        if (targetSocial.invites.length > 10) targetSocial.invites.length = 10;
        await saveSocialState(env, toUser, targetSocial);
        return jsonResp({ success: true, message: "تم إرسال الدعوة إلى @" + toUser });
      } catch (e) {
        return jsonResp({ success: false, message: e.message }, 400);
      }
    }

    if (path === "/friends/invite/dismiss" && request.method === "POST") {
      try {
        const body = await request.json();
        const me = cleanKey(body.username);
        const inviteId = (body.inviteId || "").toString();
        const mySocial = await getSocialState(env, me);
        mySocial.invites = mySocial.invites.filter(i => i.inviteId !== inviteId);
        await saveSocialState(env, me, mySocial);
        return jsonResp({ success: true });
      } catch (e) {
        return jsonResp({ success: false }, 400);
      }
    }

    return jsonResp({ status: "NOT_FOUND" }, 404);
  }
};
