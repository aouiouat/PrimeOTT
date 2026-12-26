/**
 * REYZO AI Module (v3.4.0 — Zero-KV on Cloudflare D1 + Workers AI + Automatic Gemini 2.5 Flash Upgrade)
 *
 * Endpoints:
 *   GET  /api/ai/quota          -> Returns { enabled, used, limit, remaining, engine }
 *   POST /api/ai/chat           -> Conversational movie/series/channel assistant (chat / mood / describe / party / for_you)
 *   POST /api/ai/detail-summary -> Spoiler-free summary + family-friendly rating + 3 real TMDB similar titles
 *
 * Engine priority:
 *   1) If env.GEMINI_API_KEY is configured in Cloudflare Secrets -> Gemini 2.5 Flash (best Arabic/Algerian Darija/French)
 *      with automatic fallback to Cloudflare Workers AI if Gemini fails/throttles.
 *   2) Default zero-key mode -> Cloudflare Workers AI (@cf/meta/llama-3.3-70b-instruct-fp8-fast -> @cf/qwen/qwen2.5-7b-instruct-fast)
 */

import { loadAppConfigMap, buildStructuredConfig } from "./admin.js";

const DEFAULT_TMDB_KEY = "8265bd1679663a7ea12ac168da84d2e8";
const DEFAULT_TMDB_ALT = "8476a7ab80ad76f0936744df0430e67c";
const TMDB_IMG_POSTER = "https://image.tmdb.org/t/p/w500";
const TMDB_IMG_BACKDROP = "https://image.tmdb.org/t/p/w780";

const LIVE_TV_KEYWORDS = [
  "قناة", "قنوات", "بث", "مباشر", "مباراة", "مباريات", "رياضة", "رياضية", "كورة", "كرة",
  "أخبار", "اخبار", "قرآن", "أطفال", "اطفال", "وثائقي", "تلفاز", "تلفزيون", "شاشة",
  "bein", "beinsport", "ssc", "canal", "mbc", "rotana", "osn", "shahid", "aljazeera", "alarabiya",
  "rmc", "tf1", "france", "m6", "eurosport", "espn", "sky", "dazn", "bt sport", "fox", "cnn", "bbc",
  "chaine", "chaîne", "chaines", "chaînes", "direct", "sport", "match", "foot", "football", "infos",
  "channel", "channels", "live tv", "live", "sports", "news", "stream", "iptv", "tv"
];

function utcDayKey() {
  return new Date().toISOString().slice(0, 10); // YYYY-MM-DD
}

function normLang(raw) {
  const l = (raw || "ar").toString().trim().toLowerCase().slice(0, 2);
  return l === "fr" || l === "en" ? l : "ar";
}

function langName(lang) {
  if (lang === "fr") return "French";
  if (lang === "en") return "English";
  return "Arabic (friendly, natural Arabic; if the user writes in Algerian Darija, understand it effortlessly and reply warmly in clear Arabic/light Darija)";
}

function localizedSystemMessage(lang, code) {
  const msgs = {
    disabled: {
      ar: "ميزة REYZO AI متوقفة مؤقتاً من قِبل الإدارة.",
      fr: "REYZO AI est temporairement désactivé par l'administration.",
      en: "REYZO AI is temporarily disabled by the admin."
    },
    limit: {
      ar: "لقد وصلت إلى الحد اليومي لرسائل REYZO AI. جرّب مجدداً غداً!",
      fr: "Vous avez atteint votre limite quotidienne REYZO AI. Réessayez demain !",
      en: "You have reached your daily REYZO AI message limit. Try again tomorrow!"
    },
    unavailable: {
      ar: "المساعد الذكي مشغول حالياً، يرجى المحاولة بعد لحظات.",
      fr: "L'assistant IA est momentanément indisponible, veuillez réessayer.",
      en: "AI assistant is momentarily busy, please try again shortly."
    },
    empty: {
      ar: "اكتب سؤالك أو صف الفيلم الذي تبحث عنه.",
      fr: "Écrivez votre question ou décrivez le film que vous cherchez.",
      en: "Please enter a question or describe the movie you are looking for."
    }
  };
  return (msgs[code] && msgs[code][lang]) || (msgs[code] && msgs[code].en) || "Error";
}

async function resolveUserKey(request, body, env, helpers) {
  const { extractAuthClaims, cleanKey } = helpers;
  try {
    const claims = await extractAuthClaims(request, env);
    if (claims && (claims.username || claims.email || claims.sub)) {
      const k = cleanKey(claims.username || claims.email || `uid_${claims.sub}`);
      if (k) return { userKey: `u:${k}`, role: (claims.role || "USER").toUpperCase() };
    }
  } catch (_) {}

  const bodyUser = cleanKey(body?.userKey || body?.username || body?.email || "");
  if (bodyUser) return { userKey: `u:${bodyUser}`, role: "USER" };

  const devId = (body?.deviceId || body?.device_id || "").toString().trim().replace(/[^a-zA-Z0-9_.-]/g, "").slice(0, 48);
  if (devId) return { userKey: `d:${devId}`, role: "USER" };

  const ip = (request.headers.get("CF-Connecting-IP") || request.headers.get("X-Forwarded-For") || "guest").split(",")[0].trim();
  return { userKey: `ip:${ip.slice(0, 40)}`, role: "USER" };
}

