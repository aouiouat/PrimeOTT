/**
 * REYZO Content Management Module (v3.0.0 — 100% Unified D1, Zero Legacy Panel Dependency)
 * - Public Android endpoints:
 *     GET /api/v2/catalog        (serves D1 live_categories & live_channels directly)
 *     GET /api/v2/vod-overrides  (returns hidden TMDB IDs & custom VOD overrides)
 *     GET /api/v2/vod-stream     (checks D1 vod_overrides -> blocks hidden titles, returns custom admin streams)
 *     GET /api/v2/subtitles      (native subtitle resolver via sub.wyzie.ru)
 *     POST /api/app/activate     (native activation endpoint)
 * - Admin RBAC endpoints (/api/admin/*):
 *     GET/POST /api/admin/categories, PATCH/DELETE /api/admin/categories/:id
 *     GET/POST /api/admin/channels, PATCH/DELETE /api/admin/channels/:id
 *     GET/POST /api/admin/vod-overrides, PATCH/DELETE /api/admin/vod-overrides/:id
 */

import { requireAdmin, logAudit } from "./admin.js";
import { organizeCatalogInput, parseM3uPlaylist } from "./catalog-organizer.js";

function safeJsonParse(raw, fallback) {
  try {
    const v = JSON.parse(raw);
    return v !== null && v !== undefined ? v : fallback;
  } catch (_) {
    return fallback;
  }
}

function genId(prefix) {
  const rnd = Math.floor(1000 + Math.random() * 9000);
  return `${prefix}_${Date.now()}_${rnd}`;
}

function normalizeSources(rawSources) {
  if (!Array.isArray(rawSources)) return [];
  const out = [];
  for (let i = 0; i < rawSources.length; i++) {
    const s = rawSources[i];
    if (!s || typeof s !== "object") continue;
    const url = (s.url || "").toString().trim();
    const qualities = Array.isArray(s.qualities)
      ? s.qualities
          .filter(q => q && (q.url || "").toString().trim())
          .map(q => ({
            label: (q.label || "HD").toString().trim(),
            url: (q.url || "").toString().trim()
          }))
      : [];
    if (!url && qualities.length === 0) continue;
    out.push({
      label: (s.label || `Server ${i + 1}`).toString().trim() || `Server ${i + 1}`,
      url: url || (qualities[0] ? qualities[0].url : ""),
      qualities
    });
  }
  return out;
}

function normalizeVodStreams(rawStreams) {
  if (!Array.isArray(rawStreams)) return [];
  const out = [];
  for (let i = 0; i < rawStreams.length; i++) {
    const s = rawStreams[i];
    if (!s || typeof s !== "object") continue;
    const url = (s.url || "").toString().trim();
    if (!url) continue;
    out.push({
      server_name: (s.server_name || s.label || `REYZO VIP ${i + 1}`).toString().trim(),
      url,
      referer: (s.referer || "").toString().trim(),
      origin: (s.origin || "").toString().trim(),
      user_agent: (s.user_agent || "").toString().trim(),
      is_direct: s.is_direct !== false
    });
  }
  return out;
}

function normalizeVodSubtitles(rawSubs) {
  if (!Array.isArray(rawSubs)) return [];
  const out = [];
  for (let i = 0; i < rawSubs.length; i++) {
    const s = rawSubs[i];
    if (!s || typeof s !== "object") continue;
    const url = (s.url || "").toString().trim();
    if (!url) continue;
    const lang = (s.lang || s.language || "ar").toString().trim().toLowerCase().slice(0, 8) || "ar";
    const defaultLabel = lang === "ar" ? "العربية" : (lang === "fr" ? "Français" : (lang === "en" ? "English" : lang.toUpperCase()));
    out.push({
      id: (s.id || `admin_sub_${i + 1}`).toString().trim(),
      lang,
      label: (s.label || s.display || defaultLabel).toString().trim(),
      url,
      release: (s.release || "REYZO Admin").toString().trim()
    });
  }
  return out;
}

export async function getCatalogVersion(db) {
  try {
    const row = await db.prepare("SELECT value, updated_at FROM app_config WHERE key = 'catalog_version' LIMIT 1").first();
    if (row && row.value) {
      return {
        catalog_version: String(row.value),
        updated_at: Number(row.updated_at || 0)
      };
    }
  } catch (_) {}
  return { catalog_version: "1", updated_at: 0 };
}

export async function bumpCatalogVersion(env, actor = "admin") {
  const now = Date.now();
  const nextVer = String(now);
  try {
    await env.DB.prepare(
      `INSERT INTO app_config (key, value, updated_at, updated_by)
       VALUES ('catalog_version', ?, ?, ?)
       ON CONFLICT(key) DO UPDATE SET value = excluded.value, updated_at = excluded.updated_at, updated_by = excluded.updated_by`
    ).bind(nextVer, now, String(actor || "admin")).run();
  } catch (_) {}
  return nextVer;
}

