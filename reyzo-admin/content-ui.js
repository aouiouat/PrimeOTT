/**
 * REYZO Admin Panel — Content Manager UI Controller (v3.3)
 * Handles:
 *  - Live Categories, Live Channels (multi-source editor + live Stream Health Test)
 *  - Smart JSON & M3U Import (auto-strips decorative dividers, base64 logos, invalid URLs, duplicates) + Export JSON Backup
 *  - VOD Overrides (hide titles + inject priority direct streams)
 */

import { AdminApi } from "./api.js";
import { t } from "./i18n.js";

const ROLE_RANK = { USER: 0, MODERATOR: 1, ADMIN: 2, SUPER_ADMIN: 3 };

function $(id) {
  return document.getElementById(id);
}

function escapeHtml(val) {
  return String(val ?? "")
    .replace(/&/g, "&amp;")
    .replace(/</g, "&lt;")
    .replace(/>/g, "&gt;")
    .replace(/"/g, "&quot;")
    .replace(/'/g, "&#39;");
}

function downloadJsonFile(filename, dataObj) {
  const blob = new Blob([JSON.stringify(dataObj, null, 2)], { type: "application/json;charset=utf-8" });
  const url = URL.createObjectURL(blob);
  const a = document.createElement("a");
  a.href = url;
  a.download = filename;
  document.body.appendChild(a);
  a.click();
  a.remove();
  URL.revokeObjectURL(url);
}

export function createContentManager({ getMe, showToast, openModal, closeModal }) {
  const cState = {
    subtab: "categories",
    categories: [],
    channels: [],
    chPage: 1,
    chTotalPages: 1,
    vods: [],
    streamHealth: {} // channelId -> { ok, status, latencyMs }
  };

  function canAdmin() {
    const me = getMe();
    return (ROLE_RANK[me?.role] || 0) >= ROLE_RANK.ADMIN;
  }

  function switchSubtab(tab) {
    cState.subtab = tab;
    document.querySelectorAll("[data-content-tab]").forEach((b) => {
      b.classList.toggle("active", b.getAttribute("data-content-tab") === tab);
    });
    ["categories", "channels", "vod"].forEach((k) => {
      $(`contentPanel-${k}`)?.classList.toggle("hidden", k !== tab);
    });
    if (tab === "categories") loadCategories();
    else if (tab === "channels") loadChannels();
    else if (tab === "vod") loadVodOverrides();
  }

  // ==================== 1. CATEGORIES ====================
  async function loadCategories() {
    const tbody = $("categoriesTableBody");
    if (!tbody) return;
    tbody.innerHTML = `<tr><td colspan="5" class="empty-cell">...</td></tr>`;
    try {
      const res = await AdminApi.listCategories();
      cState.categories = res.categories || [];
      populateCategoryDropdowns();
      renderCategories();
    } catch (err) {
      tbody.innerHTML = `<tr><td colspan="5" class="empty-cell">${escapeHtml(err.message)}</td></tr>`;
      showToast(err.message, "error");
    }
  }

  function populateCategoryDropdowns() {
    const filterSel = $("channelsCatFilter");
    const modalSel = $("chCategoryId");
    const prevFilter = filterSel ? filterSel.value : "ALL";
    if (filterSel) {
      filterSel.innerHTML = `<option value="ALL">${escapeHtml(t("filter_all_cats"))}</option>` +
        cState.categories.map((c) => `<option value="${escapeHtml(c.id)}">${escapeHtml(c.name)}</option>`).join("");
      if (Array.from(filterSel.options).some((o) => o.value === prevFilter)) {
        filterSel.value = prevFilter;
      }
    }
    if (modalSel) {
      modalSel.innerHTML = cState.categories.map((c) => `<option value="${escapeHtml(c.id)}">${escapeHtml(c.name)}</option>`).join("");
    }
  }

  function renderCategories() {
    const tbody = $("categoriesTableBody");
    const isAdmin = canAdmin();
    if (cState.categories.length === 0) {
      tbody.innerHTML = `<tr><td colspan="5" class="empty-cell">${escapeHtml(t("empty_categories"))}</td></tr>`;
      return;
    }
    tbody.innerHTML = cState.categories.map((c) => `
      <tr>
        <td data-label="${escapeHtml(t("col_cat_name"))}">
          <div class="channel-cell">
            ${c.iconUrl ? `<img class="channel-thumb" src="${escapeHtml(c.iconUrl)}" alt="" onerror="this.style.display='none'" />` : ""}
            <div class="user-cell">
              <span class="user-cell-name">${escapeHtml(c.name)}</span>
              <span class="user-cell-meta">${escapeHtml(c.id)}</span>
            </div>
          </div>
        </td>
        <td data-label="${escapeHtml(t("col_cat_order"))}" class="mono">${c.sortOrder}</td>
        <td data-label="${escapeHtml(t("col_cat_channels"))}" class="mono">${c.channelCount}</td>
        <td data-label="${escapeHtml(t("col_status"))}">
          <span class="status-badge ${c.isHidden ? "status-banned" : "status-active"}">
            ${escapeHtml(c.isHidden ? t("status_hidden") : t("status_visible"))}
          </span>
        </td>
        <td data-label="${escapeHtml(t("col_actions"))}">
          <div class="actions-cell">
            ${isAdmin ? `
              <button type="button" class="btn btn-secondary btn-sm" data-cat-act="edit" data-id="${escapeHtml(c.id)}">${escapeHtml(t("btn_edit"))}</button>
              <button type="button" class="btn btn-ghost btn-sm" data-cat-act="toggle" data-id="${escapeHtml(c.id)}">${escapeHtml(c.isHidden ? t("btn_show") : t("btn_hide"))}</button>
              <button type="button" class="btn btn-danger btn-sm" data-cat-act="delete" data-id="${escapeHtml(c.id)}">${escapeHtml(t("btn_delete"))}</button>
            ` : "—"}
          </div>
        </td>
      </tr>
    `).join("");
  }

  function openCategoryModal(cat = null) {
    $("catEditId").value = cat ? cat.id : "";
    $("catModalTitle").textContent = cat ? t("modal_cat_edit") : t("modal_cat_add");
    $("catNameInput").value = cat ? cat.name : "";
    $("catIconInput").value = cat ? (cat.iconUrl || "") : "";
    $("catOrderInput").value = String(cat ? (cat.sortOrder ?? 0) : cState.categories.length);
    $("catHiddenInput").checked = !!(cat && cat.isHidden);
    openModal("categoryModal");
  }

  // ==================== 2. CHANNELS ====================
  async function loadChannels() {
    const tbody = $("channelsTableBody");
    if (!tbody) return;
    tbody.innerHTML = `<tr><td colspan="5" class="empty-cell">...</td></tr>`;
    try {
      if (cState.categories.length === 0) {
        const cr = await AdminApi.listCategories();
        cState.categories = cr.categories || [];
        populateCategoryDropdowns();
      }
      const res = await AdminApi.listChannels({
        q: $("channelsSearchInput").value.trim(),
        category_id: $("channelsCatFilter").value,
        status: $("channelsStatusFilter").value,
        page: cState.chPage,
        limit: 30
      });
      cState.channels = res.channels || [];
      cState.chTotalPages = res.totalPages || 1;
      renderChannels(res);
    } catch (err) {
      tbody.innerHTML = `<tr><td colspan="5" class="empty-cell">${escapeHtml(err.message)}</td></tr>`;
      showToast(err.message, "error");
    }
  }

  function renderChannels(res) {
    const tbody = $("channelsTableBody");
    const isAdmin = canAdmin();
    if (cState.channels.length === 0) {
      tbody.innerHTML = `<tr><td colspan="5" class="empty-cell">${escapeHtml(t("empty_channels"))}</td></tr>`;
    } else {
      tbody.innerHTML = cState.channels.map((ch) => {
        const badgeClass = ch.isBroken ? "badge-warn" : (ch.isHidden ? "status-banned" : "status-active");
        const badgeText = ch.isBroken ? t("status_broken") : (ch.isHidden ? t("status_hidden") : t("status_visible"));
        const health = cState.streamHealth[ch.id];
        const healthHtml = health
          ? `<span class="test-result-pill ${health.ok ? "ok" : "fail"}" style="margin-top:4px">${health.ok ? `✓ ${health.status} • ${health.latencyMs}ms` : `✕ ${health.status || "ERR"}`}</span>`
          : "";
        return `
          <tr>
            <td data-label="${escapeHtml(t("col_ch_name"))}">
              <div class="channel-cell">
                ${ch.logoUrl ? `<img class="channel-thumb" src="${escapeHtml(ch.logoUrl)}" alt="" onerror="this.style.display='none'" />` : ""}
                <div class="user-cell">
                  <span class="user-cell-name">${escapeHtml(ch.name)}</span>
                  <span class="user-cell-meta">${escapeHtml(ch.id)}</span>
                  ${healthHtml}
                </div>
              </div>
            </td>
            <td data-label="${escapeHtml(t("col_ch_cat"))}">${escapeHtml(ch.categoryName || ch.categoryId)}</td>
            <td data-label="${escapeHtml(t("col_ch_sources"))}" class="mono">${(() => {
              const srcs = ch.sources || [];
              const qCount = srcs.reduce((acc, s) => acc + (Array.isArray(s.qualities) ? s.qualities.length : 0), 0);
              return qCount > 0 ? `${srcs.length} (${qCount}Q)` : String(srcs.length);
            })()}</td>
            <td data-label="${escapeHtml(t("col_status"))}"><span class="status-badge ${badgeClass}">${escapeHtml(badgeText)}</span></td>
            <td data-label="${escapeHtml(t("col_actions"))}">
              <div class="actions-cell">
                <button type="button" class="btn btn-ghost btn-sm" data-ch-act="test" data-id="${escapeHtml(ch.id)}">⚡ ${escapeHtml(t("btn_test_stream"))}</button>
                ${isAdmin ? `
                  <button type="button" class="btn btn-secondary btn-sm" data-ch-act="edit" data-id="${escapeHtml(ch.id)}">${escapeHtml(t("btn_edit"))}</button>
                  <button type="button" class="btn btn-ghost btn-sm" data-ch-act="hide" data-id="${escapeHtml(ch.id)}">${escapeHtml(ch.isHidden ? t("btn_show") : t("btn_hide"))}</button>
                  <button type="button" class="btn ${ch.isBroken ? "btn-success" : "btn-ghost"} btn-sm" data-ch-act="broken" data-id="${escapeHtml(ch.id)}">${escapeHtml(ch.isBroken ? t("btn_mark_fixed") : t("btn_mark_broken"))}</button>
                  <button type="button" class="btn btn-danger btn-sm" data-ch-act="delete" data-id="${escapeHtml(ch.id)}">${escapeHtml(t("btn_delete"))}</button>
                ` : ""}
              </div>
            </td>
          </tr>
        `;
      }).join("");
    }

    $("channelsPaginationInfo").textContent = t("pagination_text", {
      page: res.page || 1,
      pages: res.totalPages || 1,
      total: res.total || 0
    });
    $("btnChannelsPrev").disabled = (res.page || 1) <= 1;
    $("btnChannelsNext").disabled = (res.page || 1) >= (res.totalPages || 1);
  }

  function ensureQualityDatalist() {
    if (document.getElementById("reyzoQualityPresets")) return;
    const dl = document.createElement("datalist");
    dl.id = "reyzoQualityPresets";
    ["4K", "FHD", "HD", "SD", "LOW", "1080p", "720p", "480p", "AUTO"].forEach((q) => {
      const opt = document.createElement("option");
      opt.value = q;
      dl.appendChild(opt);
    });
    document.body.appendChild(dl);
  }

  function addSourceQualityRow(qListEl, qLabel = "FHD", qUrl = "") {
    ensureQualityDatalist();
    const qRow = document.createElement("div");
    qRow.className = "quality-row";
    qRow.innerHTML = `
      <input type="text" class="qual-label" list="reyzoQualityPresets" placeholder="FHD / HD / SD" value="${escapeHtml(qLabel)}" />
      <input type="url" class="qual-url" dir="ltr" placeholder="${escapeHtml(t("ph_quality_url"))}" value="${escapeHtml(qUrl)}" />
      <button type="button" class="icon-btn btn-remove-qual" aria-label="Remove quality">✕</button>
    `;
    qRow.querySelector(".btn-remove-qual").addEventListener("click", () => qRow.remove());
    qListEl.appendChild(qRow);
  }

  function addChannelSourceRow(label = "", url = "", qualities = []) {
    ensureQualityDatalist();
    const container = $("chSourcesList");
    const nextIdx = container.querySelectorAll(".source-card").length + 1;
    const card = document.createElement("div");
    card.className = "source-card";
    card.innerHTML = `
      <div class="source-card-head">
        <input type="text" class="src-label" placeholder="${escapeHtml(t("ph_source_name"))}" value="${escapeHtml(label || `Server ${nextIdx}`)}" />
        <button type="button" class="icon-btn btn-remove-src" aria-label="Remove">✕</button>
      </div>
      <input type="url" class="src-url" dir="ltr" placeholder="${escapeHtml(t("ph_source_default_url"))}" value="${escapeHtml(url)}" />
      <div class="source-qualities-box">
        <div class="source-qualities-head">
          <span class="source-qualities-label">${escapeHtml(t("lbl_source_qualities"))}</span>
          <button type="button" class="btn btn-ghost btn-xs btn-add-quality">${escapeHtml(t("btn_add_quality"))}</button>
        </div>
        <div class="source-qualities-list"></div>
      </div>
    `;
    const qList = card.querySelector(".source-qualities-list");
    card.querySelector(".btn-remove-src").addEventListener("click", () => card.remove());
    card.querySelector(".btn-add-quality").addEventListener("click", () => {
      const presets = ["4K", "FHD", "HD", "SD", "LOW"];
      const used = new Set(Array.from(qList.querySelectorAll(".qual-label")).map((i) => i.value.trim().toUpperCase()));
      const nextPreset = presets.find((p) => !used.has(p)) || "HD";
      addSourceQualityRow(qList, nextPreset, "");
    });
    if (Array.isArray(qualities) && qualities.length > 0) {
      qualities.forEach((q) => {
        if (q && (q.url || q.label)) {
          addSourceQualityRow(qList, q.label || "HD", q.url || "");
        }
      });
    }
    container.appendChild(card);
  }

  function openChannelModal(ch = null) {
    if (cState.categories.length === 0) {
      showToast(t("empty_categories"), "error");
      return;
    }
    populateCategoryDropdowns();
    $("chEditId").value = ch ? ch.id : "";
    $("chModalTitle").textContent = ch ? t("modal_ch_edit") : t("modal_ch_add");
    $("chNameInput").value = ch ? ch.name : "";
    $("chCategoryId").value = ch ? ch.categoryId : (cState.categories[0]?.id || "");
    $("chLogoInput").value = ch ? (ch.logoUrl || "") : "";
    $("chOrderInput").value = String(ch ? (ch.sortOrder ?? 0) : 0);
    $("chHiddenInput").checked = !!(ch && ch.isHidden);
    $("chBrokenInput").checked = !!(ch && ch.isBroken);

    const list = $("chSourcesList");
    list.innerHTML = "";
    const sources = ch && Array.isArray(ch.sources) && ch.sources.length > 0
      ? ch.sources
      : [{ label: "Server 1", url: "", qualities: [] }];
    sources.forEach((s) => addChannelSourceRow(s.label || "", s.url || "", Array.isArray(s.qualities) ? s.qualities : []));
    openModal("channelModal");
  }

  // ==================== 3. VOD OVERRIDES ====================
  async function loadVodOverrides() {
    const tbody = $("vodTableBody");
    if (!tbody) return;
    tbody.innerHTML = `<tr><td colspan="5" class="empty-cell">...</td></tr>`;
    try {
      const res = await AdminApi.listVodOverrides({
        q: $("vodSearchInput").value.trim(),
        media_type: $("vodTypeFilter").value
      });
      cState.vods = res.overrides || [];
      renderVodOverrides();
    } catch (err) {
      tbody.innerHTML = `<tr><td colspan="5" class="empty-cell">${escapeHtml(err.message)}</td></tr>`;
      showToast(err.message, "error");
    }
  }

  function renderVodOverrides() {
    const tbody = $("vodTableBody");
    const isAdmin = canAdmin();
    if (cState.vods.length === 0) {
      tbody.innerHTML = `<tr><td colspan="5" class="empty-cell">${escapeHtml(t("empty_vod"))}</td></tr>`;
      return;
    }
    tbody.innerHTML = cState.vods.map((v) => `
      <tr>
        <td data-label="${escapeHtml(t("col_vod_title"))}">
          <div class="user-cell">
            <span class="user-cell-name">${escapeHtml(v.title || `TMDB #${v.tmdbId}`)}</span>
            <span class="user-cell-meta">TMDB #${escapeHtml(v.tmdbId)} ${v.note ? `• ${escapeHtml(v.note)}` : ""}</span>
          </div>
        </td>
        <td data-label="${escapeHtml(t("col_vod_type"))}"><span class="role-badge ${v.mediaType === "tv" ? "role-mod" : "role-super"}">${escapeHtml(v.mediaType === "tv" ? t("type_tv") : t("type_movie"))}</span></td>
        <td data-label="${escapeHtml(t("col_vod_sources_subs"))}" class="mono">
          ▶ ${(v.customStreams || []).length} &nbsp;•&nbsp; CC ${(v.customSubtitles || []).length}
        </td>
        <td data-label="${escapeHtml(t("col_status"))}">
          <span class="status-badge ${v.isHidden ? "status-banned" : "status-active"}">
            ${escapeHtml(v.isHidden ? t("status_hidden") : t("status_visible"))}
          </span>
        </td>
        <td data-label="${escapeHtml(t("col_actions"))}">
          <div class="actions-cell">
            ${isAdmin ? `
              <button type="button" class="btn btn-secondary btn-sm" data-vod-act="edit" data-id="${v.id}">${escapeHtml(t("btn_edit"))}</button>
              <button type="button" class="btn btn-ghost btn-sm" data-vod-act="toggle" data-id="${v.id}">${escapeHtml(v.isHidden ? t("btn_show") : t("btn_hide"))}</button>
              <button type="button" class="btn btn-danger btn-sm" data-vod-act="delete" data-id="${v.id}">${escapeHtml(t("btn_delete"))}</button>
            ` : "—"}
          </div>
        </td>
      </tr>
    `).join("");
  }

  function addVodStreamRow(serverName = "", url = "", referer = "") {
    const container = $("vodStreamsList");
    if (!container) return;
    const row = document.createElement("div");
    row.className = "source-row-vod";
    row.innerHTML = `
      <input type="text" class="vod-srv-name" placeholder="REYZO VIP" value="${escapeHtml(serverName)}" />
      <input type="url" class="vod-srv-url" dir="ltr" placeholder="https://.../movie.m3u8" value="${escapeHtml(url)}" />
      <input type="text" class="vod-srv-ref" dir="ltr" placeholder="Referer (opt)" value="${escapeHtml(referer)}" />
      <button type="button" class="icon-btn btn-remove-src" aria-label="Remove">✕</button>
    `;
    row.querySelector(".btn-remove-src").addEventListener("click", () => row.remove());
    container.appendChild(row);
  }

  function addVodSubtitleRow(lang = "ar", label = "", url = "") {
    const container = $("vodSubtitlesList");
    if (!container) return;
    const normL = String(lang || "ar").toLowerCase();
    const row = document.createElement("div");
    row.className = "source-row-sub";
    row.innerHTML = `
      <select class="select-input vod-sub-lang">
        <option value="ar"${normL === "ar" ? " selected" : ""}>AR</option>
        <option value="fr"${normL === "fr" ? " selected" : ""}>FR</option>
        <option value="en"${normL === "en" ? " selected" : ""}>EN</option>
        <option value="es"${normL === "es" ? " selected" : ""}>ES</option>
        <option value="tr"${normL === "tr" ? " selected" : ""}>TR</option>
        <option value="de"${normL === "de" ? " selected" : ""}>DE</option>
      </select>
      <input type="text" class="vod-sub-label" placeholder="العربية / Français" value="${escapeHtml(label)}" />
      <input type="url" class="vod-sub-url" dir="ltr" placeholder="https://.../subtitle.srt" value="${escapeHtml(url)}" />
      <button type="button" class="icon-btn btn-remove-src" aria-label="Remove">✕</button>
    `;
    row.querySelector(".btn-remove-src").addEventListener("click", () => row.remove());
    container.appendChild(row);
  }

  function openVodModal(ov = null) {
    $("vodModalTitle").textContent = ov ? t("modal_vod_edit") : t("modal_vod_add");
    $("vodTmdbIdInput").value = ov ? ov.tmdbId : "";
    $("vodTmdbIdInput").readOnly = !!ov;
    $("vodTypeInput").value = ov ? ov.mediaType : "movie";
    $("vodTypeInput").disabled = !!ov;
    $("vodTitleInput").value = ov ? (ov.title || "") : "";
    $("vodHiddenInput").checked = !!(ov && ov.isHidden);
    $("vodNoteInput").value = ov ? (ov.note || "") : "";

    const list = $("vodStreamsList");
    if (list) {
      list.innerHTML = "";
      const streams = ov && Array.isArray(ov.customStreams) ? ov.customStreams : [];
      if (streams.length > 0) {
        streams.forEach((s) => addVodStreamRow(s.server_name || "", s.url || "", s.referer || ""));
      } else {
        // Always display 1 clean Movie Source row so fields are immediately visible
        addVodStreamRow("REYZO VIP 1", "", "");
      }
    }

    const subList = $("vodSubtitlesList");
    if (subList) {
      subList.innerHTML = "";
      const subs = ov && Array.isArray(ov.customSubtitles) ? ov.customSubtitles : [];
      if (subs.length > 0) {
        subs.forEach((s) => addVodSubtitleRow(s.lang || "ar", s.label || "", s.url || ""));
      } else {
        // Always display 1 clean Subtitle row so fields are immediately visible
        addVodSubtitleRow("ar", "العربية", "");
      }
    }
    openModal("vodModal");
  }

  // ==================== WIRE EVENTS ====================
  function bindEvents() {
    document.querySelectorAll("[data-content-tab]").forEach((btn) => {
      btn.addEventListener("click", () => switchSubtab(btn.getAttribute("data-content-tab")));
    });

    // Smart Import JSON or M3U into D1 (auto-strips separators, base64 logos, duplicates)
    $("btnImportJson")?.addEventListener("click", () => {
      const inp = $("importJsonFileInput");
      if (inp) {
        inp.value = "";
        inp.click();
      }
    });

    $("importJsonFileInput")?.addEventListener("change", async (e) => {
      const file = e.target.files?.[0];
      if (!file) return;
      const btn = $("btnImportJson");
      const replaceExisting = !!$("chkReplaceOnImport")?.checked;
      if (btn) btn.disabled = true;
      try {
        const text = await file.text();
        const isM3u = /\.m3u8?$/i.test(file.name) || text.trim().startsWith("#EXTM3U");
        let res;
        if (isM3u) {
          res = await AdminApi.importCatalogM3u(text, replaceExisting);
        } else {
          const parsed = JSON.parse(text);
          res = await AdminApi.importCatalogJson(parsed, replaceExisting);
        }
        const cs = res.cleaningStats || {};
        const reportEl = $("catalogCleanReport");
        if (reportEl) {
          reportEl.classList.remove("hidden");
          reportEl.textContent = `✓ Auto-organized ${res.importedCategories || 0} categories & ${res.importedChannels || 0} channels (sorted 1, 2, 3...) — Merged ${cs.mergedQualitySources || 0} multi-quality streams, cleaned ${cs.removedSeparators || 0} dividers, ${cs.removedDuplicates || 0} duplicates, ${cs.cleanedLogos || 0} bad logos.`;
        }
        showToast(t("toast_imported", { cats: res.importedCategories || 0, chs: res.importedChannels || 0 }), "success");
        await loadCategories();
        if (cState.subtab === "channels") await loadChannels();
      } catch (err) {
        showToast(err instanceof SyntaxError ? t("toast_invalid_json") : err.message, "error");
      } finally {
        if (btn) btn.disabled = false;
      }
    });

    // 1-Click Auto-Organize & Numeric Sort existing D1 catalog
    $("btnAutoOrganizeCatalog")?.addEventListener("click", async () => {
      const btn = $("btnAutoOrganizeCatalog");
      if (btn) btn.disabled = true;
      try {
        const res = await AdminApi.autoOrganizeCatalog();
        const cs = res.cleaningStats || {};
        const reportEl = $("catalogCleanReport");
        if (reportEl) {
          reportEl.classList.remove("hidden");
          reportEl.textContent = `✨ Organized into ${res.importedCategories || 0} categories & ${res.importedChannels || 0} channels (1, 2, 3...) — Merged ${cs.mergedQualitySources || 0} qualities, removed ${cs.removedSeparators || 0} dividers & ${cs.removedDuplicates || 0} duplicates.`;
        }
        showToast(t("toast_imported", { cats: res.importedCategories || 0, chs: res.importedChannels || 0 }), "success");
        await loadCategories();
        if (cState.subtab === "channels") await loadChannels();
      } catch (err) {
        showToast(err.message, "error");
      } finally {
        if (btn) btn.disabled = false;
      }
    });

    // Export full catalog JSON backup
    $("btnExportCatalog")?.addEventListener("click", async () => {
      const btn = $("btnExportCatalog");
      if (btn) btn.disabled = true;
      try {
        const res = await AdminApi.exportCatalog();
        const dateTag = new Date().toISOString().slice(0, 10);
        downloadJsonFile(`reyzo-catalog-${dateTag}.json`, {
          exportedAt: res.exportedAt,
          categories: res.categories || [],
          channels: res.channels || []
        });
        showToast(`✓ Exported ${(res.channels || []).length} channels`, "success");
      } catch (err) {
        showToast(err.message, "error");
      } finally {
        if (btn) btn.disabled = false;
      }
    });

    // Categories buttons
    $("btnAddCategory")?.addEventListener("click", () => openCategoryModal(null));
    $("btnReloadCategories")?.addEventListener("click", () => loadCategories());
    $("categoriesTableBody")?.addEventListener("click", async (e) => {
      const btn = e.target.closest("button[data-cat-act]");
      if (!btn) return;
      const act = btn.getAttribute("data-cat-act");
      const id = btn.getAttribute("data-id");
      const cat = cState.categories.find((x) => x.id === id);
      if (!cat) return;
      if (act === "edit") {
        openCategoryModal(cat);
      } else if (act === "toggle") {
        try {
          await AdminApi.updateCategory(id, { isHidden: !cat.isHidden });
          showToast(t("toast_cat_saved"), "success");
          loadCategories();
        } catch (err) { showToast(err.message, "error"); }
      } else if (act === "delete") {
        if (!window.confirm(t("confirm_delete_generic"))) return;
        try {
          await AdminApi.deleteCategory(id, false);
          showToast(t("toast_cat_deleted"), "success");
          loadCategories();
        } catch (err) { showToast(err.message, "error"); }
      }
    });

    $("categoryForm")?.addEventListener("submit", async (e) => {
      e.preventDefault();
      const editId = $("catEditId").value.trim();
      const payload = {
        name: $("catNameInput").value.trim(),
        iconUrl: $("catIconInput").value.trim(),
        sortOrder: parseInt($("catOrderInput").value, 10) || 0,
        isHidden: $("catHiddenInput").checked
      };
      try {
        if (editId) await AdminApi.updateCategory(editId, payload);
        else await AdminApi.createCategory(payload);
        closeModal("categoryModal");
        showToast(t("toast_cat_saved"), "success");
        loadCategories();
      } catch (err) {
        showToast(err.message, "error");
      }
    });

    // Channels buttons & filters
    $("btnAddChannel")?.addEventListener("click", () => openChannelModal(null));
    $("btnAddChSource")?.addEventListener("click", () => addChannelSourceRow(`Server ${$("chSourcesList").children.length + 1}`, ""));
    $("btnReloadChannels")?.addEventListener("click", () => loadChannels());
    let chTimer = null;
    $("channelsSearchInput")?.addEventListener("input", () => {
      clearTimeout(chTimer);
      chTimer = setTimeout(() => { cState.chPage = 1; loadChannels(); }, 300);
    });
    $("channelsCatFilter")?.addEventListener("change", () => { cState.chPage = 1; loadChannels(); });
    $("channelsStatusFilter")?.addEventListener("change", () => { cState.chPage = 1; loadChannels(); });
    $("btnChannelsPrev")?.addEventListener("click", () => { if (cState.chPage > 1) { cState.chPage--; loadChannels(); } });
    $("btnChannelsNext")?.addEventListener("click", () => { if (cState.chPage < cState.chTotalPages) { cState.chPage++; loadChannels(); } });

    $("channelsTableBody")?.addEventListener("click", async (e) => {
      const btn = e.target.closest("button[data-ch-act]");
      if (!btn) return;
      const act = btn.getAttribute("data-ch-act");
      const id = btn.getAttribute("data-id");
      const ch = cState.channels.find((x) => x.id === id);
      if (!ch) return;
      if (act === "test") {
        const primaryUrl = ch.sources?.[0]?.url || "";
        if (!primaryUrl) {
          showToast("No stream URL found", "error");
          return;
        }
        btn.disabled = true;
        btn.textContent = "...";
        try {
          const r = await AdminApi.testUrl(primaryUrl);
          cState.streamHealth[ch.id] = { ok: !!r.ok, status: r.status || 0, latencyMs: r.latencyMs || 0 };
          showToast(r.ok ? `✓ ${ch.name}: HTTP ${r.status} (${r.latencyMs}ms)` : `✕ ${ch.name}: ${r.statusText || ("HTTP " + r.status)}`, r.ok ? "success" : "error");
          renderChannels({ page: cState.chPage, totalPages: cState.chTotalPages, total: cState.channels.length });
        } catch (err) {
          showToast(err.message, "error");
          btn.disabled = false;
          btn.textContent = `⚡ ${t("btn_test_stream")}`;
        }
      } else if (act === "edit") {
        openChannelModal(ch);
      } else if (act === "hide") {
        try {
          await AdminApi.updateChannel(id, { isHidden: !ch.isHidden });
          showToast(t("toast_ch_saved"), "success");
          loadChannels();
        } catch (err) { showToast(err.message, "error"); }
      } else if (act === "broken") {
        try {
          await AdminApi.updateChannel(id, { isBroken: !ch.isBroken });
          showToast(t("toast_ch_saved"), "success");
          loadChannels();
        } catch (err) { showToast(err.message, "error"); }
      } else if (act === "delete") {
        if (!window.confirm(t("confirm_delete_generic"))) return;
        try {
          await AdminApi.deleteChannel(id);
          showToast(t("toast_ch_deleted"), "success");
          loadChannels();
        } catch (err) { showToast(err.message, "error"); }
      }
    });

    $("channelForm")?.addEventListener("submit", async (e) => {
      e.preventDefault();
      const editId = $("chEditId").value.trim();
      const sources = Array.from($("chSourcesList").querySelectorAll(".source-card")).map((card, idx) => {
        const label = card.querySelector(".src-label")?.value.trim() || `Server ${idx + 1}`;
        const baseUrl = card.querySelector(".src-url")?.value.trim() || "";
        const qualities = Array.from(card.querySelectorAll(".quality-row")).map((qRow, qIdx) => ({
          label: qRow.querySelector(".qual-label")?.value.trim() || `Q${qIdx + 1}`,
          url: qRow.querySelector(".qual-url")?.value.trim() || ""
        })).filter((q) => q.url);
        return {
          label,
          url: baseUrl || (qualities[0]?.url || ""),
          qualities
        };
      }).filter((s) => s.url);

      if (sources.length === 0) {
        showToast(t("err_need_source_url"), "error");
        return;
      }

      const payload = {
        name: $("chNameInput").value.trim(),
        categoryId: $("chCategoryId").value,
        logoUrl: $("chLogoInput").value.trim(),
        sortOrder: parseInt($("chOrderInput").value, 10) || 0,
        isHidden: $("chHiddenInput").checked,
        isBroken: $("chBrokenInput").checked,
        sources
      };
      try {
        if (editId) await AdminApi.updateChannel(editId, payload);
        else await AdminApi.createChannel(payload);
        closeModal("channelModal");
        showToast(t("toast_ch_saved"), "success");
        loadChannels();
      } catch (err) {
        showToast(err.message, "error");
      }
    });

    // VOD Overrides buttons & filters
    $("btnAddVod")?.addEventListener("click", () => openVodModal(null));
    $("btnAddVodStream")?.addEventListener("click", () => addVodStreamRow(`REYZO VIP ${($("vodStreamsList")?.children.length || 0) + 1}`, "", ""));
    $("btnAddVodSubtitle")?.addEventListener("click", () => addVodSubtitleRow("ar", "", ""));
    $("btnReloadVod")?.addEventListener("click", () => loadVodOverrides());
    let vodTimer = null;
    $("vodSearchInput")?.addEventListener("input", () => {
      clearTimeout(vodTimer);
      vodTimer = setTimeout(() => loadVodOverrides(), 300);
    });
    $("vodTypeFilter")?.addEventListener("change", () => loadVodOverrides());

    // Bulk Clear All Channels & Clear All Movies/Series (with Confirmation Modal)
    const openBulkClearConfirm = (targetType) => {
      const isCh = targetType === "channels";
      $("bulkClearTargetType").value = targetType;
      $("bulkClearModalTitle").textContent = isCh ? t("modal_clear_all_channels_title") : t("modal_clear_all_vod_title");
      $("bulkClearModalDesc").textContent = isCh ? t("modal_clear_all_channels_desc") : t("modal_clear_all_vod_desc");
      $("bulkClearIncludeCatsWrap")?.classList.toggle("hidden", !isCh);
      if ($("bulkClearIncludeCatsInput")) $("bulkClearIncludeCatsInput").checked = false;
      openModal("confirmBulkClearModal");
    };

    $("btnClearAllChannels")?.addEventListener("click", () => openBulkClearConfirm("channels"));
    $("btnClearAllVod")?.addEventListener("click", () => openBulkClearConfirm("vod"));

    $("confirmBulkClearForm")?.addEventListener("submit", async (e) => {
      e.preventDefault();
      const targetType = $("bulkClearTargetType").value;
      const submitBtn = $("btnConfirmBulkClear");
      if (submitBtn) submitBtn.disabled = true;
      try {
        if (targetType === "channels") {
          const includeCats = !!$("bulkClearIncludeCatsInput")?.checked;
          const res = await AdminApi.clearAllChannels(includeCats);
          closeModal("confirmBulkClearModal");
          showToast(t("toast_channels_cleared", { chs: res.deletedChannels || 0 }), "success");
          cState.chPage = 1;
          await loadCategories();
          await loadChannels();
        } else {
          const res = await AdminApi.clearAllVodOverrides();
          closeModal("confirmBulkClearModal");
          showToast(t("toast_vod_cleared", { count: res.deletedCount || 0 }), "success");
          await loadVodOverrides();
        }
      } catch (err) {
        showToast(err.message, "error");
      } finally {
        if (submitBtn) submitBtn.disabled = false;
      }
    });

    $("vodTableBody")?.addEventListener("click", async (e) => {
      const btn = e.target.closest("button[data-vod-act]");
      if (!btn) return;
      const act = btn.getAttribute("data-vod-act");
      const id = parseInt(btn.getAttribute("data-id"), 10);
      const ov = cState.vods.find((x) => x.id === id);
      if (!ov) return;
      if (act === "edit") {
        openVodModal(ov);
      } else if (act === "toggle") {
        try {
          await AdminApi.updateVodOverride(id, { isHidden: !ov.isHidden });
          showToast(t("toast_vod_saved"), "success");
          loadVodOverrides();
        } catch (err) { showToast(err.message, "error"); }
      } else if (act === "delete") {
        if (!window.confirm(t("confirm_delete_generic"))) return;
        try {
          await AdminApi.deleteVodOverride(id);
          showToast(t("toast_vod_deleted"), "success");
          loadVodOverrides();
        } catch (err) { showToast(err.message, "error"); }
      }
    });

    $("vodForm")?.addEventListener("submit", async (e) => {
      e.preventDefault();
      const customStreams = Array.from($("vodStreamsList").querySelectorAll(".source-row-vod")).map((row, idx) => ({
        server_name: row.querySelector(".vod-srv-name").value.trim() || `REYZO VIP ${idx + 1}`,
        url: row.querySelector(".vod-srv-url").value.trim(),
        referer: row.querySelector(".vod-srv-ref").value.trim(),
        is_direct: true
      })).filter((s) => s.url);

      const customSubtitles = Array.from(($("vodSubtitlesList")?.querySelectorAll(".source-row-sub") || [])).map((row) => ({
        lang: row.querySelector(".vod-sub-lang")?.value || "ar",
        label: row.querySelector(".vod-sub-label")?.value.trim() || "",
        url: row.querySelector(".vod-sub-url")?.value.trim() || ""
      })).filter((s) => s.url);

      const payload = {
        tmdbId: $("vodTmdbIdInput").value.trim(),
        mediaType: $("vodTypeInput").value,
        title: $("vodTitleInput").value.trim(),
        isHidden: $("vodHiddenInput").checked,
        note: $("vodNoteInput").value.trim(),
        customStreams,
        customSubtitles
      };
      try {
        await AdminApi.saveVodOverride(payload);
        closeModal("vodModal");
        showToast(t("toast_vod_saved"), "success");
        loadVodOverrides();
      } catch (err) {
        showToast(err.message, "error");
      }
    });

    // Bulk Stream Server / Host Replacement Modal
    $("btnBulkReplaceServer")?.addEventListener("click", async () => {
      $("bulkOldPrefixInput").value = "";
      $("bulkNewPrefixInput").value = "";
      $("bulkResetBrokenInput").checked = true;
      const hostsEl = $("bulkDetectedHosts");
      if (hostsEl) hostsEl.textContent = "...";
      openModal("bulkServerModal");
      try {
        const res = await AdminApi.listChannelHosts();
        const hosts = res.hosts || [];
        if (hosts.length > 0) {
          $("bulkOldPrefixInput").value = hosts[0].origin;
          if (hostsEl) {
            hostsEl.textContent = hosts.map((h) => `${h.origin} (${h.count})`).join(" • ");
          }
        } else if (hostsEl) {
          hostsEl.textContent = "—";
        }
      } catch (_) {
        if (hostsEl) hostsEl.textContent = "—";
      }
    });

    $("bulkServerForm")?.addEventListener("submit", async (e) => {
      e.preventDefault();
      const oldPrefix = $("bulkOldPrefixInput").value.trim();
      const newPrefix = $("bulkNewPrefixInput").value.trim();
      const resetBroken = $("bulkResetBrokenInput").checked;
      if (!oldPrefix || !newPrefix) return;
      const submitBtn = e.target.querySelector('button[type="submit"]');
      if (submitBtn) submitBtn.disabled = true;
      try {
        const res = await AdminApi.bulkReplaceServer(oldPrefix, newPrefix, resetBroken);
        closeModal("bulkServerModal");
        showToast(
          t("toast_bulk_server_replaced", { chs: res.updatedChannels || 0, srcs: res.updatedSources || 0 }),
          "success"
        );
        loadChannels();
      } catch (err) {
        showToast(err.message, "error");
      } finally {
        if (submitBtn) submitBtn.disabled = false;
      }
    });
  }

  return {
    bindEvents,
    load() {
      const isAdmin = canAdmin();
      ["btnImportJson", "btnAutoOrganizeCatalog", "btnBulkReplaceServer", "btnExportCatalog", "btnAddCategory", "btnAddChannel", "btnClearAllChannels", "btnAddVod", "btnClearAllVod"].forEach((id) => {
        const el = $(id);
        if (el) el.classList.toggle("hidden", !isAdmin);
      });
      switchSubtab(cState.subtab);
    }
  };
}