async function getDailyUsage(db, userKey, dayKey) {
  try {
    const row = await db.prepare(
      "SELECT count FROM ai_usage_daily WHERE user_key = ? AND day_key = ? LIMIT 1"
    ).bind(userKey, dayKey).first();
    return Number(row?.count || 0);
  } catch (_) {
    return 0;
  }
}

async function incrementDailyUsage(db, userKey, dayKey) {
  const now = Date.now();
  try {
    await db.prepare(
      `INSERT INTO ai_usage_daily (user_key, day_key, count, updated_at)
       VALUES (?, ?, 1, ?)
       ON CONFLICT(user_key, day_key) DO UPDATE SET count = count + 1, updated_at = excluded.updated_at`
    ).bind(userKey, dayKey, now).run();
    return await getDailyUsage(db, userKey, dayKey);
  } catch (_) {
    return 1;
  }
}

async function readAiCache(db, cacheKey) {
  try {
    const now = Date.now();
    const row = await db.prepare(
      "SELECT response_json, expires_at FROM ai_response_cache WHERE cache_key = ? LIMIT 1"
    ).bind(cacheKey).first();
    if (!row || !row.response_json) return null;
    if (Number(row.expires_at || 0) <= now) return null;
    return JSON.parse(row.response_json);
  } catch (_) {
    return null;
  }
}

async function writeAiCache(db, cacheKey, lang, dataObj, ttlMs) {
  try {
    const now = Date.now();
    const expiresAt = now + ttlMs;
    await db.prepare(
      `INSERT INTO ai_response_cache (cache_key, response_json, lang, created_at, expires_at)
       VALUES (?, ?, ?, ?, ?)
       ON CONFLICT(cache_key) DO UPDATE SET response_json = excluded.response_json, lang = excluded.lang, created_at = excluded.created_at, expires_at = excluded.expires_at`
    ).bind(cacheKey, JSON.stringify(dataObj), lang, now, expiresAt).run();
    // Opportunistic prune (~5% of writes) to keep D1 compact
    if (Math.random() < 0.05) {
      await db.prepare("DELETE FROM ai_response_cache WHERE expires_at < ?").bind(now).run().catch(() => {});
    }
  } catch (_) {}
}

function extractJsonObject(rawText) {
  if (!rawText) return null;
  if (typeof rawText === "object") return rawText;
  const s = String(rawText).trim();
  try {
    return JSON.parse(s);
  } catch (_) {}
  const fenced = s.match(/```(?:json)?\s*([\s\S]*?)```/i);
  if (fenced && fenced[1]) {
    try {
      return JSON.parse(fenced[1].trim());
    } catch (_) {}
  }
  const firstBrace = s.indexOf("{");
  const lastBrace = s.lastIndexOf("}");
  if (firstBrace >= 0 && lastBrace > firstBrace) {
    try {
      return JSON.parse(s.slice(firstBrace, lastBrace + 1));
    } catch (_) {}
  }
  return null;
}

async function callGeminiJson(env, systemPrompt, userPrompt) {
  if (!env.GEMINI_API_KEY) return null;
  const url = `https://generativelanguage.googleapis.com/v1beta/models/gemini-2.5-flash:generateContent?key=${encodeURIComponent(env.GEMINI_API_KEY)}`;
  const controller = new AbortController();
  const timer = setTimeout(() => controller.abort(), 14000);
  try {
    const resp = await fetch(url, {
      method: "POST",
      signal: controller.signal,
      headers: { "Content-Type": "application/json" },
      body: JSON.stringify({
        systemInstruction: { parts: [{ text: systemPrompt }] },
        contents: [{ role: "user", parts: [{ text: userPrompt }] }],
        generationConfig: {
          temperature: 0.65,
          maxOutputTokens: 1200,
          responseMimeType: "application/json"
        }
      })
    });
    clearTimeout(timer);
    if (!resp.ok) return null;
    const data = await resp.json();
    const text = data?.candidates?.[0]?.content?.parts?.[0]?.text || "";
    const parsed = extractJsonObject(text);
    return parsed ? { engine: "gemini-2.5-flash", data: parsed } : null;
  } catch (_) {
    clearTimeout(timer);
    return null;
  }
}

