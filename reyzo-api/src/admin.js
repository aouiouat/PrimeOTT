/**
 * REYZO Admin Panel Backend Module (Phase 1+)
 * Strict server-side RBAC (USER < MODERATOR < ADMIN < SUPER_ADMIN),
 * Owner auto-promotion & OTP-verified activation, Users CRUD/Ban,
 * Remote App Config, Live DO Stats, and Security Audit Logging.
 */

export const DEFAULT_SUPER_ADMIN_EMAIL = "reyzonsupport@gmail.com";

export const ROLE_RANK = {
  USER: 0,
  MODERATOR: 1,
  ADMIN: 2,
  SUPER_ADMIN: 3
};

export const VALID_ROLES = ["USER", "MODERATOR", "ADMIN", "SUPER_ADMIN"];

const DEFAULT_FEATURE_FLAGS = {
  watch_together_enabled: true,
  registration_enabled: true,
  guest_mode_enabled: true,
  google_signin_enabled: true
};

const PANEL_FALLBACK_URL = "https://prime-ott-panel.prime-ott-stream.workers.dev";

export function getSuperAdminEmail(env) {
  return (env.SUPER_ADMIN_EMAIL || DEFAULT_SUPER_ADMIN_EMAIL).toString().toLowerCase().trim();
}

export async function ensureSuperAdminIfOwner(db, env, userRow) {
  if (!userRow || !db) return userRow;
  const ownerEmail = getSuperAdminEmail(env);
  if ((userRow.email || "").toLowerCase().trim() === ownerEmail) {
    if (userRow.role !== "SUPER_ADMIN" || userRow.is_banned) {
      await db.prepare(
        "UPDATE users SET role = 'SUPER_ADMIN', is_banned = 0, ban_reason = '', banned_at = 0 WHERE id = ?"
      ).bind(userRow.id).run();
      return await db.prepare("SELECT * FROM users WHERE id = ?").bind(userRow.id).first();
    }
  }
  return userRow;
}

export function bannedResponse(row, jsonResp) {
  const reason = (row && row.ban_reason) ? row.ban_reason.toString().trim() : "";
  return jsonResp({
    success: false,
    banned: true,
    errorType: "BANNED",
    banReason: reason,
    message: reason ? `تم حظر حسابك: ${reason}` : "تم حظر حسابك من قِبل إدارة REYZO"
  }, 403);
}

export async function loadAppConfigMap(db) {
  const map = {};
  let latestUpdatedAt = 0;
  let latestUpdatedBy = "";
  try {
    const res = await db.prepare("SELECT key, value, updated_at, updated_by FROM app_config").all();
    for (const r of (res.results || [])) {
      map[r.key] = r.value;
      if ((r.updated_at || 0) > latestUpdatedAt) {
        latestUpdatedAt = r.updated_at || 0;
        latestUpdatedBy = r.updated_by || "";
      }
    }
  } catch (_) {}
  return { map, latestUpdatedAt, latestUpdatedBy };
}

const DEFAULT_TEXTS = {
  maintenance: {
    ar: "التطبيق في وضع الصيانة حالياً لتقديم تجربة أفضل. سنعود قريباً!",
    en: "REYZO is currently undergoing maintenance to improve your experience. We will be back shortly!",
    fr: "REYZO est actuellement en maintenance pour améliorer votre expérience. Nous revenons très vite !"
  },
  update: {
    ar: "يتوفر إصدار جديد من REYZO مع تحسينات وميزات جديدة.",
    en: "A new version of REYZO is available with improvements and new features.",
    fr: "Une nouvelle version de REYZO est disponible avec des améliorations et de nouvelles fonctionnalités."
  }
};

export function buildStructuredConfig(cfgMap, updatedAt = 0, updatedBy = "") {
  let featureFlags = { ...DEFAULT_FEATURE_FLAGS };
  if (cfgMap.feature_flags) {
    try {
      const parsed = JSON.parse(cfgMap.feature_flags);
      if (parsed && typeof parsed === "object") {
        featureFlags = { ...DEFAULT_FEATURE_FLAGS, ...parsed };
      }
    } catch (_) {}
  }

  return {
    maintenance_mode: cfgMap.maintenance_mode === "true",
    maintenance_message: cfgMap.maintenance_message || DEFAULT_TEXTS.maintenance.ar,
    maintenance_message_en: cfgMap.maintenance_message_en || DEFAULT_TEXTS.maintenance.en,
    maintenance_message_fr: cfgMap.maintenance_message_fr || DEFAULT_TEXTS.maintenance.fr,
    min_version_code: Math.max(1, parseInt(cfgMap.min_version_code || "1", 10) || 1),
    latest_version_name: cfgMap.latest_version_name || "2.9.1",
    force_update: cfgMap.force_update === "true",
    update_url: cfgMap.update_url || "https://github.com/makhloufadel2002-dotcom/PrimeOTT/releases/latest",
    update_message: cfgMap.update_message || DEFAULT_TEXTS.update.ar,
    update_message_en: cfgMap.update_message_en || DEFAULT_TEXTS.update.en,
    update_message_fr: cfgMap.update_message_fr || DEFAULT_TEXTS.update.fr,
    announcement_text: cfgMap.announcement_text || "",
    announcement_text_en: cfgMap.announcement_text_en || "",
    announcement_text_fr: cfgMap.announcement_text_fr || "",
    ads_enabled: cfgMap.ads_enabled !== "false",
    ad_url: cfgMap.ad_url || "https://www.google.com",
    ad_seconds: Math.max(0, Math.min(60, parseInt(cfgMap.ad_seconds || "10", 10) || 10)),
    banner_badge: cfgMap.banner_badge || "🔥 LIVE",
    banner_title: cfgMap.banner_title || "REYZO Cinema & Live",
    banner_stream_id: cfgMap.banner_stream_id || "6171",
    xtream_host: cfgMap.xtream_host || "",
    xtream_username: cfgMap.xtream_username || "",
    xtream_password: cfgMap.xtream_password || "",
    feature_flags: featureFlags,
    updated_at: updatedAt,
    updated_by: updatedBy
  };
}

