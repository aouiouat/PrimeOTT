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

const DEFAULT_TELEGRAM_CHANNEL_URL = "https://t.me/reyzo_official";
const DEFAULT_SUPPORT_URL = "https://t.me/REYZO_Support";
const DEFAULT_SUPPORT_EMAIL = "reyzonsupport@gmail.com";

function maskSensitiveUrl(raw) {
  const s = String(raw || "");
  if (!s) return "";
  return s
    .replace(/([?&](?:password|pass|pwd|token|secret|key|auth)=)[^&\s]+/gi, "$1***")
    .replace(/(https?:\/\/[^:/@\s]+:)[^@\s]+@/gi, "$1***@");
}

// 25-second in-isolate cache for real Cloudflare GraphQL daily usage metrics
let _cfAnalyticsCache = { day: "", at: 0, data: null };

async function fetchCloudflareDailyAnalytics(env, todayIso) {
  const accountId = (env.CF_ACCOUNT_ID || env.CLOUDFLARE_ACCOUNT_ID || "").toString().trim();
  const apiToken = (env.CF_API_TOKEN || env.CLOUDFLARE_API_TOKEN || "").toString().trim();
  if (!accountId || !apiToken) return null;

  const now = Date.now();
  if (_cfAnalyticsCache.day === todayIso && _cfAnalyticsCache.data && (now - _cfAnalyticsCache.at) < 25000) {
    return _cfAnalyticsCache.data;
  }

  try {
    const query = `{
      viewer {
        accounts(filter: { accountTag: "${accountId}" }) {
          workersInvocationsAdaptive(limit: 20, filter: { date: "${todayIso}" }) {
            sum { requests errors subrequests }
          }
          d1AnalyticsAdaptiveGroups(limit: 20, filter: { date: "${todayIso}" }) {
            sum { readQueries writeQueries rowsRead rowsWritten }
          }
        }
      }
    }`;

    const resp = await fetch("https://api.cloudflare.com/client/v4/graphql", {
      method: "POST",
      headers: {
        "Authorization": `Bearer ${apiToken}`,
        "Content-Type": "application/json"
      },
      body: JSON.stringify({ query })
    });
    if (!resp.ok) return _cfAnalyticsCache.day === todayIso ? _cfAnalyticsCache.data : null;

    const json = await resp.json();
    const acct = json?.data?.viewer?.accounts?.[0];
    if (!acct) return _cfAnalyticsCache.day === todayIso ? _cfAnalyticsCache.data : null;

    let workersRequests = 0;
    let workersSubrequests = 0;
    let workersErrors = 0;
    for (const g of (acct.workersInvocationsAdaptive || [])) {
      workersRequests += Number(g?.sum?.requests || 0);
      workersSubrequests += Number(g?.sum?.subrequests || 0);
      workersErrors += Number(g?.sum?.errors || 0);
    }

    let d1ReadQueries = 0;
    let d1WriteQueries = 0;
    let d1RowsRead = 0;
    let d1RowsWritten = 0;
    for (const g of (acct.d1AnalyticsAdaptiveGroups || [])) {
      d1ReadQueries += Number(g?.sum?.readQueries || 0);
      d1WriteQueries += Number(g?.sum?.writeQueries || 0);
      d1RowsRead += Number(g?.sum?.rowsRead || 0);
      d1RowsWritten += Number(g?.sum?.rowsWritten || 0);
    }

    const result = {
      ok: true,
      workersRequests,
      workersSubrequests,
      workersErrors,
      d1ReadQueries,
      d1WriteQueries,
      d1RowsRead,
      d1RowsWritten
    };
    _cfAnalyticsCache = { day: todayIso, at: now, data: result };
    return result;
  } catch (_) {
    return _cfAnalyticsCache.day === todayIso ? _cfAnalyticsCache.data : null;
  }
}

function sanitizeAuditDetails(details) {
  if (!details || typeof details !== "object") return {};
  const SENSITIVE_KEYS = /password|pass|secret|token|xtream_pass|xtream_user|credential|api_key/i;
  const walk = (v, depth = 0) => {
    if (depth > 4 || v === null || v === undefined) return v;
    if (typeof v === "string") return maskSensitiveUrl(v);
    if (Array.isArray(v)) return v.slice(0, 50).map(item => walk(item, depth + 1));
    if (typeof v === "object") {
      const out = {};
      for (const [k, val] of Object.entries(v)) {
        if (SENSITIVE_KEYS.test(k)) {
          out[k] = val ? "***" : "";
        } else {
          out[k] = walk(val, depth + 1);
        }
      }
      return out;
    }
    return v;
  };
  return walk(details, 0);
}

export function parseReleaseHistory(rawJson) {
  try {
    const arr = JSON.parse(rawJson || "[]");
    if (!Array.isArray(arr)) return [];
    return arr
      .filter(x => x && typeof x === "object" && (x.latest_version_name || x.update_url))
      .slice(0, 5);
  } catch (_) {
    return [];
  }
}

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

export const SECTION_MAINTENANCE_KEYS = [
  "live_tv",
  "movies",
  "series",
  "watch_together",
  "ai_assistant"
];

export function defaultSectionMaintenance() {
  const out = {};
  for (const k of SECTION_MAINTENANCE_KEYS) {
    out[k] = { enabled: false, message: "" };
  }
  return out;
}

export function sanitizeSectionMaintenance(raw) {
  const base = defaultSectionMaintenance();
  if (!raw || typeof raw !== "object") return base;
  for (const k of SECTION_MAINTENANCE_KEYS) {
    const entry = raw[k];
    if (entry && typeof entry === "object") {
      base[k] = {
        enabled: !!entry.enabled,
        message: (entry.message || "").toString().trim().slice(0, 400)
      };
    } else if (typeof entry === "boolean") {
      base[k] = { enabled: entry, message: "" };
    }
  }
  return base;
}

export function parseSectionMaintenance(rawJson) {
  if (!rawJson) return defaultSectionMaintenance();
  try {
    return sanitizeSectionMaintenance(JSON.parse(rawJson));
  } catch (_) {
    return defaultSectionMaintenance();
  }
}