// ==================== PUBLIC ANDROID ENDPOINTS ====================
export async function handlePublicContentRoutes(request, env, url, path, helpers) {
  const { jsonResp } = helpers;

  // 0. GET /api/v2/catalog-version (Ultra-lightweight Instant Sync version check)
  if (path === "/api/v2/catalog-version" && request.method === "GET") {
    const ver = await getCatalogVersion(env.DB);
    return jsonResp({
      status: "success",
      catalog_version: ver.catalog_version,
      updated_at: ver.updated_at
    });
  }

  // 1. GET /api/v2/catalog (100% direct from D1 reyzo-db — zero stale cache)
  if (path === "/api/v2/catalog" && request.method === "GET") {
    try {
      const [catsRes, chRes, ver] = await Promise.all([
        env.DB.prepare(
          "SELECT id, name, icon_url, sort_order FROM live_categories WHERE is_hidden = 0 ORDER BY sort_order ASC, name ASC"
        ).all(),
        env.DB.prepare(
          `SELECT c.id, c.category_id, c.name, c.logo_url, c.sources_json, c.sort_order,
                  cat.name AS category_name, cat.is_hidden AS cat_hidden
           FROM live_channels c
           LEFT JOIN live_categories cat ON cat.id = c.category_id
           WHERE c.is_hidden = 0 AND c.is_broken = 0 AND (cat.is_hidden IS NULL OR cat.is_hidden = 0)
           ORDER BY COALESCE(cat.sort_order, 9999) ASC, c.sort_order ASC, c.name ASC`
        ).all(),
        getCatalogVersion(env.DB)
      ]);

      const categories = (catsRes.results || []).map(r => ({
        id: r.id,
        name: r.name,
        icon_url: r.icon_url || "",
        sort_order: r.sort_order || 0
      }));

      const channels = (chRes.results || []).map(r => {
        const sources = safeJsonParse(r.sources_json, []);
        return {
          id: r.id,
          category_id: r.category_id,
          category_name: r.category_name || "",
          name: r.name,
          logo_url: r.logo_url || "",
          sources: Array.isArray(sources) ? sources : []
        };
      }).filter(c => c.sources.length > 0);

      return jsonResp({
        status: "success",
        source: "reyzo-api-d1",
        catalog_version: ver.catalog_version,
        updated_at: ver.updated_at,
        categories,
        channels
      });
    } catch (e) {
      return jsonResp({ status: "success", source: "reyzo-api-d1", catalog_version: "1", categories: [], channels: [] });
    }
  }

  // 2. GET /api/v2/vod-overrides (Android uses this to hide blocked movies/series across Home/Search)
  if (path === "/api/v2/vod-overrides" && request.method === "GET") {
    try {
      const [rows, ver] = await Promise.all([
        env.DB.prepare(
          "SELECT tmdb_id, media_type, title, is_hidden, custom_streams_json, custom_subtitles_json, updated_at FROM vod_overrides ORDER BY updated_at DESC"
        ).all(),
        getCatalogVersion(env.DB)
      ]);
      const hidden = [];
      const overrides = [];
      for (const r of (rows.results || [])) {
        const streams = safeJsonParse(r.custom_streams_json, []);
        const subtitles = safeJsonParse(r.custom_subtitles_json || "[]", []);
        if (r.is_hidden) {
          hidden.push({ tmdb_id: r.tmdb_id, media_type: r.media_type });
        }
        overrides.push({
          tmdb_id: r.tmdb_id,
          media_type: r.media_type,
          title: r.title || "",
          is_hidden: !!r.is_hidden,
          has_custom_streams: Array.isArray(streams) && streams.length > 0,
          has_custom_subtitles: Array.isArray(subtitles) && subtitles.length > 0,
          updated_at: r.updated_at || 0
        });
      }
      return jsonResp({
        status: "success",
        catalog_version: ver.catalog_version,
        hidden,
        overrides
      });
    } catch (e) {
      return jsonResp({ status: "success", catalog_version: "1", hidden: [], overrides: [] });
    }
  }

  // 3. GET /api/v2/vod-stream (100% direct D1 vod_overrides — returns custom streams & custom subtitles)
  if (path === "/api/v2/vod-stream" && request.method === "GET") {
    const tmdbId = (url.searchParams.get("tmdb_id") || "").trim();
    const mediaType = (url.searchParams.get("type") || "movie").trim().toLowerCase() === "tv" ? "tv" : "movie";

    let customStreams = [];
    let customSubtitles = [];
    if (tmdbId) {
      try {
        const ov = await env.DB.prepare(
          "SELECT is_hidden, custom_streams_json, custom_subtitles_json FROM vod_overrides WHERE tmdb_id = ? AND media_type = ? LIMIT 1"
        ).bind(tmdbId, mediaType).first();
        if (ov) {
          if (ov.is_hidden) {
            return jsonResp({
              status: "hidden",
              hidden: true,
              message: "هذا المحتوى غير متاح حالياً بقرار من الإدارة",
              streams: [],
              subtitles: []
            });
          }
          const parsedStreams = safeJsonParse(ov.custom_streams_json, []);
          if (Array.isArray(parsedStreams)) customStreams = parsedStreams;
          const parsedSubs = safeJsonParse(ov.custom_subtitles_json || "[]", []);
          if (Array.isArray(parsedSubs)) customSubtitles = parsedSubs;
        }
      } catch (_) {}
    }

    return jsonResp({
      status: "success",
      source: "reyzo-api-d1",
      streams: customStreams,
      subtitles: customSubtitles
    });
  }

  // 4. GET /api/v2/subtitles (Admin D1 priority subtitles + Native sub.wyzie.ru lookup)
  if (path === "/api/v2/subtitles" && request.method === "GET") {
    const tmdbId = (url.searchParams.get("tmdb_id") || "").trim();
    const imdbId = (url.searchParams.get("imdb_id") || "").trim();
    const type = (url.searchParams.get("type") || "movie").trim().toLowerCase() === "tv" ? "tv" : "movie";
    const s = (url.searchParams.get("s") || "").trim();
    const e = (url.searchParams.get("e") || "").trim();

    const subtitles = [];

    // Priority 1: Admin-configured custom subtitles from D1 vod_overrides
    if (tmdbId) {
      try {
        const ov = await env.DB.prepare(
          "SELECT custom_subtitles_json FROM vod_overrides WHERE tmdb_id = ? AND media_type = ? LIMIT 1"
        ).bind(tmdbId, type).first();
        if (ov && ov.custom_subtitles_json) {
          const adminSubs = safeJsonParse(ov.custom_subtitles_json, []);
          if (Array.isArray(adminSubs)) {
            for (let i = 0; i < adminSubs.length; i++) {
              const item = adminSubs[i];
              if (!item || !item.url) continue;
              subtitles.push({
                id: String(item.id || `admin_sub_${i + 1}`),
                lang: String(item.lang || "ar").toLowerCase(),
                label: `★ ${String(item.label || item.lang || "REYZO")}`,
                release: String(item.release || "REYZO VIP"),
                url: String(item.url),
                is_admin: true
              });
            }
          }
        }
      } catch (_) {}
    }

    // Priority 2: Native Wyzie subtitle lookup
    const lookupId = imdbId || tmdbId;
    if (lookupId) {
      try {
        const qs = new URLSearchParams({ id: lookupId });
        if (type === "tv" && s && e) {
          qs.set("season", s);
          qs.set("episode", e);
        }
        const controller = new AbortController();
        const timer = setTimeout(() => controller.abort(), 5000);
        const r = await fetch(`https://sub.wyzie.ru/search?${qs.toString()}`, {
          signal: controller.signal,
          headers: { "User-Agent": "REYZO-App/3.4" }
        });
        clearTimeout(timer);
        if (r.ok) {
          const arr = await r.json();
          if (Array.isArray(arr)) {
            for (let i = 0; i < Math.min(arr.length, 40); i++) {
              const item = arr[i];
              if (!item || !item.url) continue;
              subtitles.push({
                id: String(item.id || `wyzie_${i}`),
                lang: String(item.language || "ar").toLowerCase(),
                label: String(item.display || item.language || "Subtitle"),
                release: String(item.release || item.fileName || ""),
                url: String(item.url)
              });
            }
          }
        }
      } catch (_) {}
    }
    return jsonResp({ status: "success", source: "reyzo-api", subtitles });
  }

  // 5. POST /api/app/activate (Native activation endpoint)
  if (path === "/api/app/activate" && request.method === "POST") {
    return jsonResp({
      status: "success",
      expire_date: "2028-12-31",
      message: "REYZO Active"
    });
  }

  return null;
}