async function callWorkersAiJson(env, systemPrompt, userPrompt) {
  if (!env.AI || typeof env.AI.run !== "function") return null;
  const models = [
    "@cf/meta/llama-3.3-70b-instruct-fp8-fast",
    "@cf/qwen/qwen2.5-7b-instruct-fast",
    "@cf/meta/llama-3.1-8b-instruct"
  ];
  for (const model of models) {
    try {
      const res = await env.AI.run(model, {
        messages: [
          { role: "system", content: systemPrompt },
          { role: "user", content: userPrompt }
        ],
        max_tokens: 1100,
        temperature: 0.6
      });
      const raw = res?.response ?? res?.result?.response ?? (typeof res === "string" ? res : "");
      const parsed = extractJsonObject(raw);
      if (parsed) {
        return { engine: `workers-ai:${model.split("/").pop()}`, data: parsed };
      }
    } catch (_) {
      // Try next fallback model
    }
  }
  return null;
}

async function runStructuredAi(env, systemPrompt, userPrompt) {
  // If GEMINI_API_KEY is configured in Cloudflare Secrets, prefer Gemini 2.5 Flash first
  if (env.GEMINI_API_KEY) {
    const gem = await callGeminiJson(env, systemPrompt, userPrompt);
    if (gem) return gem;
  }
  // Default free built-in Cloudflare Workers AI
  const cf = await callWorkersAiJson(env, systemPrompt, userPrompt);
  if (cf) return cf;
  return null;
}

// ==================== TMDB VERIFICATION & HIDDEN FILTER ====================
async function getHiddenVodSet(db) {
  const hidden = new Set();
  try {
    const rows = await db.prepare("SELECT tmdb_id, media_type FROM vod_overrides WHERE is_hidden = 1").all();
    for (const r of (rows.results || [])) {
      hidden.add(`${r.media_type}:${r.tmdb_id}`);
    }
  } catch (_) {}
  return hidden;
}

async function searchTmdbOne(env, item, lang) {
  const title = (item?.title || item?.name || "").toString().trim();
  if (!title) return null;
  const rawType = (item?.media_type || item?.type || "movie").toString().toLowerCase();
  const preferredType = rawType === "tv" || rawType === "series" ? "tv" : "movie";
  const year = (item?.year || "").toString().replace(/[^0-9]/g, "").slice(0, 4);
  const tmdbLang = lang === "fr" ? "fr-FR" : (lang === "en" ? "en-US" : "ar-SA");
  const apiKey = env.TMDB_API_KEY || DEFAULT_TMDB_KEY;

  const tryFetch = async (endpoint, queryTitle, yr) => {
    const qs = new URLSearchParams({
      api_key: apiKey,
      query: queryTitle,
      language: tmdbLang,
      include_adult: "false"
    });
    if (yr) {
      if (endpoint === "movie") qs.set("year", yr);
      else qs.set("first_air_date_year", yr);
    }
    const controller = new AbortController();
    const timer = setTimeout(() => controller.abort(), 4500);
    try {
      const r = await fetch(`https://api.themoviedb.org/3/search/${endpoint}?${qs.toString()}`, {
        signal: controller.signal,
        headers: { "User-Agent": "REYZO-App/3.4" }
      });
      clearTimeout(timer);
      if (!r.ok) return null;
      const d = await r.json();
      const results = Array.isArray(d.results) ? d.results : [];
      if (results.length === 0) return null;
      // Prefer an item that actually has a poster
      return results.find(x => x && x.poster_path) || results[0];
    } catch (_) {
      clearTimeout(timer);
      return null;
    }
  };

  let hit = await tryFetch(preferredType, title, year);
  let resolvedType = preferredType;
  if (!hit && year) {
    hit = await tryFetch(preferredType, title, "");
  }
  if (!hit) {
    const altType = preferredType === "movie" ? "tv" : "movie";
    hit = await tryFetch(altType, title, year) || await tryFetch(altType, title, "");
    if (hit) resolvedType = altType;
  }
  if (!hit || !hit.id) return null;

  const relDate = String(hit.release_date || hit.first_air_date || "");
  const rating = Number(hit.vote_average || 0);
  return {
    tmdb_id: String(hit.id),
    media_type: resolvedType,
    title: String(hit.title || hit.name || title),
    original_title: String(hit.original_title || hit.original_name || title),
    year: relDate ? relDate.slice(0, 4) : (year || ""),
    rating: Math.round(rating * 10) / 10,
    poster_url: hit.poster_path ? (TMDB_IMG_POSTER + hit.poster_path) : "",
    backdrop_url: hit.backdrop_path ? (TMDB_IMG_BACKDROP + hit.backdrop_path) : "",
    overview: String(hit.overview || "").slice(0, 260),
    reason: (item?.reason || "").toString().trim().slice(0, 180)
  };
}

