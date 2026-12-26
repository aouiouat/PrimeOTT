/**
 * REYZO Unified Cloud Core (reyzo-api)
 * Stack: Cloudflare Workers + D1 (SQLite) + Durable Objects (SQLite-backed Free Tier) + Brevo Email
 * Zero-KV architecture:
 *  - Users (PBKDF2-SHA256 hashed passwords + HS256 JWT + Google ID Token verification) -> D1
 *  - Friends, Requests, Room Invites, Compressed Avatars (<=45KB), Email OTP Resets -> D1
 *  - Live Online Presence (__PRESENCE_HUB__ DO in-memory) -> ZERO D1/KV writes per heartbeat!
 *  - Watch Together Rooms (__ROOMS_REGISTRY__ DO) + Zero-lag Binary Audio/Sync WS (room:<CODE> DO)
 */

import {
  ensureSuperAdminIfOwner,
  getSuperAdminEmail,
  bannedResponse,
  loadAppConfigMap,
  buildStructuredConfig,
  resolveLocalizedConfig,
  handlePublicAppConfig,
  handlePublicUpdateCheck,
  handleAdminRoutes
} from "./admin.js";
import {
  handlePublicContentRoutes,
  handleAdminContentRoutes
} from "./content.js";
import {
  fetchUnreadNotificationsForUser,
  handlePublicNotificationRoutes,
  handleAdminOperationsRoutes
} from "./operations.js";
import { handleAiRoutes } from "./ai.js";
import { REYZO_LOGO_PNG_B64 } from "./logo.js";

const CORS_HEADERS = {
  "Access-Control-Allow-Origin": "*",
  "Access-Control-Allow-Methods": "GET, POST, PUT, PATCH, DELETE, OPTIONS",
  "Access-Control-Allow-Headers": "Content-Type, Authorization, X-User-Email, X-User-Id"
};

function jsonResp(obj, status = 200) {
  return new Response(JSON.stringify(obj), {
    status,
    headers: {
      ...CORS_HEADERS,
      "Content-Type": "application/json; charset=utf-8",
      "Cache-Control": "no-store, no-cache, must-revalidate"
    }
  });
}

function cleanKey(raw) {
  return (raw || "").toString().replace(/^@/, "").toLowerCase().trim();
}

function cleanEmail(raw) {
  return (raw || "").toString().toLowerCase().trim();
}

function genRoomCode() {
  const chars = "ABCDEFGHJKLMNPQRSTUVWXYZ23456789";
  const bytes = new Uint8Array(6);
  crypto.getRandomValues(bytes);
  let out = "";
  for (let i = 0; i < 6; i++) out += chars[bytes[i] % chars.length];
  return out;
}