export function resolveLocalizedConfig(cfg, rawLang = "ar") {
  const lang = (rawLang || "ar").toString().toLowerCase().slice(0, 2);
  const maintMsg = lang === "en"
    ? (cfg.maintenance_message_en || DEFAULT_TEXTS.maintenance.en)
    : lang === "fr"
      ? (cfg.maintenance_message_fr || DEFAULT_TEXTS.maintenance.fr)
      : (cfg.maintenance_message || DEFAULT_TEXTS.maintenance.ar);

  const updMsg = lang === "en"
    ? (cfg.update_message_en || DEFAULT_TEXTS.update.en)
    : lang === "fr"
      ? (cfg.update_message_fr || DEFAULT_TEXTS.update.fr)
      : (cfg.update_message || DEFAULT_TEXTS.update.ar);

  const annText = lang === "en"
    ? (cfg.announcement_text_en || cfg.announcement_text || "")
    : lang === "fr"
      ? (cfg.announcement_text_fr || cfg.announcement_text || "")
      : (cfg.announcement_text || "");

  return {
    maintenance: {
      enabled: !!cfg.maintenance_mode,
      message: maintMsg,
      messages: {
        ar: cfg.maintenance_message || DEFAULT_TEXTS.maintenance.ar,
        en: cfg.maintenance_message_en || DEFAULT_TEXTS.maintenance.en,
        fr: cfg.maintenance_message_fr || DEFAULT_TEXTS.maintenance.fr
      }
    },
    update: {
      force: !!cfg.force_update,
      min_version_code: cfg.min_version_code,
      latest_version_name: cfg.latest_version_name,
      url: cfg.update_url,
      message: updMsg,
      messages: {
        ar: cfg.update_message || DEFAULT_TEXTS.update.ar,
        en: cfg.update_message_en || DEFAULT_TEXTS.update.en,
        fr: cfg.update_message_fr || DEFAULT_TEXTS.update.fr
      }
    },
    announcement_text: annText,
    announcements: {
      ar: cfg.announcement_text || "",
      en: cfg.announcement_text_en || "",
      fr: cfg.announcement_text_fr || ""
    },
    feature_flags: cfg.feature_flags,
    updated_at: cfg.updated_at || 0
  };
}

export async function logAudit(env, adminUser, action, targetType, targetId, details, request) {
  try {
    const ip = request ? (request.headers.get("CF-Connecting-IP") || request.headers.get("X-Forwarded-For") || "") : "";
    await env.DB.prepare(
      `INSERT INTO audit_logs (admin_id, admin_email, admin_role, action, target_type, target_id, details_json, ip_address, created_at)
       VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?)`
    ).bind(
      adminUser ? (adminUser.id || 0) : 0,
      adminUser ? (adminUser.email || "system") : "system",
      adminUser ? (adminUser.role || "SYSTEM") : "SYSTEM",
      action,
      targetType || "",
      String(targetId || ""),
      JSON.stringify(details || {}),
      ip.slice(0, 64),
      Date.now()
    ).run();
  } catch (_) {}
}

export async function requireAdmin(request, env, minRole, helpers) {
  const { extractAuthClaims, jsonResp } = helpers;
  const claims = await extractAuthClaims(request, env);
  if (!claims || (!claims.sub && !claims.email)) {
    return { error: jsonResp({ success: false, message: "Unauthorized: valid Bearer token required" }, 401) };
  }

  let user = null;
  if (claims.sub) {
    user = await env.DB.prepare("SELECT * FROM users WHERE id = ?").bind(claims.sub).first();
  }
  if (!user && claims.email) {
    user = await env.DB.prepare("SELECT * FROM users WHERE email = ?").bind(claims.email.toLowerCase()).first();
  }
  if (!user) {
    return { error: jsonResp({ success: false, message: "Unauthorized: account not found" }, 401) };
  }

  user = await ensureSuperAdminIfOwner(env.DB, env, user);

  if (user.is_banned) {
    return { error: bannedResponse(user, jsonResp) };
  }

  const userRank = ROLE_RANK[user.role] || 0;
  const requiredRank = ROLE_RANK[minRole] ?? ROLE_RANK.MODERATOR;
  if (userRank < requiredRank) {
    return {
      error: jsonResp({
        success: false,
        errorType: "FORBIDDEN",
        message: "ليس لديك صلاحية الوصول إلى لوحة التحكم"
      }, 403)
    };
  }

  return { user };
}

/**
 * Public GET /api/app/config served directly from reyzo-api D1 app_config.
 * Supports ?lang=ar|en|fr and returns localized messages plus full i18n map.
 */
