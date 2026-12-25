/**
 * REYZO Live Operations Module (Phase 3 + v2.9.1 Real-Time i18n Upgrades)
 * - Public Android endpoints:
 *     GET  /api/notifications/inbox?lang=ar|en|fr (active unread global + user-targeted notifications, localized)
 *     POST /api/notifications/read  (marks a notification read per user/device)
 * - Shared helper fetchUnreadNotificationsForUser(...) used by real-time heartbeat pulse
 * - Admin RBAC endpoints:
 *     GET  /api/admin/rooms
 *     POST /api/admin/rooms/:code/close
 *     GET/POST /api/admin/notifications (supports multilingual i18n: { en: {title, body}, fr: {title, body} })
 *     PATCH/DELETE /api/admin/notifications/:id
 */

import { requireAdmin, logAudit } from "./admin.js";

const VALID_NOTIF_TYPES = ["INFO", "WARNING", "PROMO", "URGENT"];

function parseI18nJson(raw) {
  try {
    const obj = JSON.parse(raw || "{}");
    return obj && typeof obj === "object" ? obj : {};
  } catch (_) {
    return {};
  }
}

function sanitizeI18n(raw) {
  const out = {};
  if (!raw || typeof raw !== "object") return out;
  for (const lang of ["en", "fr"]) {
    const entry = raw[lang];
    if (entry && typeof entry === "object") {
      const title = (entry.title || "").toString().trim().slice(0, 140);
      const body = (entry.body || "").toString().trim().slice(0, 800);
      if (title || body) out[lang] = { title, body };
    }
  }
  return out;
}

function localizeNotificationRow(r, rawLang = "ar") {
  const lang = (rawLang || "ar").toString().toLowerCase().slice(0, 2);
  const i18n = parseI18nJson(r.i18n_json);
  const localized = (lang === "en" || lang === "fr") ? i18n[lang] : null;
  return {
    id: r.id,
    title: (localized && localized.title) ? localized.title : r.title,
    body: (localized && localized.body) ? localized.body : r.body,
    type: r.type || "INFO",
    isTargeted: !!(r.target_user_key && r.target_user_key.length > 0),
    actionUrl: r.action_url || "",
    createdAt: r.created_at || 0
  };
}

export async function fetchUnreadNotificationsForUser(env, { uKey = "", email = "", deviceId = "", lang = "ar" }) {
  try {
    const readKey = uKey || email || deviceId || "guest";
    const now = Date.now();
    const targets = [""];
    if (uKey) targets.push(uKey);
    if (email && email !== uKey) targets.push(email);

    const placeholders = targets.map(() => "?").join(", ");
    const rows = await env.DB.prepare(
      `SELECT n.id, n.title, n.body, n.type, n.target_user_key, n.action_url, n.i18n_json, n.created_at
       FROM notifications n
       LEFT JOIN notification_reads r
         ON r.notification_id = n.id AND r.user_key = ?
       WHERE n.is_active = 1
         AND (n.expires_at = 0 OR n.expires_at > ?)
         AND n.target_user_key IN (${placeholders})
         AND r.notification_id IS NULL
       ORDER BY n.created_at DESC
       LIMIT 10`
    ).bind(readKey, now, ...targets).all();

    return (rows.results || []).map(r => localizeNotificationRow(r, lang));
  } catch (_) {
    return [];
  }
}