function escapeHtml(str) {
  return (str || "").toString()
    .replace(/&/g, "&amp;")
    .replace(/</g, "&lt;")
    .replace(/>/g, "&gt;")
    .replace(/"/g, "&quot;")
    .replace(/'/g, "&#39;");
}

// ==================== CRYPTO: PBKDF2-SHA256 + SHA-256 + HS256 JWT ====================
function bytesToHex(buf) {
  return Array.from(new Uint8Array(buf), b => b.toString(16).padStart(2, "0")).join("");
}

function hexToBytes(hex) {
  const arr = new Uint8Array(hex.length / 2);
  for (let i = 0; i < arr.length; i++) {
    arr[i] = parseInt(hex.slice(i * 2, i * 2 + 2), 16);
  }
  return arr;
}

function timingSafeEqual(a, b) {
  if (typeof a !== "string" || typeof b !== "string" || a.length !== b.length) return false;
  let diff = 0;
  for (let i = 0; i < a.length; i++) diff |= a.charCodeAt(i) ^ b.charCodeAt(i);
  return diff === 0;
}

async function sha256Hex(text) {
  const data = new TextEncoder().encode(text);
  const digest = await crypto.subtle.digest("SHA-256", data);
  return bytesToHex(digest);
}

async function hashPassword(password) {
  const salt = new Uint8Array(16);
  crypto.getRandomValues(salt);
  const keyMat = await crypto.subtle.importKey(
    "raw",
    new TextEncoder().encode(password),
    "PBKDF2",
    false,
    ["deriveBits"]
  );
  const derived = await crypto.subtle.deriveBits(
    { name: "PBKDF2", salt, iterations: 100000, hash: "SHA-256" },
    keyMat,
    256
  );
  return `pbkdf2$${bytesToHex(salt)}$${bytesToHex(derived)}`;
}

async function verifyPassword(password, storedHash) {
  if (!storedHash || !storedHash.startsWith("pbkdf2$")) return false;
  const parts = storedHash.split("$");
  if (parts.length !== 3) return false;
  const salt = hexToBytes(parts[1]);
  const expectedHex = parts[2];
  const keyMat = await crypto.subtle.importKey(
    "raw",
    new TextEncoder().encode(password),
    "PBKDF2",
    false,
    ["deriveBits"]
  );
  const derived = await crypto.subtle.deriveBits(
    { name: "PBKDF2", salt, iterations: 100000, hash: "SHA-256" },
    keyMat,
    256
  );
  return timingSafeEqual(bytesToHex(derived), expectedHex);
}

function base64UrlEncode(input) {
  const bytes = typeof input === "string" ? new TextEncoder().encode(input) : new Uint8Array(input);
  let bin = "";
  for (let i = 0; i < bytes.length; i++) bin += String.fromCharCode(bytes[i]);
  return btoa(bin).replace(/\+/g, "-").replace(/\//g, "_").replace(/=+$/, "");
}

function base64UrlDecodeToString(str) {
  const padded = str.replace(/-/g, "+").replace(/_/g, "/") + "===".slice((str.length + 3) % 4);
  const bin = atob(padded);
  const bytes = new Uint8Array(bin.length);
  for (let i = 0; i < bin.length; i++) bytes[i] = bin.charCodeAt(i);
  return new TextDecoder().decode(bytes);
}

async function signJwt(payload, secret) {
  if (!secret) return "";
  const header = base64UrlEncode(JSON.stringify({ alg: "HS256", typ: "JWT" }));
  const nowSec = Math.floor(Date.now() / 1000);
  const body = base64UrlEncode(JSON.stringify({
    ...payload,
    iat: nowSec,
    exp: nowSec + 30 * 24 * 3600 // 30 days
  }));
  const signingInput = `${header}.${body}`;
  const key = await crypto.subtle.importKey(
    "raw",
    new TextEncoder().encode(secret),
    { name: "HMAC", hash: "SHA-256" },
    false,
    ["sign"]
  );
  const sig = await crypto.subtle.sign("HMAC", key, new TextEncoder().encode(signingInput));
  return `${signingInput}.${base64UrlEncode(sig)}`;
}

async function verifyJwt(token, secret) {
  if (!token || !secret) return null;
  const parts = token.split(".");
  if (parts.length !== 3) return null;
  try {
    const signingInput = `${parts[0]}.${parts[1]}`;
    const key = await crypto.subtle.importKey(
      "raw",
      new TextEncoder().encode(secret),
      { name: "HMAC", hash: "SHA-256" },
      false,
      ["sign"]
    );
    const expectedSig = base64UrlEncode(
      await crypto.subtle.sign("HMAC", key, new TextEncoder().encode(signingInput))
    );
    if (!timingSafeEqual(expectedSig, parts[2])) return null;
    const payload = JSON.parse(base64UrlDecodeToString(parts[1]));
    if (payload.exp && payload.exp < Math.floor(Date.now() / 1000)) return null;
    return payload;
  } catch (_) {
    return null;
  }
}

async function extractAuthClaims(request, env) {
  const auth = request.headers.get("Authorization") || "";
  if (!auth.startsWith("Bearer ")) return null;
  const token = auth.slice(7).trim();
  return verifyJwt(token, env.JWT_SECRET);
}

function toSafeUser(row) {
  if (!row) return null;
  return {
    id: row.id,
    email: row.email,
    username: row.username,
    fullName: row.full_name || row.username,
    role: row.role || "USER",
    isBanned: !!row.is_banned,
    banReason: row.ban_reason || "",
    hasPassword: !!row.has_password,
    avatar: row.avatar || "👑",
    photoUri: row.photo_uri || "",
    prefQualityIdx: row.pref_quality_idx ?? 0,
    notifEnabled: !!row.notif_enabled,
    voiceClear: !!row.voice_clear,
    autoAudio: !!row.auto_audio,
    appLang: row.app_lang || "ar",
    createdAt: row.created_at || 0,
    lastLoginAt: row.last_login_at || 0,
    updatedAt: row.updated_at || Date.now()
  };
}

async function sendEmail(env, toEmail, toName, subject, htmlContent, opts = {}) {
  const fromEmail = (env.EMAIL_FROM || "reyzonsupport@gmail.com").trim();
  // Security / transactional emails MUST NOT include List-Unsubscribe or List-Unsubscribe-Post headers
  const safeHeaders = {};
  if (opts && opts.headers && typeof opts.headers === "object") {
    for (const [k, v] of Object.entries(opts.headers)) {
      const lk = k.toLowerCase();
      if (lk === "list-unsubscribe" || lk === "list-unsubscribe-post") continue;
      safeHeaders[k] = v;
    }
  }

  if (env.BREVO_API_KEY) {
    const payload = {
      sender: { name: "REYZO", email: fromEmail },
      replyTo: { name: "REYZO", email: fromEmail },
      to: [{ email: toEmail, name: toName || toEmail }],
      subject,
      htmlContent,
      tags: ["transactional", "security"]
    };
    if (Object.keys(safeHeaders).length > 0) {
      payload.headers = safeHeaders;
    }
    const r = await fetch("https://api.brevo.com/v3/smtp/email", {
      method: "POST",
      headers: {
        "api-key": env.BREVO_API_KEY,
        "Content-Type": "application/json",
        "Accept": "application/json"
      },
      body: JSON.stringify(payload)
    });
    if (r.ok) return { ok: true };
    const errText = await r.text().catch(() => "");
    return { ok: false, error: errText.slice(0, 150) };
  }
  if (env.RESEND_API_KEY) {
    const payload = {
      from: `REYZO <${fromEmail || "onboarding@resend.dev"}>`,
      to: [toEmail],
      subject,
      html: htmlContent
    };
    if (Object.keys(safeHeaders).length > 0) {
      payload.headers = safeHeaders;
    }
    const r = await fetch("https://api.resend.com/emails", {
      method: "POST",
      headers: { "Authorization": "Bearer " + env.RESEND_API_KEY, "Content-Type": "application/json" },
      body: JSON.stringify(payload)
    });
    if (r.ok) return { ok: true };
    const errText = await r.text().catch(() => "");
    return { ok: false, error: errText.slice(0, 150) };
  }
  return { ok: false, error: "EMAIL_NOT_CONFIGURED" };
}

function normalizeEmailLang(rawLang) {
  const c = (rawLang || "ar").toString().trim().toLowerCase().slice(0, 2);
  return c === "fr" || c === "en" ? c : "ar";
}

function buildPasswordResetEmail({ lang, displayName, otpCode, resetLink, logoUrl, supportUrl, supportEmail }) {
  const l = normalizeEmailLang(lang);
  const safeName = escapeHtml(displayName || "REYZO");
  const safeSupportUrl = escapeHtml(supportUrl || "https://t.me/REYZO_Support");
  const tgHandle = (supportUrl || "").includes("t.me/")
    ? "@" + (supportUrl.split("t.me/")[1] || "REYZO_Support").split(/[/?#]/)[0]
    : "@REYZO_Support";
  const safeEmail = escapeHtml(supportEmail || "reyzonsupport@gmail.com");

  const copy = l === "fr" ? {
    dir: "ltr",
    align: "left",
    subject: "REYZO — Code de réinitialisation du mot de passe",
    title: "Réinitialisation du mot de passe",
    greeting: `Bonjour <b>${safeName}</b>,`,
    intro: "Utilisez le code de vérification ci-dessous dans l'application REYZO pour choisir un nouveau mot de passe :",
    expiry: "Ce code est valable pendant 10 minutes uniquement.",
    cta: "Ouvrir la page de réinitialisation",
    ignore: "Si vous n'êtes pas à l'origine de cette demande, vous pouvez ignorer cet e-mail en toute sécurité.",
    helpLabel: "Besoin d'aide ? Contactez notre support :"
  } : l === "en" ? {
    dir: "ltr",
    align: "left",
    subject: "REYZO — Password Reset Verification Code",
    title: "Password Reset",
    greeting: `Hello <b>${safeName}</b>,`,
    intro: "Use the verification code below inside the REYZO app to set a new password:",
    expiry: "This code expires in 10 minutes.",
    cta: "Open Password Reset Page",
    ignore: "If you did not request a password reset, you can safely ignore this email.",
    helpLabel: "Need help? Contact our support team:"
  } : {
    dir: "rtl",
    align: "right",
    subject: "REYZO — رمز التحقق لاستعادة كلمة المرور",
    title: "استعادة كلمة المرور",
    greeting: `مرحباً <b>${safeName}</b>،`,
    intro: "استخدم رمز التحقق التالي داخل تطبيق REYZO لإكمال تعيين كلمة مرور جديدة:",
    expiry: "الرمز صالح لمدة 10 دقائق فقط.",
    cta: "فتح صفحة استعادة كلمة المرور",
    ignore: "إذا لم تطلب تغيير كلمة المرور، يمكنك تجاهل هذه الرسالة بأمان.",
    helpLabel: "هل تحتاج مساعدة؟ تواصل مع فريق الدعم:"
  };

  const html = `<!doctype html>
<html lang="${l}" dir="${copy.dir}">
<head><meta charset="utf-8"><meta name="viewport" content="width=device-width,initial-scale=1"></head>
<body style="margin:0;padding:24px 12px;background:#070A12;font-family:-apple-system,BlinkMacSystemFont,'Segoe UI',Roboto,Arial,sans-serif;color:#FFFFFF;">
  <div style="max-width:480px;margin:0 auto;background:#0E1320;border:1px solid #1E293B;border-radius:20px;padding:30px 26px;direction:${copy.dir};text-align:${copy.align};">
    <div style="text-align:center;margin-bottom:20px;">
      <img src="${escapeHtml(logoUrl)}" width="78" height="78" alt="REYZO" style="display:block;margin:0 auto 12px;border-radius:18px;border:1px solid #262F45;" />
      <h2 style="margin:0;color:#FFFFFF;font-size:20px;font-weight:800;letter-spacing:0.3px;">${copy.title}</h2>
    </div>
    <p style="margin:0 0 10px;color:#E2E8F0;font-size:15px;line-height:1.6;">${copy.greeting}</p>
    <p style="margin:0 0 18px;color:#CBD5E1;font-size:14px;line-height:1.6;">${copy.intro}</p>
    <div style="background:#080B14;border:1.5px solid #E50914;border-radius:14px;padding:18px 12px;text-align:center;margin:18px 0;">
      <span style="font-size:34px;letter-spacing:9px;font-weight:800;color:#FFFFFF;font-family:'Courier New',monospace;">${escapeHtml(otpCode)}</span>
    </div>
    <p style="margin:0 0 18px;text-align:center;color:#94A3B8;font-size:12.5px;">${copy.expiry}</p>
    <div style="text-align:center;margin:20px 0;">
      <a href="${escapeHtml(resetLink)}" style="display:inline-block;background:#E50914;color:#FFFFFF;text-decoration:none;padding:12px 24px;border-radius:12px;font-size:14px;font-weight:700;">${copy.cta}</a>
    </div>
    <p style="margin:18px 0 0;color:#64748B;font-size:12px;line-height:1.6;">${copy.ignore}</p>
    <hr style="border:none;border-top:1px solid #1E293B;margin:22px 0 16px;" />
    <div style="text-align:center;color:#94A3B8;font-size:12px;line-height:1.8;">
      <div>${copy.helpLabel}</div>
      <div style="margin-top:4px;">
        <a href="${safeSupportUrl}" style="color:#38BDF8;text-decoration:none;font-weight:700;">Telegram: ${escapeHtml(tgHandle)}</a>
        &nbsp;•&nbsp;
        <a href="mailto:${safeEmail}" style="color:#60A5FA;text-decoration:none;font-weight:700;">${safeEmail}</a>
      </div>
    </div>
  </div>
</body>
</html>`;

  return { subject: copy.subject, html, lang: l };
}

// ==================== D1 HELPERS ====================
async function findUserByIdentifier(db, identifier) {
  const key = cleanKey(identifier);
  if (!key) return null;
  return await db.prepare(
    "SELECT * FROM users WHERE email = ? OR username = ? LIMIT 1"
  ).bind(key, key).first();
}

async function getAvatarFromD1(db, handleOrName) {
  const k = cleanKey(handleOrName);
  if (!k || !db) return "";
  try {
    const row = await db.prepare(
      "SELECT avatar_b64 FROM users WHERE username = ? OR email = ? LIMIT 1"
    ).bind(k, k).first();
    return (row && row.avatar_b64) || "";
  } catch (_) {
    return "";
  }
}

async function verifyGoogleIdToken(idToken, expectedClientId) {
  if (!idToken || idToken.split(".").length !== 3) return null;
  try {
    const resp = await fetch("https://oauth2.googleapis.com/tokeninfo?id_token=" + encodeURIComponent(idToken));
    if (!resp.ok) return null;
    const info = await resp.json();
    if (!info || !info.email) return null;
    if (info.email_verified !== "true" && info.email_verified !== true) return null;
    if (expectedClientId && info.aud !== expectedClientId) return null;
    return {
      sub: info.sub || "",
      email: cleanEmail(info.email),
      name: (info.name || "").toString().trim(),
      picture: (info.picture || "").toString().trim()
    };
  } catch (_) {
    return null;
  }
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

// ==================== DURABLE OBJECT: RoomHubDO ====================
// Serves 3 clean responsibilities without burning ANY KV writes:
//  1) __PRESENCE_HUB__    : Pure in-memory online presence map (ZERO disk/KV writes!)
//  2) __ROOMS_REGISTRY__  : Strongly-consistent active Watch Rooms registry
//  3) room:<CODE>         : Zero-lag binary voice & real-time sync WebSocket hub
export class RoomHubDO {
  constructor(state, env) {
    this.state = state;
    this.env = env;
    this.sessions = new Map();     // WebSocket -> { userId, userName, roomId }
    this.roomCode = "";
    this.rooms = null;             // Lazy-loaded Map<code, roomObj> for __ROOMS_REGISTRY__
    this.presenceMap = new Map();  // Pure in-memory Map<username, presenceObj> for __PRESENCE_HUB__
    this.usageDay = "";            // UTC YYYY-MM-DD for persistent zero-KV usage tracker
    this.usageCounters = { workersRequests: 0, d1ApproxQueries: 0, wsMessages: 0 };
    this.usageLoaded = false;
  }

  async ensureUsageDay() {
    const today = new Date().toISOString().slice(0, 10);
    if (!this.usageLoaded || this.usageDay !== today) {
      this.usageLoaded = true;
      this.usageDay = today;
      try {
        const saved = await this.state.storage.get("usage:" + today);
        if (saved && typeof saved === "object") {
          this.usageCounters = {
            workersRequests: Number(saved.workersRequests || 0),
            d1ApproxQueries: Number(saved.d1ApproxQueries || 0),
            wsMessages: Number(saved.wsMessages || 0)
          };
          return;
        }
      } catch (_) {}
      this.usageCounters = { workersRequests: 0, d1ApproxQueries: 0, wsMessages: 0 };
    }
  }

  async ensureRoomsLoaded() {
    if (this.rooms !== null) return;
    this.rooms = new Map();
    try {
      const saved = await this.state.storage.list({ prefix: "room:" });
      for (const [, val] of saved.entries()) {
        if (val && val.room_code) this.rooms.set(val.room_code, val);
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

  async resolveAvatar(handle, name) {
    if (!this.env.DB) return "";
    const k1 = cleanKey(handle);
    if (k1) {
      const a1 = await getAvatarFromD1(this.env.DB, k1);
      if (a1) return a1;
    }
    const k2 = cleanKey(name);
    if (k2 && k2 !== k1) {
      const a2 = await getAvatarFromD1(this.env.DB, k2);
      if (a2) return a2;
    }
    return "";
  }

  async fetch(request) {
    const url = new URL(request.url);
    const path = url.pathname;
    const upgradeHeader = request.headers.get("Upgrade");

    // ---- Mode 0: Persistent Zero-KV Daily Usage Tracker (__PRESENCE_HUB__) ----
    if (path === "/internal/usage/add" && request.method === "POST") {
      await this.ensureUsageDay();
      try {
        const b = await request.json();
        this.usageCounters.workersRequests += Math.max(0, Number(b.workersRequests || 0));
        this.usageCounters.d1ApproxQueries += Math.max(0, Number(b.d1ApproxQueries || 0));
        this.usageCounters.wsMessages += Math.max(0, Number(b.wsMessages || 0));
        await this.state.storage.put("usage:" + this.usageDay, this.usageCounters);
      } catch (_) {}
      return jsonResp({ success: true });
    }

    if (path === "/internal/usage/stats" && request.method === "GET") {
      await this.ensureUsageDay();
      return jsonResp({
        success: true,
        day: this.usageDay,
        ...this.usageCounters
      });
    }

    // ---- Mode 1: In-Memory Presence Hub (__PRESENCE_HUB__) ----
    if (path === "/internal/presence/heartbeat" && request.method === "POST") {
      try {
        const body = await request.json();
        const uKey = cleanKey(body.username);
        if (!uKey) return jsonResp({ success: false }, 400);
        const now = Date.now();
        this.presenceMap.set(uKey, {
          username: uKey,
          displayName: (body.displayName || uKey).toString().trim(),
          email: cleanEmail(body.email),
          lastSeenAt: now,
          activeRoomCode: (body.activeRoomCode || "").toString().toUpperCase().trim(),
          activeRoomTitle: (body.activeRoomTitle || "").toString().trim()
        });
        // Periodically prune stale entries (> 3 min)
        if (this.presenceMap.size > 150) {
          for (const [k, v] of this.presenceMap.entries()) {
            if (now - (v.lastSeenAt || 0) > 180000) this.presenceMap.delete(k);
          }
        }
        return jsonResp({ success: true });
      } catch (e) {
        return jsonResp({ success: false, message: e.message }, 400);
      }
    }

    if (path === "/internal/presence/offline" && request.method === "POST") {
      try {
        const body = await request.json();
        const uKey = cleanKey(body.username);
        if (uKey) this.presenceMap.delete(uKey);
        return jsonResp({ success: true });
      } catch (e) {
        return jsonResp({ success: false }, 400);
      }
    }

    if (path === "/internal/presence/batch" && request.method === "POST") {
      try {
        const body = await request.json();
        const users = Array.isArray(body.users) ? body.users : [];
        const now = Date.now();
        const result = {};
        for (const u of users) {
          const k = cleanKey(u);
          const p = this.presenceMap.get(k);
          if (p && (now - (p.lastSeenAt || 0)) < 180000) {
            result[k] = {
              ...p,
              isOnline: (now - (p.lastSeenAt || 0)) < 22000
            };
          }
        }
        return jsonResp({ success: true, presence: result });
      } catch (e) {
        return jsonResp({ success: false, presence: {} }, 400);
      }
    }

    if (path === "/internal/presence/stats" && request.method === "GET") {
      const now = Date.now();
      const onlineUsers = [];
      for (const [k, v] of this.presenceMap.entries()) {
        const age = now - (v.lastSeenAt || 0);
        if (age > 180000) {
          this.presenceMap.delete(k);
          continue;
        }
        if (age < 22000) {
          onlineUsers.push({
            username: v.username,
            displayName: v.displayName || v.username,
            email: v.email || "",
            activeRoomCode: v.activeRoomCode || "",
            activeRoomTitle: v.activeRoomTitle || "",
            lastSeenAt: v.lastSeenAt || now
          });
        }
      }
      onlineUsers.sort((a, b) => (b.lastSeenAt || 0) - (a.lastSeenAt || 0));
      return jsonResp({
        success: true,
        onlineCount: onlineUsers.length,
        onlineUsers
      });
    }

    // ---- Mode 2: Strongly-Consistent Watch Rooms Registry (__ROOMS_REGISTRY__) ----
    if (path === "/internal/delete-room") {
      const code = (url.searchParams.get("code") || "").toUpperCase().trim();
      await this.removeRoom(code);
      return jsonResp({ status: "success", deleted: code });
    }

    if (path === "/internal/remove-participant" && request.method === "POST") {
      await this.ensureRoomsLoaded();
      try {
        const b = await request.json();
        const code = (b.code || "").toUpperCase().trim();
        const targetId = (b.userId || "").toString().trim();
        const targetName = (b.userName || "").toString().trim().toLowerCase();
        const r = this.rooms.get(code);
        if (r && Array.isArray(r.participants)) {
          r.participants = r.participants.filter(p => {
            if (targetId && p.user_id === targetId) return false;
            if (targetName && (p.user_name || "").toLowerCase() === targetName) return false;
            return true;
          });
          await this.putRoom(r);
        }
      } catch (_) {}
      return jsonResp({ success: true });
    }

    if (path === "/internal/rooms/stats" && request.method === "GET") {
      await this.ensureRoomsLoaded();
      const now = Date.now();
      const activeRooms = [];
      const toDelete = [];
      let totalViewers = 0;

      for (const [code, r] of this.rooms.entries()) {
        const parts = (r.participants || []).filter(p => (now - (p.last_seen || 0)) < 180000);
        if (parts.length === 0 || (now - (r.last_active_at || r.created_at || 0)) > 180000) {
          toDelete.push(code);
          continue;
        }
        totalViewers += parts.length;
        activeRooms.push({
          room_code: r.room_code,
          room_name: r.room_name,
          host_name: r.host_name,
          host_handle: r.host_handle || "",
          content_type: r.content_type || "VOD",
          content_title: r.content_title || "بث مشترك",
          is_private: !!r.is_private,
          participant_count: parts.length,
          participants: parts.map(p => ({
            user_id: p.user_id || "",
            user_name: p.user_name || "مشاهد",
            user_handle: p.user_handle || "",
            is_host: !!(p.is_host || p.user_id === r.host_id),
            last_seen: p.last_seen || 0
          })),
          created_at: r.created_at || 0,
          last_active_at: r.last_active_at || 0
        });
      }
      for (const code of toDelete) await this.removeRoom(code);
      activeRooms.sort((a, b) => (b.participant_count || 0) - (a.participant_count || 0));
      return jsonResp({
        success: true,
        activeCount: activeRooms.length,
        totalViewers,
        rooms: activeRooms
      });
    }

    if (path === "/internal/room-meta") {
      await this.ensureRoomsLoaded();
      const code = (url.searchParams.get("code") || "").toUpperCase().trim();
      const r = this.rooms.get(code);
      if (!r) return jsonResp({ found: false }, 404);
      const now = Date.now();
      const parts = (r.participants || []).filter(p => (now - (p.last_seen || 0)) < 180000);
      if (parts.length === 0) {
        await this.removeRoom(code);
        return jsonResp({ found: false }, 404);
      }
      const hostAvatar = await this.resolveAvatar(r.host_handle, r.host_name);
      return jsonResp({
        found: true,
        room_code: r.room_code,
        room_name: r.room_name,
        host_name: r.host_name,
        host_handle: r.host_handle || "",
        host_avatar: hostAvatar,
        content_title: r.content_title || "مشاهدة جماعية",
        content_poster: r.content_poster || "",
        participant_count: parts.length,
        is_private: !!r.is_private
      });
    }

    if (path.startsWith("/api/watch/")) {
      return this.handleWatchApi(request, path, url.origin);
    }

    // ---- Mode 3: Per-Room WebSocket Hub (room:<CODE>) ----
    if (path === "/internal/ws/peers" && request.method === "GET") {
      const peers = [];
      for (const [, info] of this.sessions.entries()) {
        peers.push({ userId: info.userId, userName: info.userName, roomId: info.roomId });
      }
      return jsonResp({ success: true, count: peers.length, peers });
    }

    if (path === "/internal/ws/broadcast" && request.method === "POST") {
      let text = "";
      let senderName = "REYZO Admin";
      try {
        const b = await request.json();
        text = (b.text || "").toString().trim().slice(0, 500);
        if (b.senderName) senderName = b.senderName.toString().trim().slice(0, 60);
      } catch (_) {}
      if (!text) return jsonResp({ success: false, message: "text required" }, 400);
      const payload = JSON.stringify({
        type: "ADMIN_BROADCAST",
        senderId: "SYSTEM_ADMIN",
        senderName,
        sentAt: Date.now(),
        data: { text, msgId: "ADM_" + Date.now() }
      });
      let delivered = 0;
      for (const [peer] of this.sessions.entries()) {
        try { peer.send(payload); delivered++; } catch (_) { this.sessions.delete(peer); }
      }
      return jsonResp({ success: true, delivered });
    }

    if (path === "/internal/ws/mute-all" && request.method === "POST") {
      const payload = JSON.stringify({
        type: "MUTE_ALL",
        senderId: "SYSTEM_ADMIN",
        senderName: "REYZO Admin",
        sentAt: Date.now(),
        data: { byAdmin: true }
      });
      let delivered = 0;
      for (const [peer] of this.sessions.entries()) {
        try { peer.send(payload); delivered++; } catch (_) { this.sessions.delete(peer); }
      }
      return jsonResp({ success: true, delivered });
    }

    if (path === "/internal/ws/kick" && request.method === "POST") {
      let targetUserId = "";
      let targetUserName = "";
      let reason = "";
      try {
        const b = await request.json();
        targetUserId = (b.userId || "").toString().trim();
        targetUserName = (b.userName || "").toString().trim().toLowerCase();
        reason = (b.reason || "").toString().trim().slice(0, 200);
      } catch (_) {}
      let kickedCount = 0;
      const kickedList = [];
      for (const [peer, info] of Array.from(this.sessions.entries())) {
        const matchId = targetUserId && info.userId === targetUserId;
        const matchName = targetUserName && (info.userName || "").toLowerCase() === targetUserName;
        if (matchId || matchName) {
          kickedList.push(info);
          const kickNotice = JSON.stringify({
            type: "USER_KICKED",
            senderId: "SYSTEM_ADMIN",
            senderName: "REYZO Admin",
            sentAt: Date.now(),
            data: { targetUserId: info.userId, reason }
          });
          try { peer.send(kickNotice); } catch (_) {}
          try { peer.close(1000, "Kicked by admin"); } catch (_) {}
          this.sessions.delete(peer);
          kickedCount++;
        }
      }
      for (const info of kickedList) {
        const leftMsg = JSON.stringify({
          type: "USER_LEFT",
          senderId: info.userId,
          senderName: info.userName,
          sentAt: Date.now(),
          data: { userId: info.userId, userName: info.userName, onlineCount: this.sessions.size }
        });
        for (const [peer] of this.sessions.entries()) {
          try { peer.send(leftMsg); } catch (_) { this.sessions.delete(peer); }
        }
      }
      return jsonResp({ success: true, kickedCount });
    }

    if (path === "/internal/ws/force-close" && request.method === "POST") {
      let reason = "";
      try {
        const b = await request.json();
        if (b && b.reason) reason = b.reason.toString();
      } catch (_) {}
      const closedCount = this.sessions.size;
      const notice = JSON.stringify({
        type: "ROOM_CLOSED",
        senderId: "SYSTEM",
        senderName: "REYZO Admin",
        sentAt: Date.now(),
        data: { reason }
      });
      for (const [peer] of this.sessions.entries()) {
        try { peer.send(notice); } catch (_) {}
        try { peer.close(1000, "Closed by admin"); } catch (_) {}
      }
      this.sessions.clear();
      return jsonResp({ success: true, disconnectedPeers: closedCount });
    }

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
        }
        // NOTE: Do NOT immediately delete the room from __ROOMS_REGISTRY__ on WS disconnect,
        // because switching apps / network handoffs briefly drop WS. Rooms are deleted cleanly
        // via explicit LEAVE/CLOSE_ROOM/Admin Force-Close or after 180s inactivity TTL.
      }
    };

    server.addEventListener("close", onDisconnect);
    server.addEventListener("error", onDisconnect);

    return new Response(null, { status: 101, webSocket: client });
  }

  async enrichParticipants(parts) {
    const out = [];
    for (const p of (parts || [])) {
      const av = await this.resolveAvatar(p.user_handle, p.user_name);
      out.push({ ...p, avatar_b64: av });
    }
    return out;
  }

  async handleWatchApi(request, path, publicOrigin) {
    await this.ensureRoomsLoaded();
    const now = Date.now();
    const originBase = (publicOrigin && !publicOrigin.includes("internal"))
      ? publicOrigin
      : "https://reyzo-api.reyzo-app.workers.dev";

    if (path === "/api/watch/rooms" && request.method === "GET") {
      const activeRooms = [];
      const toDelete = [];

      for (const [code, r] of this.rooms.entries()) {
        const parts = (r.participants || []).filter(p => (now - (p.last_seen || 0)) < 180000);
        if (parts.length === 0 || (now - (r.last_active_at || r.created_at || 0)) > 180000) {
          toDelete.push(code);
          continue;
        }
        // Private rooms must never appear in the public Watch Together lobby
        if (r.is_private) {
          continue;
        }
        const hostAvatar = await this.resolveAvatar(r.host_handle, r.host_name);
        activeRooms.push({
          room_id: r.room_code,
          room_code: r.room_code,
          room_name: r.room_name,
          room_icon: r.room_icon || "🎬",
          host_name: r.host_name,
          host_handle: r.host_handle || "",
          host_avatar: hostAvatar,
          is_private: false,
          is_locked: !!r.is_locked,
          content_type: r.content_type || "VOD",
          stream_id: r.stream_id || "0",
          content_title: r.content_title || "بث مشترك",
          content_poster: r.content_poster || "",
          participant_count: parts.length,
          invite_url: originBase + "/join/" + r.room_code
        });
      }

      for (const code of toDelete) await this.removeRoom(code);
      activeRooms.sort((a, b) => (b.participant_count || 0) - (a.participant_count || 0));
      return jsonResp({ status: "success", rooms: activeRooms });
    }

    if (path === "/api/watch/create" && request.method === "POST") {
      try {
        const body = await request.json();
        const code = genRoomCode();
        const deviceId = (body.device_id || body.host_id || "").toString().trim();
        const userName = (body.user_name || body.host_name || "مضيف").toString().trim();
        const userHandle = cleanKey(body.user_handle || body.host_handle || "");

        const room = {
          room_id: code,
          room_code: code,
          room_name: (body.room_name || body.title || ("غرفة " + userName)).toString().trim(),
          room_icon: body.room_icon || "🎬",
          host_id: deviceId,
          host_name: userName,
          host_handle: userHandle,
          is_private: !!body.is_private,
          password: (body.password || "").toString().trim(),
          is_locked: false,
          allow_guests_control: !!body.allow_guests_control,
          content_type: (body.content_type || "VOD").toString().toUpperCase(),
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
            { device_id: deviceId, user_name: userName, user_handle: userHandle, role: "HOST", is_muted: 1, in_voice: 1, last_seen: now }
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
        const userHandle = cleanKey(body.user_handle || "");
        const password = (body.password || "").toString().trim();

        const room = this.rooms.get(code);
        if (!room) return jsonResp({ status: "not_found", message: "لم يتم العثور على الغرفة" }, 404);

        const isHost = room.host_id === deviceId;
        const bannedIds = Array.isArray(room.banned_ids) ? room.banned_ids : [];
        const bannedHandles = Array.isArray(room.banned_handles) ? room.banned_handles : [];
        if (!isHost && (bannedIds.includes(deviceId) || (userHandle && bannedHandles.includes(userHandle)))) {
          return jsonResp({ status: "banned", banned: true, message: "تم حظرك من دخول هذه الغرفة" }, 403);
        }
        if (room.is_private && room.password && !isHost && room.password !== password) {
          return jsonResp({ status: "password_required", require_password: true, message: "كلمة مرور مطلوبة" }, 403);
        }

        room.participants = (room.participants || []).filter(p => (now - (p.last_seen || 0)) < 180000);
        const existing = room.participants.find(p => p.device_id === deviceId);
        if (existing) {
          existing.user_name = userName;
          if (userHandle) existing.user_handle = userHandle;
          existing.last_seen = now;
        } else {
          room.participants.push({
            device_id: deviceId,
            user_name: userName,
            user_handle: userHandle,
            role: isHost ? "HOST" : "MEMBER",
            is_muted: 1,
            in_voice: 1,
            last_seen: now
          });
        }
        room.last_active_at = now;
        await this.putRoom(room);

        const enriched = await this.enrichParticipants(room.participants);
        const hostAvatar = await this.resolveAvatar(room.host_handle, room.host_name);
        return jsonResp({
          status: "success",
          room: { ...room, host_avatar: hostAvatar, is_host: isHost, invite_url: originBase + "/join/" + code },
          participants: enriched,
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

        room.participants = (room.participants || []).filter(p => (now - (p.last_seen || 0)) < 180000);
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
          if (pu.content_poster !== undefined && pu.content_poster.toString().trim()) {
            room.content_poster = pu.content_poster.toString().trim();
          }
          if (pu.content_type !== undefined && pu.content_type.toString().trim()) {
            room.content_type = pu.content_type.toString().toUpperCase().trim();
          }
          if (pu.is_private !== undefined) {
            room.is_private = !!pu.is_private;
            if (!room.is_private) room.password = "";
          }
          if (pu.is_playing !== undefined) room.is_playing = !!pu.is_playing;
          const pos = pu.playback_position_ms ?? pu.position_ms;
          if (pos !== undefined) room.playback_position_ms = Number(pos) || 0;
          room.sync_seq = (room.sync_seq || 1) + 1;
        }

        room.last_active_at = now;
        await this.putRoom(room);

        const enriched = await this.enrichParticipants(room.participants);
        const newMessages = (room.messages || []).filter(m => Number(m.id) > lastMsgId);
        return jsonResp({
          status: "success",
          room: { ...room, is_host: isHost, invite_url: originBase + "/join/" + code },
          participants: enriched,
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

        const callerPart = (room.participants || []).find(p => p.device_id === deviceId);
        const isCallerHost = room.host_id === deviceId || (callerPart && callerPart.role === "HOST");

        if (action === "CLOSE_ROOM") {
          await this.removeRoom(code);
          return jsonResp({ status: "success", closed: true });
        }

        if (action === "LEAVE") {
          room.participants = (room.participants || []).filter(p => p.device_id !== deviceId);
          if (room.participants.length === 0) {
            await this.removeRoom(code);
            return jsonResp({ status: "success", closed: true });
          }
          if (room.host_id === deviceId) {
            room.host_id = room.participants[0].device_id;
            room.host_name = room.participants[0].user_name;
            room.host_handle = room.participants[0].user_handle || "";
            room.participants[0].role = "HOST";
          }
          room.last_active_at = now;
          await this.putRoom(room);
          return jsonResp({ status: "success", remaining: room.participants.length });
        }

        if ((action === "KICK" || action === "BAN") && isCallerHost && targetId) {
          const targetPart = (room.participants || []).find(p => p.device_id === targetId);
          if (action === "BAN") {
            room.banned_ids = Array.isArray(room.banned_ids) ? room.banned_ids : [];
            room.banned_handles = Array.isArray(room.banned_handles) ? room.banned_handles : [];
            if (!room.banned_ids.includes(targetId)) room.banned_ids.push(targetId);
            if (targetPart?.user_handle && !room.banned_handles.includes(targetPart.user_handle)) {
              room.banned_handles.push(targetPart.user_handle);
            }
          }
          room.participants = (room.participants || []).filter(p => p.device_id !== targetId);
          const kickPayload = JSON.stringify({
            type: "USER_KICKED",
            targetUserId: targetId,
            banned: action === "BAN",
            reason: action === "BAN" ? "تم حظرك من هذه الغرفة من طرف المضيف" : "تم طردك من الغرفة من طرف المضيف"
          });
          for (const [peer, info] of this.sessions.entries()) {
            if (info?.userId === targetId) {
              try { peer.send(kickPayload); } catch (_) {}
            }
          }
          if (room.participants.length === 0) await this.removeRoom(code);
          else await this.putRoom(room);
          return jsonResp({ status: "success", banned: action === "BAN" });
        }

        if (action === "MUTE_ALL" && isCallerHost) {
          for (const p of (room.participants || [])) {
            if (p.device_id !== deviceId) p.is_muted = 1;
          }
          await this.putRoom(room);
          return jsonResp({ status: "success" });
        }

        if (action === "SET_PRIVACY" && isCallerHost) {
          const nextPriv =
            body.is_private === true ||
            body.is_private === 1 ||
            body.is_private === "true" ||
            targetId === "1" ||
            targetId === "true";
          room.is_private = nextPriv;
          if (!nextPriv) {
            room.password = "";
          } else if (typeof body.password === "string") {
            room.password = body.password.trim();
          }
          if (callerPart) {
            callerPart.last_seen = now;
          } else if (deviceId) {
            room.participants = room.participants || [];
            room.participants.push({
              device_id: deviceId,
              user_name: room.host_name || "Host",
              user_handle: room.host_handle || "",
              role: "HOST",
              is_muted: 1,
              in_voice: 1,
              last_seen: now
            });
          }
          room.last_active_at = now;
          await this.putRoom(room);
          return jsonResp({ status: "success", is_private: !!room.is_private, has_password: !!room.password });
        }

        if (action === "SET_CHAT_LOCK" && isCallerHost) {
          room.is_locked =
            body.is_locked === true ||
            body.is_locked === 1 ||
            targetId === "1" ||
            targetId === "true";
          if (callerPart) callerPart.last_seen = now;
          room.last_active_at = now;
          await this.putRoom(room);
          return jsonResp({ status: "success", is_locked: !!room.is_locked });
        }

        if (["KICK", "BAN", "MUTE_ALL", "SET_PRIVACY", "SET_CHAT_LOCK"].includes(action) && !isCallerHost) {
          return jsonResp({ status: "forbidden", message: "Host permission required" }, 403);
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
        try { peer.send(text); } catch (_) { this.sessions.delete(peer); }
      }
    }
  }
}

// ==================== LUXURY /join/CODE LANDING PAGE ====================
function renderInviteLandingPage(code, roomInfo) {
  const safeCode = escapeHtml(code);
  const isLive = !!(roomInfo && roomInfo.found);
  const roomName = escapeHtml(isLive ? roomInfo.room_name : ("غرفة #" + code));
  const hostName = escapeHtml(isLive ? roomInfo.host_name : "مضيف REYZO");
  const watchingTitle = escapeHtml(isLive ? (roomInfo.content_title || "مشاهدة جماعية مباشرة") : "انتهت هذه الجلسة أو أُغلقت الغرفة");
  const viewers = isLive ? (roomInfo.participant_count || 1) : 0;
  const hostAvatarB64 = isLive && roomInfo.host_avatar ? roomInfo.host_avatar : "";
  const posterUrl = isLive && roomInfo.content_poster ? escapeHtml(roomInfo.content_poster) : "";
  const initialChar = escapeHtml((isLive ? roomInfo.host_name : "R").trim().slice(0, 1).toUpperCase() || "R");

  const deepLinkScheme = "primeott://watch?code=" + encodeURIComponent(code);
  const androidIntentUrl = "intent://watch?code=" + encodeURIComponent(code) + "#Intent;scheme=primeott;package=com.primeott.app;end";
  const ogTitle = isLive ? ("🎬 " + roomName + " • REYZO Watch Together") : "REYZO • Watch Together";
  const ogDesc = isLive
    ? (hostName + " يدعوك لمشاهدة «" + watchingTitle + "» مباشرة الآن مع " + viewers + " مشاهد • الكود #" + safeCode)
    : ("افتح تطبيق REYZO للمشاهدة الجماعية مع أصدقائك • الكود #" + safeCode);

  const avatarHtml = hostAvatarB64
    ? `<img src="data:image/jpeg;base64,${hostAvatarB64}" alt="${hostName}" style="width:52px;height:52px;border-radius:50%;object-fit:cover;border:2px solid #FF2A36" />`
    : `<div style="width:52px;height:52px;border-radius:50%;background:linear-gradient(135deg,#FF2A36,#B91C1C);display:flex;align-items:center;justify-content:center;font-weight:800;font-size:20px">${initialChar}</div>`;

  return `<!DOCTYPE html>
<html lang="ar" dir="rtl"><head>
<meta charset="UTF-8" /><meta name="viewport" content="width=device-width,initial-scale=1.0" />
<title>${ogTitle}</title>
<meta name="theme-color" content="#0A0E17" />
<meta property="og:title" content="${ogTitle}" />
<meta property="og:description" content="${ogDesc}" />
${posterUrl ? `<meta property="og:image" content="${posterUrl}" />` : ""}
<style>
*{box-sizing:border-box;margin:0;padding:0}
body{min-height:100vh;font-family:system-ui,-apple-system,sans-serif;background:radial-gradient(circle at 50% 0%,rgba(229,9,20,.28),#070A12 65%);color:#F8FAFC;display:flex;align-items:center;justify-content:center;padding:20px}
.shell{width:100%;max-width:420px;text-align:center}
.brand{direction:ltr;font-size:32px;font-weight:900;letter-spacing:.12em;margin-bottom:18px}
.brand span{color:#FF2A36}
.card{background:rgba(15,21,36,.92);border:1px solid rgba(255,255,255,.14);border-radius:26px;padding:26px 22px;box-shadow:0 24px 60px rgba(0,0,0,.6)}
.pill{display:inline-flex;align-items:center;gap:6px;padding:6px 14px;border-radius:999px;background:rgba(255,42,54,.16);color:#FF6B74;font-weight:700;font-size:12px;margin-bottom:14px}
.host{display:flex;align-items:center;justify-content:center;gap:12px;margin:14px 0}
.title{font-size:20px;font-weight:800;margin-bottom:6px}
.sub{color:#93C5FD;font-size:14px;margin-bottom:16px}
.code{display:inline-block;padding:8px 18px;border-radius:12px;background:rgba(255,255,255,.07);border:1px solid rgba(255,255,255,.12);font-weight:800;letter-spacing:2px;margin-bottom:20px}
.cta{display:block;width:100%;padding:14px;border-radius:14px;background:linear-gradient(135deg,#FF2A36,#C8102E);color:#fff;text-decoration:none;font-weight:800;font-size:15px}
</style></head>
<body><div class="shell">
  <div class="brand">REY<span>ZO</span></div>
  <div class="card">
    <div class="pill">${isLive ? `🔴 مباشر الآن • ${viewers} مشاهد` : "غرفة المشاهدة الجماعية"}</div>
    <div class="host">${avatarHtml}<div style="text-align:right"><div class="title">${roomName}</div><div style="color:#94A3B8;font-size:13px">${hostName}</div></div></div>
    <div class="sub">🎬 ${watchingTitle}</div>
    <div class="code">#${safeCode}</div>
    <a class="cta" href="${androidIntentUrl}">الانضمام الآن في تطبيق REYZO</a>
  </div>
</div>
<script>setTimeout(function(){window.location.href="${deepLinkScheme}";},350);</script>
</body></html>`;
}

// Persistent zero-KV daily usage tracker (writes to D1 daily_usage_metrics + RoomHubDO storage)
let _isolateReqDay = "";
let _isolatePendingReqs = 0;
let _isolatePendingD1 = 0;
let _isolateLastFlushAt = 0;
let _usageTableEnsured = false;

function trackWorkerUsage(env, ctx, path) {
  const today = new Date().toISOString().slice(0, 10);
  const now = Date.now();
  if (_isolateReqDay !== today) {
    _isolateReqDay = today;
    _isolatePendingReqs = 0;
    _isolatePendingD1 = 0;
    _isolateLastFlushAt = 0;
  }
  _isolatePendingReqs += 1;
  if (path.startsWith("/api/") || path.startsWith("/auth/")) {
    _isolatePendingD1 += 1;
  }
  const shouldFlush =
    _isolateLastFlushAt === 0 ||
    _isolatePendingReqs >= 5 ||
    (now - _isolateLastFlushAt) >= 10000;

  if (shouldFlush && ctx && typeof ctx.waitUntil === "function") {
    const reqBatch = _isolatePendingReqs;
    const d1Batch = _isolatePendingD1;
    _isolatePendingReqs = 0;
    _isolatePendingD1 = 0;
    _isolateLastFlushAt = now;
    ctx.waitUntil(
      (async () => {
        const tasks = [];
        if (env.DB) {
          tasks.push(
            (async () => {
              try {
                if (!_usageTableEnsured) {
                  await env.DB.prepare(
                    `CREATE TABLE IF NOT EXISTS daily_usage_metrics (
                       day TEXT PRIMARY KEY,
                       workers_requests INTEGER NOT NULL DEFAULT 0,
                       d1_queries INTEGER NOT NULL DEFAULT 0,
                       updated_at INTEGER NOT NULL DEFAULT 0
                     )`
                  ).run();
                  _usageTableEnsured = true;
                }
                await env.DB.prepare(
                  `INSERT INTO daily_usage_metrics (day, workers_requests, d1_queries, updated_at)
                   VALUES (?, ?, ?, ?)
                   ON CONFLICT(day) DO UPDATE SET
                     workers_requests = workers_requests + excluded.workers_requests,
                     d1_queries = d1_queries + excluded.d1_queries,
                     updated_at = excluded.updated_at`
                ).bind(today, reqBatch, d1Batch, now).run();
              } catch (_) {}
            })()
          );
        }
        if (env.ROOM_HUB) {
          tasks.push(
            (async () => {
              try {
                const stub = env.ROOM_HUB.get(env.ROOM_HUB.idFromName("__PRESENCE_HUB__"));
                await stub.fetch("https://internal/internal/usage/add", {
                  method: "POST",
                  headers: { "Content-Type": "application/json" },
                  body: JSON.stringify({ workersRequests: reqBatch, d1ApproxQueries: d1Batch })
                });
              } catch (_) {}
            })()
          );
        }
        await Promise.allSettled(tasks);
      })()
    );
  }
}

// ==================== MAIN WORKER FETCH HANDLER ====================
export default {
  async fetch(request, env, ctx) {
    if (request.method === "OPTIONS") {
      return new Response(null, { headers: CORS_HEADERS });
    }

    const url = new URL(request.url);
    const path = url.pathname;
    trackWorkerUsage(env, ctx, path);

    // 0. Health Check
    if (path === "/" || path === "/health") {
      return jsonResp({
        status: "OK",
        service: "reyzo-api",
        version: "3.4.0",
        architecture: "d1+do-zero-kv-standalone",
        adminPanel: true,
        ai: true,
        aiEngine: env.GEMINI_API_KEY ? "gemini-2.5-flash" : "cloudflare-workers-ai",
        timestamp: Date.now()
      });
    }

    // 0a. Official REYZO Logo Asset (for transactional emails & web pages)
    if (path === "/assets/reyzo-logo.png" && request.method === "GET") {
      const bin = atob(REYZO_LOGO_PNG_B64);
      const bytes = new Uint8Array(bin.length);
      for (let i = 0; i < bin.length; i++) bytes[i] = bin.charCodeAt(i);
      return new Response(bytes, {
        status: 200,
        headers: {
          "Content-Type": "image/png",
          "Cache-Control": "public, max-age=86400",
          ...CORS_HEADERS
        }
      });
    }

    const adminHelpers = {
      jsonResp,
      cleanEmail,
      cleanKey,
      sha256Hex,
      timingSafeEqual,
      hashPassword,
      signJwt,
      extractAuthClaims,
      toSafeUser,
      escapeHtml,
      sendEmail
    };

    // 0b. Public Remote App Config & Delta Update Check (100% standalone D1 app_config)
    if (path === "/api/app/config" && request.method === "GET") {
      return handlePublicAppConfig(request, env, adminHelpers);
    }
    if (path === "/api/update" && request.method === "GET") {
      return handlePublicUpdateCheck(request, env, adminHelpers);
    }

    // 0c. Public Live Catalog, VOD Overrides/Streams, Subtitles & Activation (/api/v2/*, /api/app/activate)
    if (path.startsWith("/api/v2/") || path === "/api/app/activate") {
      const contentRes = await handlePublicContentRoutes(request, env, url, path, adminHelpers);
      if (contentRes) return contentRes;
    }

    // 0c2. REYZO AI Endpoints (/api/ai/*) — Workers AI + automatic Gemini upgrade (Zero-KV D1)
    if (path.startsWith("/api/ai/")) {
      const aiRes = await handleAiRoutes(request, env, url, path, adminHelpers);
      if (aiRes) return aiRes;
    }

    // 0d. Public In-App Notifications Inbox & Read Receipt (/api/notifications/*)
    if (path.startsWith("/api/notifications/")) {
      const notifRes = await handlePublicNotificationRoutes(request, env, url, path, adminHelpers);
      if (notifRes) return notifRes;
    }

    // 0e. Admin Panel API (/api/admin/*) — strict RBAC enforced inside modules
    if (path.startsWith("/api/admin/")) {
      const adminRes = await handleAdminRoutes(request, env, url, path, adminHelpers);
      if (adminRes) return adminRes;
      const adminContentRes = await handleAdminContentRoutes(request, env, url, path, adminHelpers);
      if (adminContentRes) return adminContentRes;
      const adminOpsRes = await handleAdminOperationsRoutes(request, env, url, path, adminHelpers);
      if (adminOpsRes) return adminOpsRes;
      return jsonResp({ success: false, message: "Admin route not found" }, 404);
    }

    // ==================== 1. AUTHENTICATION (PBKDF2 + JWT + GOOGLE + BREVO OTP) ====================
    if (path === "/auth/register" && request.method === "POST") {
      try {
        const body = await request.json();
        const email = cleanEmail(body.email);
        const username = cleanKey(body.username);
        const fullName = (body.fullName || body.username || "").toString().trim();
        const password = (body.password || "").toString();

        if (!email || !username || !password) {
          return jsonResp({ success: false, message: "يرجى ملء جميع الحقول المطلوبة" }, 400);
        }
        if (password.length < 6) {
          return jsonResp({ success: false, message: "كلمة المرور يجب أن تكون 6 أحرف على الأقل" }, 400);
        }

        const ownerEmail = getSuperAdminEmail(env);
        const existingEmail = await env.DB.prepare("SELECT * FROM users WHERE email = ?").bind(email).first();

        // Protect reserved SUPER_ADMIN owner email from unverified direct registration
        if (email === ownerEmail && !existingEmail) {
          return jsonResp({
            success: false,
            errorType: "OWNER_USE_ACTIVATION",
            message: "حساب المالك محمي — استخدم تسجيل الدخول عبر Google أو فعّله برمز البريد من لوحة التحكم"
          }, 403);
        }

        // Respect remote feature_flags.registration_enabled (except owner)
        if (email !== ownerEmail) {
          const { map } = await loadAppConfigMap(env.DB);
          const cfg = buildStructuredConfig(map);
          if (cfg.feature_flags && cfg.feature_flags.registration_enabled === false) {
            return jsonResp({
              success: false,
              errorType: "REGISTRATION_DISABLED",
              message: "التسجيل الجديد متوقف مؤقتاً من قِبل الإدارة"
            }, 403);
          }
        }

        if (existingEmail && existingEmail.is_banned) {
          return bannedResponse(existingEmail, jsonResp);
        }
        if (existingEmail && existingEmail.has_password) {
          return jsonResp({ success: false, message: "Email Already Registered" }, 409);
        }
        const existingUser = await env.DB.prepare("SELECT id, email FROM users WHERE username = ?").bind(username).first();
        if (existingUser && existingUser.email !== email) {
          return jsonResp({ success: false, message: "Username Already Exists" }, 409);
        }

        const now = Date.now();
        const passHash = await hashPassword(password);

        if (existingEmail) {
          await env.DB.prepare(
            `UPDATE users SET username = ?, full_name = ?, password_hash = ?, has_password = 1,
             avatar = ?, photo_uri = ?, app_lang = ?, last_login_at = ?, updated_at = ? WHERE email = ?`
          ).bind(
            username, fullName || username, passHash,
            body.avatar || "👑", body.photoUri || "", body.appLang || "ar", now, now, email
          ).run();
        } else {
          await env.DB.prepare(
            `INSERT INTO users (email, username, full_name, password_hash, has_password, avatar, photo_uri,
              pref_quality_idx, notif_enabled, voice_clear, auto_audio, app_lang, last_login_at, created_at, updated_at)
             VALUES (?, ?, ?, ?, 1, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)`
          ).bind(
            email, username, fullName || username, passHash,
            body.avatar || "👑", body.photoUri || "",
            body.prefQualityIdx ?? 0, body.notifEnabled === false ? 0 : 1,
            body.voiceClear === false ? 0 : 1, body.autoAudio === false ? 0 : 1,
            body.appLang || "ar", now, now, now
          ).run();
        }

        let row = await env.DB.prepare("SELECT * FROM users WHERE email = ?").bind(email).first();
        row = await ensureSuperAdminIfOwner(env.DB, env, row);
        const token = await signJwt({ sub: row.id, email: row.email, username: row.username, role: row.role || "USER" }, env.JWT_SECRET);
        return jsonResp({ success: true, token, user: toSafeUser(row) });
      } catch (e) {
        return jsonResp({ success: false, message: e.message }, 400);
      }
    }

    if (path === "/auth/login" && request.method === "POST") {
      try {
        const body = await request.json();
        const identifier = (body.username || body.email || "").toString().trim();
        const password = (body.password || "").toString();
        let row = await findUserByIdentifier(env.DB, identifier);

        if (!row) {
          return jsonResp({ success: false, errorType: "NOT_FOUND", message: "Account not found" }, 404);
        }
        row = await ensureSuperAdminIfOwner(env.DB, env, row);
        if (row.is_banned) {
          return bannedResponse(row, jsonResp);
        }
        if (!row.has_password || !row.password_hash) {
          return jsonResp({ success: false, errorType: "GOOGLE_NO_PASS", message: "Google account has no password set yet" }, 403);
        }
        const ok = await verifyPassword(password, row.password_hash);
        if (!ok) {
          return jsonResp({ success: false, errorType: "WRONG_PASS", message: "Invalid password" }, 401);
        }

        const now = Date.now();
        await env.DB.prepare("UPDATE users SET last_login_at = ? WHERE id = ?").bind(now, row.id).run();
        row.last_login_at = now;

        const token = await signJwt({ sub: row.id, email: row.email, username: row.username, role: row.role || "USER" }, env.JWT_SECRET);
        return jsonResp({ success: true, token, user: toSafeUser(row) });
      } catch (e) {
        return jsonResp({ success: false, message: e.message }, 400);
      }
    }

    if (path === "/auth/google" && request.method === "POST") {
      try {
        const body = await request.json();
        const rawIdToken = (body.idToken || body.oauthToken || "").toString().trim();
        let email = cleanEmail(body.email);
        let googleSub = "";
        let displayName = (body.fullName || body.displayName || "").toString().trim();
        let photoUri = (body.photoUri || "").toString().trim();
        let googleVerified = false;

        // Verify real Google ID token when present
        if (rawIdToken && rawIdToken.split(".").length === 3) {
          const verified = await verifyGoogleIdToken(rawIdToken, env.GOOGLE_WEB_CLIENT_ID);
          if (!verified) {
            return jsonResp({ success: false, message: "Invalid Google ID token" }, 401);
          }
          email = verified.email;
          googleSub = verified.sub;
          googleVerified = true;
          if (!displayName && verified.name) displayName = verified.name;
          if (!photoUri && verified.picture) photoUri = verified.picture;
        }

        if (!email || !email.includes("@")) {
          return jsonResp({ success: false, message: "Email required" }, 400);
        }

        const ownerEmail = getSuperAdminEmail(env);
        if (email === ownerEmail && !googleVerified) {
          return jsonResp({ success: false, message: "Valid Google ID token required for owner account" }, 401);
        }

        const now = Date.now();
        let row = await env.DB.prepare("SELECT * FROM users WHERE email = ?").bind(email).first();
        if (!row) {
          const initialRole = (email === ownerEmail && googleVerified) ? "SUPER_ADMIN" : "USER";
          let baseUsername = cleanKey(email.split("@")[0]).replace(/[^a-z0-9_]/g, "");
          if (baseUsername.length < 3) baseUsername = "reyzo_" + Math.floor(1000 + Math.random() * 9000);
          const taken = await env.DB.prepare("SELECT id FROM users WHERE username = ?").bind(baseUsername).first();
          if (taken) baseUsername = `${baseUsername.slice(0, 18)}_${Math.floor(100 + Math.random() * 900)}`;

          await env.DB.prepare(
            `INSERT INTO users (email, username, full_name, password_hash, has_password, google_sub, role, avatar, photo_uri,
              pref_quality_idx, notif_enabled, voice_clear, auto_audio, app_lang, last_login_at, created_at, updated_at)
             VALUES (?, ?, ?, '', 0, ?, ?, '👑', ?, 0, 1, 1, 1, 'ar', ?, ?, ?)`
          ).bind(email, baseUsername, displayName || baseUsername, googleSub, initialRole, photoUri, now, now, now).run();
          row = await env.DB.prepare("SELECT * FROM users WHERE email = ?").bind(email).first();
        } else {
          row = await ensureSuperAdminIfOwner(env.DB, env, row);
          if (row.is_banned) {
            return bannedResponse(row, jsonResp);
          }
          const newSub = googleSub || row.google_sub || "";
          const newPhoto = row.photo_uri || photoUri || "";
          await env.DB.prepare(
            "UPDATE users SET google_sub = ?, photo_uri = ?, last_login_at = ?, updated_at = ? WHERE id = ?"
          ).bind(newSub, newPhoto, now, now, row.id).run();
          row = await env.DB.prepare("SELECT * FROM users WHERE id = ?").bind(row.id).first();
        }

        row = await ensureSuperAdminIfOwner(env.DB, env, row);
        const token = await signJwt({ sub: row.id, email: row.email, username: row.username, role: row.role || "USER" }, env.JWT_SECRET);
        return jsonResp({ success: true, token, user: toSafeUser(row) });
      } catch (e) {
        return jsonResp({ success: false, message: e.message }, 400);
      }
    }

    // Forgot Password -> 6-digit OTP sent via Brevo (or Resend fallback)
    if (path === "/reset-password" && request.method === "GET") {
      const codeParam = (url.searchParams.get("code") || "").replace(/[^0-9]/g, "").slice(0, 6);
      const l = normalizeEmailLang(url.searchParams.get("lang") || "ar");
      const logoUrl = `${url.origin}/assets/reyzo-logo.png`;
      const rpCopy = l === "fr" ? {
        dir: "ltr",
        title: "REYZO — Réinitialisation du mot de passe",
        sub: "Saisissez le code de vérification ci-dessous dans l'application REYZO pour changer votre mot de passe :",
        exp: "Ce code est valable pendant 10 minutes uniquement."
      } : l === "en" ? {
        dir: "ltr",
        title: "REYZO — Password Reset",
        sub: "Enter the verification code below inside the REYZO app to complete your password reset:",
        exp: "This code expires in 10 minutes."
      } : {
        dir: "rtl",
        title: "REYZO — استعادة كلمة المرور",
        sub: "أدخل رمز التحقق التالي داخل تطبيق REYZO لإكمال تغيير كلمة المرور:",
        exp: "الرمز صالح لمدة 10 دقائق فقط."
      };
      const html = `<!doctype html><html lang="${l}" dir="${rpCopy.dir}"><head><meta charset="utf-8"><meta name="viewport" content="width=device-width,initial-scale=1"><title>${rpCopy.title}</title>
<style>body{margin:0;min-height:100vh;display:flex;align-items:center;justify-content:center;background:#080B14;color:#fff;font-family:system-ui,sans-serif;padding:20px}.card{background:#111728;border:1px solid rgba(255,255,255,.12);border-radius:20px;padding:28px;max-width:400px;width:100%;text-align:center}.code{font-size:34px;letter-spacing:10px;font-weight:800;color:#FF2A36;background:#0B0F1C;padding:16px;border-radius:14px;margin:18px 0}</style></head>
<body><div class="card"><img src="${escapeHtml(logoUrl)}" width="72" height="72" alt="REYZO" style="border-radius:16px;margin-bottom:12px"><h2 style="margin:0 0 10px">REYZO</h2><p style="color:#94A3B8">${rpCopy.sub}</p><div class="code">${escapeHtml(codeParam || "------")}</div><p style="color:#64748B;font-size:13px">${rpCopy.exp}</p></div></body></html>`;
      return new Response(html, { status: 200, headers: { "Content-Type": "text/html; charset=utf-8" } });
    }

    if (path === "/auth/forgot-password" && request.method === "POST") {
      try {
        const body = await request.json();
        const identifier = (body.identifier || body.email || body.username || "").toString().trim();
        const reqLang = normalizeEmailLang(body.lang || url.searchParams.get("lang") || "ar");
        if (!identifier) return jsonResp({ success: false, message: "يرجى إدخال البريد الإلكتروني أو اسم المستخدم" }, 400);

        const user = await findUserByIdentifier(env.DB, identifier);
        if (!user || !user.email || user.email.endsWith("@royaltv.local")) {
          return jsonResp({ success: false, errorType: "NOT_FOUND", message: "لم يتم العثور على حساب مرتبط بهذا البريد أو اسم المستخدم" }, 404);
        }
        if (user.is_banned) {
          return bannedResponse(user, jsonResp);
        }
        if (!user.has_password) {
          return jsonResp({ success: false, errorType: "GOOGLE_NO_PASS", message: "هذا الحساب مرتبط بـ Google" }, 403);
        }

        const mailLang = normalizeEmailLang(body.lang || user.app_lang || reqLang);
        const bytes = new Uint32Array(1);
        crypto.getRandomValues(bytes);
        const otpCode = String(100000 + (bytes[0] % 900000));
        const codeHash = await sha256Hex(otpCode + ":" + user.email);
        const now = Date.now();
        const expiresAt = now + 10 * 60 * 1000;

        await env.DB.prepare(
          `INSERT INTO password_resets (email, code_hash, attempts, expires_at, created_at)
           VALUES (?, ?, 0, ?, ?)
           ON CONFLICT(email) DO UPDATE SET code_hash = excluded.code_hash, attempts = 0, expires_at = excluded.expires_at, created_at = excluded.created_at`
        ).bind(user.email, codeHash, expiresAt, now).run();

        let supportUrl = "https://t.me/REYZO_Support";
        try {
          const cfgMap = await loadAppConfigMap(env.DB);
          const cfgSup = (cfgMap.support_url || "").toString().trim();
          if (cfgSup.startsWith("http://") || cfgSup.startsWith("https://")) {
            supportUrl = cfgSup;
          }
        } catch (_) {}

        const resetLink = `${url.origin}/reset-password?email=${encodeURIComponent(user.email)}&code=${otpCode}&lang=${mailLang}`;
        const logoUrl = `${url.origin}/assets/reyzo-logo.png`;
        const emailDoc = buildPasswordResetEmail({
          lang: mailLang,
          displayName: user.full_name || user.username,
          otpCode,
          resetLink,
          logoUrl,
          supportUrl,
          supportEmail: env.EMAIL_FROM || "reyzonsupport@gmail.com"
        });

        const mailRes = await sendEmail(env, user.email, user.full_name || user.username, emailDoc.subject, emailDoc.html);
        if (!mailRes.ok) {
          if (mailRes.error === "EMAIL_NOT_CONFIGURED") {
            return jsonResp({ success: false, errorType: "EMAIL_NOT_CONFIGURED", message: "خدمة إرسال البريد غير مفعّلة بعد" }, 503);
          }
          return jsonResp({ success: false, message: "تعذّر إرسال البريد الإلكتروني، حاول مجدداً", detail: mailRes.error }, 502);
        }

        const [lp, dp] = user.email.split("@");
        const maskedEmail = lp.slice(0, 2) + "***@" + (dp || "");
        return jsonResp({ success: true, maskedEmail, lang: mailLang });
      } catch (e) {
        return jsonResp({ success: false, message: e.message }, 400);
      }
    }

    if (path === "/auth/reset-password" && request.method === "POST") {
      try {
        const body = await request.json();
        const identifier = (body.identifier || body.email || body.username || "").toString().trim();
        const code = (body.code || "").toString().trim();
        const newPassword = (body.newPassword || "").toString();

        if (!identifier || code.length !== 6 || newPassword.length < 6) {
          return jsonResp({ success: false, message: "بيانات غير صالحة" }, 400);
        }

        const user = await findUserByIdentifier(env.DB, identifier);
        if (!user) return jsonResp({ success: false, message: "الحساب غير موجود" }, 404);

        const rec = await env.DB.prepare("SELECT * FROM password_resets WHERE email = ?").bind(user.email).first();
        if (!rec) return jsonResp({ success: false, message: "رمز التحقق غير صالح أو انتهت صلاحيته" }, 400);

        if (rec.attempts >= 5 || Date.now() > rec.expires_at) {
          await env.DB.prepare("DELETE FROM password_resets WHERE email = ?").bind(user.email).run();
          return jsonResp({ success: false, message: "انتهت صلاحية الرمز، يرجى طلب رمز جديد" }, 400);
        }

        const candidateHash = await sha256Hex(code + ":" + user.email);
        if (!timingSafeEqual(candidateHash, rec.code_hash)) {
          await env.DB.prepare("UPDATE password_resets SET attempts = attempts + 1 WHERE email = ?").bind(user.email).run();
          return jsonResp({ success: false, message: "رمز التحقق غير صحيح" }, 401);
        }

        const newHash = await hashPassword(newPassword);
        await env.DB.prepare(
          "UPDATE users SET password_hash = ?, has_password = 1, updated_at = ? WHERE id = ?"
        ).bind(newHash, Date.now(), user.id).run();
        await env.DB.prepare("DELETE FROM password_resets WHERE email = ?").bind(user.email).run();

        return jsonResp({ success: true, email: user.email });
      } catch (e) {
        return jsonResp({ success: false, message: e.message }, 400);
      }
    }

    // ==================== 2. USER PROFILE & COMPRESSED AVATARS (D1) ====================
    if (path === "/user/profile" && request.method === "GET") {
      const email = cleanKey(url.searchParams.get("email"));
      const user = await findUserByIdentifier(env.DB, email);
      if (!user) return jsonResp({ success: false, message: "User not found" }, 404);
      return jsonResp({ success: true, user: toSafeUser(user) });
    }

    if (path === "/user/profile" && request.method === "POST") {
      try {
        const body = await request.json();
        const claims = await extractAuthClaims(request, env);
        const email = cleanEmail(body.email || (claims && claims.email));
        if (!email) return jsonResp({ success: false, message: "Email required" }, 400);
        if (claims && claims.email !== email) {
          return jsonResp({ success: false, message: "Forbidden" }, 403);
        }

        let user = await env.DB.prepare("SELECT * FROM users WHERE email = ?").bind(email).first();
        const now = Date.now();
        if (user && user.is_banned) {
          return bannedResponse(user, jsonResp);
        }
        if (!user) {
          if (email === getSuperAdminEmail(env)) {
            return jsonResp({ success: false, message: "Forbidden" }, 403);
          }
          const defUser = cleanKey(body.username || email.split("@")[0]);
          await env.DB.prepare(
            `INSERT INTO users (email, username, full_name, password_hash, has_password, avatar, photo_uri,
              pref_quality_idx, notif_enabled, voice_clear, auto_audio, app_lang, created_at, updated_at)
             VALUES (?, ?, ?, '', 0, '👑', '', 0, 1, 1, 1, 'ar', ?, ?)`
          ).bind(email, defUser, body.fullName || defUser, now, now).run();
          user = await env.DB.prepare("SELECT * FROM users WHERE email = ?").bind(email).first();
        }

        let newUsername = user.username;
        if (body.username) {
          const cleanedU = cleanKey(body.username);
          if (cleanedU && cleanedU !== user.username) {
            const taken = await env.DB.prepare("SELECT id, email FROM users WHERE username = ?").bind(cleanedU).first();
            if (taken && taken.email !== email) {
              return jsonResp({ success: false, message: "Username already taken" }, 409);
            }
            const oldU = user.username;
            newUsername = cleanedU;
            // Cascade handle rename across social tables
            await env.DB.batch([
              env.DB.prepare("UPDATE friendships SET user_key = ? WHERE user_key = ?").bind(newUsername, oldU),
              env.DB.prepare("UPDATE friendships SET friend_key = ? WHERE friend_key = ?").bind(newUsername, oldU),
              env.DB.prepare("UPDATE friend_requests SET to_user_key = ? WHERE to_user_key = ?").bind(newUsername, oldU),
              env.DB.prepare("UPDATE friend_requests SET from_user_key = ? WHERE from_user_key = ?").bind(newUsername, oldU),
              env.DB.prepare("UPDATE room_invites SET to_user_key = ? WHERE to_user_key = ?").bind(newUsername, oldU),
              env.DB.prepare("UPDATE room_invites SET from_user_key = ? WHERE from_user_key = ?").bind(newUsername, oldU)
            ]);
          }
        }

        const newFullName = body.fullName !== undefined ? body.fullName.toString().trim() : user.full_name;
        let newPassHash = user.password_hash;
        let newHasPass = user.has_password;
        if (body.password && body.password !== "GOOGLE_OAUTH_ONLY" && body.password.toString().length >= 6) {
          newPassHash = await hashPassword(body.password.toString());
          newHasPass = 1;
        }

        await env.DB.prepare(
          `UPDATE users SET username = ?, full_name = ?, password_hash = ?, has_password = ?,
           avatar = ?, photo_uri = ?, pref_quality_idx = ?, notif_enabled = ?,
           voice_clear = ?, auto_audio = ?, app_lang = ?, updated_at = ?
           WHERE id = ?`
        ).bind(
          newUsername,
          newFullName || newUsername,
          newPassHash,
          newHasPass,
          body.avatar !== undefined ? body.avatar : user.avatar,
          body.photoUri !== undefined ? body.photoUri : user.photo_uri,
          body.prefQualityIdx !== undefined ? body.prefQualityIdx : user.pref_quality_idx,
          body.notifEnabled !== undefined ? (body.notifEnabled ? 1 : 0) : user.notif_enabled,
          body.voiceClear !== undefined ? (body.voiceClear ? 1 : 0) : user.voice_clear,
          body.autoAudio !== undefined ? (body.autoAudio ? 1 : 0) : user.auto_audio,
          body.appLang !== undefined ? body.appLang : user.app_lang,
          now,
          user.id
        ).run();

        const updated = await env.DB.prepare("SELECT * FROM users WHERE id = ?").bind(user.id).first();
        const token = await signJwt({ sub: updated.id, email: updated.email, username: updated.username, role: updated.role || "USER" }, env.JWT_SECRET);
        return jsonResp({ success: true, token, user: toSafeUser(updated) });
      } catch (e) {
        return jsonResp({ success: false, message: e.message }, 400);
      }
    }

    if (path === "/user/avatar" && request.method === "POST") {
      try {
        const body = await request.json();
        const uKey = cleanKey(body.username);
        const avatarB64 = (body.avatarBase64 || "").toString().trim();
        if (!uKey) return jsonResp({ success: false, message: "username required" }, 400);
        if (avatarB64.length > 45000) return jsonResp({ success: false, message: "Avatar too large" }, 413);

        const now = Date.now();
        const existing = await env.DB.prepare("SELECT id FROM users WHERE username = ? OR email = ?").bind(uKey, uKey).first();
        if (existing) {
          await env.DB.prepare("UPDATE users SET avatar_b64 = ?, updated_at = ? WHERE id = ?").bind(avatarB64, now, existing.id).run();
        } else {
          await env.DB.prepare(
            `INSERT INTO users (email, username, full_name, password_hash, has_password, avatar_b64, created_at, updated_at)
             VALUES (?, ?, ?, '', 0, ?, ?, ?)`
          ).bind(`${uKey}@royaltv.local`, uKey, uKey, avatarB64, now, now).run();
        }
        return jsonResp({ success: true, sizeBytes: avatarB64.length });
      } catch (e) {
        return jsonResp({ success: false, message: e.message }, 400);
      }
    }

    if (path === "/user/avatar" && request.method === "GET") {
      const uKey = cleanKey(url.searchParams.get("user"));
      if (!uKey) return jsonResp({ success: false, avatarBase64: "" }, 404);
      const b64 = await getAvatarFromD1(env.DB, uKey);
      return jsonResp({ success: !!b64, avatarBase64: b64 });
    }

    if (path === "/user/avatar/migrate" && request.method === "POST") {
      try {
        const body = await request.json();
        const oldKey = cleanKey(body.oldUsername);
        const newKey = cleanKey(body.newUsername);
        if (!oldKey || !newKey || oldKey === newKey) return jsonResp({ success: true, migrated: false });

        const oldRow = await env.DB.prepare("SELECT avatar_b64 FROM users WHERE username = ?").bind(oldKey).first();
        const b64 = (oldRow && oldRow.avatar_b64) || "";
        if (b64) {
          await env.DB.prepare("UPDATE users SET avatar_b64 = ?, updated_at = ? WHERE username = ?").bind(b64, Date.now(), newKey).run();
        }
        await env.DB.batch([
          env.DB.prepare("UPDATE friendships SET user_key = ? WHERE user_key = ?").bind(newKey, oldKey),
          env.DB.prepare("UPDATE friendships SET friend_key = ? WHERE friend_key = ?").bind(newKey, oldKey),
          env.DB.prepare("UPDATE friend_requests SET to_user_key = ? WHERE to_user_key = ?").bind(newKey, oldKey),
          env.DB.prepare("UPDATE friend_requests SET from_user_key = ? WHERE from_user_key = ?").bind(newKey, oldKey),
          env.DB.prepare("UPDATE room_invites SET to_user_key = ? WHERE to_user_key = ?").bind(newKey, oldKey)
        ]);
        return jsonResp({ success: true, migrated: !!b64 });
      } catch (e) {
        return jsonResp({ success: false, message: e.message }, 400);
      }
    }

    // ==================== 3. FRIENDS, REAL-TIME PRESENCE & LIVE PULSE ====================
    if (path === "/friends/offline" && request.method === "POST") {
      try {
        const body = await request.json();
        const uKey = cleanKey(body.username);
        if (uKey && env.ROOM_HUB) {
          const pId = env.ROOM_HUB.idFromName("__PRESENCE_HUB__");
          const pStub = env.ROOM_HUB.get(pId);
          await pStub.fetch("https://internal/internal/presence/offline", {
            method: "POST",
            headers: { "Content-Type": "application/json" },
            body: JSON.stringify({ username: uKey })
          });
        }
        return jsonResp({ success: true });
      } catch (e) {
        return jsonResp({ success: false }, 400);
      }
    }

    const SOCIAL_I18N = {
      enter_user_or_email: {
        ar: "يرجى إدخال اسم المستخدم أو البريد الإلكتروني",
        en: "Please enter a username or email",
        fr: "Veuillez saisir un nom d'utilisateur ou un e-mail"
      },
      cannot_add_self: {
        ar: "لا يمكنك إضافة نفسك كصديق",
        en: "You cannot add yourself as a friend",
        fr: "Vous ne pouvez pas vous ajouter vous-même"
      },
      already_friends: {
        ar: "أنتما صديقان بالفعل",
        en: "You are already friends",
        fr: "Vous êtes déjà amis"
      },
      req_sent: {
        ar: "تم إرسال طلب الصداقة إلى @{user}",
        en: "Friend request sent to @{user}",
        fr: "Demande d'ami envoyée à @{user}"
      },
      missing_data: {
        ar: "بيانات ناقصة",
        en: "Missing required data",
        fr: "Données manquantes"
      },
      req_accepted: {
        ar: "تم قبول طلب الصداقة بنجاح",
        en: "Friend request accepted",
        fr: "Demande d'ami acceptée"
      },
      req_declined: {
        ar: "تم رفض الطلب",
        en: "Request declined",
        fr: "Demande refusée"
      },
      invite_sent: {
        ar: "تم إرسال الدعوة إلى @{user}",
        en: "Invitation sent to @{user}",
        fr: "Invitation envoyée à @{user}"
      }
    };
    const trSocial = (rawLang, key, vars = {}) => {
      const l = (rawLang || "ar").toString().toLowerCase().slice(0, 2);
      const bucket = SOCIAL_I18N[key] || {};
      let str = bucket[l] || bucket.ar || key;
      for (const [k, v] of Object.entries(vars)) {
        str = str.replace(`{${k}}`, v);
      }
      return str;
    };

    if (path === "/friends/heartbeat" && request.method === "POST") {
      try {
        const body = await request.json();
        const uKey = cleanKey(body.username);
        const email = cleanEmail(body.email || "");
        const deviceId = cleanKey(body.deviceId || body.device_id || "");
        const lang = (body.lang || "ar").toString().toLowerCase().slice(0, 2);
        const isGuest = !!body.isGuest || !uKey || uKey === "زائر" || uKey.startsWith("user_");
        const isBackgroundPoll = !!body.backgroundPoll;

        let uStatus = null;
        if (!isGuest && uKey) {
          uStatus = await env.DB.prepare(
            "SELECT is_banned, ban_reason, role FROM users WHERE username = ? OR email = ? LIMIT 1"
          ).bind(uKey, email || uKey).first();
          if (uStatus && uStatus.is_banned) {
            return bannedResponse(uStatus, jsonResp);
          }

          // Update pure in-memory Durable Object Presence Hub only when app is in foreground!
          if (!isBackgroundPoll && env.ROOM_HUB) {
            const pId = env.ROOM_HUB.idFromName("__PRESENCE_HUB__");
            const pStub = env.ROOM_HUB.get(pId);
            await pStub.fetch("https://internal/internal/presence/heartbeat", {
              method: "POST",
              headers: { "Content-Type": "application/json" },
              body: JSON.stringify(body)
            });
          }
        }

        const cutoff = Date.now() - 15 * 60 * 1000;
        const [invRows, reqRows, cfgData, notifications] = await Promise.all([
          (!isGuest && uKey)
            ? env.DB.prepare(
                `SELECT invite_id, from_user_key, from_display_name, room_code, room_name, stream_title, created_at
                 FROM room_invites WHERE to_user_key = ? AND created_at > ? ORDER BY created_at DESC LIMIT 10`
              ).bind(uKey, cutoff).all()
            : Promise.resolve({ results: [] }),
          (!isGuest && uKey)
            ? env.DB.prepare(
                `SELECT from_user_key, from_display_name, from_email, created_at
                 FROM friend_requests WHERE to_user_key = ? ORDER BY created_at DESC LIMIT 10`
              ).bind(uKey).all()
            : Promise.resolve({ results: [] }),
          loadAppConfigMap(env.DB),
          fetchUnreadNotificationsForUser(env, {
            uKey: isGuest ? "" : uKey,
            email: isGuest ? "" : email,
            deviceId,
            lang
          })
        ]);

        const invites = (invRows.results || []).map(r => ({
          inviteId: r.invite_id,
          fromUsername: r.from_user_key,
          fromDisplayName: r.from_display_name || r.from_user_key,
          roomCode: r.room_code,
          roomName: r.room_name,
          streamTitle: r.stream_title,
          createdAt: r.created_at
        }));

        const friendRequests = (reqRows.results || []).map(r => ({
          fromUsername: r.from_user_key,
          fromDisplayName: r.from_display_name || r.from_user_key,
          fromEmail: r.from_email || "",
          createdAt: r.created_at
        }));

        const cfg = buildStructuredConfig(cfgData.map, cfgData.latestUpdatedAt, cfgData.latestUpdatedBy);
        const liveConfig = resolveLocalizedConfig(cfg, lang);

        return jsonResp({
          success: true,
          role: (uStatus && uStatus.role) || "USER",
          invites,
          friendRequests,
          notifications,
          liveConfig
        });
      } catch (e) {
        return jsonResp({ success: false, message: e.message }, 400);
      }
    }

    if ((path === "/api/friends/search" || path === "/friends/search") && request.method === "GET") {
      try {
        const rawQ = (url.searchParams.get("q") || "").toString().trim().replace(/^@+/, "");
        if (rawQ.length < 2) {
          return jsonResp({ success: true, users: [] });
        }

        let meKey = "";
        const claims = await extractAuthClaims(request, env);
        if (claims && claims.username) {
          meKey = cleanKey(claims.username);
        }
        if (!meKey) {
          meKey = cleanKey(url.searchParams.get("user"));
        }
        if (!meKey) {
          const emailParam = cleanEmail(url.searchParams.get("email"));
          if (emailParam) {
            const uRow = await env.DB.prepare("SELECT username FROM users WHERE email = ?").bind(emailParam).first();
            if (uRow) meKey = cleanKey(uRow.username);
          }
        }

        const qLower = rawQ.toLowerCase();
        const likeContains = `%${qLower}%`;
        const likePrefix = `${qLower}%`;

        const uRows = await env.DB.prepare(
          `SELECT id, username, full_name, avatar_b64, photo_uri
           FROM users
           WHERE COALESCE(is_banned, 0) = 0
             AND LOWER(username) != ?
             AND (LOWER(username) LIKE ? OR LOWER(COALESCE(full_name, '')) LIKE ?)
           ORDER BY
             CASE
               WHEN LOWER(username) = ? THEN 0
               WHEN LOWER(username) LIKE ? THEN 1
               WHEN LOWER(COALESCE(full_name, '')) LIKE ? THEN 2
               ELSE 3
             END,
             LOWER(username) ASC
           LIMIT 10`
        ).bind(meKey || "", likeContains, likeContains, qLower, likePrefix, likePrefix).all();

        const friendSet = new Set();
        const outgoingPendingSet = new Set();
        const incomingPendingSet = new Set();

        if (meKey) {
          const [fRes, outRes, inRes] = await Promise.all([
            env.DB.prepare("SELECT friend_key FROM friendships WHERE user_key = ?").bind(meKey).all(),
            env.DB.prepare("SELECT to_user_key FROM friend_requests WHERE from_user_key = ?").bind(meKey).all(),
            env.DB.prepare("SELECT from_user_key FROM friend_requests WHERE to_user_key = ?").bind(meKey).all()
          ]);
          for (const r of (fRes.results || [])) friendSet.add(cleanKey(r.friend_key));
          for (const r of (outRes.results || [])) outgoingPendingSet.add(cleanKey(r.to_user_key));
          for (const r of (inRes.results || [])) incomingPendingSet.add(cleanKey(r.from_user_key));
        }

        const users = (uRows.results || []).map(row => {
          const uKey = cleanKey(row.username);
          let status = "none";
          let pendingDirection = "";
          if (friendSet.has(uKey)) {
            status = "friend";
          } else if (outgoingPendingSet.has(uKey)) {
            status = "pending";
            pendingDirection = "outgoing";
          } else if (incomingPendingSet.has(uKey)) {
            status = "pending";
            pendingDirection = "incoming";
          }
          const rawPhoto = (row.photo_uri || "").toString().trim();
          const avatarUrl = (rawPhoto.startsWith("http://") || rawPhoto.startsWith("https://")) ? rawPhoto : "";
          return {
            id: row.id,
            name: (row.full_name || row.username || "").toString().trim(),
            username: row.username,
            avatar_url: avatarUrl,
            avatar_base64: row.avatar_b64 || "",
            status,
            pending_direction: pendingDirection
          };
        });

        return jsonResp({ success: true, users });
      } catch (e) {
        return jsonResp({ success: false, users: [], message: e.message }, 500);
      }
    }

    if (path === "/friends/list" && request.method === "GET") {
      let uKey = cleanKey(url.searchParams.get("user"));
      const emailParam = cleanEmail(url.searchParams.get("email"));
      if (!uKey && emailParam) {
        const uRow = await env.DB.prepare("SELECT username FROM users WHERE email = ?").bind(emailParam).first();
        if (uRow) uKey = uRow.username;
      }
      if (!uKey) return jsonResp({ success: false, friends: [], requests: [], invites: [] }, 400);

      // Single JOIN query gets friends + real displayName + real compressed avatar!
      const fRows = await env.DB.prepare(
        `SELECT f.friend_key, f.friend_display_name, f.friend_email,
                u.full_name AS real_name, u.email AS real_email, u.avatar_b64 AS avatar_b64
         FROM friendships f
         LEFT JOIN users u ON u.username = f.friend_key
         WHERE f.user_key = ?
         ORDER BY f.created_at DESC`
      ).bind(uKey).all();

      const friendKeys = (fRows.results || []).map(r => r.friend_key);
      let presenceMap = {};
      if (friendKeys.length > 0 && env.ROOM_HUB) {
        try {
          const pId = env.ROOM_HUB.idFromName("__PRESENCE_HUB__");
          const pStub = env.ROOM_HUB.get(pId);
          const pResp = await pStub.fetch("https://internal/internal/presence/batch", {
            method: "POST",
            headers: { "Content-Type": "application/json" },
            body: JSON.stringify({ users: friendKeys })
          });
          if (pResp.ok) {
            const pj = await pResp.json();
            presenceMap = pj.presence || {};
          }
        } catch (_) {}
      }

      const enrichedFriends = (fRows.results || []).map(r => {
        const p = presenceMap[r.friend_key];
        const isOnline = !!(p && p.isOnline);
        return {
          username: r.friend_key,
          displayName: (p && p.displayName) || r.real_name || r.friend_display_name || r.friend_key,
          email: (p && p.email) || r.real_email || r.friend_email || "",
          isOnline,
          lastSeenAt: (p && p.lastSeenAt) || 0,
          activeRoomCode: isOnline ? ((p && p.activeRoomCode) || "") : "",
          activeRoomTitle: isOnline ? ((p && p.activeRoomTitle) || "") : "",
          avatarBase64: r.avatar_b64 || ""
        };
      });

      const reqRows = await env.DB.prepare(
        `SELECT from_user_key, from_display_name, from_email, created_at
         FROM friend_requests WHERE to_user_key = ? ORDER BY created_at DESC LIMIT 50`
      ).bind(uKey).all();

      const cutoff = Date.now() - 15 * 60 * 1000;
      const invRows = await env.DB.prepare(
        `SELECT invite_id, from_user_key, from_display_name, room_code, room_name, stream_title, created_at
         FROM room_invites WHERE to_user_key = ? AND created_at > ? ORDER BY created_at DESC LIMIT 10`
      ).bind(uKey, cutoff).all();

      return jsonResp({
        success: true,
        friends: enrichedFriends,
        requests: (reqRows.results || []).map(r => ({
          fromUsername: r.from_user_key,
          fromDisplayName: r.from_display_name || r.from_user_key,
          fromEmail: r.from_email || "",
          createdAt: r.created_at
        })),
        invites: (invRows.results || []).map(r => ({
          inviteId: r.invite_id,
          fromUsername: r.from_user_key,
          fromDisplayName: r.from_display_name || r.from_user_key,
          roomCode: r.room_code,
          roomName: r.room_name,
          streamTitle: r.stream_title,
          createdAt: r.created_at
        }))
      });
    }

    if (path === "/friends/request" && request.method === "POST") {
      try {
        const body = await request.json();
        const lang = body.lang || "ar";
        const fromUser = cleanKey(body.fromUsername);
        const fromName = (body.fromDisplayName || fromUser).toString().trim();
        const fromEmail = cleanEmail(body.fromEmail);
        let targetKey = cleanKey(body.target);

        if (!fromUser || !targetKey) {
          return jsonResp({ success: false, message: trSocial(lang, "enter_user_or_email") }, 400);
        }
        if (targetKey.includes("@")) {
          const found = await env.DB.prepare("SELECT username FROM users WHERE email = ?").bind(targetKey).first();
          if (found) targetKey = found.username;
        }
        if (targetKey === fromUser) {
          return jsonResp({ success: false, message: trSocial(lang, "cannot_add_self") }, 400);
        }

        const alreadyFriend = await env.DB.prepare(
          "SELECT 1 FROM friendships WHERE user_key = ? AND friend_key = ?"
        ).bind(targetKey, fromUser).first();
        if (alreadyFriend) {
          return jsonResp({ success: false, message: trSocial(lang, "already_friends") }, 409);
        }

        await env.DB.prepare(
          `INSERT OR REPLACE INTO friend_requests (to_user_key, from_user_key, from_display_name, from_email, created_at)
           VALUES (?, ?, ?, ?, ?)`
        ).bind(targetKey, fromUser, fromName, fromEmail, Date.now()).run();

        return jsonResp({ success: true, message: trSocial(lang, "req_sent", { user: targetKey }) });
      } catch (e) {
        return jsonResp({ success: false, message: e.message }, 400);
      }
    }

    if (path === "/friends/respond" && request.method === "POST") {
      try {
        const body = await request.json();
        const lang = body.lang || "ar";
        const me = cleanKey(body.username);
        const myName = (body.displayName || me).toString().trim();
        const fromUser = cleanKey(body.fromUsername);
        const accept = !!body.accept;
        if (!me || !fromUser) return jsonResp({ success: false, message: trSocial(lang, "missing_data") }, 400);

        const reqRow = await env.DB.prepare(
          "SELECT from_display_name, from_email FROM friend_requests WHERE to_user_key = ? AND from_user_key = ?"
        ).bind(me, fromUser).first();

        await env.DB.prepare(
          "DELETE FROM friend_requests WHERE to_user_key = ? AND from_user_key = ?"
        ).bind(me, fromUser).run();

        if (accept) {
          const now = Date.now();
          await env.DB.batch([
            env.DB.prepare(
              `INSERT OR IGNORE INTO friendships (user_key, friend_key, friend_display_name, friend_email, created_at)
               VALUES (?, ?, ?, ?, ?)`
            ).bind(me, fromUser, (reqRow && reqRow.from_display_name) || fromUser, (reqRow && reqRow.from_email) || "", now),
            env.DB.prepare(
              `INSERT OR IGNORE INTO friendships (user_key, friend_key, friend_display_name, friend_email, created_at)
               VALUES (?, ?, ?, '', ?)`
            ).bind(fromUser, me, myName, now)
          ]);
        }

        return jsonResp({ success: true, message: trSocial(lang, accept ? "req_accepted" : "req_declined") });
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
        await env.DB.batch([
          env.DB.prepare("DELETE FROM friendships WHERE user_key = ? AND friend_key = ?").bind(me, friend),
          env.DB.prepare("DELETE FROM friendships WHERE user_key = ? AND friend_key = ?").bind(friend, me)
        ]);
        return jsonResp({ success: true });
      } catch (e) {
        return jsonResp({ success: false, message: e.message }, 400);
      }
    }

    if (path === "/friends/invite" && request.method === "POST") {
      try {
        const body = await request.json();
        const lang = body.lang || "ar";
        const toUser = cleanKey(body.toUsername);
        const fromUser = cleanKey(body.fromUsername);
        const roomCode = (body.roomCode || "").toString().toUpperCase().trim();
        if (!toUser || !roomCode) return jsonResp({ success: false, message: trSocial(lang, "missing_data") }, 400);

        const inviteId = "INV_" + Date.now() + "_" + Math.floor(Math.random() * 1000);
        await env.DB.batch([
          env.DB.prepare("DELETE FROM room_invites WHERE to_user_key = ? AND room_code = ?").bind(toUser, roomCode),
          env.DB.prepare(
            `INSERT INTO room_invites (invite_id, to_user_key, from_user_key, from_display_name, room_code, room_name, stream_title, created_at)
             VALUES (?, ?, ?, ?, ?, ?, ?, ?)`
          ).bind(
            inviteId, toUser, fromUser,
            (body.fromDisplayName || fromUser).toString().trim(),
            roomCode,
            (body.roomName || ("Room #" + roomCode)).toString().trim(),
            (body.streamTitle || "").toString().trim(),
            Date.now()
          )
        ]);
        return jsonResp({ success: true, message: trSocial(lang, "invite_sent", { user: toUser }) });
      } catch (e) {
        return jsonResp({ success: false, message: e.message }, 400);
      }
    }

    if (path === "/friends/invite/dismiss" && request.method === "POST") {
      try {
        const body = await request.json();
        const me = cleanKey(body.username);
        const inviteId = (body.inviteId || "").toString();
        await env.DB.prepare("DELETE FROM room_invites WHERE to_user_key = ? AND invite_id = ?").bind(me, inviteId).run();
        return jsonResp({ success: true });
      } catch (e) {
        return jsonResp({ success: false }, 400);
      }
    }

    // ==================== 4. WATCH TOGETHER ROOMS, /join/CODE & WEBSOCKET ====================
    if ((path.startsWith("/join/") || path === "/watch") && request.method === "GET") {
      const codeRaw = path.startsWith("/join/")
        ? path.slice("/join/".length).split("/")[0]
        : (url.searchParams.get("code") || url.searchParams.get("room") || "");
      const code = codeRaw.toUpperCase().trim();
      let roomInfo = { found: false };
      if (code && env.ROOM_HUB) {
        try {
          const id = env.ROOM_HUB.idFromName("__ROOMS_REGISTRY__");
          const stub = env.ROOM_HUB.get(id);
          const r = await stub.fetch("https://internal/internal/room-meta?code=" + encodeURIComponent(code));
          if (r.ok) roomInfo = await r.json();
        } catch (_) {}
      }
      return new Response(renderInviteLandingPage(code || "REYZO", roomInfo), {
        status: 200,
        headers: { "Content-Type": "text/html; charset=utf-8", "Cache-Control": "no-store" }
      });
    }

    if (path === "/ws/room") {
      const roomId = (url.searchParams.get("roomId") || "DEFAULT").toUpperCase().trim();
      if (!env.ROOM_HUB) return jsonResp({ success: false, message: "ROOM_HUB missing" }, 500);
      const id = env.ROOM_HUB.idFromName("room:" + roomId);
      const stub = env.ROOM_HUB.get(id);
      return stub.fetch(request);
    }

    if (path.startsWith("/api/watch/")) {
      if (!env.ROOM_HUB) return jsonResp({ status: "error", message: "ROOM_HUB missing" }, 500);
      if ((path === "/api/watch/create" || path === "/api/watch/join") && request.method === "POST") {
        const claims = await extractAuthClaims(request, env);
        if (claims && (claims.sub || claims.email)) {
          const uRow = claims.sub
            ? await env.DB.prepare("SELECT is_banned, ban_reason FROM users WHERE id = ?").bind(claims.sub).first()
            : await env.DB.prepare("SELECT is_banned, ban_reason FROM users WHERE email = ?").bind(cleanEmail(claims.email)).first();
          if (uRow && uRow.is_banned) {
            return bannedResponse(uRow, jsonResp);
          }
        }
      }
      const id = env.ROOM_HUB.idFromName("__ROOMS_REGISTRY__");
      const stub = env.ROOM_HUB.get(id);
      return stub.fetch(request);
    }

    return jsonResp({ status: "NOT_FOUND" }, 404);
  }
};