export async function handlePublicAppConfig(request, env, helpers) {
  const { jsonResp } = helpers;
  const url = new URL(request.url);
  const lang = (url.searchParams.get("lang") || "ar").toLowerCase().slice(0, 2);
  const { map, latestUpdatedAt, latestUpdatedBy } = await loadAppConfigMap(env.DB);
  const cfg = buildStructuredConfig(map, latestUpdatedAt, latestUpdatedBy);
  const localized = resolveLocalizedConfig(cfg, lang);

  let panelServer = null;
  let panelMatches = [];
  let panelAdUrl = "";

  try {
    const controller = new AbortController();
    const timer = setTimeout(() => controller.abort(), 2500);
    const resp = await fetch(`${PANEL_FALLBACK_URL}/api/app/config`, { signal: controller.signal });
    clearTimeout(timer);
    if (resp.ok) {
      const pj = await resp.json();
      if (pj && pj.status === "success") {
        if (pj.server) panelServer = pj.server;
        if (Array.isArray(pj.matches)) panelMatches = pj.matches;
        if (pj.ad_url) panelAdUrl = pj.ad_url;
      }
    }
  } catch (_) {}

  const serverObj = {
    host: cfg.xtream_host || (panelServer && panelServer.host) || "",
    username: cfg.xtream_username || (panelServer && panelServer.username) || "",
    password: cfg.xtream_password || (panelServer && panelServer.password) || ""
  };

  return jsonResp({
    status: "success",
    source: "reyzo-api",
    lang,
    server: serverObj,
    ad_url: cfg.ad_url || panelAdUrl || "https://www.google.com",
    remote_config: {
      ads_enabled: cfg.ads_enabled,
      ad_seconds: cfg.ad_seconds,
      banner_badge: cfg.banner_badge,
      banner_title: cfg.banner_title,
      banner_stream_id: cfg.banner_stream_id
    },
    maintenance: localized.maintenance,
    update: localized.update,
    announcement_text: localized.announcement_text,
    announcements: localized.announcements,
    feature_flags: localized.feature_flags,
    matches: panelMatches,
    updated_at: cfg.updated_at
  });
}

function toAdminUserSummary(row) {
  return {
    id: row.id,
    email: row.email,
    username: row.username,
    fullName: row.full_name || row.username,
    role: row.role || "USER",
    isBanned: !!row.is_banned,
    banReason: row.ban_reason || "",
    bannedAt: row.banned_at || 0,
    hasPassword: !!row.has_password,
    isGoogleLinked: !!(row.google_sub && row.google_sub.length > 0),
    avatar: row.avatar || "👑",
    photoUri: row.photo_uri || "",
    hasAvatarB64: !!(row.has_avatar_b64 || (row.avatar_b64 && row.avatar_b64.length > 0)),
    appLang: row.app_lang || "ar",
    createdAt: row.created_at || 0,
    updatedAt: row.updated_at || 0,
    lastLoginAt: row.last_login_at || 0
  };
}

