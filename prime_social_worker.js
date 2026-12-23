/**
 * REYZO - Real-Time Social, Voice & Watch Together Cloudflare Worker
 * - Durable Object (RoomHubDO): True multi-peer WebSocket room relay for:
 *   * Binary frames: Ultra-low-latency 8kHz u-law voice chat (<40ms)
 *   * Text frames: Instant PLAYBACK_SYNC, CHAT_MSG, EMOJI, VOICE_SPEAKING, MUTE_ALL, ROOM_CLOSED
 * - KV (PRIME_SOCIAL_KV): Friends, Online Presence, Room Invites, and Compressed Micro-Avatars (<15KB)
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
 * Durable Object: Real-time room hub for Watch Together (Voice + Playback Sync + Chat)
 */
export class RoomHubDO {
  constructor(state, env) {
    this.state = state;
    this.env = env;
    this.sessions = new Map(); // WebSocket -> { userId, userName }
  }

  async fetch(request) {
    const url = new URL(request.url);
    const upgradeHeader = request.headers.get("Upgrade");
    if (!upgradeHeader || upgradeHeader.toLowerCase() !== "websocket") {
      return jsonResp({ online: this.sessions.size });
    }

    const userId = url.searchParams.get("userId") || ("u_" + Math.floor(Math.random() * 100000));
    const userName = url.searchParams.get("userName") || "مشاهد";

    const pair = new WebSocketPair();
    const [client, server] = Object.values(pair);

    server.accept();
    this.sessions.set(server, { userId, userName });

    // Notify peers that someone joined
    this.broadcastText(server, JSON.stringify({
      type: "USER_JOINED",
      senderId: userId,
      senderName: userName,
      sentAt: Date.now(),
      data: { onlineCount: this.sessions.size }
    }));

    server.addEventListener("message", (event) => {
      const payload = event.data;
      // Binary frame = ultra-low-latency u-law voice packet -> relay immediately to all other peers!
      if (payload instanceof ArrayBuffer || ArrayBuffer.isView(payload)) {
        for (const [peer] of this.sessions.entries()) {
          if (peer !== server) {
            try { peer.send(payload); } catch (_) { this.sessions.delete(peer); }
          }
        }
        return;
      }

      // Text frame = JSON event (PING, PLAYBACK_SYNC, CHAT_MSG, EMOJI, VOICE_SPEAKING, MUTE_ALL, ROOM_CLOSED)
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
        this.broadcastText(server, JSON.stringify({
          type: "USER_LEFT",
          senderId: userId,
          senderName: userName,
          sentAt: Date.now(),
          data: { onlineCount: this.sessions.size }
        }));
      }
    };

    server.addEventListener("close", onDisconnect);
    server.addEventListener("error", onDisconnect);

    return new Response(null, { status: 101, webSocket: client });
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

    // 0. Real-Time Room WebSocket Hub (Durable Object per roomId)
    if (path === "/ws/room") {
      const roomId = (url.searchParams.get("roomId") || "DEFAULT").toUpperCase().trim();
      if (!env.ROOM_HUB) {
        return jsonResp({ success: false, message: "ROOM_HUB binding missing" }, 500);
      }
      const id = env.ROOM_HUB.idFromName("room:" + roomId);
      const stub = env.ROOM_HUB.get(id);
      return stub.fetch(request);
    }

    // 1. Compressed Micro-Avatar Upload & Fetch (max 32KB base64, tiny footprint in KV)
    if (path === "/user/avatar" && request.method === "POST") {
      try {
        const body = await request.json();
        const uKey = cleanKey(body.username);
        const avatarB64 = (body.avatarBase64 || "").toString().trim();
        if (!uKey) return jsonResp({ success: false, message: "username required" }, 400);
        if (avatarB64.length > 45000) {
          return jsonResp({ success: false, message: "Avatar too large (max ~32KB)" }, 413);
        }
        if (env.PRIME_SOCIAL_KV) {
          if (avatarB64.length === 0) {
            await env.PRIME_SOCIAL_KV.delete("avatar:" + uKey);
          } else {
            await env.PRIME_SOCIAL_KV.put("avatar:" + uKey, avatarB64);
          }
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

    // 2. Presence Heartbeat + Pending Room Invites
    if (path === "/friends/heartbeat" && request.method === "POST") {
      try {
        const body = await request.json();
        const uKey = cleanKey(body.username);
        if (!uKey) return jsonResp({ success: false, message: "username required" }, 400);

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

    // 3. Friends List + Live Status + Requests + Invites
    if (path === "/friends/list" && request.method === "GET") {
      const uKey = cleanKey(url.searchParams.get("user"));
      if (!uKey) return jsonResp({ success: false, friends: [], requests: [], invites: [] }, 400);

      const now = Date.now();
      const social = await getSocialState(env, uKey);
      const enrichedFriends = [];

      for (const f of social.friends) {
        const p = await getPresence(env, f.username);
        const isOnline = !!(p && (now - (p.lastSeenAt || 0)) < 65000);
        enrichedFriends.push({
          username: f.username,
          displayName: (p && p.displayName) || f.displayName || f.username,
          email: (p && p.email) || f.email || "",
          isOnline,
          lastSeenAt: (p && p.lastSeenAt) || 0,
          activeRoomCode: isOnline ? ((p && p.activeRoomCode) || "") : "",
          activeRoomTitle: isOnline ? ((p && p.activeRoomTitle) || "") : ""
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

    // 4. Send Friend Request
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

    // 5. Respond to Friend Request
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
        return jsonResp({
          success: true,
          message: accept ? "تم قبول طلب الصداقة بنجاح" : "تم رفض الطلب"
        });
      } catch (e) {
        return jsonResp({ success: false, message: e.message }, 400);
      }
    }

    // 6. Remove Friend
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

    // 7. Send Room Invite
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

    // 8. Dismiss Invite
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