async function verifyRecommendationsWithTmdb(env, rawItems, lang, maxCount = 5, excludeTmdbId = "") {
  if (!Array.isArray(rawItems) || rawItems.length === 0) return [];
  const hiddenSet = await getHiddenVodSet(env.DB);
  const candidates = rawItems.slice(0, Math.min(rawItems.length, maxCount + 3));
  const resolved = await Promise.all(candidates.map(item => searchTmdbOne(env, item, lang)));

  const seen = new Set();
  const out = [];
  for (const r of resolved) {
    if (!r || !r.tmdb_id) continue;
    if (excludeTmdbId && r.tmdb_id === String(excludeTmdbId)) continue;
    const key = `${r.media_type}:${r.tmdb_id}`;
    if (hiddenSet.has(key) || seen.has(key)) continue;
    seen.add(key);
    out.push(r);
    if (out.length >= maxCount) break;
  }
  return out;
}

// ==================== D1 LIVE CHANNELS MATCHING ====================
function looksLikeLiveChannelQuery(text) {
  const lower = (text || "").toString().toLowerCase();
  return LIVE_TV_KEYWORDS.some(k => lower.includes(k));
}

async function matchLiveChannelsInD1(db, message, aiKeywords = []) {
  try {
    const rawTerms = [];
    if (Array.isArray(aiKeywords)) {
      for (const kw of aiKeywords) {
        const s = (kw || "").toString().trim().toLowerCase();
        if (s.length >= 2) rawTerms.push(s);
      }
    }
    const cleanWords = (message || "")
      .toString()
      .toLowerCase()
      .replace(/[^\p{L}\p{N}\s+]/gu, " ")
      .split(/\s+/)
      .filter(w => w.length >= 2);

    // Map Arabic/French/Darija category synonyms to common IPTV channel/category terms
    const synonymMap = [
      { keys: ["رياضة", "رياضية", "كورة", "كرة", "مباراة", "مباريات", "sport", "sports", "foot", "football", "match"], adds: ["sport", "bein", "ssc", "canal", "rmc", "eurosport", "dazn"] },
      { keys: ["أخبار", "اخبار", "news", "infos"], adds: ["news", "jazeera", "arabiya", "france 24", "cnn", "bbc", "sky"] },
      { keys: ["أطفال", "اطفال", "كرتون", "kids", "enfants", "cartoon"], adds: ["kids", "cartoon", "disney", "spacetoon", "mbc 3", "jeem"] },
      { keys: ["أفلام", "افلام", "سينما", "cinema", "cinéma", "films", "movies"], adds: ["mbc 2", "mbc max", "osn", "rotana", "cinema", "action", "canal"] },
      { keys: ["فرنسية", "فرنسي", "france", "français", "francais"], adds: ["fr", "tf1", "france", "m6", "canal", "rmc"] },
      { keys: ["عربية", "عربي", "arabe", "arabic"], adds: ["mbc", "rotana", "bein", "osn", "jazeera", "ar"] }
    ];

    const tokens = new Set([...rawTerms, ...cleanWords]);
    for (const entry of synonymMap) {
      if (entry.keys.some(k => cleanWords.includes(k) || (message || "").toLowerCase().includes(k))) {
        for (const a of entry.adds) tokens.add(a);
      }
    }

    const rows = await db.prepare(
      `SELECT c.id, c.category_id, c.name, c.logo_url, c.sources_json, cat.name AS category_name
       FROM live_channels c
       LEFT JOIN live_categories cat ON cat.id = c.category_id
       WHERE c.is_hidden = 0 AND c.is_broken = 0 AND (cat.is_hidden IS NULL OR cat.is_hidden = 0)
       ORDER BY COALESCE(cat.sort_order, 9999) ASC, c.sort_order ASC, c.name ASC
       LIMIT 350`
    ).all();

    const scored = [];
    for (const r of (rows.results || [])) {
      let sources = [];
      try {
        sources = JSON.parse(r.sources_json || "[]");
      } catch (_) {}
      if (!Array.isArray(sources) || sources.length === 0) continue;
      const hay = `${r.name || ""} ${r.category_name || ""}`.toLowerCase();
      let score = 0;
      for (const tok of tokens) {
        if (tok.length < 2) continue;
        if (hay.includes(tok)) {
          score += tok.length >= 4 ? 3 : 2;
        }
      }
      if (score > 0) {
        scored.push({
          score,
          id: r.id,
          category_id: r.category_id,
          category_name: r.category_name || "",
          name: r.name,
          logo_url: r.logo_url || "",
          stream_url: sources[0]?.url || "",
          sources
        });
      }
    }

    // If user asked generally about live channels ("قنوات", "live tv") and no keyword matched, return top 6 channels
    if (scored.length === 0 && looksLikeLiveChannelQuery(message)) {
      for (const r of (rows.results || []).slice(0, 6)) {
        let sources = [];
        try { sources = JSON.parse(r.sources_json || "[]"); } catch (_) {}
        if (!Array.isArray(sources) || sources.length === 0) continue;
        scored.push({
          score: 1,
          id: r.id,
          category_id: r.category_id,
          category_name: r.category_name || "",
          name: r.name,
          logo_url: r.logo_url || "",
          stream_url: sources[0]?.url || "",
          sources
        });
      }
    }

    scored.sort((a, b) => b.score - a.score);
    return scored.slice(0, 6).map(({ score, ...rest }) => rest);
  } catch (_) {
    return [];
  }
}

