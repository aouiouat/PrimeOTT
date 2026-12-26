/**
 * REYZO Smart Catalog Organizer (v3.3.1)
 * - Auto-creates clean categories from channel `group` or inferred brand/name
 * - Merges quality-split groups (e.g. beIN SPORTS 4K/HD/SD -> beIN SPORTS)
 * - Cleans provider prefixes/symbols & strips decorative separators, dead streams, base64 logos
 * - Merges multi-quality variants of the same channel into selectable sources (4K > FHD > HD > SD)
 * - Sorts categories by priority and channels in strict natural numeric order (1, 2, 3, 4 ... 10, 11, 12)
 */

const QUALITY_RANK = { "4K": 1, "UHD": 1, "FHD": 2, "1080P": 2, "HD": 3, "720P": 3, "SD": 4, "LOW": 5, "LIVE": 6 };

const CATEGORY_PRIORITY = [
  "beIN SPORTS",
  "Thamanya Sports",
  "Shahid Sports",
  "StarzPlay / AD Sports",
  "SSC Sports",
  "Arabic Sports",
  "beIN SPORTS France",
  "Canal+ France",
  "France Sport",
  "Canal+ Africa",
  "beIN Entertainment",
  "MBC",
  "OSN",
  "Rotana",
  "NileSat",
  "Arabic News",
  "Arabic Kids",
  "Islamic",
  "Almajd TV",
  "Algeria",
  "Morocco",
  "Tunisia",
  "Egypt",
  "Iraq",
  "Oman",
  "France Cinema",
  "France Famille",
  "France Infos",
  "France Découverte",
  "France Musique",
  "UK Entertainment",
  "Spain Cinema",
  "Spain News",
  "Italy Documentary",
  "Netherlands Cinema",
  "Netherlands Entertainment",
  "Netherlands HD",
  "Netherlands Kids",
  "Germany Cinema",
  "Germany Documentary",
  "Portugal",
  "Iran"
];