export async function handleAdminRoutes(request, env, url, path, helpers) {
  const {
    jsonResp,
    cleanEmail,
    cleanKey,
    sha256Hex,
    timingSafeEqual,
    hashPassword,
    signJwt,
    toSafeUser,
    escapeHtml,
    sendEmail
  } = helpers;

  // ==================== 0. OWNER OTP-VERIFIED FIRST-TIME ACTIVATION ====================
  // Securely allows ONLY the configured SUPER_ADMIN_EMAIL to claim/activate their password via Brevo email OTP
  if (path === "/api/admin/owner/request-code" && request.method === "POST") {
    try {
      const body = await request.json();
      const email = cleanEmail(body.email);
      const ownerEmail = getSuperAdminEmail(env);
      if (!email || email !== ownerEmail) {
        return jsonResp({ success: false, message: "هذا المسار مخصص لبريد المالك الرئيسي فقط" }, 403);
      }

      const bytes = new Uint32Array(1);
      crypto.getRandomValues(bytes);
      const otpCode = String(100000 + (bytes[0] % 900000));
      const codeHash = await sha256Hex("owner:" + otpCode + ":" + ownerEmail);
      const now = Date.now();
      const expiresAt = now + 10 * 60 * 1000;

      await env.DB.prepare(
        `INSERT INTO password_resets (email, code_hash, attempts, expires_at, created_at)
         VALUES (?, ?, 0, ?, ?)
         ON CONFLICT(email) DO UPDATE SET code_hash = excluded.code_hash, attempts = 0, expires_at = excluded.expires_at, created_at = excluded.created_at`
      ).bind(ownerEmail, codeHash, expiresAt, now).run();

      const htmlBody = `
        <div style="font-family:Arial,sans-serif;background:#0B0F1A;color:#FFFFFF;padding:28px;border-radius:16px;max-width:480px;margin:auto;direction:rtl;text-align:right">
          <h2 style="color:#E50914;margin-top:0">REYZO Admin — تفعيل حساب المالك (SUPER_ADMIN)</h2>
          <p style="color:#CBD5E1;font-size:14px">استخدم رمز التحقق التالي لتفعيل حساب المالك الرئيسي وتعيين كلمة مرور لوحة التحكم (صالح لمدة 10 دقائق):</p>
          <div style="background:#151C2E;border:1px solid #E50914;border-radius:12px;padding:18px;text-align:center;font-size:32px;letter-spacing:8px;font-weight:bold;color:#FFFFFF;margin:18px 0">${otpCode}</div>
          <p style="color:#64748B;font-size:12px">إذا لم تطلب هذا الرمز، تجاهل الرسالة فوراً.</p>
        </div>`;

      const mailRes = await sendEmail(env, ownerEmail, "REYZO Owner", "REYZO Admin — رمز تفعيل حساب المالك", htmlBody);
      if (!mailRes.ok) {
        return jsonResp({ success: false, message: "تعذّر إرسال رمز التفعيل إلى البريد", detail: mailRes.error }, 502);
      }

      const [lp, dp] = ownerEmail.split("@");
      return jsonResp({ success: true, maskedEmail: lp.slice(0, 2) + "***@" + (dp || "") });
    } catch (e) {
      return jsonResp({ success: false, message: e.message }, 400);
    }
  }

  if (path === "/api/admin/owner/activate" && request.method === "POST") {
    try {
      const body = await request.json();
      const email = cleanEmail(body.email);
      const code = (body.code || "").toString().trim();
      const password = (body.password || "").toString();
      const fullName = (body.fullName || "REYZO Owner").toString().trim();
      const ownerEmail = getSuperAdminEmail(env);

      if (email !== ownerEmail) {
        return jsonResp({ success: false, message: "هذا المسار مخصص لبريد المالك الرئيسي فقط" }, 403);
      }
      if (code.length !== 6 || password.length < 8) {
        return jsonResp({ success: false, message: "الرمز يجب أن يكون 6 أرقام وكلمة المرور 8 أحرف على الأقل" }, 400);
      }

      const rec = await env.DB.prepare("SELECT * FROM password_resets WHERE email = ?").bind(ownerEmail).first();
      if (!rec || rec.attempts >= 5 || Date.now() > rec.expires_at) {
        if (rec) await env.DB.prepare("DELETE FROM password_resets WHERE email = ?").bind(ownerEmail).run();
        return jsonResp({ success: false, message: "انتهت صلاحية الرمز، يرجى طلب رمز جديد" }, 400);
      }

      const candidateHash = await sha256Hex("owner:" + code + ":" + ownerEmail);
      if (!timingSafeEqual(candidateHash, rec.code_hash)) {
        await env.DB.prepare("UPDATE password_resets SET attempts = attempts + 1 WHERE email = ?").bind(ownerEmail).run();
        return jsonResp({ success: false, message: "رمز التحقق غير صحيح" }, 401);
      }

      const now = Date.now();
      const passHash = await hashPassword(password);
      let row = await env.DB.prepare("SELECT * FROM users WHERE email = ?").bind(ownerEmail).first();

      if (row) {
        await env.DB.prepare(
          `UPDATE users SET password_hash = ?, has_password = 1, role = 'SUPER_ADMIN', is_banned = 0,
           ban_reason = '', banned_at = 0, full_name = ?, last_login_at = ?, updated_at = ? WHERE id = ?`
        ).bind(passHash, fullName || row.full_name, now, now, row.id).run();
      } else {
        let baseUsername = cleanKey(body.username || ownerEmail.split("@")[0]).replace(/[^a-z0-9_]/g, "");
        if (baseUsername.length < 3) baseUsername = "reyzo_admin";
        const taken = await env.DB.prepare("SELECT id FROM users WHERE username = ?").bind(baseUsername).first();
        if (taken) baseUsername = `${baseUsername.slice(0, 16)}_admin`;

        await env.DB.prepare(
          `INSERT INTO users (email, username, full_name, password_hash, has_password, role, is_banned,
            avatar, photo_uri, pref_quality_idx, notif_enabled, voice_clear, auto_audio, app_lang,
            last_login_at, created_at, updated_at)
           VALUES (?, ?, ?, ?, 1, 'SUPER_ADMIN', 0, '👑', '', 0, 1, 1, 1, 'ar', ?, ?, ?)`
        ).bind(ownerEmail, baseUsername, fullName, passHash, now, now, now).run();
      }

      await env.DB.prepare("DELETE FROM password_resets WHERE email = ?").bind(ownerEmail).run();
      row = await env.DB.prepare("SELECT * FROM users WHERE email = ?").bind(ownerEmail).first();
      const token = await signJwt({ sub: row.id, email: row.email, username: row.username, role: row.role }, env.JWT_SECRET);

      await logAudit(env, row, "OWNER_ACTIVATED", "USER", row.id, { email: row.email }, request);
      return jsonResp({ success: true, token, user: toSafeUser(row) });
    } catch (e) {
      return jsonResp({ success: false, message: e.message }, 400);
    }
  }

  // ==================== 1. ADMIN SESSION INFO (/api/admin/me) ====================
  if (path === "/api/admin/me" && request.method === "GET") {
    const auth = await requireAdmin(request, env, "MODERATOR", helpers);
    if (auth.error) return auth.error;
    return jsonResp({
      success: true,
      user: toSafeUser(auth.user),
      googleClientId: env.GOOGLE_WEB_CLIENT_ID || ""
    });
  }

  // ==================== 2. LIVE DASHBOARD STATS (/api/admin/stats) ====================
  if (path === "/api/admin/stats" && request.method === "GET") {
    const auth = await requireAdmin(request, env, "MODERATOR", helpers);
    if (auth.error) return auth.error;

    const now = Date.now();
    const dayAgo = now - 24 * 3600 * 1000;
    const weekAgo = now - 7 * 24 * 3600 * 1000;

    const [userCounts, configData, auditRes] = await Promise.all([
      env.DB.prepare(`
        SELECT
          COUNT(*) AS total,
          SUM(CASE WHEN is_banned = 1 THEN 1 ELSE 0 END) AS banned,
          SUM(CASE WHEN role IN ('ADMIN', 'SUPER_ADMIN') THEN 1 ELSE 0 END) AS admins,
          SUM(CASE WHEN role = 'MODERATOR' THEN 1 ELSE 0 END) AS moderators,
          SUM(CASE WHEN created_at >= ? THEN 1 ELSE 0 END) AS new24h,
          SUM(CASE WHEN created_at >= ? THEN 1 ELSE 0 END) AS new7d,
          SUM(CASE WHEN last_login_at >= ? THEN 1 ELSE 0 END) AS active24h
        FROM users
      `).bind(dayAgo, weekAgo, dayAgo).first(),
      loadAppConfigMap(env.DB),
      env.DB.prepare(
        "SELECT id, admin_email, admin_role, action, target_type, target_id, details_json, ip_address, created_at FROM audit_logs ORDER BY created_at DESC LIMIT 8"
      ).all()
    ]);

    let presenceStats = { onlineCount: 0, onlineUsers: [] };
    let roomsStats = { activeCount: 0, totalViewers: 0, rooms: [] };

    if (env.ROOM_HUB) {
      try {
        const pStub = env.ROOM_HUB.get(env.ROOM_HUB.idFromName("__PRESENCE_HUB__"));
        const pResp = await pStub.fetch("https://internal/internal/presence/stats");
        if (pResp.ok) presenceStats = await pResp.json();
      } catch (_) {}

      try {
        const rStub = env.ROOM_HUB.get(env.ROOM_HUB.idFromName("__ROOMS_REGISTRY__"));
        const rResp = await rStub.fetch("https://internal/internal/rooms/stats");
        if (rResp.ok) roomsStats = await rResp.json();
      } catch (_) {}
    }

    const cfg = buildStructuredConfig(configData.map, configData.latestUpdatedAt, configData.latestUpdatedBy);

    return jsonResp({
      success: true,
      timestamp: now,
      users: {
        total: Number(userCounts?.total || 0),
        banned: Number(userCounts?.banned || 0),
        admins: Number(userCounts?.admins || 0),
        moderators: Number(userCounts?.moderators || 0),
        new24h: Number(userCounts?.new24h || 0),
        new7d: Number(userCounts?.new7d || 0),
        active24h: Number(userCounts?.active24h || 0)
      },
      presence: {
        onlineCount: Number(presenceStats.onlineCount || 0),
        onlineUsers: Array.isArray(presenceStats.onlineUsers) ? presenceStats.onlineUsers.slice(0, 50) : []
      },
      rooms: {
        activeCount: Number(roomsStats.activeCount || 0),
        totalViewers: Number(roomsStats.totalViewers || 0),
        rooms: Array.isArray(roomsStats.rooms) ? roomsStats.rooms : []
      },
      config: {
        maintenanceMode: cfg.maintenance_mode,
        forceUpdate: cfg.force_update,
        minVersionCode: cfg.min_version_code,
        latestVersionName: cfg.latest_version_name,
        adsEnabled: cfg.ads_enabled
      },
      recentAuditLogs: (auditRes.results || []).map(r => ({
        id: r.id,
        adminEmail: r.admin_email,
        adminRole: r.admin_role,
        action: r.action,
        targetType: r.target_type,
        targetId: r.target_id,
        details: (() => { try { return JSON.parse(r.details_json || "{}"); } catch (_) { return {}; } })(),
        ipAddress: r.ip_address,
        createdAt: r.created_at
      }))
    });
  }

  // ==================== 3. USERS MANAGEMENT (/api/admin/users*) ====================
  if (path === "/api/admin/users" && request.method === "GET") {
    const auth = await requireAdmin(request, env, "MODERATOR", helpers);
    if (auth.error) return auth.error;

    const q = (url.searchParams.get("q") || "").trim().toLowerCase();
    const roleFilter = (url.searchParams.get("role") || "ALL").toUpperCase().trim();
    const statusFilter = (url.searchParams.get("status") || "ALL").toUpperCase().trim();
    const page = Math.max(1, parseInt(url.searchParams.get("page") || "1", 10) || 1);
    const limit = Math.max(1, Math.min(100, parseInt(url.searchParams.get("limit") || "20", 10) || 20));
    const offset = (page - 1) * limit;

    const whereClauses = [];
    const params = [];

    if (q) {
      whereClauses.push("(LOWER(email) LIKE ? OR LOWER(username) LIKE ? OR LOWER(full_name) LIKE ?)");
      const like = `%${q}%`;
      params.push(like, like, like);
    }
    if (roleFilter !== "ALL" && VALID_ROLES.includes(roleFilter)) {
      whereClauses.push("role = ?");
      params.push(roleFilter);
    }
    if (statusFilter === "BANNED") {
      whereClauses.push("is_banned = 1");
    } else if (statusFilter === "ACTIVE") {
      whereClauses.push("is_banned = 0");
    }

    const whereSql = whereClauses.length ? ("WHERE " + whereClauses.join(" AND ")) : "";

    const countRow = await env.DB.prepare(`SELECT COUNT(*) AS cnt FROM users ${whereSql}`).bind(...params).first();
    const total = Number(countRow?.cnt || 0);

    const rows = await env.DB.prepare(
      `SELECT id, email, username, full_name, role, is_banned, ban_reason, banned_at,
              has_password, google_sub, avatar, photo_uri,
              CASE WHEN LENGTH(avatar_b64) > 0 THEN 1 ELSE 0 END AS has_avatar_b64,
              app_lang, created_at, updated_at, last_login_at
       FROM users ${whereSql}
       ORDER BY created_at DESC
       LIMIT ? OFFSET ?`
    ).bind(...params, limit, offset).all();

    return jsonResp({
      success: true,
      total,
      page,
      limit,
      totalPages: Math.max(1, Math.ceil(total / limit)),
      users: (rows.results || []).map(toAdminUserSummary)
    });
  }

  // Match /api/admin/users/:id/ban
  const banMatch = path.match(/^\/api\/admin\/users\/(\d+)\/ban$/);
  if (banMatch && request.method === "POST") {
    const auth = await requireAdmin(request, env, "MODERATOR", helpers);
    if (auth.error) return auth.error;

    const targetId = parseInt(banMatch[1], 10);
    const target = await env.DB.prepare("SELECT * FROM users WHERE id = ?").bind(targetId).first();
    if (!target) return jsonResp({ success: false, message: "المستخدم غير موجود" }, 404);

    if (target.id === auth.user.id) {
      return jsonResp({ success: false, message: "لا يمكنك حظر حسابك الشخصي" }, 400);
    }
    if (target.role === "SUPER_ADMIN" || cleanEmail(target.email) === getSuperAdminEmail(env)) {
      return jsonResp({ success: false, message: "لا يمكن حظر المالك الرئيسي (SUPER_ADMIN)" }, 403);
    }
    if ((ROLE_RANK[target.role] || 0) >= (ROLE_RANK[auth.user.role] || 0)) {
      return jsonResp({ success: false, message: "لا تملك صلاحية حظر مستخدم بنفس رتبتك أو أعلى" }, 403);
    }

    try {
      const body = await request.json();
      const isBanned = !!body.isBanned;
      const banReason = isBanned ? (body.banReason || "").toString().trim().slice(0, 300) : "";
      const now = Date.now();

      await env.DB.prepare(
        "UPDATE users SET is_banned = ?, ban_reason = ?, banned_at = ?, updated_at = ? WHERE id = ?"
      ).bind(isBanned ? 1 : 0, banReason, isBanned ? now : 0, now, target.id).run();

      const updated = await env.DB.prepare("SELECT * FROM users WHERE id = ?").bind(target.id).first();
      await logAudit(
        env,
        auth.user,
        isBanned ? "USER_BANNED" : "USER_UNBANNED",
        "USER",
        target.id,
        { email: target.email, username: target.username, banReason },
        request
      );

      return jsonResp({ success: true, user: toAdminUserSummary(updated) });
    } catch (e) {
      return jsonResp({ success: false, message: e.message }, 400);
    }
  }

  // Match /api/admin/users/:id (GET, PATCH, DELETE)
  const userMatch = path.match(/^\/api\/admin\/users\/(\d+)$/);
  if (userMatch) {
    const targetId = parseInt(userMatch[1], 10);

    if (request.method === "GET") {
      const auth = await requireAdmin(request, env, "MODERATOR", helpers);
      if (auth.error) return auth.error;
      const target = await env.DB.prepare("SELECT * FROM users WHERE id = ?").bind(targetId).first();
      if (!target) return jsonResp({ success: false, message: "المستخدم غير موجود" }, 404);
      const friendsCount = await env.DB.prepare(
        "SELECT COUNT(*) AS cnt FROM friendships WHERE user_key = ?"
      ).bind(target.username).first();

      return jsonResp({
        success: true,
        user: {
          ...toAdminUserSummary(target),
          avatarBase64: target.avatar_b64 || "",
          friendsCount: Number(friendsCount?.cnt || 0)
        }
      });
    }

    if (request.method === "PATCH") {
      const auth = await requireAdmin(request, env, "ADMIN", helpers);
      if (auth.error) return auth.error;

      const target = await env.DB.prepare("SELECT * FROM users WHERE id = ?").bind(targetId).first();
      if (!target) return jsonResp({ success: false, message: "المستخدم غير موجود" }, 404);

      const isSelf = target.id === auth.user.id;
      const isOwnerTarget = cleanEmail(target.email) === getSuperAdminEmail(env);
      const actorRank = ROLE_RANK[auth.user.role] || 0;
      const targetRank = ROLE_RANK[target.role] || 0;

      if (!isSelf && targetRank >= actorRank && auth.user.role !== "SUPER_ADMIN") {
        return jsonResp({ success: false, message: "لا تملك صلاحية تعديل مستخدم بنفس رتبتك أو أعلى" }, 403);
      }

      try {
        const body = await request.json();
        let newFullName = body.fullName !== undefined ? body.fullName.toString().trim() : target.full_name;
        let newUsername = target.username;
        let newEmail = target.email;
        let newRole = target.role || "USER";
        let newPassHash = target.password_hash;
        let newHasPass = target.has_password;
        const changes = {};

        if (body.username !== undefined) {
          const cleaned = cleanKey(body.username);
          if (cleaned && cleaned !== target.username) {
            const exists = await env.DB.prepare("SELECT id FROM users WHERE username = ? AND id != ?").bind(cleaned, target.id).first();
            if (exists) return jsonResp({ success: false, message: "اسم المستخدم مستعمل مسبقاً" }, 409);
            newUsername = cleaned;
            changes.username = { from: target.username, to: newUsername };
          }
        }

        if (body.email !== undefined) {
          const cleaned = cleanEmail(body.email);
          if (cleaned && cleaned !== target.email) {
            if (isOwnerTarget) {
              return jsonResp({ success: false, message: "لا يمكن تغيير البريد الإلكتروني للمالك الرئيسي" }, 403);
            }
            const exists = await env.DB.prepare("SELECT id FROM users WHERE email = ? AND id != ?").bind(cleaned, target.id).first();
            if (exists) return jsonResp({ success: false, message: "البريد الإلكتروني مستعمل مسبقاً" }, 409);
            newEmail = cleaned;
            changes.email = { from: target.email, to: newEmail };
          }
        }

        if (body.role !== undefined) {
          const requestedRole = body.role.toString().toUpperCase().trim();
          if (!VALID_ROLES.includes(requestedRole)) {
            return jsonResp({ success: false, message: "رتبة غير صالحة" }, 400);
          }
          if (requestedRole !== target.role) {
            if (isOwnerTarget && requestedRole !== "SUPER_ADMIN") {
              return jsonResp({ success: false, message: "لا يمكن خفض رتبة المالك الرئيسي" }, 403);
            }
            if (isSelf) {
              return jsonResp({ success: false, message: "لا يمكنك تغيير رتبتك بنفسك" }, 400);
            }
            // Only SUPER_ADMIN can assign or revoke ADMIN / SUPER_ADMIN
            if ((requestedRole === "ADMIN" || requestedRole === "SUPER_ADMIN" || target.role === "ADMIN" || target.role === "SUPER_ADMIN") && auth.user.role !== "SUPER_ADMIN") {
              return jsonResp({ success: false, message: "فقط SUPER_ADMIN يمكنه منح أو سحب صلاحية Admin" }, 403);
            }
            newRole = requestedRole;
            changes.role = { from: target.role, to: newRole };
          }
        }

        if (body.newPassword && body.newPassword.toString().length >= 6) {
          newPassHash = await hashPassword(body.newPassword.toString());
          newHasPass = 1;
          changes.passwordReset = true;
        }

        if (newFullName !== target.full_name) {
          changes.fullName = { from: target.full_name, to: newFullName };
        }

        const now = Date.now();
        await env.DB.prepare(
          `UPDATE users SET email = ?, username = ?, full_name = ?, role = ?, password_hash = ?, has_password = ?, updated_at = ?
           WHERE id = ?`
        ).bind(newEmail, newUsername, newFullName || newUsername, newRole, newPassHash, newHasPass, now, target.id).run();

        // Cascade handle rename if username changed
        if (newUsername !== target.username) {
          const oldU = target.username;
          await env.DB.batch([
            env.DB.prepare("UPDATE friendships SET user_key = ? WHERE user_key = ?").bind(newUsername, oldU),
            env.DB.prepare("UPDATE friendships SET friend_key = ? WHERE friend_key = ?").bind(newUsername, oldU),
            env.DB.prepare("UPDATE friend_requests SET to_user_key = ? WHERE to_user_key = ?").bind(newUsername, oldU),
            env.DB.prepare("UPDATE friend_requests SET from_user_key = ? WHERE from_user_key = ?").bind(newUsername, oldU),
            env.DB.prepare("UPDATE room_invites SET to_user_key = ? WHERE to_user_key = ?").bind(newUsername, oldU),
            env.DB.prepare("UPDATE room_invites SET from_user_key = ? WHERE from_user_key = ?").bind(newUsername, oldU)
          ]);
        }

        const updated = await env.DB.prepare("SELECT * FROM users WHERE id = ?").bind(target.id).first();
        await logAudit(
          env,
          auth.user,
          changes.role ? "USER_ROLE_CHANGED" : "USER_UPDATED",
          "USER",
          target.id,
          { email: updated.email, changes },
          request
        );

        return jsonResp({ success: true, user: toAdminUserSummary(updated) });
      } catch (e) {
        return jsonResp({ success: false, message: e.message }, 400);
      }
    }

    if (request.method === "DELETE") {
      const auth = await requireAdmin(request, env, "ADMIN", helpers);
      if (auth.error) return auth.error;

      const target = await env.DB.prepare("SELECT * FROM users WHERE id = ?").bind(targetId).first();
      if (!target) return jsonResp({ success: false, message: "المستخدم غير موجود" }, 404);

      if (target.id === auth.user.id) {
        return jsonResp({ success: false, message: "لا يمكنك حذف حسابك الشخصي" }, 400);
      }
      if (target.role === "SUPER_ADMIN" || cleanEmail(target.email) === getSuperAdminEmail(env)) {
        return jsonResp({ success: false, message: "لا يمكن حذف المالك الرئيسي (SUPER_ADMIN)" }, 403);
      }
      if (target.role === "ADMIN" && auth.user.role !== "SUPER_ADMIN") {
        return jsonResp({ success: false, message: "فقط SUPER_ADMIN يمكنه حذف حساب Admin" }, 403);
      }

      const uKey = target.username;
      await env.DB.batch([
        env.DB.prepare("DELETE FROM friendships WHERE user_key = ? OR friend_key = ?").bind(uKey, uKey),
        env.DB.prepare("DELETE FROM friend_requests WHERE to_user_key = ? OR from_user_key = ?").bind(uKey, uKey),
        env.DB.prepare("DELETE FROM room_invites WHERE to_user_key = ? OR from_user_key = ?").bind(uKey, uKey),
        env.DB.prepare("DELETE FROM password_resets WHERE email = ?").bind(target.email),
        env.DB.prepare("DELETE FROM notification_reads WHERE user_key = ?").bind(uKey),
        env.DB.prepare("DELETE FROM users WHERE id = ?").bind(target.id)
      ]);

      await logAudit(
        env,
        auth.user,
        "USER_DELETED",
        "USER",
        target.id,
        { email: target.email, username: target.username, role: target.role },
        request
      );

      return jsonResp({ success: true, deletedId: target.id });
    }
  }

  // ==================== 4. REMOTE APP CONFIG (/api/admin/config) ====================
  if (path === "/api/admin/config" && request.method === "GET") {
    const auth = await requireAdmin(request, env, "MODERATOR", helpers);
    if (auth.error) return auth.error;
    const { map, latestUpdatedAt, latestUpdatedBy } = await loadAppConfigMap(env.DB);
    return jsonResp({
      success: true,
      config: buildStructuredConfig(map, latestUpdatedAt, latestUpdatedBy)
    });
  }

  if (path === "/api/admin/config" && request.method === "PUT") {
    const auth = await requireAdmin(request, env, "ADMIN", helpers);
    if (auth.error) return auth.error;

    try {
      const body = await request.json();
      const now = Date.now();
      const actor = auth.user.email;
      const updates = [];
      const changedKeys = [];

      const setKey = (k, v) => {
        updates.push(
          env.DB.prepare(
            `INSERT INTO app_config (key, value, updated_at, updated_by)
             VALUES (?, ?, ?, ?)
             ON CONFLICT(key) DO UPDATE SET value = excluded.value, updated_at = excluded.updated_at, updated_by = excluded.updated_by`
          ).bind(k, String(v), now, actor)
        );
        changedKeys.push(k);
      };

      if (body.maintenance_mode !== undefined) setKey("maintenance_mode", body.maintenance_mode ? "true" : "false");
      if (body.maintenance_message !== undefined) setKey("maintenance_message", body.maintenance_message.toString().trim().slice(0, 500));
      if (body.maintenance_message_en !== undefined) setKey("maintenance_message_en", body.maintenance_message_en.toString().trim().slice(0, 500));
      if (body.maintenance_message_fr !== undefined) setKey("maintenance_message_fr", body.maintenance_message_fr.toString().trim().slice(0, 500));
      if (body.min_version_code !== undefined) setKey("min_version_code", Math.max(1, parseInt(body.min_version_code, 10) || 1));
      if (body.latest_version_name !== undefined) setKey("latest_version_name", body.latest_version_name.toString().trim().slice(0, 40));
      if (body.force_update !== undefined) setKey("force_update", body.force_update ? "true" : "false");
      if (body.update_url !== undefined) setKey("update_url", body.update_url.toString().trim().slice(0, 500));
      if (body.update_message !== undefined) setKey("update_message", body.update_message.toString().trim().slice(0, 500));
      if (body.update_message_en !== undefined) setKey("update_message_en", body.update_message_en.toString().trim().slice(0, 500));
      if (body.update_message_fr !== undefined) setKey("update_message_fr", body.update_message_fr.toString().trim().slice(0, 500));
      if (body.announcement_text !== undefined) setKey("announcement_text", body.announcement_text.toString().trim().slice(0, 500));
      if (body.announcement_text_en !== undefined) setKey("announcement_text_en", body.announcement_text_en.toString().trim().slice(0, 500));
      if (body.announcement_text_fr !== undefined) setKey("announcement_text_fr", body.announcement_text_fr.toString().trim().slice(0, 500));
      if (body.ads_enabled !== undefined) setKey("ads_enabled", body.ads_enabled ? "true" : "false");
      if (body.ad_url !== undefined) setKey("ad_url", body.ad_url.toString().trim().slice(0, 500));
      if (body.ad_seconds !== undefined) setKey("ad_seconds", Math.max(0, Math.min(60, parseInt(body.ad_seconds, 10) || 10)));
      if (body.banner_badge !== undefined) setKey("banner_badge", body.banner_badge.toString().trim().slice(0, 80));
      if (body.banner_title !== undefined) setKey("banner_title", body.banner_title.toString().trim().slice(0, 150));
      if (body.banner_stream_id !== undefined) setKey("banner_stream_id", body.banner_stream_id.toString().trim().slice(0, 60));
      if (body.xtream_host !== undefined) setKey("xtream_host", body.xtream_host.toString().trim().slice(0, 300));
      if (body.xtream_username !== undefined) setKey("xtream_username", body.xtream_username.toString().trim().slice(0, 120));
      if (body.xtream_password !== undefined) setKey("xtream_password", body.xtream_password.toString().trim().slice(0, 120));

      if (body.feature_flags && typeof body.feature_flags === "object") {
        const cleanFlags = {
          watch_together_enabled: body.feature_flags.watch_together_enabled !== false,
          registration_enabled: body.feature_flags.registration_enabled !== false,
          guest_mode_enabled: body.feature_flags.guest_mode_enabled !== false,
          google_signin_enabled: body.feature_flags.google_signin_enabled !== false
        };
        setKey("feature_flags", JSON.stringify(cleanFlags));
      }

      if (updates.length > 0) {
        await env.DB.batch(updates);
        await logAudit(env, auth.user, "CONFIG_UPDATED", "APP_CONFIG", "global", { changedKeys }, request);
      }

      const { map, latestUpdatedAt, latestUpdatedBy } = await loadAppConfigMap(env.DB);
      return jsonResp({
        success: true,
        config: buildStructuredConfig(map, latestUpdatedAt, latestUpdatedBy)
      });
    } catch (e) {
      return jsonResp({ success: false, message: e.message }, 400);
    }
  }

  // ==================== 5. AUDIT LOGS (/api/admin/audit-logs) ====================
  if (path === "/api/admin/audit-logs" && request.method === "GET") {
    const auth = await requireAdmin(request, env, "MODERATOR", helpers);
    if (auth.error) return auth.error;

    const actionFilter = (url.searchParams.get("action") || "").trim().toUpperCase();
    const page = Math.max(1, parseInt(url.searchParams.get("page") || "1", 10) || 1);
    const limit = Math.max(1, Math.min(100, parseInt(url.searchParams.get("limit") || "30", 10) || 30));
    const offset = (page - 1) * limit;

    const whereSql = actionFilter ? "WHERE action = ?" : "";
    const params = actionFilter ? [actionFilter] : [];

    const countRow = await env.DB.prepare(`SELECT COUNT(*) AS cnt FROM audit_logs ${whereSql}`).bind(...params).first();
    const total = Number(countRow?.cnt || 0);

    const rows = await env.DB.prepare(
      `SELECT id, admin_id, admin_email, admin_role, action, target_type, target_id, details_json, ip_address, created_at
       FROM audit_logs ${whereSql}
       ORDER BY created_at DESC LIMIT ? OFFSET ?`
    ).bind(...params, limit, offset).all();

    return jsonResp({
      success: true,
      total,
      page,
      limit,
      totalPages: Math.max(1, Math.ceil(total / limit)),
      logs: (rows.results || []).map(r => ({
        id: r.id,
        adminId: r.admin_id,
        adminEmail: r.admin_email,
        adminRole: r.admin_role,
        action: r.action,
        targetType: r.target_type,
        targetId: r.target_id,
        details: (() => { try { return JSON.parse(r.details_json || "{}"); } catch (_) { return {}; } })(),
        ipAddress: r.ip_address,
        createdAt: r.created_at
      }))
    });
  }

  return null;
}