// ==================== ROUTE HANDLER ====================
export async function handleAiRoutes(request, env, url, path, helpers) {
  const { jsonResp, sha256Hex } = helpers;

  // 1. GET /api/ai/quota
  if (path === "/api/ai/quota" && request.method === "GET") {
    const { map } = await loadAppConfigMap(env.DB);
    const cfg = buildStructuredConfig(map);
    const fakeBody = {
      userKey: url.searchParams.get("user") || "",
      deviceId: url.searchParams.get("device_id") || ""
    };
    const { userKey, role } = await resolveUserKey(request, fakeBody, env, helpers);
    const dayKey = utcDayKey();
    const used = await getDailyUsage(env.DB, userKey, dayKey);
    const isAdmin = role === "ADMIN" || role === "SUPER_ADMIN";
    const limit = isAdmin ? Math.max(cfg.ai_daily_limit, 100) : cfg.ai_daily_limit;
    return jsonResp({
      status: "success",
      enabled: !!cfg.ai_enabled,
      engine: env.GEMINI_API_KEY ? "gemini-2.5-flash" : "cloudflare-workers-ai",
      used,
      limit,
      remaining: Math.max(0, limit - used)
    });
  }

  // 2. POST /api/ai/chat
  if (path === "/api/ai/chat" && request.method === "POST") {
    try {
      const body = await request.json();
      const lang = normLang(body.lang);
      const mode = (body.mode || "chat").toString().toLowerCase().trim(); // chat | mood | describe | party | for_you
      const message = (body.message || "").toString().trim().slice(0, 600);
      const history = Array.isArray(body.history) ? body.history.slice(-4) : [];
      const favorites = Array.isArray(body.favorites) ? body.favorites.slice(0, 12).map(x => String(x || "").trim()).filter(Boolean) : [];
      const recent = Array.isArray(body.recent) ? body.recent.slice(0, 10).map(x => String(x || "").trim()).filter(Boolean) : [];

      if (!message && mode !== "for_you" && mode !== "party") {
        return jsonResp({ status: "error", message: localizedSystemMessage(lang, "empty") }, 400);
      }

      const { map } = await loadAppConfigMap(env.DB);
      const cfg = buildStructuredConfig(map);
      if (!cfg.ai_enabled) {
        return jsonResp({ status: "disabled", errorType: "AI_DISABLED", message: localizedSystemMessage(lang, "disabled") }, 403);
      }

      const { userKey, role } = await resolveUserKey(request, body, env, helpers);
      const dayKey = utcDayKey();
      const isAdmin = role === "ADMIN" || role === "SUPER_ADMIN";
      const limit = isAdmin ? Math.max(cfg.ai_daily_limit, 100) : cfg.ai_daily_limit;
      const currentUsed = await getDailyUsage(env.DB, userKey, dayKey);

      if (currentUsed >= limit && mode !== "for_you") {
        return jsonResp({
          status: "limit_reached",
          errorType: "AI_LIMIT_REACHED",
          message: localizedSystemMessage(lang, "limit"),
          quota: { used: currentUsed, limit, remaining: 0 }
        }, 429);
      }

      // Check cache for common single-turn queries (mood chips, party picks, repeated questions)
      const isCacheable = history.length === 0 && mode !== "for_you" && message.length <= 160;
      let cacheKey = "";
      if (isCacheable) {
        const normKey = `${mode}|${lang}|${message.toLowerCase().replace(/\s+/g, " ")}`;
        cacheKey = "chat_" + (await sha256Hex(normKey)).slice(0, 32);
        const cached = await readAiCache(env.DB, cacheKey);
        if (cached) {
          // Live channels are always fresh from D1 even on cached replies
          let liveChannels = [];
          if (looksLikeLiveChannelQuery(message) || (Array.isArray(cached.channel_keywords) && cached.channel_keywords.length > 0)) {
            liveChannels = await matchLiveChannelsInD1(env.DB, message, cached.channel_keywords || []);
          }
          const usedAfter = mode === "for_you" ? currentUsed : await incrementDailyUsage(env.DB, userKey, dayKey);
          return jsonResp({
            status: "success",
            engine: cached.engine || "cache",
            cached: true,
            reply: cached.reply || "",
            recommendations: cached.recommendations || [],
            live_channels: liveChannels,
            quota: { used: usedAfter, limit, remaining: Math.max(0, limit - usedAfter) }
          });
        }
      }

      // Build smart multilingual prompt tailored to mode (auto-matches the user's own language regardless of app UI language!)
      const recCount = mode === "party" ? 3 : (mode === "for_you" ? 6 : 4);
      const hasFreeText = message.length > 0 && mode !== "for_you";
      const languageRule = hasFreeText
        ? `CRITICAL MULTILINGUAL RULE: Automatically detect the EXACT language and dialect of the user's message — you fluently understand ALL world languages and dialects including Algerian Darija (الدارجة الجزائرية), Maghrebi Arabizi (e.g. "3tini film chbab", "wach netfarrej"), Modern Standard Arabic, French, English, Spanish, Turkish, German, Italian, Portuguese, Amazigh/Tamazight, etc., EVEN IF the user mixes languages (e.g. Darija + French). ALWAYS write "reply" and every "reason" in the EXACT same language/dialect the user spoke or wrote — NEVER force the app UI language if the user spoke another language! Only fall back to ${langName(lang)} if the user's language is completely ambiguous.`
        : `Language for "reply" and "reason": ${langName(lang)}.`;

      const systemPrompt = `You are REYZO AI, the smart multilingual cinema & live TV assistant inside the REYZO streaming app.
You understand EVERY spoken and written human language, including Algerian Darija, Arabizi (Latin-script Arabic with numbers like 3/7/9), Arabic, French, English, Spanish, Turkish, German, Italian, and mixed Franco-Arabic speech effortlessly.
ALWAYS respond with STRICT valid JSON ONLY (no markdown outside JSON, no extra commentary).
${languageRule}

Required JSON schema:
{
  "reply": "Short, warm, engaging 1-2 sentence response in the user's detected language/dialect.",
  "recommendations": [
    {
      "title": "Exact official English or original title for TMDB search (e.g. Inception, Breaking Bad)",
      "media_type": "movie" or "tv",
      "year": "YYYY",
      "reason": "One punchy line in the user's detected language/dialect explaining why it matches"
    }
  ],
  "channel_keywords": ["optional keywords if user asks for Live TV / sports / news channels, e.g. bein, sport, mbc; otherwise []"]
}

Rules:
- Recommend ONLY real, well-known, already-released movies or TV series (released <= 2025) so they exist on TMDB.
- Return up to ${recCount} strong, diverse recommendations (unless the user ONLY asked for Live TV channels, in which case recommendations can be [] and channel_keywords must list relevant channel search words).
- If the user describes a movie whose name they forgot ("describe-to-find"), identify the exact movie(s) first and explain briefly why it matches their scene description.
- If mode is "party", pick crowd-pleasing, exciting movies great for watching together with friends!
- Never include spoilers in "reply" or "reason".`;

      let userPrompt = "";
      if (mode === "for_you") {
        const favStr = favorites.length ? favorites.join(", ") : "popular thriller, sci-fi & action hits";
        const recStr = recent.length ? recent.join(", ") : "none";
        userPrompt = `Mode: PERSONALIZED FOR YOU.
User's My List favorites: ${favStr}.
User's recently watched: ${recStr}.
Recommend ${recCount} real movies/series tailored to their taste that are NOT already in their list. Reply in ${langName(lang)}.`;
      } else if (mode === "party") {
        userPrompt = `Mode: WATCH TOGETHER PARTY NIGHT.
User request: ${message || "Suggest 3 awesome, fun, gripping movies for a Watch Together night with friends!"}
Recommend exactly 3 great group-watch movies.`;
      } else {
        const histText = history.length
          ? "Recent conversation:\n" + history.map(h => `${h.role === "assistant" ? "REYZO AI" : "User"}: ${String(h.text || "").slice(0, 200)}`).join("\n") + "\n\n"
          : "";
        userPrompt = `${histText}Mode: ${mode.toUpperCase()}\nUser message: ${message}`;
      }

      const aiRes = await runStructuredAi(env, systemPrompt, userPrompt);
      if (!aiRes || !aiRes.data) {
        return jsonResp({ status: "error", message: localizedSystemMessage(lang, "unavailable") }, 503);
      }

      const parsed = aiRes.data;
      const replyText = (parsed.reply || "").toString().trim().slice(0, 500);
      const rawRecs = Array.isArray(parsed.recommendations) ? parsed.recommendations : [];
      const chKeywords = Array.isArray(parsed.channel_keywords) ? parsed.channel_keywords : [];

      const wantLive = looksLikeLiveChannelQuery(message) || chKeywords.length > 0;
      const [recommendations, liveChannels] = await Promise.all([
        verifyRecommendationsWithTmdb(env, rawRecs, lang, recCount),
        wantLive ? matchLiveChannelsInD1(env.DB, message, chKeywords) : Promise.resolve([])
      ]);

      const usedAfter = mode === "for_you"
        ? currentUsed
        : await incrementDailyUsage(env.DB, userKey, dayKey);

      if (isCacheable && (recommendations.length > 0 || liveChannels.length > 0)) {
        await writeAiCache(env.DB, cacheKey, lang, {
          engine: aiRes.engine,
          reply: replyText,
          recommendations,
          channel_keywords: chKeywords
        }, 6 * 3600 * 1000);
      }

      return jsonResp({
        status: "success",
        engine: aiRes.engine,
        cached: false,
        reply: replyText,
        recommendations,
        live_channels: liveChannels,
        quota: { used: usedAfter, limit, remaining: Math.max(0, limit - usedAfter) }
      });
    } catch (e) {
      return jsonResp({ status: "error", message: e.message || "AI Error" }, 500);
    }
  }

  // 3. POST /api/ai/detail-summary (Spoiler-free summary + family suitability + 3 similar playable TMDB titles)
  if (path === "/api/ai/detail-summary" && request.method === "POST") {
    try {
      const body = await request.json();
      const lang = normLang(body.lang);
      const tmdbId = (body.tmdb_id ?? body.tmdbId ?? "").toString().replace(/[^0-9]/g, "").trim();
      const mediaType = (body.media_type ?? body.mediaType ?? "movie").toString().toLowerCase() === "tv" ? "tv" : "movie";
      const title = (body.title || "").toString().trim().slice(0, 160);
      const overview = (body.overview || "").toString().trim().slice(0, 600);
      const genres = (body.genres || "").toString().trim().slice(0, 160);
      const year = (body.year || "").toString().trim().slice(0, 10);

      if (!title && !tmdbId) {
        return jsonResp({ status: "error", message: "Missing title or tmdb_id" }, 400);
      }

      const { map } = await loadAppConfigMap(env.DB);
      const cfg = buildStructuredConfig(map);
      if (!cfg.ai_enabled) {
        return jsonResp({ status: "disabled", errorType: "AI_DISABLED", message: localizedSystemMessage(lang, "disabled") }, 403);
      }

      const { userKey, role } = await resolveUserKey(request, body, env, helpers);
      const dayKey = utcDayKey();
      const isAdmin = role === "ADMIN" || role === "SUPER_ADMIN";
      const limit = isAdmin ? Math.max(cfg.ai_daily_limit, 100) : cfg.ai_daily_limit;
      const currentUsed = await getDailyUsage(env.DB, userKey, dayKey);

      const cacheKey = `detail_${mediaType}_${tmdbId || (await sha256Hex(title.toLowerCase())).slice(0, 16)}_${lang}`;
      const cached = await readAiCache(env.DB, cacheKey);
      if (cached) {
        return jsonResp({
          status: "success",
          engine: cached.engine || "cache",
          cached: true,
          summary_no_spoiler: cached.summary_no_spoiler || "",
          family_friendly: cached.family_friendly || "moderate",
          family_note: cached.family_note || "",
          vibe_tags: cached.vibe_tags || [],
          similar: cached.similar || [],
          quota: { used: currentUsed, limit, remaining: Math.max(0, limit - currentUsed) }
        });
      }

      if (currentUsed >= limit) {
        return jsonResp({
          status: "limit_reached",
          errorType: "AI_LIMIT_REACHED",
          message: localizedSystemMessage(lang, "limit"),
          quota: { used: currentUsed, limit, remaining: 0 }
        }, 429);
      }

      const systemPrompt = `You are REYZO AI inside a cinema app.
Given a movie or TV series, return STRICT valid JSON ONLY in ${langName(lang)}:
{
  "summary_no_spoiler": "Engaging 2-3 sentence spoiler-free summary in target language (NEVER reveal plot twists or ending).",
  "family_friendly": "yes" | "moderate" | "no",
  "family_note": "Short 1-sentence guidance in target language explaining if it's suitable for family viewing (e.g. violence/language/themes).",
  "vibe_tags": ["3 short mood tags in target language"],
  "similar": [
    {
      "title": "Exact official English or original title for TMDB search (different from the input title)",
      "media_type": "movie" or "tv",
      "year": "YYYY",
      "reason": "One short line in target language explaining why fans will love it"
    }
  ]
}
Return exactly 3 real, well-known similar titles released <= 2025.`;

      const userPrompt = `Title: ${title} (${year || "N/A"})\nType: ${mediaType}\nGenres: ${genres || "N/A"}\nOverview: ${overview || "N/A"}`;

      const aiRes = await runStructuredAi(env, systemPrompt, userPrompt);
      if (!aiRes || !aiRes.data) {
        return jsonResp({ status: "error", message: localizedSystemMessage(lang, "unavailable") }, 503);
      }

      const p = aiRes.data;
      const similar = await verifyRecommendationsWithTmdb(env, Array.isArray(p.similar) ? p.similar : [], lang, 3, tmdbId);
      const famRaw = (p.family_friendly || "moderate").toString().toLowerCase();
      const familyFriendly = famRaw === "yes" || famRaw === "no" ? famRaw : "moderate";
      const vibeTags = Array.isArray(p.vibe_tags) ? p.vibe_tags.slice(0, 4).map(x => String(x || "").trim()).filter(Boolean) : [];

      const payloadToCache = {
        engine: aiRes.engine,
        summary_no_spoiler: (p.summary_no_spoiler || "").toString().trim().slice(0, 600),
        family_friendly: familyFriendly,
        family_note: (p.family_note || "").toString().trim().slice(0, 240),
        vibe_tags: vibeTags,
        similar
      };

      await writeAiCache(env.DB, cacheKey, lang, payloadToCache, 48 * 3600 * 1000);
      const usedAfter = await incrementDailyUsage(env.DB, userKey, dayKey);

      return jsonResp({
        status: "success",
        engine: aiRes.engine,
        cached: false,
        ...payloadToCache,
        quota: { used: usedAfter, limit, remaining: Math.max(0, limit - usedAfter) }
      });
    } catch (e) {
      return jsonResp({ status: "error", message: e.message || "AI Error" }, 500);
    }
  }

  // 4. POST /api/ai/transcribe (Universal Voice-to-Text via Cloudflare Workers AI Whisper — works on 100% of phones even without Google Speech Services)
  if (path === "/api/ai/transcribe" && request.method === "POST") {
    try {
      const cfgMap = await loadAppConfigMap(env.DB);
      const cfg = buildStructuredConfig(cfgMap, "ar");
      const urlObj = new URL(request.url);
      let lang = normLang(urlObj.searchParams.get("lang") || "ar");

      if (!cfg.ai_enabled) {
        return jsonResp({ status: "error", error: "ai_disabled", message: localizedSystemMessage(lang, "disabled") }, 403);
      }
      if (!env.AI) {
        return jsonResp({ status: "error", message: localizedSystemMessage(lang, "unavailable") }, 503);
      }

      const contentType = (request.headers.get("Content-Type") || "").toLowerCase();
      let audioBase64 = "";
      let audioBytes = null;

      if (contentType.includes("application/json")) {
        const body = await request.json().catch(() => ({}));
        if (body.lang) lang = normLang(body.lang);
        audioBase64 = (body.audioBase64 || body.audio || "").toString().trim();
        if (audioBase64.includes(",")) audioBase64 = audioBase64.split(",").pop() || "";
        if (audioBase64.length > 4_200_000) {
          return jsonResp({ status: "error", message: "Audio too large" }, 413);
        }
      } else {
        const buf = await request.arrayBuffer();
        if (!buf || buf.byteLength < 512) {
          return jsonResp({ status: "error", message: "Audio too short" }, 400);
        }
        if (buf.byteLength > 3_000_000) {
          return jsonResp({ status: "error", message: "Audio too large" }, 413);
        }
        audioBytes = new Uint8Array(buf);
        let bin = "";
        const chunk = 0x8000;
        for (let i = 0; i < audioBytes.length; i += chunk) {
          bin += String.fromCharCode.apply(null, audioBytes.subarray(i, i + chunk));
        }
        audioBase64 = btoa(bin);
      }

      if (!audioBase64 || audioBase64.length < 100) {
        return jsonResp({ status: "error", message: "Empty audio" }, 400);
      }

      let transcript = "";
      // Primary: Whisper Large v3 Turbo with AUTOMATIC language detection (understands ALL 99+ languages:
      // Arabic, Algerian Darija, French, English, Spanish, Turkish, mixed code-switching — never locked to app UI language!)
      try {
        const res = await env.AI.run("@cf/openai/whisper-large-v3-turbo", {
          audio: audioBase64,
          task: "transcribe"
        });
        transcript = (res?.text || "").toString().trim();
      } catch (_) {}

      // Fallback: Classic Whisper (takes byte array)
      if (!transcript) {
        try {
          if (!audioBytes) {
            const rawBin = atob(audioBase64);
            audioBytes = new Uint8Array(rawBin.length);
            for (let i = 0; i < rawBin.length; i++) audioBytes[i] = rawBin.charCodeAt(i);
          }
          const res2 = await env.AI.run("@cf/openai/whisper", {
            audio: Array.from(audioBytes)
          });
          transcript = (res2?.text || "").toString().trim();
        } catch (_) {}
      }

      if (!transcript) {
        return jsonResp({ status: "error", message: localizedSystemMessage(lang, "empty") }, 422);
      }

      return jsonResp({ status: "success", text: transcript.slice(0, 500) });
    } catch (e) {
      return jsonResp({ status: "error", message: e.message || "Transcribe Error" }, 500);
    }
  }

  return null;
}
