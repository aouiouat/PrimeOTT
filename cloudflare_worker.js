/**
 * Royal TV / Prime OTT - Full Cloud Storage Worker (Cloudflare KV / D1 / Memory)
 * Stores Users, Google OAuth Accounts, Per-Email Profiles, Settings, and Active Watch Rooms.
 */

const memUsersByEmail = new Map();
const memUsersByUsername = new Map();
const memRooms = new Map();
const memRoomEvents = new Map();
const memVoiceChunks = new Map();

async function getUserFromCloud(env, key) {
  const cleanKey = (key || "").toLowerCase().trim();
  if (!cleanKey) return null;
  if (env && env.ROYAL_KV) {
    const raw = await env.ROYAL_KV.get("user:" + cleanKey);
    if (raw) return JSON.parse(raw);
  }
  return memUsersByEmail.get(cleanKey) || memUsersByUsername.get(cleanKey) || null;
}

async function saveUserToCloud(env, userObj) {
  const email = (userObj.email || "").toLowerCase().trim();
  const username = (userObj.username || "").toLowerCase().trim();
  if (email) memUsersByEmail.set(email, userObj);
  if (username) memUsersByUsername.set(username, userObj);
  if (env && env.ROYAL_KV) {
    const raw = JSON.stringify(userObj);
    if (email) await env.ROYAL_KV.put("user:" + email, raw);
    if (username) await env.ROYAL_KV.put("user:" + username, raw);
  }
}