// ==================== ADMIN CONTENT ENDPOINTS (/api/admin/*) ====================
export async function handleAdminContentRoutes(request, env, url, path, helpers) {
  const { jsonResp } = helpers;

  // ---- 1. LIVE CATEGORIES ----
  if (path === "/api/admin/categories" && request.method === "GET") {
    const auth = await requireAdmin(request, env, "MODERATOR", helpers);
    if (auth.error) return auth.error;

    const rows = await env.DB.prepare(
      `SELECT cat.id, cat.name, cat.icon_url, cat.sort_order, cat.is_hidden, cat.created_at, cat.updated_at,
              COUNT(ch.id) AS channel_count
       FROM live_categories cat
       LEFT JOIN live_channels ch ON ch.category_id = cat.id
       GROUP BY cat.id
       ORDER BY cat.sort_order ASC, cat.name ASC`
    ).all();

    return jsonResp({
      success: true,
      categories: (rows.results || []).map(r => ({
        id: r.id,
        name: r.name,
        iconUrl: r.icon_url || "",
        sortOrder: Number(r.sort_order || 0),
        isHidden: !!r.is_hidden,
        channelCount: Number(r.channel_count || 0),
        createdAt: r.created_at || 0,
        updatedAt: r.updated_at || 0
      }))
    });
  }

  if (path === "/api/admin/categories" && request.method === "POST") {
    const auth = await requireAdmin(request, env, "ADMIN", helpers);
    if (auth.error) return auth.error;
    try {
      const body = await request.json();
      const name = (body.name || "").toString().trim();
      if (!name) return jsonResp({ success: false, message: "اسم القسم مطلوب" }, 400);

      const id = (body.id || "").toString().trim() || genId("cat");
      const iconUrl = (body.iconUrl ?? body.icon_url ?? "").toString().trim();
      const sortOrder = parseInt(body.sortOrder ?? body.sort_order ?? "0", 10) || 0;
      const isHidden = body.isHidden || body.is_hidden ? 1 : 0;
      const now = Date.now();

      await env.DB.prepare(
        `INSERT INTO live_categories (id, name, icon_url, sort_order, is_hidden, created_at, updated_at)
         VALUES (?, ?, ?, ?, ?, ?, ?)`
      ).bind(id, name, iconUrl, sortOrder, isHidden, now, now).run();

      const catalogVersion = await bumpCatalogVersion(env, auth.user.email);
      await logAudit(env, auth.user, "CATEGORY_CREATED", "CATEGORY", id, { name, sortOrder, isHidden: !!isHidden }, request);
      return jsonResp({
        success: true,
        catalog_version: catalogVersion,
        category: { id, name, iconUrl, sortOrder, isHidden: !!isHidden, channelCount: 0, createdAt: now, updatedAt: now }
      });
    } catch (e) {
      return jsonResp({ success: false, message: e.message }, 400);
    }
  }

  const catMatch = path.match(/^\/api\/admin\/categories\/([^/]+)$/);
  if (catMatch) {
    const catId = decodeURIComponent(catMatch[1]);
    if (request.method === "PATCH") {
      const auth = await requireAdmin(request, env, "ADMIN", helpers);
      if (auth.error) return auth.error;
      const existing = await env.DB.prepare("SELECT * FROM live_categories WHERE id = ?").bind(catId).first();
      if (!existing) return jsonResp({ success: false, message: "القسم غير موجود" }, 404);
      try {
        const body = await request.json();
        const name = body.name !== undefined ? body.name.toString().trim() : existing.name;
        const iconUrl = (body.iconUrl ?? body.icon_url) !== undefined ? (body.iconUrl ?? body.icon_url).toString().trim() : existing.icon_url;
        const sortOrder = (body.sortOrder ?? body.sort_order) !== undefined ? (parseInt(body.sortOrder ?? body.sort_order, 10) || 0) : existing.sort_order;
        const isHidden = (body.isHidden ?? body.is_hidden) !== undefined ? ((body.isHidden ?? body.is_hidden) ? 1 : 0) : existing.is_hidden;
        const now = Date.now();

        await env.DB.prepare(
          "UPDATE live_categories SET name = ?, icon_url = ?, sort_order = ?, is_hidden = ?, updated_at = ? WHERE id = ?"
        ).bind(name || existing.name, iconUrl, sortOrder, isHidden, now, catId).run();

        const catalogVersion = await bumpCatalogVersion(env, auth.user.email);
        await logAudit(env, auth.user, "CATEGORY_UPDATED", "CATEGORY", catId, { name, isHidden: !!isHidden }, request);
        return jsonResp({
          success: true,
          catalog_version: catalogVersion,
          category: { id: catId, name: name || existing.name, iconUrl, sortOrder, isHidden: !!isHidden, updatedAt: now }
        });
      } catch (e) {
        return jsonResp({ success: false, message: e.message }, 400);
      }
    }

    if (request.method === "DELETE") {
      const auth = await requireAdmin(request, env, "ADMIN", helpers);
      if (auth.error) return auth.error;
      const existing = await env.DB.prepare("SELECT * FROM live_categories WHERE id = ?").bind(catId).first();
      if (!existing) return jsonResp({ success: false, message: "القسم غير موجود" }, 404);

      const deleteChannels = url.searchParams.get("deleteChannels") === "true";
      const stmts = [env.DB.prepare("DELETE FROM live_categories WHERE id = ?").bind(catId)];
      if (deleteChannels) {
        stmts.push(env.DB.prepare("DELETE FROM live_channels WHERE category_id = ?").bind(catId));
      }
      await env.DB.batch(stmts);
      const catalogVersion = await bumpCatalogVersion(env, auth.user.email);
      await logAudit(env, auth.user, "CATEGORY_DELETED", "CATEGORY", catId, { name: existing.name, deleteChannels }, request);
      return jsonResp({ success: true, deletedId: catId, catalog_version: catalogVersion });
    }
  }

  // ---- 2. LIVE CHANNELS ----
  if (path === "/api/admin/channels" && request.method === "GET") {
    const auth = await requireAdmin(request, env, "MODERATOR", helpers);
    if (auth.error) return auth.error;

    const q = (url.searchParams.get("q") || "").trim().toLowerCase();
    const catFilter = (url.searchParams.get("category_id") || "ALL").trim();
    const statusFilter = (url.searchParams.get("status") || "ALL").toUpperCase().trim();
    const page = Math.max(1, parseInt(url.searchParams.get("page") || "1", 10) || 1);
    const limit = Math.max(1, Math.min(100, parseInt(url.searchParams.get("limit") || "30", 10) || 30));
    const offset = (page - 1) * limit;

    const where = [];
    const params = [];
    if (q) {
      where.push("(LOWER(c.name) LIKE ? OR LOWER(c.id) LIKE ?)");
      params.push(`%${q}%`, `%${q}%`);
    }
    if (catFilter && catFilter !== "ALL") {
      where.push("c.category_id = ?");
      params.push(catFilter);
    }
    if (statusFilter === "VISIBLE") {
      where.push("c.is_hidden = 0 AND c.is_broken = 0");
    } else if (statusFilter === "HIDDEN") {
      where.push("c.is_hidden = 1");
    } else if (statusFilter === "BROKEN") {
      where.push("c.is_broken = 1");
    }

    const whereSql = where.length ? ("WHERE " + where.join(" AND ")) : "";
    const countRow = await env.DB.prepare(`SELECT COUNT(*) AS cnt FROM live_channels c ${whereSql}`).bind(...params).first();
    const total = Number(countRow?.cnt || 0);

    const rows = await env.DB.prepare(
      `SELECT c.*, cat.name AS category_name
       FROM live_channels c
       LEFT JOIN live_categories cat ON cat.id = c.category_id
       ${whereSql}
       ORDER BY COALESCE(cat.sort_order, 9999) ASC, c.sort_order ASC, c.name ASC
       LIMIT ? OFFSET ?`
    ).bind(...params, limit, offset).all();

    return jsonResp({
      success: true,
      total,
      page,
      limit,
      totalPages: Math.max(1, Math.ceil(total / limit)),
      channels: (rows.results || []).map(r => ({
        id: r.id,
        categoryId: r.category_id,
        categoryName: r.category_name || "",
        name: r.name,
        logoUrl: r.logo_url || "",
        sources: safeJsonParse(r.sources_json, []),
        sortOrder: Number(r.sort_order || 0),
        isHidden: !!r.is_hidden,
        isBroken: !!r.is_broken,
        createdAt: r.created_at || 0,
        updatedAt: r.updated_at || 0
      }))
    });
  }

  if (path === "/api/admin/channels" && request.method === "POST") {
    const auth = await requireAdmin(request, env, "ADMIN", helpers);
    if (auth.error) return auth.error;
    try {
      const body = await request.json();
      const name = (body.name || "").toString().trim();
      const categoryId = (body.categoryId ?? body.category_id ?? "").toString().trim();
      const sources = normalizeSources(body.sources);
      if (!name || !categoryId) return jsonResp({ success: false, message: "اسم القناة والقسم مطلوبان" }, 400);
      if (sources.length === 0) return jsonResp({ success: false, message: "أضف رابط بث واحد على الأقل" }, 400);

      const id = (body.id || "").toString().trim() || genId("ch");
      const logoUrl = (body.logoUrl ?? body.logo_url ?? "").toString().trim();
      const sortOrder = parseInt(body.sortOrder ?? body.sort_order ?? "0", 10) || 0;
      const isHidden = body.isHidden || body.is_hidden ? 1 : 0;
      const isBroken = body.isBroken || body.is_broken ? 1 : 0;
      const now = Date.now();

      await env.DB.prepare(
        `INSERT INTO live_channels (id, category_id, name, logo_url, sources_json, sort_order, is_hidden, is_broken, created_at, updated_at)
         VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?)`
      ).bind(id, categoryId, name, logoUrl, JSON.stringify(sources), sortOrder, isHidden, isBroken, now, now).run();

      const catalogVersion = await bumpCatalogVersion(env, auth.user.email);
      await logAudit(env, auth.user, "CHANNEL_CREATED", "CHANNEL", id, { name, categoryId, sourcesCount: sources.length }, request);
      return jsonResp({
        success: true,
        catalog_version: catalogVersion,
        channel: { id, categoryId, name, logoUrl, sources, sortOrder, isHidden: !!isHidden, isBroken: !!isBroken, createdAt: now, updatedAt: now }
      });
    } catch (e) {
      return jsonResp({ success: false, message: e.message }, 400);
    }
  }

  // Bulk Clear All Channels (and optionally categories) with Instant Sync version bump
  if (path === "/api/admin/channels/clear-all" && request.method === "DELETE") {
    const auth = await requireAdmin(request, env, "ADMIN", helpers);
    if (auth.error) return auth.error;
    try {
      const includeCategories = url.searchParams.get("includeCategories") === "true";
      const chCountRow = await env.DB.prepare("SELECT COUNT(*) AS cnt FROM live_channels").first();
      const catCountRow = await env.DB.prepare("SELECT COUNT(*) AS cnt FROM live_categories").first();
      const deletedChannels = Number(chCountRow?.cnt || 0);
      const deletedCategories = includeCategories ? Number(catCountRow?.cnt || 0) : 0;

      const stmts = [env.DB.prepare("DELETE FROM live_channels")];
      if (includeCategories) {
        stmts.push(env.DB.prepare("DELETE FROM live_categories"));
      }
      await env.DB.batch(stmts);
      const catalogVersion = await bumpCatalogVersion(env, auth.user.email);
      await logAudit(env, auth.user, "CHANNELS_CLEARED_ALL", "CATALOG", "clear-all-channels", {
        deletedChannels,
        deletedCategories,
        includeCategories
      }, request);

      return jsonResp({
        success: true,
        deletedChannels,
        deletedCategories,
        catalog_version: catalogVersion
      });
    } catch (e) {
      return jsonResp({ success: false, message: e.message }, 500);
    }
  }

  const chMatch = path.match(/^\/api\/admin\/channels\/([^/]+)$/);
  if (chMatch) {
    const chId = decodeURIComponent(chMatch[1]);
    if (request.method === "PATCH") {
      const auth = await requireAdmin(request, env, "ADMIN", helpers);
      if (auth.error) return auth.error;
      const existing = await env.DB.prepare("SELECT * FROM live_channels WHERE id = ?").bind(chId).first();
      if (!existing) return jsonResp({ success: false, message: "القناة غير موجودة" }, 404);
      try {
        const body = await request.json();
        const name = body.name !== undefined ? body.name.toString().trim() : existing.name;
        const categoryId = (body.categoryId ?? body.category_id) !== undefined ? (body.categoryId ?? body.category_id).toString().trim() : existing.category_id;
        const logoUrl = (body.logoUrl ?? body.logo_url) !== undefined ? (body.logoUrl ?? body.logo_url).toString().trim() : existing.logo_url;
        const sourcesJson = body.sources !== undefined ? JSON.stringify(normalizeSources(body.sources)) : existing.sources_json;
        const sortOrder = (body.sortOrder ?? body.sort_order) !== undefined ? (parseInt(body.sortOrder ?? body.sort_order, 10) || 0) : existing.sort_order;
        const isHidden = (body.isHidden ?? body.is_hidden) !== undefined ? ((body.isHidden ?? body.is_hidden) ? 1 : 0) : existing.is_hidden;
        const isBroken = (body.isBroken ?? body.is_broken) !== undefined ? ((body.isBroken ?? body.is_broken) ? 1 : 0) : existing.is_broken;
        const now = Date.now();

        await env.DB.prepare(
          `UPDATE live_channels SET category_id = ?, name = ?, logo_url = ?, sources_json = ?,
           sort_order = ?, is_hidden = ?, is_broken = ?, updated_at = ? WHERE id = ?`
        ).bind(categoryId || existing.category_id, name || existing.name, logoUrl, sourcesJson, sortOrder, isHidden, isBroken, now, chId).run();

        const catalogVersion = await bumpCatalogVersion(env, auth.user.email);
        await logAudit(env, auth.user, "CHANNEL_UPDATED", "CHANNEL", chId, { name, isHidden: !!isHidden, isBroken: !!isBroken }, request);
        return jsonResp({
          success: true,
          catalog_version: catalogVersion,
          channel: {
            id: chId,
            categoryId: categoryId || existing.category_id,
            name: name || existing.name,
            logoUrl,
            sources: safeJsonParse(sourcesJson, []),
            sortOrder,
            isHidden: !!isHidden,
            isBroken: !!isBroken,
            updatedAt: now
          }
        });
      } catch (e) {
        return jsonResp({ success: false, message: e.message }, 400);
      }
    }

    if (request.method === "DELETE") {
      const auth = await requireAdmin(request, env, "ADMIN", helpers);
      if (auth.error) return auth.error;
      const existing = await env.DB.prepare("SELECT * FROM live_channels WHERE id = ?").bind(chId).first();
      if (!existing) return jsonResp({ success: false, message: "القناة غير موجودة" }, 404);
      await env.DB.prepare("DELETE FROM live_channels WHERE id = ?").bind(chId).run();
      const catalogVersion = await bumpCatalogVersion(env, auth.user.email);
      await logAudit(env, auth.user, "CHANNEL_DELETED", "CHANNEL", chId, { name: existing.name }, request);
      return jsonResp({ success: true, deletedId: chId, catalog_version: catalogVersion });
    }
  }

  // ---- 3. SMART BULK JSON/M3U CATALOG IMPORT, EXPORT & 1-CLICK AUTO-ORGANIZE (D1) ----
  const persistOrganizedCatalog = async (cats, chs, replaceExisting = false) => {
    const now = Date.now();
    if (replaceExisting) {
      await env.DB.batch([
        env.DB.prepare("DELETE FROM live_channels"),
        env.DB.prepare("DELETE FROM live_categories")
      ]);
    }
    const catStmts = cats.map((c, idx) =>
      env.DB.prepare(
        `INSERT INTO live_categories (id, name, icon_url, sort_order, is_hidden, created_at, updated_at)
         VALUES (?, ?, ?, ?, 0, ?, ?)
         ON CONFLICT(id) DO UPDATE SET name = excluded.name, icon_url = excluded.icon_url, sort_order = excluded.sort_order, updated_at = excluded.updated_at`
      ).bind(String(c.id || `cat_${idx + 1}`), String(c.name || "Category"), String(c.icon_url || ""), Number(c.sort_order ?? (idx + 1)), now, now)
    );
    const chStmts = chs.map((ch, idx) =>
      env.DB.prepare(
        `INSERT INTO live_channels (id, category_id, name, logo_url, sources_json, sort_order, is_hidden, is_broken, created_at, updated_at)
         VALUES (?, ?, ?, ?, ?, ?, 0, 0, ?, ?)
         ON CONFLICT(id) DO UPDATE SET category_id = excluded.category_id, name = excluded.name, logo_url = excluded.logo_url, sources_json = excluded.sources_json, sort_order = excluded.sort_order, updated_at = excluded.updated_at`
      ).bind(String(ch.id || `ch_${idx + 1}`), String(ch.category_id || "cat_general"), String(ch.name || "Channel"), String(ch.logo_url || ""), JSON.stringify(ch.sources), Number(ch.sort_order ?? (idx + 1)), now, now)
    );
    const allStmts = [...catStmts, ...chStmts];
    for (let i = 0; i < allStmts.length; i += 40) {
      await env.DB.batch(allStmts.slice(i, i + 40));
    }
  };

  if (path === "/api/admin/catalog/export" && request.method === "GET") {
    const auth = await requireAdmin(request, env, "ADMIN", helpers);
    if (auth.error) return auth.error;
    const [catsRes, chRes] = await Promise.all([
      env.DB.prepare("SELECT id, name, icon_url, sort_order, is_hidden FROM live_categories ORDER BY sort_order ASC, name ASC").all(),
      env.DB.prepare("SELECT id, category_id, name, logo_url, sources_json, sort_order, is_hidden, is_broken FROM live_channels ORDER BY sort_order ASC, name ASC").all()
    ]);
    const categories = (catsRes.results || []).map(r => ({
      id: r.id,
      name: r.name,
      icon_url: r.icon_url || "",
      sort_order: Number(r.sort_order || 0),
      is_hidden: !!r.is_hidden
    }));
    const channels = (chRes.results || []).map(r => ({
      id: r.id,
      category_id: r.category_id,
      name: r.name,
      logo_url: r.logo_url || "",
      sources: safeJsonParse(r.sources_json, []),
      sort_order: Number(r.sort_order || 0),
      is_hidden: !!r.is_hidden,
      is_broken: !!r.is_broken
    }));
    await logAudit(env, auth.user, "CATALOG_EXPORTED", "CATALOG", "json-export", {
      categoriesCount: categories.length,
      channelsCount: channels.length
    }, request);
    return jsonResp({
      success: true,
      exportedAt: Date.now(),
      categories,
      channels
    });
  }

  if (path === "/api/admin/catalog/auto-organize" && request.method === "POST") {
    const auth = await requireAdmin(request, env, "ADMIN", helpers);
    if (auth.error) return auth.error;
    try {
      const [catsRes, chRes] = await Promise.all([
        env.DB.prepare("SELECT id, name, icon_url, sort_order FROM live_categories").all(),
        env.DB.prepare("SELECT id, category_id, name, logo_url, sources_json FROM live_channels").all()
      ]);
      const rawCats = (catsRes.results || []).map(r => ({
        id: r.id,
        name: r.name,
        icon_url: r.icon_url || ""
      }));
      const rawChs = (chRes.results || []).map(r => ({
        id: r.id,
        category_id: r.category_id,
        name: r.name,
        logo_url: r.logo_url || "",
        sources: safeJsonParse(r.sources_json, [])
      }));
      const { categories: cats, channels: chs, stats } = organizeCatalogInput({ categories: rawCats, channels: rawChs }, normalizeSources);
      await persistOrganizedCatalog(cats, chs, true);
      const catalogVersion = await bumpCatalogVersion(env, auth.user.email);
      await logAudit(env, auth.user, "CATALOG_AUTO_ORGANIZED", "CATALOG", "d1-reorg", {
        categories: cats.length,
        channels: chs.length,
        mergedQualitySources: stats.mergedQualitySources,
        removedSeparators: stats.removedSeparators,
        removedDuplicates: stats.removedDuplicates
      }, request);
      return jsonResp({
        success: true,
        catalog_version: catalogVersion,
        importedCategories: cats.length,
        importedChannels: chs.length,
        cleaningStats: stats
      });
    } catch (e) {
      return jsonResp({ success: false, message: e.message }, 500);
    }
  }

  // ==================== 2c. CHANNEL STREAM HOSTS & BULK SERVER SWAP ====================
  if (path === "/api/admin/channels/hosts" && request.method === "GET") {
    const auth = await requireAdmin(request, env, "MODERATOR", helpers);
    if (auth.error) return auth.error;
    const chRes = await env.DB.prepare("SELECT sources_json FROM live_channels").all();
    const hostCounts = new Map();
    for (const r of (chRes.results || [])) {
      const srcs = safeJsonParse(r.sources_json, []);
      for (const s of srcs) {
        const u = (s?.url || "").trim();
        if (!u) continue;
        try {
          const parsed = new URL(u);
          const origin = parsed.origin;
          hostCounts.set(origin, (hostCounts.get(origin) || 0) + 1);
        } catch (_) {}
      }
    }
    const hosts = Array.from(hostCounts.entries())
      .map(([origin, count]) => ({ origin, count }))
      .sort((a, b) => b.count - a.count);
    return jsonResp({ success: true, hosts });
  }

  if (path === "/api/admin/channels/bulk-replace-server" && request.method === "POST") {
    const auth = await requireAdmin(request, env, "ADMIN", helpers);
    if (auth.error) return auth.error;
    try {
      const body = await request.json();
      const oldPrefix = (body.oldPrefix || "").toString().trim().replace(/\/+$/, "");
      const newPrefix = (body.newPrefix || "").toString().trim().replace(/\/+$/, "");
      const resetBroken = body.resetBroken !== false;

      if (!oldPrefix || !newPrefix) {
        return jsonResp({ success: false, message: "يرجى إدخال الخادم القديم والخادم الجديد" }, 400);
      }
      if (!newPrefix.startsWith("http://") && !newPrefix.startsWith("https://")) {
        return jsonResp({ success: false, message: "الرابط الجديد يجب أن يبدأ بـ http:// أو https://" }, 400);
      }

      const chRes = await env.DB.prepare("SELECT id, sources_json FROM live_channels").all();
      const now = Date.now();
      const stmts = [];
      let updatedChannels = 0;
      let updatedSources = 0;

      for (const row of (chRes.results || [])) {
        const srcs = safeJsonParse(row.sources_json, []);
        let changed = false;
        const nextSrcs = srcs.map((s) => {
          if (!s || typeof s !== "object") return s;
          const u = String(s.url || "");
          if (u.includes(oldPrefix)) {
            changed = true;
            updatedSources += 1;
            return { ...s, url: u.replace(oldPrefix, newPrefix) };
          }
          return s;
        });
        if (changed) {
          updatedChannels += 1;
          stmts.push(
            resetBroken
              ? env.DB.prepare("UPDATE live_channels SET sources_json = ?, is_broken = 0, updated_at = ? WHERE id = ?")
                  .bind(JSON.stringify(nextSrcs), now, row.id)
              : env.DB.prepare("UPDATE live_channels SET sources_json = ?, updated_at = ? WHERE id = ?")
                  .bind(JSON.stringify(nextSrcs), now, row.id)
          );
        }
      }

      for (let i = 0; i < stmts.length; i += 40) {
        await env.DB.batch(stmts.slice(i, i + 40));
      }

      const catalogVersion = await bumpCatalogVersion(env, auth.user.email);
      await logAudit(env, auth.user, "CATALOG_SERVER_REPLACED", "CATALOG", "bulk-swap", {
        updatedChannels,
        updatedSources,
        resetBroken
      }, request);

      return jsonResp({
        success: true,
        catalog_version: catalogVersion,
        updatedChannels,
        updatedSources
      });
    } catch (e) {
      return jsonResp({ success: false, message: e.message }, 400);
    }
  }

  if ((path === "/api/admin/catalog/import-json" || path === "/api/admin/catalog/import-m3u") && request.method === "POST") {
    const auth = await requireAdmin(request, env, "ADMIN", helpers);
    if (auth.error) return auth.error;
    try {
      const data = await request.json();
      let importType = "json";
      let inputObj = data;
      const replaceExisting = data && typeof data === "object" && data.replaceExisting === true;

      if (path === "/api/admin/catalog/import-m3u" || (data && typeof data.m3uText === "string")) {
        importType = "m3u";
        inputObj = parseM3uPlaylist(data.m3uText || "");
      } else if (data && typeof data === "object" && data.payload) {
        inputObj = data.payload;
      }

      const { categories: cats, channels: chs, stats } = organizeCatalogInput(inputObj, normalizeSources);
      await persistOrganizedCatalog(cats, chs, replaceExisting);
      const catalogVersion = await bumpCatalogVersion(env, auth.user.email);

      await logAudit(env, auth.user, "CATALOG_IMPORTED", "CATALOG", `${importType}-import`, {
        importType,
        replaceExisting,
        importedCategories: cats.length,
        importedChannels: chs.length,
        mergedQualitySources: stats.mergedQualitySources,
        removedSeparators: stats.removedSeparators,
        removedDuplicates: stats.removedDuplicates,
        cleanedLogos: stats.cleanedLogos
      }, request);

      return jsonResp({
        success: true,
        catalog_version: catalogVersion,
        importType,
        replaceExisting,
        importedCategories: cats.length,
        importedChannels: chs.length,
        cleaningStats: stats
      });
    } catch (e) {
      return jsonResp({ success: false, message: e.message }, 500);
    }
  }

  // ---- 4. VOD OVERRIDES (MOVIES & SERIES — SOURCES + SUBTITLES) ----
  if (path === "/api/admin/vod-overrides" && request.method === "GET") {
    const auth = await requireAdmin(request, env, "MODERATOR", helpers);
    if (auth.error) return auth.error;

    const q = (url.searchParams.get("q") || "").trim().toLowerCase();
    const typeFilter = (url.searchParams.get("media_type") || "ALL").toLowerCase().trim();
    const where = [];
    const params = [];
    if (q) {
      where.push("(LOWER(title) LIKE ? OR LOWER(tmdb_id) LIKE ? OR LOWER(note) LIKE ?)");
      params.push(`%${q}%`, `%${q}%`, `%${q}%`);
    }
    if (typeFilter === "movie" || typeFilter === "tv") {
      where.push("media_type = ?");
      params.push(typeFilter);
    }
    const whereSql = where.length ? ("WHERE " + where.join(" AND ")) : "";
    const rows = await env.DB.prepare(
      `SELECT * FROM vod_overrides ${whereSql} ORDER BY updated_at DESC LIMIT 100`
    ).bind(...params).all();

    return jsonResp({
      success: true,
      overrides: (rows.results || []).map(r => ({
        id: r.id,
        tmdbId: r.tmdb_id,
        mediaType: r.media_type,
        title: r.title || "",
        isHidden: !!r.is_hidden,
        customStreams: safeJsonParse(r.custom_streams_json, []),
        customSubtitles: safeJsonParse(r.custom_subtitles_json || "[]", []),
        note: r.note || "",
        updatedAt: r.updated_at || 0,
        updatedBy: r.updated_by || ""
      }))
    });
  }

  if (path === "/api/admin/vod-overrides" && request.method === "POST") {
    const auth = await requireAdmin(request, env, "ADMIN", helpers);
    if (auth.error) return auth.error;
    try {
      const body = await request.json();
      const tmdbId = (body.tmdbId ?? body.tmdb_id ?? "").toString().replace(/[^0-9]/g, "").trim();
      const mediaType = (body.mediaType ?? body.media_type ?? "movie").toString().toLowerCase() === "tv" ? "tv" : "movie";
      if (!tmdbId) return jsonResp({ success: false, message: "رقم TMDB ID مطلوب" }, 400);

      const title = (body.title || `TMDB #${tmdbId}`).toString().trim();
      const isHidden = (body.isHidden ?? body.is_hidden) ? 1 : 0;
      const customStreams = normalizeVodStreams(body.customStreams ?? body.custom_streams ?? []);
      const customSubtitles = normalizeVodSubtitles(body.customSubtitles ?? body.custom_subtitles ?? []);
      const note = (body.note || "").toString().trim().slice(0, 300);
      const now = Date.now();

      await env.DB.prepare(
        `INSERT INTO vod_overrides (tmdb_id, media_type, title, is_hidden, custom_streams_json, custom_subtitles_json, note, updated_at, updated_by)
         VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?)
         ON CONFLICT(tmdb_id, media_type) DO UPDATE SET
           title = excluded.title,
           is_hidden = excluded.is_hidden,
           custom_streams_json = excluded.custom_streams_json,
           custom_subtitles_json = excluded.custom_subtitles_json,
           note = excluded.note,
           updated_at = excluded.updated_at,
           updated_by = excluded.updated_by`
      ).bind(
        tmdbId, mediaType, title, isHidden,
        JSON.stringify(customStreams), JSON.stringify(customSubtitles),
        note, now, auth.user.email
      ).run();

      const saved = await env.DB.prepare("SELECT * FROM vod_overrides WHERE tmdb_id = ? AND media_type = ?").bind(tmdbId, mediaType).first();
      const catalogVersion = await bumpCatalogVersion(env, auth.user.email);
      await logAudit(env, auth.user, "VOD_OVERRIDE_SAVED", "VOD", `${mediaType}:${tmdbId}`, {
        title, isHidden: !!isHidden, customStreamsCount: customStreams.length, customSubtitlesCount: customSubtitles.length
      }, request);

      return jsonResp({
        success: true,
        catalog_version: catalogVersion,
        override: {
          id: saved.id,
          tmdbId: saved.tmdb_id,
          mediaType: saved.media_type,
          title: saved.title,
          isHidden: !!saved.is_hidden,
          customStreams,
          customSubtitles,
          note: saved.note,
          updatedAt: saved.updated_at,
          updatedBy: saved.updated_by
        }
      });
    } catch (e) {
      return jsonResp({ success: false, message: e.message }, 400);
    }
  }

  // Bulk Clear All VOD Overrides (Movies & Series) with Instant Sync version bump
  if (path === "/api/admin/vod-overrides/clear-all" && request.method === "DELETE") {
    const auth = await requireAdmin(request, env, "ADMIN", helpers);
    if (auth.error) return auth.error;
    try {
      const cntRow = await env.DB.prepare("SELECT COUNT(*) AS cnt FROM vod_overrides").first();
      const deletedCount = Number(cntRow?.cnt || 0);
      await env.DB.prepare("DELETE FROM vod_overrides").run();
      const catalogVersion = await bumpCatalogVersion(env, auth.user.email);
      await logAudit(env, auth.user, "VOD_CLEARED_ALL", "VOD", "clear-all-vod", { deletedCount }, request);
      return jsonResp({
        success: true,
        deletedCount,
        catalog_version: catalogVersion
      });
    } catch (e) {
      return jsonResp({ success: false, message: e.message }, 500);
    }
  }

  const vodMatch = path.match(/^\/api\/admin\/vod-overrides\/(\d+)$/);
  if (vodMatch) {
    const id = parseInt(vodMatch[1], 10);
    if (request.method === "PATCH") {
      const auth = await requireAdmin(request, env, "ADMIN", helpers);
      if (auth.error) return auth.error;
      const existing = await env.DB.prepare("SELECT * FROM vod_overrides WHERE id = ?").bind(id).first();
      if (!existing) return jsonResp({ success: false, message: "السجل غير موجود" }, 404);
      try {
        const body = await request.json();
        const title = body.title !== undefined ? body.title.toString().trim() : existing.title;
        const isHidden = (body.isHidden ?? body.is_hidden) !== undefined ? ((body.isHidden ?? body.is_hidden) ? 1 : 0) : existing.is_hidden;
        const streamsJson = (body.customStreams ?? body.custom_streams) !== undefined
          ? JSON.stringify(normalizeVodStreams(body.customStreams ?? body.custom_streams))
          : existing.custom_streams_json;
        const subsJson = (body.customSubtitles ?? body.custom_subtitles) !== undefined
          ? JSON.stringify(normalizeVodSubtitles(body.customSubtitles ?? body.custom_subtitles))
          : (existing.custom_subtitles_json || "[]");
        const note = body.note !== undefined ? body.note.toString().trim().slice(0, 300) : existing.note;
        const now = Date.now();

        await env.DB.prepare(
          "UPDATE vod_overrides SET title = ?, is_hidden = ?, custom_streams_json = ?, custom_subtitles_json = ?, note = ?, updated_at = ?, updated_by = ? WHERE id = ?"
        ).bind(title, isHidden, streamsJson, subsJson, note, now, auth.user.email, id).run();

        const catalogVersion = await bumpCatalogVersion(env, auth.user.email);
        await logAudit(env, auth.user, "VOD_OVERRIDE_UPDATED", "VOD", `${existing.media_type}:${existing.tmdb_id}`, { title, isHidden: !!isHidden }, request);
        return jsonResp({ success: true, id, catalog_version: catalogVersion });
      } catch (e) {
        return jsonResp({ success: false, message: e.message }, 400);
      }
    }

    if (request.method === "DELETE") {
      const auth = await requireAdmin(request, env, "ADMIN", helpers);
      if (auth.error) return auth.error;
      const existing = await env.DB.prepare("SELECT * FROM vod_overrides WHERE id = ?").bind(id).first();
      if (!existing) return jsonResp({ success: false, message: "السجل غير موجود" }, 404);
      await env.DB.prepare("DELETE FROM vod_overrides WHERE id = ?").bind(id).run();
      const catalogVersion = await bumpCatalogVersion(env, auth.user.email);
      await logAudit(env, auth.user, "VOD_OVERRIDE_DELETED", "VOD", `${existing.media_type}:${existing.tmdb_id}`, { title: existing.title }, request);
      return jsonResp({ success: true, deletedId: id, catalog_version: catalogVersion });
    }
  }

  return null;
}