export function buildStructuredConfig(cfgMap, updatedAt = 0, updatedBy = "", maskSecrets = false) {
  let featureFlags = { ...DEFAULT_FEATURE_FLAGS };
  if (cfgMap.feature_flags) {
    try {
      const parsed = JSON.parse(cfgMap.feature_flags);
      if (parsed && typeof parsed === "object") {
        featureFlags = { ...DEFAULT_FEATURE_FLAGS, ...parsed };
      }
    } catch (_) {}
  }

  const sectionMaintenance = parseSectionMaintenance(cfgMap.section_maintenance);

  const hasXtreamPass = !!(cfgMap.xtream_password && cfgMap.xtream_password.length > 0);
  const hasXtreamUser = !!(cfgMap.xtream_username && cfgMap.xtream_username.length > 0);
  const announcementEnabled = cfgMap.announcement_enabled !== undefined
    ? cfgMap.announcement_enabled === "true"
    : !!(cfgMap.announcement_text || cfgMap.announcement_text_en || cfgMap.announcement_text_fr);

  return {
    maintenance_mode: cfgMap.maintenance_mode === "true",
    maintenance_message: cfgMap.maintenance_message || DEFAULT_TEXTS.maintenance.ar,
    maintenance_message_en: cfgMap.maintenance_message_en || DEFAULT_TEXTS.maintenance.en,
    maintenance_message_fr: cfgMap.maintenance_message_fr || DEFAULT_TEXTS.maintenance.fr,
    section_maintenance: sectionMaintenance,
    min_version_code: Math.max(1, parseInt(cfgMap.min_version_code || "1", 10) || 1),
    latest_version_name: cfgMap.latest_version_name || "3.5.0",
    force_update: cfgMap.force_update === "true",
    update_url: cfgMap.update_url || "https://github.com/makhloufadel2002-dotcom/PrimeOTT/releases/latest",
    full_apk_sha256: (cfgMap.full_apk_sha256 || "").trim().toLowerCase(),
    full_apk_size_bytes: Math.max(0, parseInt(cfgMap.full_apk_size_bytes || "0", 10) || 0),
    patch_url: (cfgMap.patch_url || "").trim(),
    patch_from_version_code: Math.max(0, parseInt(cfgMap.patch_from_version_code || "0", 10) || 0),
    patch_sha256: (cfgMap.patch_sha256 || "").trim().toLowerCase(),
    patch_base_sha256: (cfgMap.patch_base_sha256 || "").trim().toLowerCase(),
    patch_size_bytes: Math.max(0, parseInt(cfgMap.patch_size_bytes || "0", 10) || 0),
    update_message: cfgMap.update_message || DEFAULT_TEXTS.update.ar,
    update_message_en: cfgMap.update_message_en || DEFAULT_TEXTS.update.en,
    update_message_fr: cfgMap.update_message_fr || DEFAULT_TEXTS.update.fr,
    changelog_ar: cfgMap.changelog_ar || "",
    changelog_en: cfgMap.changelog_en || "",
    changelog_fr: cfgMap.changelog_fr || "",
    release_history: parseReleaseHistory(cfgMap.release_history_json),
    announcement_enabled: announcementEnabled,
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
    xtream_username: maskSecrets ? "" : (cfgMap.xtream_username || ""),
    xtream_password: maskSecrets ? "" : (cfgMap.xtream_password || ""),
    has_xtream_credentials: hasXtreamUser || hasXtreamPass,
    telegram_channel_url: cfgMap.telegram_channel_url || DEFAULT_TELEGRAM_CHANNEL_URL,
    support_url: cfgMap.support_url || DEFAULT_SUPPORT_URL,
    support_email: cfgMap.support_email || DEFAULT_SUPPORT_EMAIL,
    catalog_version: String(cfgMap.catalog_version || "1"),
    ai_enabled: cfgMap.ai_enabled !== "false",
    ai_daily_limit: Math.max(1, Math.min(200, parseInt(cfgMap.ai_daily_limit || "20", 10) || 20)),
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

  const changelog = lang === "en"
    ? (cfg.changelog_en || cfg.changelog_ar || "")
    : lang === "fr"
      ? (cfg.changelog_fr || cfg.changelog_ar || "")
      : (cfg.changelog_ar || "");

  const rawAnnText = lang === "en"
    ? (cfg.announcement_text_en || cfg.announcement_text || "")
    : lang === "fr"
      ? (cfg.announcement_text_fr || cfg.announcement_text || "")
      : (cfg.announcement_text || "");
  const annText = cfg.announcement_enabled ? rawAnnText : "";
  const sectionMaintenance = sanitizeSectionMaintenance(cfg.section_maintenance);

  return {
    maintenance: {
      enabled: !!cfg.maintenance_mode,
      message: maintMsg,
      messages: {
        ar: cfg.maintenance_message || DEFAULT_TEXTS.maintenance.ar,
        en: cfg.maintenance_message_en || DEFAULT_TEXTS.maintenance.en,
        fr: cfg.maintenance_message_fr || DEFAULT_TEXTS.maintenance.fr
      },
      sections: sectionMaintenance
    },
    section_maintenance: sectionMaintenance,
    update: {
      force: !!cfg.force_update,
      min_version_code: cfg.min_version_code,
      latest_version_name: cfg.latest_version_name,
      url: cfg.update_url,
      full_apk_url: cfg.update_url,
      full_apk_sha256: cfg.full_apk_sha256 || "",
      full_apk_size_bytes: Number(cfg.full_apk_size_bytes || 0),
      patch_url: cfg.patch_url || "",
      patch_from_version_code: Number(cfg.patch_from_version_code || 0),
      patch_sha256: cfg.patch_sha256 || "",
      patch_base_sha256: cfg.patch_base_sha256 || "",
      patch_size_bytes: Number(cfg.patch_size_bytes || 0),
      message: updMsg,
      messages: {
        ar: cfg.update_message || DEFAULT_TEXTS.update.ar,
        en: cfg.update_message_en || DEFAULT_TEXTS.update.en,
        fr: cfg.update_message_fr || DEFAULT_TEXTS.update.fr
      },
      changelog,
      changelogs: {
        ar: cfg.changelog_ar || "",
        en: cfg.changelog_en || "",
        fr: cfg.changelog_fr || ""
      }
    },
    announcement_enabled: !!cfg.announcement_enabled,
    announcement_text: annText,
    announcements: {
      ar: cfg.announcement_enabled ? (cfg.announcement_text || "") : "",
      en: cfg.announcement_enabled ? (cfg.announcement_text_en || "") : "",
      fr: cfg.announcement_enabled ? (cfg.announcement_text_fr || "") : ""
    },
    telegram_channel_url: cfg.telegram_channel_url || DEFAULT_TELEGRAM_CHANNEL_URL,
    support_url: cfg.support_url || DEFAULT_SUPPORT_URL,
    support_email: cfg.support_email || DEFAULT_SUPPORT_EMAIL,
    catalog_version: String(cfg.catalog_version || "1"),
    ai_enabled: cfg.ai_enabled !== false,
    ai_daily_limit: Number(cfg.ai_daily_limit || 20),
    feature_flags: cfg.feature_flags,
    updated_at: cfg.updated_at || 0
  };
}

export async function logAudit(env, adminUser, action, targetType, targetId, details, request) {
  try {
    const ip = request ? (request.headers.get("CF-Connecting-IP") || request.headers.get("X-Forwarded-For") || "") : "";
    const safeDetails = sanitizeAuditDetails(details || {});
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
      JSON.stringify(safeDetails),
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
 * Public GET /api/app/config served 100% natively from reyzo-api D1 app_config.
 * Zero dependency on legacy panel workers.
 */
export async function handlePublicAppConfig(request, env, helpers) {
  const { jsonResp } = helpers;
  const url = new URL(request.url);
  const lang = (url.searchParams.get("lang") || "ar").toLowerCase().slice(0, 2);
  const { map, latestUpdatedAt, latestUpdatedBy } = await loadAppConfigMap(env.DB);
  const cfg = buildStructuredConfig(map, latestUpdatedAt, latestUpdatedBy, false);
  const localized = resolveLocalizedConfig(cfg, lang);

  return jsonResp({
    status: "success",
    source: "reyzo-api-d1",
    lang,
    server: {
      host: cfg.xtream_host || "",
      username: cfg.xtream_username || "",
      password: cfg.xtream_password || ""
    },
    ad_url: cfg.ad_url || "https://www.google.com",
    telegram_channel_url: localized.telegram_channel_url,
    support_url: localized.support_url,
    support_email: localized.support_email,
    remote_config: {
      ads_enabled: cfg.ads_enabled,
      ad_seconds: cfg.ad_seconds,
      banner_badge: cfg.banner_badge,
      banner_title: cfg.banner_title,
      banner_stream_id: cfg.banner_stream_id
    },
    maintenance: localized.maintenance,
    section_maintenance: localized.section_maintenance,
    update: localized.update,
    announcement_enabled: localized.announcement_enabled,
    announcement_text: localized.announcement_text,
    announcements: localized.announcements,
    catalog_version: localized.catalog_version,
    ai_enabled: localized.ai_enabled,
    ai_daily_limit: localized.ai_daily_limit,
    feature_flags: localized.feature_flags,
    matches: [],
    updated_at: cfg.updated_at
  });
}

/**
 * Public GET /api/update dedicated endpoint returning full + delta patch metadata.
 */
export async function handlePublicUpdateCheck(request, env, helpers) {
  const { jsonResp } = helpers;
  const url = new URL(request.url);
  const lang = (url.searchParams.get("lang") || "ar").toLowerCase().slice(0, 2);
  const { map, latestUpdatedAt, latestUpdatedBy } = await loadAppConfigMap(env.DB);
  const cfg = buildStructuredConfig(map, latestUpdatedAt, latestUpdatedBy, false);
  const localized = resolveLocalizedConfig(cfg, lang);
  return jsonResp({
    status: "success",
    source: "reyzo-api-d1",
    lang,
    update: localized.update,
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
    const twoWeeksAgo = now - 14 * 24 * 3600 * 1000;

    const [userCounts, dailySignupsRes, tableCountsRes, configData, auditRes] = await Promise.all([
      env.DB.prepare(`
        SELECT
          COUNT(*) AS total,
          SUM(CASE WHEN is_banned = 1 THEN 1 ELSE 0 END) AS banned,
          SUM(CASE WHEN role IN ('ADMIN', 'SUPER_ADMIN') THEN 1 ELSE 0 END) AS admins,
          SUM(CASE WHEN role = 'MODERATOR' THEN 1 ELSE 0 END) AS moderators,
          SUM(CASE WHEN created_at >= ? THEN 1 ELSE 0 END) AS new24h,
          SUM(CASE WHEN created_at >= ? THEN 1 ELSE 0 END) AS new7d,
          SUM(CASE WHEN last_login_at >= ? THEN 1 ELSE 0 END) AS active24h,
          SUM(CASE WHEN LENGTH(COALESCE(google_sub, '')) > 0 AND has_password = 1 THEN 1 ELSE 0 END) AS authBoth,
          SUM(CASE WHEN LENGTH(COALESCE(google_sub, '')) > 0 AND has_password = 0 THEN 1 ELSE 0 END) AS authGoogleOnly,
          SUM(CASE WHEN LENGTH(COALESCE(google_sub, '')) = 0 THEN 1 ELSE 0 END) AS authPasswordOnly
        FROM users
      `).bind(dayAgo, weekAgo, dayAgo).first(),
      env.DB.prepare(`SELECT created_at FROM users WHERE created_at >= ? ORDER BY created_at ASC`).bind(twoWeeksAgo).all(),
      env.DB.prepare(`
        SELECT
          (SELECT COUNT(*) FROM live_categories) AS categories,
          (SELECT COUNT(*) FROM live_channels) AS channels,
          (SELECT COUNT(*) FROM live_channels WHERE is_broken = 1) AS brokenChannels,
          (SELECT COUNT(*) FROM notifications) AS notifications,
          (SELECT COUNT(*) FROM audit_logs) AS auditLogs
      `).first().catch(() => ({ categories: 0, channels: 0, brokenChannels: 0, notifications: 0, auditLogs: 0 })),
      loadAppConfigMap(env.DB),
      env.DB.prepare(
        "SELECT id, admin_email, admin_role, action, target_type, target_id, details_json, ip_address, created_at FROM audit_logs ORDER BY created_at DESC LIMIT 8"
      ).all()
    ]);

    // Build 14-day signup time series
    const dayMap = new Map();
    for (let i = 13; i >= 0; i--) {
      const d = new Date(now - i * 86400000);
      const iso = d.toISOString().slice(0, 10);
      dayMap.set(iso, { date: iso, label: iso.slice(5), count: 0 });
    }
    for (const row of (dailySignupsRes.results || [])) {
      const ts = Number(row.created_at || 0);
      if (ts > 0) {
        const iso = new Date(ts).toISOString().slice(0, 10);
        if (dayMap.has(iso)) dayMap.get(iso).count += 1;
      }
    }
    const usersByDay = Array.from(dayMap.values());

    const todayIso = new Date().toISOString().slice(0, 10);
    let presenceStats = { onlineCount: 0, onlineUsers: [] };
    let roomsStats = { activeCount: 0, totalViewers: 0, rooms: [] };
    let usageCounters = { day: todayIso, workersRequests: 0, d1ApproxQueries: 0 };
    let d1MetricRow = null;
    let cfGraphql = null;

    const parallelOps = [];
    if (env.ROOM_HUB) {
      parallelOps.push(
        (async () => {
          try {
            const pStub = env.ROOM_HUB.get(env.ROOM_HUB.idFromName("__PRESENCE_HUB__"));
            const [pResp, uResp] = await Promise.all([
              pStub.fetch("https://internal/internal/presence/stats"),
              pStub.fetch("https://internal/internal/usage/stats")
            ]);
            if (pResp.ok) presenceStats = await pResp.json();
            if (uResp.ok) usageCounters = await uResp.json();
          } catch (_) {}
        })(),
        (async () => {
          try {
            const rStub = env.ROOM_HUB.get(env.ROOM_HUB.idFromName("__ROOMS_REGISTRY__"));
            const rResp = await rStub.fetch("https://internal/internal/rooms/stats");
            if (rResp.ok) roomsStats = await rResp.json();
          } catch (_) {}
        })()
      );
    }

    // Read persistent D1 daily usage table (safe even before first write)
    parallelOps.push(
      (async () => {
        try {
          d1MetricRow = await env.DB.prepare(
            "SELECT day, workers_requests, d1_queries FROM daily_usage_metrics WHERE day = ?"
          ).bind(todayIso).first();
        } catch (_) {}
      })()
    );

    // Fetch real Cloudflare daily analytics via GraphQL API if secrets are configured (cached 25s)
    parallelOps.push(
      (async () => {
        cfGraphql = await fetchCloudflareDailyAnalytics(env, todayIso);
      })()
    );

    await Promise.all(parallelOps);

    const activeRoomsList = Array.isArray(roomsStats.rooms) ? roomsStats.rooms : [];
    const liveRoomsCount = activeRoomsList.filter(rm => (rm.content_type || "").toUpperCase() === "LIVE").length;
    const vodRoomsCount = activeRoomsList.length - liveRoomsCount;

    // Cloudflare free-tier daily quota limits (100k Workers req/day, 100k KV reads/day, 5M D1 rows read/day, 100k D1 rows written/day)
    const workersLimit = 100000;
    const kvLimit = 100000;
    const d1ReadsLimit = 5000000;
    const d1WritesLimit = 100000;
    const totalDbRows = Number(userCounts?.total || 0) + Number(tableCountsRes?.channels || 0) + Number(tableCountsRes?.categories || 0) + Number(tableCountsRes?.notifications || 0) + Number(tableCountsRes?.auditLogs || 0);

    const persistedWorkers = Math.max(
      Number(usageCounters.workersRequests || 0),
      Number(d1MetricRow?.workers_requests || 0)
    );
    const persistedD1Queries = Math.max(
      Number(usageCounters.d1ApproxQueries || 0),
      Number(d1MetricRow?.d1_queries || 0)
    );

    const hasCfAnalytics = !!(cfGraphql && cfGraphql.ok);
    const workersUsed = Math.max(
      hasCfAnalytics ? Number(cfGraphql.workersRequests || 0) : 0,
      persistedWorkers
    );
    const workersSubrequests = hasCfAnalytics ? Number(cfGraphql.workersSubrequests || 0) : 0;
    const workersErrors = hasCfAnalytics ? Number(cfGraphql.workersErrors || 0) : 0;

    const fallbackEstReads = persistedD1Queries * Math.max(8, Math.min(80, Math.ceil(totalDbRows / 10)));
    const fallbackEstWrites = Math.max(persistedD1Queries > 0 ? 1 : 0, Math.round(persistedD1Queries * 0.15));

    const d1RowsRead = hasCfAnalytics
      ? Math.max(Number(cfGraphql.d1RowsRead || 0), fallbackEstReads)
      : fallbackEstReads;
    const d1RowsWritten = hasCfAnalytics
      ? Math.max(Number(cfGraphql.d1RowsWritten || 0), fallbackEstWrites)
      : fallbackEstWrites;
    const d1ReadQueries = hasCfAnalytics
      ? Math.max(Number(cfGraphql.d1ReadQueries || 0), persistedD1Queries)
      : persistedD1Queries;
    const d1WriteQueries = hasCfAnalytics ? Number(cfGraphql.d1WriteQueries || 0) : 0;

    const roundPct = (used, limit) => {
      if (!used || used <= 0) return 0;
      const raw = (used / limit) * 100;
      if (raw < 0.01) return 0.01;
      return Math.min(100, Math.round(raw * 100) / 100);
    };

    const workersPct = roundPct(workersUsed, workersLimit);
    const kvPct = 0; // 100% Zero-KV architecture!
    const d1ReadPct = roundPct(d1RowsRead, d1ReadsLimit);
    const d1WritePct = roundPct(d1RowsWritten, d1WritesLimit);
    const maxPct = Math.max(workersPct, kvPct, d1ReadPct, d1WritePct);

    const cfg = buildStructuredConfig(configData.map, configData.latestUpdatedAt, configData.latestUpdatedBy, true);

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
        liveCount: liveRoomsCount,
        vodCount: vodRoomsCount,
        rooms: activeRoomsList
      },
      content: {
        categories: Number(tableCountsRes?.categories || 0),
        channels: Number(tableCountsRes?.channels || 0),
        brokenChannels: Number(tableCountsRes?.brokenChannels || 0),
        notifications: Number(tableCountsRes?.notifications || 0)
      },
      charts: {
        usersByDay,
        authBreakdown: {
          googleOnly: Number(userCounts?.authGoogleOnly || 0),
          passwordOnly: Number(userCounts?.authPasswordOnly || 0),
          both: Number(userCounts?.authBoth || 0)
        },
        roomTypes: {
          live: liveRoomsCount,
          vod: vodRoomsCount
        }
      },
      usage: {
        day: todayIso,
        source: hasCfAnalytics ? "cloudflare-graphql" : "d1-persistent",
        zeroKv: true,
        alert70: maxPct >= 70,
        maxPct,
        workers: {
          used: workersUsed,
          limit: workersLimit,
          pct: workersPct,
          subrequests: workersSubrequests,
          errors: workersErrors
        },
        kv: { used: 0, limit: kvLimit, pct: 0 },
        d1: {
          totalRows: totalDbRows,
          estReads: d1RowsRead,
          rowsRead: d1RowsRead,
          readQueries: d1ReadQueries,
          readsLimit: d1ReadsLimit,
          readsPct: d1ReadPct,
          estWrites: d1RowsWritten,
          rowsWritten: d1RowsWritten,
          writeQueries: d1WriteQueries,
          writesLimit: d1WritesLimit,
          writesPct: d1WritePct
        }
      },
      config: {
        maintenanceMode: cfg.maintenance_mode,
        forceUpdate: cfg.force_update,
        minVersionCode: cfg.min_version_code,
        latestVersionName: cfg.latest_version_name,
        updateUrl: cfg.update_url,
        adsEnabled: cfg.ads_enabled,
        announcementEnabled: cfg.announcement_enabled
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
  if (path === "/api/admin/users/export" && request.method === "GET") {
    const auth = await requireAdmin(request, env, "ADMIN", helpers);
    if (auth.error) return auth.error;

    const rows = await env.DB.prepare(
      `SELECT id, email, username, full_name, role, is_banned, ban_reason, banned_at,
              has_password, google_sub, avatar, photo_uri,
              CASE WHEN LENGTH(avatar_b64) > 0 THEN 1 ELSE 0 END AS has_avatar_b64,
              app_lang, created_at, updated_at, last_login_at
       FROM users
       ORDER BY created_at DESC
       LIMIT 2000`
    ).all();

    await logAudit(env, auth.user, "USERS_EXPORTED", "USER", "bulk", { count: (rows.results || []).length }, request);
    return jsonResp({
      success: true,
      exportedAt: Date.now(),
      count: (rows.results || []).length,
      users: (rows.results || []).map(toAdminUserSummary)
    });
  }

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
      const [friendsCount, userAudits] = await Promise.all([
        env.DB.prepare("SELECT COUNT(*) AS cnt FROM friendships WHERE user_key = ?").bind(target.username).first(),
        env.DB.prepare(
          "SELECT id, admin_email, admin_role, action, details_json, created_at FROM audit_logs WHERE target_type = 'USER' AND target_id = ? ORDER BY created_at DESC LIMIT 10"
        ).bind(String(target.id)).all()
      ]);

      return jsonResp({
        success: true,
        user: {
          ...toAdminUserSummary(target),
          avatarBase64: target.avatar_b64 || "",
          friendsCount: Number(friendsCount?.cnt || 0),
          recentAuditLogs: (userAudits.results || []).map(r => ({
            id: r.id,
            adminEmail: r.admin_email,
            adminRole: r.admin_role,
            action: r.action,
            details: (() => { try { return JSON.parse(r.details_json || "{}"); } catch (_) { return {}; } })(),
            createdAt: r.created_at
          }))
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
      config: buildStructuredConfig(map, latestUpdatedAt, latestUpdatedBy, true)
    });
  }

  if (path === "/api/admin/config" && request.method === "PUT") {
    const auth = await requireAdmin(request, env, "ADMIN", helpers);
    if (auth.error) return auth.error;

    try {
      const body = await request.json();
      const now = Date.now();
      const actor = auth.user.email;
      const existingData = await loadAppConfigMap(env.DB);
      const existingMap = existingData.map || {};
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
      if (body.section_maintenance && typeof body.section_maintenance === "object") {
        const cleanSections = sanitizeSectionMaintenance(body.section_maintenance);
        setKey("section_maintenance", JSON.stringify(cleanSections));
      }
      if (body.min_version_code !== undefined) setKey("min_version_code", Math.max(1, parseInt(body.min_version_code, 10) || 1));
      if (body.latest_version_name !== undefined) setKey("latest_version_name", body.latest_version_name.toString().trim().slice(0, 40));
      if (body.force_update !== undefined) setKey("force_update", body.force_update ? "true" : "false");
      if (body.update_url !== undefined) setKey("update_url", body.update_url.toString().trim().slice(0, 500));
      if (body.full_apk_sha256 !== undefined) setKey("full_apk_sha256", body.full_apk_sha256.toString().trim().toLowerCase().slice(0, 128));
      if (body.full_apk_size_bytes !== undefined) setKey("full_apk_size_bytes", Math.max(0, parseInt(body.full_apk_size_bytes, 10) || 0));
      if (body.patch_url !== undefined) setKey("patch_url", body.patch_url.toString().trim().slice(0, 500));
      if (body.patch_from_version_code !== undefined) setKey("patch_from_version_code", Math.max(0, parseInt(body.patch_from_version_code, 10) || 0));
      if (body.patch_sha256 !== undefined) setKey("patch_sha256", body.patch_sha256.toString().trim().toLowerCase().slice(0, 128));
      if (body.patch_base_sha256 !== undefined) setKey("patch_base_sha256", body.patch_base_sha256.toString().trim().toLowerCase().slice(0, 128));
      if (body.patch_size_bytes !== undefined) setKey("patch_size_bytes", Math.max(0, parseInt(body.patch_size_bytes, 10) || 0));
      if (body.update_message !== undefined) setKey("update_message", body.update_message.toString().trim().slice(0, 500));
      if (body.update_message_en !== undefined) setKey("update_message_en", body.update_message_en.toString().trim().slice(0, 500));
      if (body.update_message_fr !== undefined) setKey("update_message_fr", body.update_message_fr.toString().trim().slice(0, 500));
      if (body.changelog_ar !== undefined) setKey("changelog_ar", body.changelog_ar.toString().trim().slice(0, 1000));
      if (body.changelog_en !== undefined) setKey("changelog_en", body.changelog_en.toString().trim().slice(0, 1000));
      if (body.changelog_fr !== undefined) setKey("changelog_fr", body.changelog_fr.toString().trim().slice(0, 1000));
      if (body.announcement_enabled !== undefined) setKey("announcement_enabled", body.announcement_enabled ? "true" : "false");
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
      // Only update Xtream credentials if explicitly submitted (never wipe on masked GET roundtrip)
      if (body.clear_xtream_credentials === true) {
        setKey("xtream_username", "");
        setKey("xtream_password", "");
      } else {
        if (body.xtream_username && body.xtream_username.toString().trim()) {
          setKey("xtream_username", body.xtream_username.toString().trim().slice(0, 120));
        }
        if (body.xtream_password && body.xtream_password.toString().trim()) {
          setKey("xtream_password", body.xtream_password.toString().trim().slice(0, 120));
        }
      }
      if (body.telegram_channel_url !== undefined) setKey("telegram_channel_url", body.telegram_channel_url.toString().trim().slice(0, 500));
      if (body.support_url !== undefined) setKey("support_url", body.support_url.toString().trim().slice(0, 500));
      if (body.support_email !== undefined) setKey("support_email", body.support_email.toString().trim().slice(0, 160));
      if (body.ai_enabled !== undefined) setKey("ai_enabled", body.ai_enabled ? "true" : "false");
      if (body.ai_daily_limit !== undefined) setKey("ai_daily_limit", Math.max(1, Math.min(200, parseInt(body.ai_daily_limit, 10) || 20)));

      if (body.feature_flags && typeof body.feature_flags === "object") {
        const cleanFlags = {
          watch_together_enabled: body.feature_flags.watch_together_enabled !== false,
          registration_enabled: body.feature_flags.registration_enabled !== false,
          guest_mode_enabled: body.feature_flags.guest_mode_enabled !== false,
          google_signin_enabled: body.feature_flags.google_signin_enabled !== false
        };
        setKey("feature_flags", JSON.stringify(cleanFlags));
      }

      // Bump catalog_version whenever section maintenance, global maintenance, or flags change so apps apply instantly
      if (body.section_maintenance !== undefined || body.maintenance_mode !== undefined || body.feature_flags !== undefined) {
        setKey("catalog_version", String(now));
      }

      // Auto-record Release History (last 5 unique releases) whenever version/URL/patch changes
      const nextVer = (body.latest_version_name !== undefined ? body.latest_version_name.toString().trim() : (existingMap.latest_version_name || "")).slice(0, 40);
      const nextCode = body.min_version_code !== undefined ? Math.max(1, parseInt(body.min_version_code, 10) || 1) : (parseInt(existingMap.min_version_code || "1", 10) || 1);
      const nextUrl = (body.update_url !== undefined ? body.update_url.toString().trim() : (existingMap.update_url || "")).slice(0, 500);
      const releaseTouched = body.latest_version_name !== undefined || body.update_url !== undefined || body.min_version_code !== undefined || body.changelog_ar !== undefined || body.patch_url !== undefined;
      if (releaseTouched && nextVer && nextUrl) {
        const hist = parseReleaseHistory(existingMap.release_history_json);
        const entry = {
          id: "rel_" + now,
          latest_version_name: nextVer,
          min_version_code: nextCode,
          update_url: nextUrl,
          full_apk_sha256: (body.full_apk_sha256 !== undefined ? body.full_apk_sha256.toString().trim().toLowerCase() : (existingMap.full_apk_sha256 || "")).slice(0, 128),
          full_apk_size_bytes: body.full_apk_size_bytes !== undefined ? Math.max(0, parseInt(body.full_apk_size_bytes, 10) || 0) : (parseInt(existingMap.full_apk_size_bytes || "0", 10) || 0),
          patch_url: (body.patch_url !== undefined ? body.patch_url.toString().trim() : (existingMap.patch_url || "")).slice(0, 500),
          patch_from_version_code: body.patch_from_version_code !== undefined ? Math.max(0, parseInt(body.patch_from_version_code, 10) || 0) : (parseInt(existingMap.patch_from_version_code || "0", 10) || 0),
          patch_sha256: (body.patch_sha256 !== undefined ? body.patch_sha256.toString().trim().toLowerCase() : (existingMap.patch_sha256 || "")).slice(0, 128),
          patch_base_sha256: (body.patch_base_sha256 !== undefined ? body.patch_base_sha256.toString().trim().toLowerCase() : (existingMap.patch_base_sha256 || "")).slice(0, 128),
          patch_size_bytes: body.patch_size_bytes !== undefined ? Math.max(0, parseInt(body.patch_size_bytes, 10) || 0) : (parseInt(existingMap.patch_size_bytes || "0", 10) || 0),
          changelog_ar: (body.changelog_ar !== undefined ? body.changelog_ar.toString().trim() : (existingMap.changelog_ar || "")).slice(0, 1000),
          changelog_en: (body.changelog_en !== undefined ? body.changelog_en.toString().trim() : (existingMap.changelog_en || "")).slice(0, 1000),
          changelog_fr: (body.changelog_fr !== undefined ? body.changelog_fr.toString().trim() : (existingMap.changelog_fr || "")).slice(0, 1000),
          saved_at: now,
          saved_by: actor
        };
        const deduped = [entry, ...hist.filter(h => !(h.latest_version_name === nextVer && Number(h.min_version_code) === nextCode))].slice(0, 5);
        setKey("release_history_json", JSON.stringify(deduped));
      }

      if (updates.length > 0) {
        await env.DB.batch(updates);
        const safeChangedKeys = changedKeys.filter(k => k !== "release_history_json");
        await logAudit(env, auth.user, "CONFIG_UPDATED", "APP_CONFIG", "global", {
          changedKeys: safeChangedKeys,
          maintenance_mode: body.maintenance_mode,
          section_maintenance_updated: body.section_maintenance !== undefined,
          force_update: body.force_update,
          latest_version_name: body.latest_version_name
        }, request);
      }

      const { map, latestUpdatedAt, latestUpdatedBy } = await loadAppConfigMap(env.DB);
      return jsonResp({
        success: true,
        config: buildStructuredConfig(map, latestUpdatedAt, latestUpdatedBy, true)
      });
    } catch (e) {
      return jsonResp({ success: false, message: e.message }, 400);
    }
  }

  // ==================== 4b. RELEASE HISTORY ROLLBACK (/api/admin/releases/rollback) ====================
  if (path === "/api/admin/releases/rollback" && request.method === "POST") {
    const auth = await requireAdmin(request, env, "ADMIN", helpers);
    if (auth.error) return auth.error;
    try {
      const body = await request.json();
      const releaseId = (body.releaseId || "").toString().trim();
      const existingData = await loadAppConfigMap(env.DB);
      const hist = parseReleaseHistory(existingData.map.release_history_json);
      const target = hist.find(h => h.id === releaseId) || (Number.isInteger(body.index) ? hist[body.index] : null);
      if (!target) {
        return jsonResp({ success: false, message: "الإصدار غير موجود في السجل" }, 404);
      }

      const now = Date.now();
      const actor = auth.user.email;
      const setStmt = (k, v) => env.DB.prepare(
        `INSERT INTO app_config (key, value, updated_at, updated_by)
         VALUES (?, ?, ?, ?)
         ON CONFLICT(key) DO UPDATE SET value = excluded.value, updated_at = excluded.updated_at, updated_by = excluded.updated_by`
      ).bind(k, String(v), now, actor);

      await env.DB.batch([
        setStmt("latest_version_name", target.latest_version_name),
        setStmt("min_version_code", target.min_version_code || 1),
        setStmt("update_url", target.update_url),
        setStmt("full_apk_sha256", target.full_apk_sha256 || ""),
        setStmt("full_apk_size_bytes", target.full_apk_size_bytes || 0),
        setStmt("patch_url", target.patch_url || ""),
        setStmt("patch_from_version_code", target.patch_from_version_code || 0),
        setStmt("patch_sha256", target.patch_sha256 || ""),
        setStmt("patch_base_sha256", target.patch_base_sha256 || ""),
        setStmt("patch_size_bytes", target.patch_size_bytes || 0),
        setStmt("changelog_ar", target.changelog_ar || ""),
        setStmt("changelog_en", target.changelog_en || ""),
        setStmt("changelog_fr", target.changelog_fr || "")
      ]);

      await logAudit(env, auth.user, "RELEASE_ROLLBACK", "APP_CONFIG", target.latest_version_name, {
        latest_version_name: target.latest_version_name,
        min_version_code: target.min_version_code,
        update_url: target.update_url
      }, request);

      const { map, latestUpdatedAt, latestUpdatedBy } = await loadAppConfigMap(env.DB);
      return jsonResp({
        success: true,
        rolledBackTo: target,
        config: buildStructuredConfig(map, latestUpdatedAt, latestUpdatedBy, true)
      });
    } catch (e) {
      return jsonResp({ success: false, message: e.message }, 400);
    }
  }

  // ==================== 4c. ADMIN TOOLS: GITHUB LATEST RELEASE & URL/STREAM TESTER ====================
  if (path === "/api/admin/tools/latest-github-release" && request.method === "GET") {
    const auth = await requireAdmin(request, env, "MODERATOR", helpers);
    if (auth.error) return auth.error;
    try {
      const repo = "makhloufadel2002-dotcom/PrimeOTT";
      const webHeaders = {
        "User-Agent": "Mozilla/5.0 (compatible; REYZO-Admin/3.5)",
        "Accept": "text/html,application/xhtml+xml,application/xml;q=0.9,*/*;q=0.8"
      };

      let tag = "";
      let versionName = "";
      let apkUrl = "";
      let fullApkSha256 = "";
      let fullApkSizeBytes = 0;
      let patchUrl = "";
      let patchFromVersionCode = 0;
      let patchSha256 = "";
      let patchBaseSha256 = "";
      let patchSizeBytes = 0;
      let suggestedVersionCode = null;
      let publishedAt = "";
      let notes = "";
      let htmlUrl = `https://github.com/${repo}/releases/latest`;
      let source = "github-web";

      // 1) Primary (Zero API rate-limit): resolve latest tag via GitHub /releases/latest 302 redirect
      try {
        const redir = await fetch(`https://github.com/${repo}/releases/latest`, {
          method: "HEAD",
          redirect: "manual",
          headers: webHeaders
        });
        const loc = redir.headers.get("location") || "";
        const m = loc.match(/\/releases\/tag\/([^/?#]+)/i);
        if (m && m[1]) {
          tag = decodeURIComponent(m[1].trim());
          htmlUrl = `https://github.com/${repo}/releases/tag/${tag}`;
        }
      } catch (_) {}

      // 2) Secondary fallback: Releases Atom feed (also immune to api.github.com IP rate-limits)
      let atomXml = "";
      try {
        const atomResp = await fetch(`https://github.com/${repo}/releases.atom`, { headers: webHeaders });
        if (atomResp.ok) {
          atomXml = await atomResp.text();
          if (!tag) {
            const linkM = atomXml.match(/<entry>[\s\S]*?href="https:\/\/github\.com\/[^"]+\/releases\/tag\/([^"]+)"/i);
            if (linkM && linkM[1]) {
              tag = decodeURIComponent(linkM[1].trim());
              htmlUrl = `https://github.com/${repo}/releases/tag/${tag}`;
              source = "github-atom";
            }
          }
          const firstEntry = atomXml.match(/<entry>([\s\S]*?)<\/entry>/i)?.[1] || "";
          const pubM = firstEntry.match(/<updated>([^<]+)<\/updated>/i);
          if (pubM && pubM[1]) publishedAt = pubM[1].trim();
          const contentM = firstEntry.match(/<content[^>]*>([\s\S]*?)<\/content>/i);
          if (contentM && contentM[1]) {
            notes = contentM[1]
              .replace(/&lt;/g, "<").replace(/&gt;/g, ">").replace(/&amp;/g, "&").replace(/&quot;/g, '"')
              .replace(/<[^>]+>/g, " ").replace(/\s+/g, " ").trim().slice(0, 1600);
          }
        }
      } catch (_) {}

      // 3) If tag resolved, fetch update-manifest.json + expanded_assets + build.gradle.kts in parallel
      if (tag) {
        versionName = tag.replace(/^v/i, "");
        const [manifestRes, assetsRes, gradleRes] = await Promise.allSettled([
          fetch(`https://github.com/${repo}/releases/download/${encodeURIComponent(tag)}/update-manifest.json`, {
            headers: { "User-Agent": "REYZO-Admin/3.5", "Accept": "application/json" },
            redirect: "follow"
          }),
          fetch(`https://github.com/${repo}/releases/expanded_assets/${encodeURIComponent(tag)}`, { headers: webHeaders }),
          fetch(`https://raw.githubusercontent.com/${repo}/${encodeURIComponent(tag)}/app/build.gradle.kts`, { headers: webHeaders })
        ]);

        if (manifestRes.status === "fulfilled" && manifestRes.value.ok) {
          try {
            const mf = await manifestRes.value.json();
            if (mf && typeof mf === "object") {
              if (mf.version_name) versionName = String(mf.version_name).trim();
              if (mf.version_code) suggestedVersionCode = parseInt(mf.version_code, 10) || suggestedVersionCode;
              if (mf.full_apk_url) apkUrl = String(mf.full_apk_url).trim();
              if (mf.full_apk_sha256) fullApkSha256 = String(mf.full_apk_sha256).trim().toLowerCase();
              if (mf.full_apk_size_bytes) fullApkSizeBytes = parseInt(mf.full_apk_size_bytes, 10) || 0;
              if (mf.patch_url) patchUrl = String(mf.patch_url).trim();
              if (mf.patch_from_version_code) patchFromVersionCode = parseInt(mf.patch_from_version_code, 10) || 0;
              if (mf.patch_sha256) patchSha256 = String(mf.patch_sha256).trim().toLowerCase();
              if (mf.patch_base_sha256) patchBaseSha256 = String(mf.patch_base_sha256).trim().toLowerCase();
              if (mf.patch_size_bytes) patchSizeBytes = parseInt(mf.patch_size_bytes, 10) || 0;
              source = "github-manifest";
            }
          } catch (_) {}
        }

        if (assetsRes.status === "fulfilled" && assetsRes.value.ok) {
          const assetsHtml = await assetsRes.value.text();
          if (!apkUrl) {
            const apkMatch = assetsHtml.match(/href="(\/[^"]+\/releases\/download\/[^"]+\.apk)"/i);
            if (apkMatch && apkMatch[1]) {
              apkUrl = `https://github.com${apkMatch[1]}`;
            }
          }
          if (!patchUrl) {
            const patchMatch = assetsHtml.match(/href="(\/[^"]+\/releases\/download\/[^"]+\.patch)"/i);
            if (patchMatch && patchMatch[1]) {
              patchUrl = `https://github.com${patchMatch[1]}`;
            }
          }
        }

        if (gradleRes.status === "fulfilled" && gradleRes.value.ok) {
          const gradleTxt = await gradleRes.value.text();
          const vcM = gradleTxt.match(/versionCode\s*=\s*(\d+)/);
          const vnM = gradleTxt.match(/versionName\s*=\s*"([^"]+)"/);
          if (!suggestedVersionCode && vcM && vcM[1]) suggestedVersionCode = parseInt(vcM[1], 10);
          if (vnM && vnM[1]) versionName = vnM[1].trim();
        }

        if (!suggestedVersionCode && notes) {
          const vcNotes = notes.match(/versionCode\s*[:=]?\s*(\d+)/i);
          if (vcNotes && vcNotes[1]) suggestedVersionCode = parseInt(vcNotes[1], 10);
        }

        // Parse SHA-256 & patch hints from release notes if manifest wasn't present
        if (notes) {
          if (!fullApkSha256) {
            const mFull = notes.match(/(?:full_apk_sha256|SHA-256)\s*[:=]?\s*([a-f0-9]{64})/i);
            if (mFull && mFull[1]) fullApkSha256 = mFull[1].toLowerCase();
          }
          if (!patchSha256) {
            const mPatch = notes.match(/patch_sha256\s*[:=]?\s*([a-f0-9]{64})/i);
            if (mPatch && mPatch[1]) patchSha256 = mPatch[1].toLowerCase();
          }
          if (!patchBaseSha256) {
            const mBase = notes.match(/(?:patch_base_sha256|base_sha256)\s*[:=]?\s*([a-f0-9]{64})/i);
            if (mBase && mBase[1]) patchBaseSha256 = mBase[1].toLowerCase();
          }
        }
        if (patchUrl && !patchFromVersionCode) {
          const mFrom = patchUrl.match(/from-(\d+)-to-(\d+)\.patch/i);
          if (mFrom && mFrom[1]) patchFromVersionCode = parseInt(mFrom[1], 10) || 0;
        }

        if (!apkUrl) {
          apkUrl = `https://github.com/${repo}/releases/download/${tag}/REYZO-${tag}.apk`;
        }
      }

      // 4) Last-resort fallback to api.github.com (with optional GITHUB_TOKEN if configured)
      if (!tag) {
        const apiHeaders = {
          "User-Agent": "REYZO-Admin/3.5",
          "Accept": "application/vnd.github+json"
        };
        if (env.GITHUB_TOKEN) apiHeaders["Authorization"] = `Bearer ${env.GITHUB_TOKEN}`;
        const r = await fetch(`https://api.github.com/repos/${repo}/releases/latest`, { headers: apiHeaders });
        if (!r.ok) {
          return jsonResp({ success: false, message: `GitHub API HTTP ${r.status}` }, 502);
        }
        const rel = await r.json();
        tag = String(rel.tag_name || "").trim();
        versionName = tag.replace(/^v/i, "");
        if (Array.isArray(rel.assets)) {
          const apkAsset = rel.assets.find(a => (a.name || "").toLowerCase().endsWith(".apk"));
          if (apkAsset && apkAsset.browser_download_url) {
            apkUrl = apkAsset.browser_download_url;
            fullApkSizeBytes = Number(apkAsset.size || 0);
          }
          const patchAsset = rel.assets.find(a => (a.name || "").toLowerCase().endsWith(".patch"));
          if (patchAsset && patchAsset.browser_download_url) {
            patchUrl = patchAsset.browser_download_url;
            patchSizeBytes = Number(patchAsset.size || 0);
            const mFrom = patchAsset.name.match(/from-(\d+)-to-(\d+)\.patch/i);
            if (mFrom && mFrom[1]) patchFromVersionCode = parseInt(mFrom[1], 10) || 0;
          }
        }
        if (!apkUrl && tag) {
          const bodyText = String(rel.body || "");
          const directMatch = bodyText.match(/https:\/\/github\.com\/[^\s)]+\.apk/i);
          apkUrl = directMatch ? directMatch[0] : `https://github.com/${repo}/raw/${tag}/REYZO-${tag}.apk`;
        }
        const vcMatch = String(rel.body || "").match(/versionCode\s*[:=]?\s*(\d+)/i);
        suggestedVersionCode = vcMatch ? parseInt(vcMatch[1], 10) : null;
        publishedAt = rel.published_at || "";
        htmlUrl = rel.html_url || htmlUrl;
        notes = String(rel.body || "").slice(0, 1600);
        source = "github-api";
      }

      if (!tag) {
        return jsonResp({ success: false, message: "تعذّر العثور على أي إصدار منشور في GitHub" }, 502);
      }

      return jsonResp({
        success: true,
        tag,
        versionName,
        apkUrl,
        fullApkSha256,
        fullApkSizeBytes,
        patchUrl,
        patchFromVersionCode,
        patchSha256,
        patchBaseSha256,
        patchSizeBytes,
        suggestedVersionCode,
        publishedAt,
        htmlUrl,
        notes,
        source
      });
    } catch (e) {
      return jsonResp({ success: false, message: e.message }, 502);
    }
  }

  if (path === "/api/admin/tools/test-url" && request.method === "POST") {
    const auth = await requireAdmin(request, env, "MODERATOR", helpers);
    if (auth.error) return auth.error;
    try {
      const body = await request.json();
      const targetUrl = (body.url || "").toString().trim();
      if (!targetUrl.startsWith("http://") && !targetUrl.startsWith("https://")) {
        return jsonResp({ success: false, ok: false, message: "رابط غير صالح (يجب أن يبدأ بـ http:// أو https://)" }, 400);
      }
      const started = Date.now();
      const controller = new AbortController();
      const timer = setTimeout(() => controller.abort(), 8500);
      let resp;
      try {
        resp = await fetch(targetUrl, {
          method: "HEAD",
          redirect: "follow",
          signal: controller.signal,
          headers: { "User-Agent": "REYZO-Admin/3.3" }
        });
        // Some HLS or CDN servers reject HEAD with 405/403/501 — retry lightweight GET with Range
        if (!resp.ok && (resp.status === 405 || resp.status === 403 || resp.status === 501)) {
          resp = await fetch(targetUrl, {
            method: "GET",
            redirect: "follow",
            signal: controller.signal,
            headers: { "User-Agent": "IPTVSmartersPlayer", "Range": "bytes=0-1023" }
          });
        }
      } finally {
        clearTimeout(timer);
      }
      const latencyMs = Date.now() - started;
      const contentLength = parseInt(resp.headers.get("content-length") || "0", 10) || 0;
      const contentType = resp.headers.get("content-type") || "";
      return jsonResp({
        success: true,
        ok: resp.ok || resp.status === 206,
        status: resp.status,
        statusText: resp.statusText || "",
        latencyMs,
        contentType,
        contentLength,
        sizeMB: contentLength > 0 ? Math.round((contentLength / (1024 * 1024)) * 100) / 100 : null,
        finalUrl: maskSensitiveUrl(resp.url || targetUrl)
      });
    } catch (e) {
      return jsonResp({
        success: true,
        ok: false,
        status: 0,
        statusText: e.name === "AbortError" ? "TIMEOUT" : (e.message || "NETWORK_ERROR"),
        latencyMs: 8500
      });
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
        details: (() => { try { return sanitizeAuditDetails(JSON.parse(r.details_json || "{}")); } catch (_) { return {}; } })(),
        ipAddress: r.ip_address,
        createdAt: r.created_at
      }))
    });
  }

  return null;
}