export default {
  async fetch(request, env, ctx) {
    const url = new URL(request.url);
    const path = url.pathname;
    const corsHeaders = {
      "Access-Control-Allow-Origin": "*",
      "Access-Control-Allow-Methods": "GET, POST, PUT, DELETE, OPTIONS",
      "Access-Control-Allow-Headers": "Content-Type, Authorization, X-User-Email, X-User-Id",
    };

    if (request.method === "OPTIONS") {
      return new Response(null, { headers: corsHeaders });
    }

    const jsonResp = (obj, status = 200) =>
      new Response(JSON.stringify(obj), {
        status,
        headers: { ...corsHeaders, "Content-Type": "application/json" }
      });

    // 1. Health Check
    if (path === "/health") {
      return jsonResp({ status: "OK", timestamp: Date.now() });
    }

    // 2. Register New Account on Cloudflare
    if (path === "/auth/register" && request.method === "POST") {
      try {
        const body = await request.json();
        const email = (body.email || "").toLowerCase().trim();
        const username = (body.username || "").trim();
        const password = body.password || "";
        if (!email || !username || !password) {
          return jsonResp({ success: false, message: "Missing required fields" }, 400);
        }
        const existingEmail = await getUserFromCloud(env, email);
        if (existingEmail && existingEmail.hasPassword) {
          return jsonResp({ success: false, message: "Email Already Registered" }, 409);
        }
        const existingUser = await getUserFromCloud(env, username);
        if (existingUser && existingUser.email !== email) {
          return jsonResp({ success: false, message: "Username Already Exists" }, 409);
        }

        const userRecord = {
          email,
          username,
          fullName: body.fullName || username,
          password,
          hasPassword: true,
          avatar: body.avatar || "👑",
          photoUri: body.photoUri || "",
          prefQualityIdx: body.prefQualityIdx ?? 0,
          notifEnabled: body.notifEnabled ?? true,
          voiceClear: body.voiceClear ?? true,
          autoAudio: body.autoAudio ?? true,
          appLang: body.appLang || "ar",
          updatedAt: Date.now()
        };
        await saveUserToCloud(env, userRecord);
        return jsonResp({ success: true, user: userRecord });
      } catch (e) {
        return jsonResp({ success: false, message: e.message }, 400);
      }
    }

    // 3. Login with Username or Email + Password from Cloudflare
    if (path === "/auth/login" && request.method === "POST") {
      try {
        const body = await request.json();
        const identifier = (body.username || body.email || "").toLowerCase().trim();
        const password = body.password || "";
        const user = await getUserFromCloud(env, identifier);

        if (!user) {
          return jsonResp({ success: false, errorType: "NOT_FOUND", message: "Account not found" }, 404);
        }
        if (!user.hasPassword || user.password === "GOOGLE_OAUTH_ONLY") {
          return jsonResp({ success: false, errorType: "GOOGLE_NO_PASS", message: "Google account has no password set yet" }, 403);
        }
        if (user.password !== password) {
          return jsonResp({ success: false, errorType: "WRONG_PASS", message: "Invalid password" }, 401);
        }
        return jsonResp({ success: true, user });
      } catch (e) {
        return jsonResp({ success: false, message: e.message }, 400);
      }
    }

    // 4. Google OAuth Login & Cloud Sync
    if (path === "/auth/google" && request.method === "POST") {
      try {
        const body = await request.json();
        const email = (body.email || "").toLowerCase().trim();
        if (!email) return jsonResp({ success: false, message: "Email required" }, 400);

        let user = await getUserFromCloud(env, email);
        const incomingIdToken = body.idToken || body.oauthToken || "GOOGLE_AUTHORIZED";
        const incomingDisplayName = (body.fullName || body.displayName || "").toString().trim();
        const incomingPhoto = (body.photoUri || "").toString().trim();
        if (!user) {
          let baseUsername = email.split("@")[0];
          let existingByU = await getUserFromCloud(env, baseUsername);
          if (existingByU && existingByU.email !== email) {
            baseUsername = baseUsername + "_" + Math.floor(100 + Math.random() * 900);
          }
          user = {
            email,
            username: baseUsername,
            fullName: incomingDisplayName || baseUsername,
            password: "GOOGLE_OAUTH_ONLY",
            hasPassword: false,
            oauthToken: incomingIdToken,
            avatar: "👑",
            photoUri: incomingPhoto,
            prefQualityIdx: 0,
            notifEnabled: true,
            voiceClear: true,
            autoAudio: true,
            appLang: "ar",
            updatedAt: Date.now()
          };
          await saveUserToCloud(env, user);
        } else if (incomingIdToken) {
          user.oauthToken = incomingIdToken;
          if (!user.photoUri && incomingPhoto) user.photoUri = incomingPhoto;
          user.updatedAt = Date.now();
          await saveUserToCloud(env, user);
        }
        return jsonResp({ success: true, user });
      } catch (e) {
        return jsonResp({ success: false, message: e.message }, 400);
      }
    }

    // 4b. Forgot Password -> Generate 6-digit OTP & Send Email (NEVER expose password!)
    if (path === "/auth/forgot-password" && request.method === "POST") {
      try {
        const body = await request.json();
        const identifier = (body.identifier || body.email || body.username || "").toLowerCase().trim();
        if (!identifier) return jsonResp({ success: false, message: "يرجى إدخال البريد الإلكتروني أو اسم المستخدم" }, 400);

        const user = await getUserFromCloud(env, identifier);
        if (!user || !user.email || user.email.endsWith("@royaltv.local")) {
          return jsonResp({ success: false, errorType: "NOT_FOUND", message: "لم يتم العثور على حساب مرتبط بهذا البريد أو اسم المستخدم" }, 404);
        }
        if (!user.hasPassword || user.password === "GOOGLE_OAUTH_ONLY") {
          return jsonResp({ success: false, errorType: "GOOGLE_NO_PASS", message: "هذا الحساب مرتبط بـ Google" }, 403);
        }

        const bytes = new Uint32Array(1);
        crypto.getRandomValues(bytes);
        const otpCode = String(100000 + (bytes[0] % 900000));
        const resetRecord = {
          email: user.email,
          code: otpCode,
          attempts: 0,
          expiresAt: Date.now() + 10 * 60 * 1000
        };

        if (env && env.ROYAL_KV) {
          await env.ROYAL_KV.put("reset_otp:" + user.email, JSON.stringify(resetRecord), { expirationTtl: 600 });
        }

        const resetLink = `${url.origin}/reset-password?email=${encodeURIComponent(user.email)}&code=${otpCode}`;
        const htmlBody = `
          <div style="font-family:Arial,sans-serif;background:#0B0F1A;color:#FFFFFF;padding:28px;border-radius:16px;max-width:480px;margin:auto;direction:rtl;text-align:right">
            <h2 style="color:#FF2A36;margin-top:0">REYZO — استعادة كلمة المرور</h2>
            <p style="color:#CBD5E1;font-size:15px">مرحباً <b>${user.fullName || user.username}</b>،</p>
            <p style="color:#CBD5E1;font-size:14px">استخدم رمز التحقق التالي لتغيير كلمة المرور الخاصة بحسابك (صالح لمدة 10 دقائق):</p>
            <div style="background:#151C2E;border:1px solid #FF2A36;border-radius:12px;padding:18px;text-align:center;font-size:32px;letter-spacing:8px;font-weight:bold;color:#FFFFFF;margin:18px 0">${otpCode}</div>
            <p style="color:#94A3B8;font-size:13px">أو يمكنك فتح الرابط المباشر:</p>
            <p style="text-align:center;margin:16px 0"><a href="${resetLink}" style="display:inline-block;background:#FF2A36;color:#FFFFFF;text-decoration:none;padding:12px 24px;border-radius:10px;font-weight:bold">فتح صفحة استعادة كلمة المرور</a></p>
            <p style="color:#64748B;font-size:12px">إذا لم تطلب تغيير كلمة المرور، يمكنك تجاهل هذه الرسالة بأمان.</p>
          </div>`;

        let emailSent = false;
        if (env && env.RESEND_API_KEY) {
          const r = await fetch("https://api.resend.com/emails", {
            method: "POST",
            headers: {
              "Authorization": "Bearer " + env.RESEND_API_KEY,
              "Content-Type": "application/json"
            },
            body: JSON.stringify({
              from: env.EMAIL_FROM || "REYZO <onboarding@resend.dev>",
              to: [user.email],
              subject: "REYZO — رمز التحقق لاستعادة كلمة المرور",
              html: htmlBody
            })
          });
          emailSent = r.ok;
        } else if (env && env.BREVO_API_KEY) {
          const r = await fetch("https://api.brevo.com/v3/smtp/email", {
            method: "POST",
            headers: {
              "api-key": env.BREVO_API_KEY,
              "Content-Type": "application/json"
            },
            body: JSON.stringify({
              sender: { name: "REYZO", email: env.EMAIL_FROM || "noreply@reyzo.app" },
              to: [{ email: user.email }],
              subject: "REYZO — رمز التحقق لاستعادة كلمة المرور",
              htmlContent: htmlBody
            })
          });
          emailSent = r.ok;
        } else {
          return jsonResp({
            success: false,
            errorType: "EMAIL_NOT_CONFIGURED",
            message: "خدمة إرسال البريد غير مفعّلة على الخادم بعد (RESEND_API_KEY / BREVO_API_KEY)"
          }, 503);
        }

        if (!emailSent) {
          return jsonResp({ success: false, message: "تعذّر إرسال البريد الإلكتروني، حاول مجدداً" }, 502);
        }

        const [localPart, domainPart] = user.email.split("@");
        const maskedEmail = (localPart.slice(0, 2) + "***@" + (domainPart || "")).trim();
        return jsonResp({ success: true, maskedEmail });
      } catch (e) {
        return jsonResp({ success: false, message: e.message }, 400);
      }
    }

    // 4c. Reset Password -> Verify 6-digit OTP & Update Password
    if (path === "/auth/reset-password" && request.method === "POST") {
      try {
        const body = await request.json();
        const identifier = (body.identifier || body.email || body.username || "").toLowerCase().trim();
        const code = (body.code || "").toString().trim();
        const newPassword = (body.newPassword || "").toString();

        if (!identifier || code.length !== 6 || newPassword.length < 6) {
          return jsonResp({ success: false, message: "بيانات غير صالحة" }, 400);
        }

        const user = await getUserFromCloud(env, identifier);
        if (!user || !user.email) {
          return jsonResp({ success: false, message: "الحساب غير موجود" }, 404);
        }

        const rawOtp = env && env.ROYAL_KV ? await env.ROYAL_KV.get("reset_otp:" + user.email) : null;
        if (!rawOtp) {
          return jsonResp({ success: false, message: "رمز التحقق غير صالح أو انتهت صلاحيته" }, 400);
        }
        const rec = JSON.parse(rawOtp);
        if ((rec.attempts || 0) >= 5 || Date.now() > (rec.expiresAt || 0)) {
          if (env && env.ROYAL_KV) await env.ROYAL_KV.delete("reset_otp:" + user.email);
          return jsonResp({ success: false, message: "انتهت صلاحية الرمز، يرجى طلب رمز جديد" }, 400);
        }
        if (rec.code !== code) {
          rec.attempts = (rec.attempts || 0) + 1;
          if (env && env.ROYAL_KV) {
            await env.ROYAL_KV.put("reset_otp:" + user.email, JSON.stringify(rec), { expirationTtl: 600 });
          }
          return jsonResp({ success: false, message: "رمز التحقق غير صحيح" }, 401);
        }

        user.password = newPassword;
        user.hasPassword = true;
        user.updatedAt = Date.now();
        await saveUserToCloud(env, user);
        if (env && env.ROYAL_KV) await env.ROYAL_KV.delete("reset_otp:" + user.email);

        return jsonResp({ success: true, email: user.email });
      } catch (e) {
        return jsonResp({ success: false, message: e.message }, 400);
      }
    }

    // 5. Get or Update User Profile & Settings on Cloudflare (Isolated per Email)
    if (path === "/user/profile" && request.method === "GET") {
      const email = (url.searchParams.get("email") || "").toLowerCase().trim();
      const user = await getUserFromCloud(env, email);
      if (!user) return jsonResp({ success: false, message: "User not found" }, 404);
      return jsonResp({ success: true, user });
    }

    if (path === "/user/profile" && request.method === "POST") {
      try {
        const body = await request.json();
        const email = (body.email || "").toLowerCase().trim();
        if (!email) return jsonResp({ success: false, message: "Email required" }, 400);

        let user = await getUserFromCloud(env, email);
        if (!user) {
          user = { email, username: body.username || email.split("@")[0], hasPassword: false };
        }

        if (body.username && body.username !== user.username) {
          const checkTaken = await getUserFromCloud(env, body.username);
          if (checkTaken && checkTaken.email !== email) {
            return jsonResp({ success: false, message: "Username already taken" }, 409);
          }
          memUsersByUsername.delete((user.username || "").toLowerCase());
          user.username = body.username;
          user.fullName = body.username;
        }

        if (body.password && body.password !== "GOOGLE_OAUTH_ONLY") {
          user.password = body.password;
          user.hasPassword = true;
        }
        if (body.avatar !== undefined) user.avatar = body.avatar;
        if (body.photoUri !== undefined) user.photoUri = body.photoUri;
        if (body.prefQualityIdx !== undefined) user.prefQualityIdx = body.prefQualityIdx;
        if (body.notifEnabled !== undefined) user.notifEnabled = body.notifEnabled;
        if (body.voiceClear !== undefined) user.voiceClear = body.voiceClear;
        if (body.autoAudio !== undefined) user.autoAudio = body.autoAudio;
        if (body.appLang !== undefined) user.appLang = body.appLang;
        user.updatedAt = Date.now();

        await saveUserToCloud(env, user);
        return jsonResp({ success: true, user });
      } catch (e) {
        return jsonResp({ success: false, message: e.message }, 400);
      }
    }

    // 6. Watch Together Rooms (Public & Active Only, Auto-Close Inactive)
    if (path === "/rooms/create" && request.method === "POST") {
      try {
        const room = await request.json();
        room.createdAt = Date.now();
        room.lastActiveAt = Date.now();
        room.expiresAt = Date.now() + 3 * 3600 * 1000;
        room.onlineCount = Math.max(1, room.onlineCount || 1);
        room.status = "LIVE";
        memRooms.set(room.roomId, room);
        return jsonResp({ success: true, room });
      } catch (e) {
        return jsonResp({ success: false, message: e.message }, 400);
      }
    }

    if (path === "/rooms/list" && request.method === "GET") {
      const now = Date.now();
      const rooms = [];
      for (const [id, r] of memRooms.entries()) {
        const inactiveTooLong = (now - (r.lastActiveAt || r.createdAt || now)) > 120000;
        if (r.expiresAt > now && r.status !== "CLOSED" && (r.onlineCount || 0) > 0 && !inactiveTooLong) {
          rooms.push(r);
        } else {
          memRooms.delete(id);
        }
      }
      return jsonResp({ success: true, rooms });
    }

    if (path === "/room/event" && request.method === "POST") {
      try {
        const ev = await request.json();
        const roomId = ev.roomId;
        if (ev.type === "ROOM_CLOSED" || ev.status === "CLOSED" || ev.onlineCount === 0) {
          memRooms.delete(roomId);
          return jsonResp({ success: true, closed: true });
        }
        if (memRooms.has(roomId)) {
          const r = memRooms.get(roomId);
          r.lastActiveAt = Date.now();
          if (ev.onlineCount !== undefined) r.onlineCount = ev.onlineCount;
          if (ev.type === "PLAYBACK_SYNC" && ev.data) {
            r.streamUrl = ev.data.streamUrl || r.streamUrl;
            r.streamTitle = ev.data.streamTitle || r.streamTitle;
            r.isPlaying = ev.data.isPlaying ?? r.isPlaying;
            r.playbackPositionMs = ev.data.positionMs ?? r.playbackPositionMs;
          }
        }
        if (!memRoomEvents.has(roomId)) memRoomEvents.set(roomId, []);
        const list = memRoomEvents.get(roomId);
        list.push(ev);
        if (list.length > 50) list.shift();
        return jsonResp({ success: true });
      } catch (e) {
        return jsonResp({ success: false, message: e.message }, 400);
      }
    }

    if (path === "/voice/push" && request.method === "POST") {
      try {
        const chunk = await request.json();
        const roomId = chunk.roomId;
        if (!memVoiceChunks.has(roomId)) memVoiceChunks.set(roomId, []);
        const arr = memVoiceChunks.get(roomId);
        arr.push(chunk);
        if (arr.length > 30) arr.shift();
        return jsonResp({ success: true });
      } catch (e) {
        return jsonResp({ success: false }, 400);
      }
    }

    if (path === "/voice/pull" && request.method === "GET") {
      const roomId = url.searchParams.get("roomId");
      const since = parseInt(url.searchParams.get("since") || "0", 10);
      const arr = memVoiceChunks.get(roomId) || [];
      return jsonResp({ chunks: arr.filter(c => c.ts > since) });
    }

    if (path === "/ws/room") {
      const upgradeHeader = request.headers.get("Upgrade");
      if (!upgradeHeader || upgradeHeader !== "websocket") {
        return new Response("Expected WebSocket", { status: 426 });
      }
      const pair = new WebSocketPair();
      const [client, server] = Object.values(pair);
      server.accept();
      server.addEventListener("message", event => {
        try { server.send(event.data); } catch (_) {}
      });
      return new Response(null, { status: 101, webSocket: client });
    }

    // 7. Friends System (Online Presence, Friend Requests, Accept/Decline, Room Invites)
    const getSocialState = async (uKey) => {
      const k = (uKey || "").toLowerCase().trim();
      if (!k) return { friends: [], requests: [], invites: [] };
      if (env && env.ROYAL_KV) {
        const raw = await env.ROYAL_KV.get("social:" + k);
        if (raw) return JSON.parse(raw);
      }
      return { friends: [], requests: [], invites: [] };
    };
    const saveSocialState = async (uKey, state) => {
      const k = (uKey || "").toLowerCase().trim();
      if (k && env && env.ROYAL_KV) {
        await env.ROYAL_KV.put("social:" + k, JSON.stringify(state));
      }
    };
    const getPresence = async (uKey) => {
      const k = (uKey || "").toLowerCase().trim();
      if (!k) return null;
      if (env && env.ROYAL_KV) {
        const raw = await env.ROYAL_KV.get("presence:" + k);
        if (raw) return JSON.parse(raw);
      }
      return null;
    };

    if (path === "/friends/heartbeat" && request.method === "POST") {
      try {
        const body = await request.json();
        const uKey = (body.username || "").toLowerCase().trim();
        if (!uKey) return jsonResp({ success: false }, 400);
        const now = Date.now();
        const pData = {
          username: uKey,
          displayName: body.displayName || uKey,
          email: (body.email || "").toLowerCase().trim(),
          lastSeenAt: now,
          activeRoomCode: body.activeRoomCode || "",
          activeRoomTitle: body.activeRoomTitle || ""
        };
        if (env && env.ROYAL_KV) {
          await env.ROYAL_KV.put("presence:" + uKey, JSON.stringify(pData), { expirationTtl: 180 });
        }
        const social = await getSocialState(uKey);
        const freshInvites = (social.invites || []).filter(i => (now - (i.createdAt || 0)) < 15 * 60 * 1000);
        return jsonResp({ success: true, invites: freshInvites });
      } catch (e) {
        return jsonResp({ success: false, message: e.message }, 400);
      }
    }

    if (path === "/friends/list" && request.method === "GET") {
      const uKey = (url.searchParams.get("user") || "").toLowerCase().trim();
      if (!uKey) return jsonResp({ success: false, friends: [], requests: [], invites: [] }, 400);
      const now = Date.now();
      const social = await getSocialState(uKey);
      const enrichedFriends = [];
      for (const f of (social.friends || [])) {
        const p = await getPresence(f.username);
        const isOnline = !!(p && (now - (p.lastSeenAt || 0)) < 65000);
        enrichedFriends.push({
          username: f.username,
          displayName: (p && p.displayName) || f.displayName || f.username,
          email: f.email || "",
          isOnline,
          lastSeenAt: (p && p.lastSeenAt) || 0,
          activeRoomCode: isOnline ? ((p && p.activeRoomCode) || "") : "",
          activeRoomTitle: isOnline ? ((p && p.activeRoomTitle) || "") : ""
        });
      }
      const freshInvites = (social.invites || []).filter(i => (now - (i.createdAt || 0)) < 15 * 60 * 1000);
      return jsonResp({
        success: true,
        friends: enrichedFriends,
        requests: social.requests || [],
        invites: freshInvites
      });
    }

    if (path === "/friends/request" && request.method === "POST") {
      try {
        const body = await request.json();
        const fromUser = (body.fromUsername || "").toLowerCase().trim();
        const fromName = body.fromDisplayName || fromUser;
        const rawTarget = (body.target || "").toLowerCase().trim();
        if (!fromUser || !rawTarget) return jsonResp({ success: false, message: "بيانات ناقصة" }, 400);

        const targetAcc = await getUserFromCloud(env, rawTarget);
        const targetKey = (targetAcc && targetAcc.username) ? targetAcc.username.toLowerCase().trim() : rawTarget;
        if (targetKey === fromUser) return jsonResp({ success: false, message: "لا يمكنك إضافة نفسك" }, 400);

        const targetSocial = await getSocialState(targetKey);
        if ((targetSocial.friends || []).some(f => f.username === fromUser)) {
          return jsonResp({ success: false, message: "أنتما صديقان بالفعل" }, 409);
        }
        if (!(targetSocial.requests || []).some(r => r.fromUsername === fromUser)) {
          targetSocial.requests = targetSocial.requests || [];
          targetSocial.requests.unshift({
            fromUsername: fromUser,
            fromDisplayName: fromName,
            fromEmail: (body.fromEmail || "").toLowerCase().trim(),
            createdAt: Date.now()
          });
          await saveSocialState(targetKey, targetSocial);
        }
        return jsonResp({ success: true, message: "تم إرسال طلب الصداقة إلى @" + targetKey });
      } catch (e) {
        return jsonResp({ success: false, message: e.message }, 400);
      }
    }

    if (path === "/friends/respond" && request.method === "POST") {
      try {
        const body = await request.json();
        const me = (body.username || "").toLowerCase().trim();
        const myName = body.displayName || me;
        const fromUser = (body.fromUsername || "").toLowerCase().trim();
        const accept = !!body.accept;
        const mySocial = await getSocialState(me);
        const reqObj = (mySocial.requests || []).find(r => r.fromUsername === fromUser);
        mySocial.requests = (mySocial.requests || []).filter(r => r.fromUsername !== fromUser);

        if (accept && fromUser) {
          mySocial.friends = mySocial.friends || [];
          if (!mySocial.friends.some(f => f.username === fromUser)) {
            mySocial.friends.push({
              username: fromUser,
              displayName: (reqObj && reqObj.fromDisplayName) || fromUser,
              email: (reqObj && reqObj.fromEmail) || ""
            });
          }
          const otherSocial = await getSocialState(fromUser);
          otherSocial.friends = otherSocial.friends || [];
          if (!otherSocial.friends.some(f => f.username === me)) {
            otherSocial.friends.push({ username: me, displayName: myName, email: "" });
          }
          await saveSocialState(fromUser, otherSocial);
        }
        await saveSocialState(me, mySocial);
        return jsonResp({ success: true, message: accept ? "تم قبول طلب الصداقة" : "تم رفض الطلب" });
      } catch (e) {
        return jsonResp({ success: false, message: e.message }, 400);
      }
    }

    if (path === "/friends/remove" && request.method === "POST") {
      try {
        const body = await request.json();
        const me = (body.username || "").toLowerCase().trim();
        const friend = (body.friendUsername || "").toLowerCase().trim();
        const mySocial = await getSocialState(me);
        mySocial.friends = (mySocial.friends || []).filter(f => f.username !== friend);
        await saveSocialState(me, mySocial);
        const otherSocial = await getSocialState(friend);
        otherSocial.friends = (otherSocial.friends || []).filter(f => f.username !== me);
        await saveSocialState(friend, otherSocial);
        return jsonResp({ success: true });
      } catch (e) {
        return jsonResp({ success: false, message: e.message }, 400);
      }
    }

    if (path === "/friends/invite" && request.method === "POST") {
      try {
        const body = await request.json();
        const toUser = (body.toUsername || "").toLowerCase().trim();
        const fromUser = (body.fromUsername || "").toLowerCase().trim();
        const roomCode = (body.roomCode || "").toUpperCase().trim();
        if (!toUser || !roomCode) return jsonResp({ success: false, message: "بيانات ناقصة" }, 400);
        const targetSocial = await getSocialState(toUser);
        targetSocial.invites = (targetSocial.invites || []).filter(i => i.roomCode !== roomCode);
        targetSocial.invites.unshift({
          inviteId: "INV_" + Date.now() + "_" + Math.floor(Math.random() * 1000),
          fromUsername: fromUser,
          fromDisplayName: body.fromDisplayName || fromUser,
          roomCode,
          roomName: body.roomName || ("غرفة #" + roomCode),
          streamTitle: body.streamTitle || "",
          createdAt: Date.now()
        });
        if (targetSocial.invites.length > 10) targetSocial.invites.length = 10;
        await saveSocialState(toUser, targetSocial);
        return jsonResp({ success: true, message: "تم إرسال الدعوة إلى @" + toUser });
      } catch (e) {
        return jsonResp({ success: false, message: e.message }, 400);
      }
    }

    if (path === "/friends/invite/dismiss" && request.method === "POST") {
      try {
        const body = await request.json();
        const me = (body.username || "").toLowerCase().trim();
        const inviteId = body.inviteId || "";
        const mySocial = await getSocialState(me);
        mySocial.invites = (mySocial.invites || []).filter(i => i.inviteId !== inviteId);
        await saveSocialState(me, mySocial);
        return jsonResp({ success: true });
      } catch (e) {
        return jsonResp({ success: false }, 400);
      }
    }

    return new Response("Royal TV Cloud Core Active", { status: 200, headers: corsHeaders });
  }
};