export async function handlePublicNotificationRoutes(request, env, url, path, helpers) {
  const { jsonResp, cleanKey, cleanEmail, extractAuthClaims } = helpers;

  if (path === "/api/notifications/inbox" && request.method === "GET") {
    const claims = await extractAuthClaims(request, env);
    const uKey = cleanKey(url.searchParams.get("user") || (claims && claims.username) || "");
    const email = cleanEmail(url.searchParams.get("email") || (claims && claims.email) || "");
    const deviceId = cleanKey(url.searchParams.get("device_id") || "");
    const lang = (url.searchParams.get("lang") || "ar").toLowerCase().slice(0, 2);

    const notifications = await fetchUnreadNotificationsForUser(env, { uKey, email, deviceId, lang });
    return jsonResp({ success: true, lang, notifications });
  }

  if (path === "/api/notifications/read" && request.method === "POST") {
    try {
      const body = await request.json();
      const claims = await extractAuthClaims(request, env);
      const notificationId = parseInt(body.notificationId ?? body.id ?? "0", 10);
      const userKey = cleanKey(body.userKey || body.username || (claims && claims.username) || body.email || body.deviceId || "guest");
      if (!notificationId || notificationId <= 0) {
        return jsonResp({ success: false, message: "notificationId required" }, 400);
      }

      await env.DB.prepare(
        `INSERT OR IGNORE INTO notification_reads (notification_id, user_key, read_at)
         VALUES (?, ?, ?)`
      ).bind(notificationId, userKey, Date.now()).run();

      return jsonResp({ success: true, notificationId, userKey });
    } catch (e) {
      return jsonResp({ success: false, message: e.message }, 400);
    }
  }

  return null;
}