export function isDecorativeSeparator(name) {
  const raw = String(name || "").trim();
  if (!raw || raw.length < 2) return true;
  if (/^[\s\-_=*~•·●◉◎★☆⭐◆◇■□▪▫▸▹►◄▶◀➤➔➜━─═┃│║+<>|/\\#]+$/.test(raw)) return true;
  if (/(?:---+|===+|═══+|━━━+|\*\*\*+|###+|⭐⭐+|◉◉+|••+|●●+)/.test(raw)) {
    const alnum = raw.replace(/[^a-zA-Z0-9\u0600-\u06FF]/g, "");
    if (alnum.length <= 28) return true;
  }
  return false;
}

export function sanitizeLogoUrl(rawLogo) {
  const s = String(rawLogo || "").trim();
  if (!s) return { url: "", cleaned: false };
  if (/^data:image\//i.test(s) || /base64,/i.test(s)) return { url: "", cleaned: true };
  if (!/^https?:\/\/[a-zA-Z0-9.-]+\.[a-zA-Z]{2,}/i.test(s)) return { url: "", cleaned: true };
  if (s.length > 500) return { url: "", cleaned: true };
  return { url: s, cleaned: false };
}

export function isValidStreamUrl(u) {
  const s = String(u || "").trim();
  return /^https?:\/\/[^\s]{6,}$/i.test(s);
}

function slugifyId(prefix, label) {
  const slug = String(label || "")
    .toLowerCase()
    .replace(/&/g, "and")
    .replace(/\+/g, "plus")
    .replace(/[^a-z0-9\u0600-\u06FF]+/g, "_")
    .replace(/^_+|_+$/g, "")
    .slice(0, 42);
  return `${prefix}_${slug || "general"}`;
}

export function normalizeCategoryName(rawGroup, rawChannelName = "") {
  const g = String(rawGroup || "").trim();
  const gLow = g.toLowerCase();
  const chLow = String(rawChannelName || "").toLowerCase();

  // 1. Explicit high-precision brand / region rules (handles messy IPTV groups & merges 4K/HD/SD splits)
  if (/bein.*(?:fr|france)/i.test(g) || /\bfr\b.*bein/i.test(g)) return "beIN SPORTS France";
  if (/bein\s*sports?/i.test(g)) return "beIN SPORTS";
  if (/bein\s*ent/i.test(g)) return "beIN Entertainment";
  if (/th[au]?many?a?h?/i.test(g) || /ثمانية/i.test(g)) return "Thamanya Sports";
  if (/shahid\s*sport/i.test(g)) return "Shahid Sports";
  if (/starz\s*play|ad\s*sport|abu\s*dhabi/i.test(g)) return "StarzPlay / AD Sports";
  if (/\bssc\b/i.test(g)) return "SSC Sports";
  if (/sports?\s*arab|arab.*\bsport/i.test(g)) return "Arabic Sports";
  if (/canal\+?\s*africa|af\s*[|i:]\s*canal/i.test(g)) return "Canal+ Africa";
  if (/canal\+/i.test(g)) return "Canal+ France";
  if (/\bmbc\b/i.test(g)) return "MBC";
  if (/\bosn\b/i.test(g)) return "OSN";
  if (/rotana/i.test(g)) return "Rotana";
  if (/nile\s*sat/i.test(g)) return "NileSat";
  if (/almajd|المجد/i.test(g)) return "Almajd TV";
  if (/islam|اسلام/i.test(g)) return "Islamic";
  if (/arabic\s*kids|kids.*arab|أطفال/i.test(g)) return "Arabic Kids";
  if (/ar\s*[|:]\s*news|arabic\s*news/i.test(g)) return "Arabic News";
  if (/maroc|morocco|المغرب/i.test(g)) return "Morocco";
  if (/alger|dz|الجزائر/i.test(g)) return "Algeria";
  if (/tunis|تونس/i.test(g)) return "Tunisia";
  if (/egypt|مصر/i.test(g)) return "Egypt";
  if (/iraq|العراق/i.test(g)) return "Iraq";
  if (/oman|عمان/i.test(g)) return "Oman";
  if (/france.*cinema/i.test(gLow)) return "France Cinema";
  if (/france.*famille/i.test(gLow)) return "France Famille";
  if (/france.*info/i.test(gLow)) return "France Infos";
  if (/france.*sport/i.test(gLow)) return "France Sport";
  if (/france.*decouverte/i.test(gLow)) return "France Découverte";
  if (/france.*musique/i.test(gLow)) return "France Musique";
  if (/uk\s*[|:]\s*entertainment/i.test(gLow)) return "UK Entertainment";
  if (/es\s*[|:]\s*spain\s*cinema/i.test(gLow)) return "Spain Cinema";
  if (/es\s*[|:]\s*spain\s*news/i.test(gLow)) return "Spain News";
  if (/it\s*[|i:]\s*doc/i.test(gLow)) return "Italy Documentary";
  if (/nl\s*[|:]\s*cinema/i.test(gLow)) return "Netherlands Cinema";
  if (/nl\s*[|:]\s*entertainment/i.test(gLow)) return "Netherlands Entertainment";
  if (/nl\s*[|:]\s*netherlands/i.test(gLow)) return "Netherlands HD";
  if (/nl\s*[|:]\s*kinder/i.test(gLow)) return "Netherlands Kids";
  if (/de\s*[|:]\s*cinema/i.test(gLow)) return "Germany Cinema";
  if (/de\s*[|:]\s*doku/i.test(gLow)) return "Germany Documentary";
  if (/portugal|^pt\s*[|:]/i.test(gLow)) return "Portugal";
  if (/iran|ايران|^ir\s*[|:]/i.test(gLow)) return "Iran";

  // 2. If group exists, clean emojis/arrows/country prefixes/quality suffixes automatically
  if (g && !isDecorativeSeparator(g)) {
    let cleaned = g
      .replace(/[⚽🎬📺🔥⭐✦★☆➾➤➜►▶]/gu, " ")
      .replace(/^(?:AR|FR|EN|UK|US|ES|IT|DE|NL|PT|MA|DZ|TN|EG|IQ|SA|AE|AF|IR)\s*(?:[|I:➾\-]+)\s*/i, "")
      .replace(/\s*[|:\-]\s*(?:4K|UHD|FHD|HD|SD|HEVC|RAW|LOW|VIP)\s*$/i, "")
      .replace(/\s+(?:4K|UHD|FHD|HD|SD|HEVC)\s*$/i, "")
      .replace(/\s*[|]\s*/g, " • ")
      .replace(/\s+/g, " ")
      .trim();
    if (cleaned && cleaned.length >= 2) return cleaned;
  }

  // 3. No usable group -> infer cleanly from channel name!
  if (/bein\s*sports?/i.test(chLow)) {
    return /\bfr\b|france/i.test(chLow) ? "beIN SPORTS France" : "beIN SPORTS";
  }
  if (/th[au]?many?a?h?|ثمانية/i.test(chLow)) return "Thamanya Sports";
  if (/shahid\s*sport/i.test(chLow)) return "Shahid Sports";
  if (/\bssc\b/i.test(chLow)) return "SSC Sports";
  if (/ad\s*sport|ad\s*premium|starz/i.test(chLow)) return "StarzPlay / AD Sports";
  if (/al\s*kass|ksa\s*sport|dubai\s*(?:sport|racing)|on\s*time|nile\s*sport|bahrain\s*sport/i.test(chLow)) return "Arabic Sports";
  if (/canal\+/i.test(chLow)) return /\baf\b|africa/i.test(chLow) ? "Canal+ Africa" : "Canal+ France";
  if (/\bmbc\b/i.test(chLow)) return "MBC";
  if (/\bosn\b/i.test(chLow)) return "OSN";
  if (/rotana/i.test(chLow)) return "Rotana";
  if (/spacetoon|disney|nick|baraem|majid|toyor|kids/i.test(chLow)) return "Arabic Kids";
  if (/jazeera|arabiya|sky\s*news|france\s*24|bfm|cnews|bbc/i.test(chLow)) return "Arabic News";
  return "General";
}

export function detectQualityLabel(rawQuality, rawName) {
  const q = String(rawQuality || "").toUpperCase().trim();
  if (q && q !== "UNKNOWN" && q !== "AUTO" && q !== "NONE") {
    if (q.includes("4K") || q.includes("UHD")) return "4K";
    if (q.includes("FHD") || q.includes("1080")) return "FHD";
    if (q.includes("HD") || q.includes("720")) return "HD";
    if (q.includes("SD") || q.includes("480") || q.includes("LOW")) return "SD";
  }
  const n = String(rawName || "").toUpperCase();
  if (/(?:\b4K\+?|\bUHD\b)/i.test(n)) return "4K";
  if (/(?:\bFHD\b|\b1080P?\b)/i.test(n)) return "FHD";
  if (/(?:\bHD\d*\b|\b720P?\b)/i.test(n)) return "HD";
  if (/(?:\bSD\b|\b480P?\b|\bLOW\b)/i.test(n)) return "SD";
  return "HD";
}

export function cleanChannelName(rawName) {
  let s = String(rawName || "").trim();

  // Remove decorative stars/emojis & bracketed provider tags like |Ar.spor|, |FR|, |AR.IRQ|
  s = s
    .replace(/[✦★☆⭐⚽🔥🎬📺]/gu, " ")
    .replace(/^\s*\|[^|]{1,14}\|\s*/g, "")
    .replace(/^\s*(?:AR|FR|EN|UK|US|ES|IT|DE|NL|PT|MA|DZ|TN|EG|IRQ|IQ|AF|IR|SA|AE)\s*(?:[|:]+|\s+-\s*|-\s*)\s*/i, "")
    .replace(/^\s*(?:4K\+?|UHD|FHD|HD|SD)\s+/i, "")
    .replace(/\s*\|\s*(?:4K\+?|UHD|FHD|HD|SD|HEVC|RAW|LOW|VIP)\s*$/i, "")
    .replace(/\s+(?:4K\+?|UHD|FHD|HD|SD|HEVC|RAW|LOW)\s*$/i, "")
    .replace(/\bHD(\d+)\b/gi, "$1") // e.g. "BEIN Movies HD1 Premiere" -> "BEIN Movies 1 Premiere"
    .replace(/\s+\b(?:HD|FHD|4K|SD)\b(?=\s+(?:\d+|[A-Za-z]))/i, "") // e.g. "BEIN Movies 2 HD Action" -> "BEIN Movies 2 Action"
    .replace(/\s+\bTNT\b\s*$/i, " TNT")
    .replace(/\s+/g, " ")
    .trim();

  // Standardize iconic sports/entertainment brand spelling for clean numeric grouping
  s = s
    .replace(/\bbein\s*sports?\b/gi, "beIN Sports")
    .replace(/\bbein\s*movies\b/gi, "beIN Movies")
    .replace(/\bbein\s*drama\b/gi, "beIN Drama")
    .replace(/\bth[au]?many?a?h?\b/gi, "Thamanya")
    .replace(/\bshahid\s*sports?\b/gi, "Shahid Sport")
    .replace(/\bcanal\+\s*live\b/gi, "Canal+ Live")
    .replace(/\bcanal\+\s*sport\b/gi, "Canal+ Sport")
    .replace(/\bon\s*time\s*sport\b/gi, "ON Time Sport")
    .replace(/\bksa\s*sports?\b/gi, "KSA Sports")
    .replace(/\bad\s*sports?\b/gi, "AD Sport")
    .replace(/\bad\s*premium\b/gi, "AD Premium")
    .replace(/\bal\s*kass\b/gi, "Al Kass")
    .replace(/\bfilm\s*1\b/gi, "Film1")
    .replace(/\s+/g, " ")
    .trim();

  return s || String(rawName || "").trim();
}

function channelMergeKey(catId, displayName) {
  const norm = String(displayName || "")
    .toLowerCase()
    .replace(/[^a-z0-9\u0600-\u06FF]+/g, " ")
    .replace(/\s+/g, " ")
    .trim();
  return `${catId}::${norm}`;
}

/**
 * Natural alphanumeric comparator: sorts "beIN Sports 1, 2, 3 ... 9, 10, 11, 12" in exact numeric order!
 */
export function naturalCompare(a, b) {
  const tokA = String(a || "").toLowerCase().match(/\d+|[^\d]+/g) || [];
  const tokB = String(b || "").toLowerCase().match(/\d+|[^\d]+/g) || [];
  const len = Math.min(tokA.length, tokB.length);
  for (let i = 0; i < len; i++) {
    const pA = tokA[i];
    const pB = tokB[i];
    const isNumA = /^\d+$/.test(pA);
    const isNumB = /^\d+$/.test(pB);
    if (isNumA && isNumB) {
      const diff = parseInt(pA, 10) - parseInt(pB, 10);
      if (diff !== 0) return diff;
    } else if (pA !== pB) {
      return pA.localeCompare(pB, "en", { sensitivity: "base" });
    }
  }
  return tokA.length - tokB.length;
}

function categoryPriorityIndex(catName) {
  const idx = CATEGORY_PRIORITY.findIndex(p => p.toLowerCase() === String(catName || "").toLowerCase());
  return idx >= 0 ? idx : 1000;
}

export function parseM3uPlaylist(m3uText) {
  const lines = String(m3uText || "").split(/\r?\n/);
  const channels = [];
  let pending = null;

  for (const rawLine of lines) {
    const line = rawLine.trim();
    if (!line) continue;
    if (line.startsWith("#EXTINF:")) {
      const logoMatch = line.match(/tvg-logo="([^"]*)"/i);
      const groupMatch = line.match(/group-title="([^"]*)"/i);
      const commaIdx = line.lastIndexOf(",");
      const name = commaIdx >= 0 ? line.slice(commaIdx + 1).trim() : "";
      const group = (groupMatch && groupMatch[1] ? groupMatch[1].trim() : "") || "";
      pending = {
        name,
        group,
        logo_url: logoMatch ? logoMatch[1].trim() : ""
      };
    } else if (!line.startsWith("#") && pending) {
      channels.push({
        name: pending.name,
        group: pending.group,
        logo_url: pending.logo_url,
        url: line
      });
      pending = null;
    }
  }
  return { categories: [], channels };
}

/**
 * Full Smart Catalog Organizer:
 * Accepts ANY JSON ({ categories, channels }, { channels: [{ name, group, url, quality, alive }] }, or raw array)
 * and produces clean categories, merged multi-quality channels, and natural numeric sorting (1, 2, 3, 4...).
 */
export function organizeCatalogInput(rawData, normalizeSourcesFn) {
  let rawCats = [];
  let rawChs = [];

  if (Array.isArray(rawData)) {
    rawChs = rawData;
  } else if (rawData && typeof rawData === "object") {
    rawCats = Array.isArray(rawData.categories) ? rawData.categories : [];
    rawChs = Array.isArray(rawData.channels) ? rawData.channels : [];
  }

  const stats = {
    rawCategories: rawCats.length,
    rawChannels: rawChs.length,
    removedSeparators: 0,
    removedDead: 0,
    removedInvalidUrls: 0,
    removedDuplicates: 0,
    mergedQualitySources: 0,
    cleanedLogos: 0
  };

  // Map explicit input category IDs -> raw names (for legacy exports that had categories[])
  const inputCatIdToRawName = new Map();
  const inputCatIdToIcon = new Map();
  for (const c of rawCats) {
    if (!c || typeof c !== "object") continue;
    const cname = String(c.name || "").trim();
    if (!cname || isDecorativeSeparator(cname)) {
      stats.removedSeparators++;
      continue;
    }
    const cid = String(c.id || "").trim();
    if (cid) {
      inputCatIdToRawName.set(cid, cname);
      const logoRes = sanitizeLogoUrl(c.icon_url || c.iconUrl || "");
      if (logoRes.cleaned) stats.cleanedLogos++;
      if (logoRes.url) inputCatIdToIcon.set(cid, logoRes.url);
    }
  }

  // Step 1: Clean channels, infer/normalize category, merge multi-quality variants into sources[]
  const categoryMap = new Map(); // catId -> { id, name, icon_url, channels: [] }
  const channelByMergeKey = new Map(); // mergeKey -> channelObj
  const globalSeenUrls = new Set();

  for (let i = 0; i < rawChs.length; i++) {
    const ch = rawChs[i];
    if (!ch || typeof ch !== "object") continue;

    if (ch.alive === false) {
      stats.removedDead++;
      continue;
    }

    const originalName = String(ch.name || ch.tvg_name || "").trim();
    if (!originalName || isDecorativeSeparator(originalName)) {
      stats.removedSeparators++;
      continue;
    }

    // Collect candidate stream sources
    const qualityLabel = detectQualityLabel(ch.quality, originalName);
    const rawSources = Array.isArray(ch.sources) && ch.sources.length > 0
      ? ch.sources
      : (ch.url ? [{ label: qualityLabel, url: ch.url, qualities: [] }] : []);

    const validSources = normalizeSourcesFn(rawSources)
      .filter(s => isValidStreamUrl(s.url))
      .map(s => ({
        ...s,
        label: (s.label && s.label !== "Server 1" && s.label !== "Live") ? s.label : qualityLabel
      }));

    if (validSources.length === 0) {
      stats.removedInvalidUrls++;
      continue;
    }

    // Filter out already-seen URLs globally
    const freshSources = [];
    for (const s of validSources) {
      const uNorm = s.url.trim().toLowerCase();
      if (globalSeenUrls.has(uNorm)) {
        stats.removedDuplicates++;
        continue;
      }
      globalSeenUrls.add(uNorm);
      freshSources.push(s);
    }
    if (freshSources.length === 0) continue;

    // Resolve category name from explicit `group` / `category_name` / `category_id` / channel brand
    const rawCatHint = ch.group
      || ch.category_name
      || ch.categoryName
      || inputCatIdToRawName.get(String(ch.category_id || ch.categoryId || "").trim())
      || "";
    const catName = normalizeCategoryName(rawCatHint, originalName);
    const catId = slugifyId("cat", catName);

    if (!categoryMap.has(catId)) {
      const iconHint = inputCatIdToIcon.get(String(ch.category_id || ch.categoryId || "").trim()) || "";
      categoryMap.set(catId, {
        id: catId,
        name: catName,
        icon_url: iconHint,
        channels: []
      });
    }

    const displayName = cleanChannelName(originalName);
    const logoRes = sanitizeLogoUrl(ch.logo_url || ch.logoUrl || ch.tvg_logo || ch.logo || "");
    if (logoRes.cleaned) stats.cleanedLogos++;

    const mKey = channelMergeKey(catId, displayName);
    if (channelByMergeKey.has(mKey)) {
      // Merge quality sources into existing channel card!
      const existing = channelByMergeKey.get(mKey);
      for (const s of freshSources) {
        const labelExists = existing.sources.some(ex => ex.label.toUpperCase() === s.label.toUpperCase());
        const finalLabel = labelExists ? `${s.label} #${existing.sources.length + 1}` : s.label;
        existing.sources.push({ ...s, label: finalLabel });
      }
      if (!existing.logo_url && logoRes.url) existing.logo_url = logoRes.url;
      stats.mergedQualitySources += freshSources.length;
    } else {
      const chObj = {
        id: slugifyId("ch", `${catName}_${displayName}`),
        category_id: catId,
        name: displayName,
        logo_url: logoRes.url,
        sources: freshSources
      };
      channelByMergeKey.set(mKey, chObj);
      categoryMap.get(catId).channels.push(chObj);
    }
  }

  // Step 2: Sort categories by curated OTT priority, then alphabetically
  const sortedCategories = Array.from(categoryMap.values())
    .filter(c => c.channels.length > 0)
    .sort((a, b) => {
      const pa = categoryPriorityIndex(a.name);
      const pb = categoryPriorityIndex(b.name);
      if (pa !== pb) return pa - pb;
      return naturalCompare(a.name, b.name);
    });

  // Step 3: Sort channels inside each category in strict natural numeric order (1, 2, 3, 4 ... 10, 11, 12)
  // and sort each channel's sources by best quality first (4K > FHD > HD > SD)
  const finalCategories = [];
  const finalChannels = [];
  const usedChIds = new Set();

  sortedCategories.forEach((cat, catIdx) => {
    finalCategories.push({
      id: cat.id,
      name: cat.name,
      icon_url: cat.icon_url || "",
      sort_order: catIdx + 1
    });

    cat.channels.sort((a, b) => naturalCompare(a.name, b.name));

    cat.channels.forEach((ch, chIdx) => {
      ch.sources.sort((s1, s2) => {
        const r1 = QUALITY_RANK[String(s1.label || "").toUpperCase().split(/\s+/)[0]] || 10;
        const r2 = QUALITY_RANK[String(s2.label || "").toUpperCase().split(/\s+/)[0]] || 10;
        return r1 - r2;
      });
      let uniqueId = ch.id;
      let suffix = 2;
      while (usedChIds.has(uniqueId)) {
        uniqueId = `${ch.id}_${suffix++}`;
      }
      usedChIds.add(uniqueId);
      finalChannels.push({
        id: uniqueId,
        category_id: cat.id,
        name: ch.name,
        logo_url: ch.logo_url || "",
        sources: ch.sources,
        sort_order: chIdx + 1
      });
    });
  });

  stats.keptCategories = finalCategories.length;
  stats.keptChannels = finalChannels.length;
  return { categories: finalCategories, channels: finalChannels, stats };
}