export async function handleAdminOperationsRoutes(request, env, url, path, helpers) {
  const { jsonResp, cleanKey } = helpers;

  // ==================== 1. ACTIVE WATCH ROOMS MONITOR & FORCE-CLOSE ====================
  if (path === "/api/admin/rooms" && request.method === "GET") {
    const auth = await requireAdmin(request, env, "MODERATOR", helpers);
    if (auth.error) return auth.error;

    let roomsStats = { activeCount: 0, totalViewers: 0, rooms: [] };
    if (env.ROOM_HUB) {
      try {
        const stub = env.ROOM_HUB.get(env.ROOM_HUB.idFromName("__ROOMS_REGISTRY__"));
        const resp = await stub.fetch("https://internal/internal/rooms/stats");
        if (resp.ok) roomsStats = await resp.json();
      } catch (_) {}
    }
    return jsonResp({
      success: true,
      activeCount: Number(roomsStats.activeCount || 0),
      totalViewers: Number(roomsStats.totalViewers || 0),
      rooms: Array.isArray(roomsStats.rooms) ? roomsStats.rooms : []
    });
  }

  const closeRoomMatch = path.match(/^\/api\/admin\/rooms\/([A-Za-z0-9_-]+)\/close$/);
  if (closeRoomMatch && request.method === "POST") {
    const auth = await requireAdmin(request, env, "MODERATOR", helpers);
    if (auth.error) return auth.error;

    const code = closeRoomMatch[1].toUpperCase().trim();
    let reason = "";
    try {
      const body = await request.json();
      if (body && body.reason && body.reason.toString().trim()) {
        reason = body.reason.toString().trim().slice(0, 250);
      }
    } catch (_) {}

    let disconnectedPeers = 0;
    if (env.ROOM_HUB) {
      try {
        const roomStub = env.ROOM_HUB.get(env.ROOM_HUB.idFromName("room:" + code));
        const wsResp = await roomStub.fetch("https://internal/internal/ws/force-close", {
          method: "POST",
          headers: { "Content-Type": "application/json" },
          body: JSON.stringify({ reason })
        });
        if (wsResp.ok) {
          const j = await wsResp.json();
          disconnectedPeers = Number(j.disconnectedPeers || 0);
        }
      } catch (_) {}

      try {
        const regStub = env.ROOM_HUB.get(env.ROOM_HUB.idFromName("__ROOMS_REGISTRY__"));
        await regStub.fetch("https://internal/internal/delete-room?code=" + encodeURIComponent(code), {
          method: "POST"
        });
      } catch (_) {}
    }

    await logAudit(env, auth.user, "ROOM_FORCE_CLOSED", "ROOM", code, { reason, disconnectedPeers }, request);
    return jsonResp({ success: true, roomCode: code, disconnectedPeers, reason });
  }

  const roomPartMatch = path.match(/^\/api\/admin\/rooms\/([A-Za-z0-9_-]+)\/participants$/);
  if (roomPartMatch && request.method === "GET") {
    const auth = await requireAdmin(request, env, "MODERATOR", helpers);
    if (auth.error) return auth.error;
    const code = roomPartMatch[1].toUpperCase().trim();
    let participants = [];
    let wsPeers = [];
    if (env.ROOM_HUB) {
      try {
        const regStub = env.ROOM_HUB.get(env.ROOM_HUB.idFromName("__ROOMS_REGISTRY__"));
        const statsResp = await regStub.fetch("https://internal/internal/rooms/stats");
        if (statsResp.ok) {
          const stats = await statsResp.json();
          const rm = (stats.rooms || []).find(r => r.room_code === code);
          if (rm && Array.isArray(rm.participants)) participants = rm.participants;
        }
      } catch (_) {}
      try {
        const roomStub = env.ROOM_HUB.get(env.ROOM_HUB.idFromName("room:" + code));
        const pResp = await roomStub.fetch("https://internal/internal/ws/peers");
        if (pResp.ok) {
          const pj = await pResp.json();
          wsPeers = Array.isArray(pj.peers) ? pj.peers : [];
        }
      } catch (_) {}
    }
    return jsonResp({ success: true, roomCode: code, participants, wsPeers });
  }

  const roomBroadcastMatch = path.match(/^\/api\/admin\/rooms\/([A-Za-z0-9_-]+)\/broadcast$/);
  if (roomBroadcastMatch && request.method === "POST") {
    const auth = await requireAdmin(request, env, "MODERATOR", helpers);
    if (auth.error) return auth.error;
    const code = roomBroadcastMatch[1].toUpperCase().trim();
    try {
      const body = await request.json();
      const text = (body.text || "").toString().trim().slice(0, 500);
      if (!text) return jsonResp({ success: false, message: "نص الرسالة مطلوب" }, 400);
      let delivered = 0;
      if (env.ROOM_HUB) {
        const roomStub = env.ROOM_HUB.get(env.ROOM_HUB.idFromName("room:" + code));
        const r = await roomStub.fetch("https://internal/internal/ws/broadcast", {
          method: "POST",
          headers: { "Content-Type": "application/json" },
          body: JSON.stringify({ text, senderName: "REYZO Admin" })
        });
        if (r.ok) {
          const j = await r.json();
          delivered = Number(j.delivered || 0);
        }
      }
      await logAudit(env, auth.user, "ROOM_ADMIN_BROADCAST", "ROOM", code, { text, delivered }, request);
      return jsonResp({ success: true, roomCode: code, delivered });
    } catch (e) {
      return jsonResp({ success: false, message: e.message }, 400);
    }
  }

  const roomMuteMatch = path.match(/^\/api\/admin\/rooms\/([A-Za-z0-9_-]+)\/mute-all$/);
  if (roomMuteMatch && request.method === "POST") {
    const auth = await requireAdmin(request, env, "MODERATOR", helpers);
    if (auth.error) return auth.error;
    const code = roomMuteMatch[1].toUpperCase().trim();
    let delivered = 0;
    if (env.ROOM_HUB) {
      const roomStub = env.ROOM_HUB.get(env.ROOM_HUB.idFromName("room:" + code));
      const r = await roomStub.fetch("https://internal/internal/ws/mute-all", { method: "POST" });
      if (r.ok) {
        const j = await r.json();
        delivered = Number(j.delivered || 0);
      }
    }
    await logAudit(env, auth.user, "ROOM_MUTE_ALL", "ROOM", code, { delivered }, request);
    return jsonResp({ success: true, roomCode: code, delivered });
  }

  const roomKickMatch = path.match(/^\/api\/admin\/rooms\/([A-Za-z0-9_-]+)\/kick$/);
  if (roomKickMatch && request.method === "POST") {
    const auth = await requireAdmin(request, env, "MODERATOR", helpers);
    if (auth.error) return auth.error;
    const code = roomKickMatch[1].toUpperCase().trim();
    try {
      const body = await request.json();
      const userId = (body.userId || "").toString().trim();
      const userName = (body.userName || "").toString().trim();
      const reason = (body.reason || "").toString().trim().slice(0, 200);
      if (!userId && !userName) {
        return jsonResp({ success: false, message: "معرّف المستخدم مطلوب" }, 400);
      }
      let kickedCount = 0;
      if (env.ROOM_HUB) {
        const roomStub = env.ROOM_HUB.get(env.ROOM_HUB.idFromName("room:" + code));
        const r = await roomStub.fetch("https://internal/internal/ws/kick", {
          method: "POST",
          headers: { "Content-Type": "application/json" },
          body: JSON.stringify({ userId, userName, reason })
        });
        if (r.ok) {
          const j = await r.json();
          kickedCount = Number(j.kickedCount || 0);
        }
        const regStub = env.ROOM_HUB.get(env.ROOM_HUB.idFromName("__ROOMS_REGISTRY__"));
        await regStub.fetch("https://internal/internal/remove-participant", {
          method: "POST",
          headers: { "Content-Type": "application/json" },
          body: JSON.stringify({ code, userId, userName })
        });
      }
      await logAudit(env, auth.user, "ROOM_USER_KICKED", "ROOM", code, { userId, userName, reason, kickedCount }, request);
      return jsonResp({ success: true, roomCode: code, kickedCount });
    } catch (e) {
      return jsonResp({ success: false, message: e.message }, 400);
    }
  }

  // ==================== 2. IN-APP NOTIFICATIONS MANAGER ====================
  if (path === "/api/admin/notifications" && request.method === "GET") {
    const auth = await requireAdmin(request, env, "MODERATOR", helpers);
    if (auth.error) return auth.error;

    const rows = await env.DB.prepare(
      `SELECT n.*, COUNT(r.user_key) AS read_count
       FROM notifications n
       LEFT JOIN notification_reads r ON r.notification_id = n.id
       GROUP BY n.id
       ORDER BY n.created_at DESC
       LIMIT 100`
    ).all();

    return jsonResp({
      success: true,
      notifications: (rows.results || []).map(r => ({
        id: r.id,
        title: r.title,
        body: r.body,
        type: r.type || "INFO",
        targetUserKey: r.target_user_key || "",
        actionUrl: r.action_url || "",
        i18n: parseI18nJson(r.i18n_json),
        isActive: !!r.is_active,
        expiresAt: r.expires_at || 0,
        createdAt: r.created_at || 0,
        createdBy: r.created_by || "",
        readCount: Number(r.read_count || 0)
      }))
    });
  }

  if (path === "/api/admin/notifications" && request.method === "POST") {
    const auth = await requireAdmin(request, env, "ADMIN", helpers);
    if (auth.error) return auth.error;
    try {
      const body = await request.json();
      const title = (body.title || "").toString().trim().slice(0, 140);
      const msgBody = (body.body || "").toString().trim().slice(0, 800);
      if (!title || !msgBody) {
        return jsonResp({ success: false, message: "عنوان الإشعار ونص الرسالة مطلوبان" }, 400);
      }

      const rawType = (body.type || "INFO").toString().toUpperCase().trim();
      const type = VALID_NOTIF_TYPES.includes(rawType) ? rawType : "INFO";
      const targetUserKey = cleanKey(body.targetUserKey ?? body.target_user_key ?? "");
      const actionUrl = (body.actionUrl ?? body.action_url ?? "").toString().trim().slice(0, 500);
      const i18n = sanitizeI18n(body.i18n);
      const expiresInHours = Math.max(0, parseInt(body.expiresInHours ?? "0", 10) || 0);
      const now = Date.now();
      const expiresAt = expiresInHours > 0 ? now + expiresInHours * 3600 * 1000 : 0;

      const res = await env.DB.prepare(
        `INSERT INTO notifications (title, body, type, target_user_key, action_url, i18n_json, is_active, expires_at, created_at, created_by)
         VALUES (?, ?, ?, ?, ?, ?, 1, ?, ?, ?)`
      ).bind(title, msgBody, type, targetUserKey, actionUrl, JSON.stringify(i18n), expiresAt, now, auth.user.email).run();

      const newId = res.meta?.last_row_id || 0;
      await logAudit(env, auth.user, "NOTIFICATION_CREATED", "NOTIFICATION", newId, {
        title, type, targetUserKey: targetUserKey || "ALL", langs: Object.keys(i18n)
      }, request);

      return jsonResp({
        success: true,
        notification: {
          id: newId,
          title,
          body: msgBody,
          type,
          targetUserKey,
          actionUrl,
          i18n,
          isActive: true,
          expiresAt,
          createdAt: now,
          createdBy: auth.user.email,
          readCount: 0
        }
      });
    } catch (e) {
      return jsonResp({ success: false, message: e.message }, 400);
    }
  }

  const notifMatch = path.match(/^\/api\/admin\/notifications\/(\d+)$/);
  if (notifMatch) {
    const id = parseInt(notifMatch[1], 10);
    if (request.method === "PATCH") {
      const auth = await requireAdmin(request, env, "ADMIN", helpers);
      if (auth.error) return auth.error;
      const existing = await env.DB.prepare("SELECT * FROM notifications WHERE id = ?").bind(id).first();
      if (!existing) return jsonResp({ success: false, message: "الإشعار غير موجود" }, 404);

      try {
        const body = await request.json();
        const isActive = (body.isActive ?? body.is_active) !== undefined ? ((body.isActive ?? body.is_active) ? 1 : 0) : existing.is_active;
        const title = body.title !== undefined ? body.title.toString().trim().slice(0, 140) : existing.title;
        const msgBody = body.body !== undefined ? body.body.toString().trim().slice(0, 800) : existing.body;
        const rawType = body.type !== undefined ? body.type.toString().toUpperCase().trim() : existing.type;
        const type = VALID_NOTIF_TYPES.includes(rawType) ? rawType : existing.type;
        const actionUrl = (body.actionUrl ?? body.action_url) !== undefined ? (body.actionUrl ?? body.action_url).toString().trim().slice(0, 500) : existing.action_url;
        const i18nJson = body.i18n !== undefined ? JSON.stringify(sanitizeI18n(body.i18n)) : (existing.i18n_json || "{}");

        await env.DB.prepare(
          "UPDATE notifications SET title = ?, body = ?, type = ?, action_url = ?, i18n_json = ?, is_active = ? WHERE id = ?"
        ).bind(title || existing.title, msgBody || existing.body, type, actionUrl, i18nJson, isActive, id).run();

        await logAudit(env, auth.user, "NOTIFICATION_UPDATED", "NOTIFICATION", id, { isActive: !!isActive }, request);
        return jsonResp({ success: true, id, isActive: !!isActive });
      } catch (e) {
        return jsonResp({ success: false, message: e.message }, 400);
      }
    }

    if (request.method === "DELETE") {
      const auth = await requireAdmin(request, env, "ADMIN", helpers);
      if (auth.error) return auth.error;
      const existing = await env.DB.prepare("SELECT * FROM notifications WHERE id = ?").bind(id).first();
      if (!existing) return jsonResp({ success: false, message: "الإشعار غير موجود" }, 404);

      await env.DB.batch([
        env.DB.prepare("DELETE FROM notification_reads WHERE notification_id = ?").bind(id),
        env.DB.prepare("DELETE FROM notifications WHERE id = ?").bind(id)
      ]);
      await logAudit(env, auth.user, "NOTIFICATION_DELETED", "NOTIFICATION", id, { title: existing.title }, request);
      return jsonResp({ success: true, deletedId: id });
    }
  }

  return null;
}
