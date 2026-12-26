/**
 * REYZO Admin Panel — Live Operations UI Controller (v3.3)
 * Handles:
 *  1) Active Watch Together Rooms monitor + Live Control (Participants, Kick, Mute All, Admin Broadcast) + Force-Close
 *  2) In-App Notifications Manager (Multilingual AR/EN/FR, One-Click Templates, Live Phone Preview, Targeted Send)
 */

import { AdminApi } from "./api.js";
import { t } from "./i18n.js";

const ROLE_RANK = { USER: 0, MODERATOR: 1, ADMIN: 2, SUPER_ADMIN: 3 };

const NOTIF_TEMPLATES = {
  update: {
    type: "PROMO",
    ar: { title: "🚀 إصدار جديد من REYZO متاح الآن!", body: "حدّث التطبيق الآن للاستمتاع بأحدث التحسينات وإصلاحات الأداء والمشاهدة الجماعية." },
    en: { title: "🚀 New REYZO Update Available!", body: "Update now to enjoy the latest performance upgrades and Watch Together improvements." },
    fr: { title: "🚀 Nouvelle mise à jour REYZO disponible !", body: "Mettez à jour maintenant pour profiter des dernières améliorations et nouveautés." }
  },
  match: {
    type: "URGENT",
    ar: { title: "⚽ مباراة كبرى تُبث الآن مباشرة!", body: "افتح قسم القنوات المباشرة أو أنشئ غرفة مشاهدة جماعية مع أصدقائك الآن." },
    en: { title: "⚽ Big Match Live Right Now!", body: "Open Live TV or start a Watch Together room with your friends right now." },
    fr: { title: "⚽ Grand match en direct maintenant !", body: "Ouvrez Live TV ou lancez une salle Watch Together avec vos amis dès maintenant." }
  },
  maint: {
    type: "WARNING",
    ar: { title: "🛠 تنبيه صيانة مجدولة", body: "سنقوم بتحديث الخوادم لفترة قصيرة لتحسين جودة البث. شكراً لصبركم!" },
    en: { title: "🛠 Scheduled Maintenance Notice", body: "We will briefly upgrade our servers to improve streaming stability. Thank you!" },
    fr: { title: "🛠 Maintenance programmée", body: "Nous mettons brièvement à jour nos serveurs pour améliorer la qualité du streaming. Merci !" }
  },
  welcome: {
    type: "INFO",
    ar: { title: "👑 مرحباً بك في REYZO!", body: "استمتع بالأفلام والمسلسلات والقنوات المباشرة وغرف المشاهدة الجماعية مع أصدقائك." },
    en: { title: "👑 Welcome to REYZO!", body: "Enjoy movies, series, live channels, and Watch Together rooms with your friends." },
    fr: { title: "👑 Bienvenue sur REYZO !", body: "Profitez des films, séries, chaînes en direct et salles Watch Together avec vos amis." }
  }
};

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

function notifTypeClass(type) {
  switch ((type || "").toUpperCase()) {
    case "URGENT": return "badge-urgent";
    case "WARNING": return "badge-warn";
    case "PROMO": return "badge-promo";
    default: return "badge-info";
  }
}

export function createOpsManager({ getMe, fmtDate, showToast, openModal, closeModal }) {
  const oState = {
    rooms: [],
    notifications: [],
    previewLang: "ar",
    activeControlRoomCode: ""
  };

  function canAdmin() {
    return (ROLE_RANK[getMe()?.role] || 0) >= ROLE_RANK.ADMIN;
  }

  // ==================== 1. ACTIVE WATCH ROOMS ====================
  async function loadRooms(silent = false) {
    const tbody = $("roomsTableBody");
    if (!tbody) return;
    if (!silent) tbody.innerHTML = `<tr><td colspan="6" class="empty-cell">...</td></tr>`;
    try {
      const res = await AdminApi.listRooms();
      oState.rooms = res.rooms || [];
      const badge = $("roomsCountBadge");
      if (badge) badge.textContent = `${res.activeCount || 0} • ${res.totalViewers || 0} 👥`;
      renderRooms();
    } catch (err) {
      if (!silent) {
        tbody.innerHTML = `<tr><td colspan="6" class="empty-cell">${escapeHtml(err.message)}</td></tr>`;
        showToast(err.message, "error");
      }
    }
  }

  function renderRooms() {
    const tbody = $("roomsTableBody");
    if (!tbody) return;
    if (oState.rooms.length === 0) {
      tbody.innerHTML = `<tr><td colspan="6" class="empty-cell">${escapeHtml(t("empty_rooms"))}</td></tr>`;
      return;
    }
    tbody.innerHTML = oState.rooms.map((rm) => {
      const isLive = (rm.content_type || "").toUpperCase() === "LIVE";
      return `
      <tr>
        <td data-label="${escapeHtml(t("rooms_col_room"))}">
          <div class="user-cell">
            <span class="user-cell-name">${escapeHtml(rm.room_name)}</span>
            <span class="user-cell-meta">#${escapeHtml(rm.room_code)} • ${escapeHtml(fmtDate(rm.created_at))}</span>
          </div>
        </td>
        <td data-label="${escapeHtml(t("rooms_col_host"))}">
          <div class="user-cell">
            <span>${escapeHtml(rm.host_name)}</span>
            ${rm.host_handle ? `<span class="user-cell-meta">@${escapeHtml(rm.host_handle)}</span>` : ""}
          </div>
        </td>
        <td data-label="${escapeHtml(t("rooms_col_content"))}">
          <div class="user-cell">
            <span>${escapeHtml(rm.content_title || "—")}</span>
            <span class="role-badge ${isLive ? "badge-urgent" : "badge-info"}" style="width:fit-content;margin-top:3px">
              ${isLive ? "📺 LIVE TV" : "🎬 MOVIE / VOD"}
            </span>
          </div>
        </td>
        <td data-label="${escapeHtml(t("rooms_col_viewers"))}" class="mono"><span class="count-chip">${Number(rm.participant_count || 0)}</span></td>
        <td data-label="${escapeHtml(t("rooms_col_privacy"))}">
          <span class="status-badge ${rm.is_private ? "badge-warn" : "status-active"}">
            ${escapeHtml(rm.is_private ? t("room_private") : t("room_public"))}
          </span>
        </td>
        <td data-label="${escapeHtml(t("col_actions"))}">
          <div class="actions-cell">
            <button type="button" class="btn btn-secondary btn-sm" data-room-control="${escapeHtml(rm.room_code)}">
              ${escapeHtml(t("btn_manage_room"))}
            </button>
            <button type="button" class="btn btn-danger btn-sm" data-room-close="${escapeHtml(rm.room_code)}">
              ${escapeHtml(t("btn_force_close"))}
            </button>
          </div>
        </td>
      </tr>
    `;
    }).join("");
  }

  function openCloseRoomModal(code) {
    const rm = oState.rooms.find((x) => x.room_code === code);
    $("closeRoomCode").value = code;
    $("closeRoomTargetInfo").textContent = rm
      ? `${rm.room_name} (#${rm.room_code}) — ${rm.host_name} (${rm.participant_count} 👥)`
      : `#${code}`;
    $("closeRoomReasonInput").value = "";
    openModal("closeRoomModal");
  }

  async function openRoomControlModal(code) {
    oState.activeControlRoomCode = code;
    const rm = oState.rooms.find((x) => x.room_code === code);
    $("roomControlCode").value = code;
    $("roomControlTitle").textContent = rm ? `${rm.room_name} (#${rm.room_code})` : `#${code}`;
    $("roomControlSubtitle").textContent = rm
      ? `Host: ${rm.host_name} • ${rm.content_title || "—"}`
      : `#${code}`;
    $("roomBroadcastInput").value = "";
    openModal("roomControlModal");
    await refreshRoomParticipants(code);
  }

  async function refreshRoomParticipants(code) {
    const listEl = $("roomParticipantsList");
    if (!listEl) return;
    listEl.innerHTML = `<div class="empty-state">...</div>`;
    try {
      const res = await AdminApi.getRoomParticipants(code);
      const parts = res.participants || [];
      const wsIds = new Set((res.wsPeers || []).map((p) => p.userId));
      if (parts.length === 0 && (res.wsPeers || []).length === 0) {
        listEl.innerHTML = `<div class="empty-state">${escapeHtml(t("empty_online"))}</div>`;
        return;
      }
      const merged = parts.length > 0
        ? parts
        : (res.wsPeers || []).map((p) => ({ user_id: p.userId, user_name: p.userName, user_handle: "", is_host: false }));

      listEl.innerHTML = merged.map((p) => {
        const wsLive = wsIds.has(p.user_id);
        return `
          <div class="list-row">
            <div>
              <div class="list-row-title">
                ${escapeHtml(p.user_name || p.user_id)}
                ${p.is_host ? `<span class="role-badge role-super" style="margin-inline-start:6px">HOST</span>` : ""}
                ${wsLive ? `<span class="status-badge status-active" style="margin-inline-start:6px">WS</span>` : ""}
              </div>
              <div class="list-row-sub mono">${p.user_handle ? `@${escapeHtml(p.user_handle)} • ` : ""}${escapeHtml(p.user_id)}</div>
            </div>
            <button type="button" class="btn btn-danger btn-sm"
              data-kick-uid="${escapeHtml(p.user_id)}"
              data-kick-uname="${escapeHtml(p.user_name || "")}">
              ${escapeHtml(t("btn_kick"))}
            </button>
          </div>
        `;
      }).join("");
    } catch (err) {
      listEl.innerHTML = `<div class="empty-state">${escapeHtml(err.message)}</div>`;
    }
  }

  // ==================== 2. IN-APP NOTIFICATIONS ====================
  async function loadNotifications() {
    const tbody = $("notificationsTableBody");
    if (!tbody) return;
    tbody.innerHTML = `<tr><td colspan="6" class="empty-cell">...</td></tr>`;
    const btnNew = $("btnNewNotification");
    if (btnNew) btnNew.classList.toggle("hidden", !canAdmin());
    try {
      const res = await AdminApi.listNotifications();
      oState.notifications = res.notifications || [];
      renderNotifications();
    } catch (err) {
      tbody.innerHTML = `<tr><td colspan="6" class="empty-cell">${escapeHtml(err.message)}</td></tr>`;
      showToast(err.message, "error");
    }
  }

  function renderNotifications() {
    const tbody = $("notificationsTableBody");
    const isAdmin = canAdmin();
    if (oState.notifications.length === 0) {
      tbody.innerHTML = `<tr><td colspan="6" class="empty-cell">${escapeHtml(t("empty_notifications"))}</td></tr>`;
      return;
    }
    tbody.innerHTML = oState.notifications.map((n) => `
      <tr>
        <td data-label="${escapeHtml(t("notif_col_title"))}">
          <div class="user-cell">
            <span class="user-cell-name">${escapeHtml(n.title)}</span>
            <span class="muted-text" style="max-width:340px">${escapeHtml(n.body)}</span>
            ${n.actionUrl ? `<span class="user-cell-meta">🔗 ${escapeHtml(n.actionUrl)}</span>` : ""}
          </div>
        </td>
        <td data-label="${escapeHtml(t("notif_col_type"))}"><span class="role-badge ${notifTypeClass(n.type)}">${escapeHtml(n.type)}</span></td>
        <td data-label="${escapeHtml(t("notif_col_target"))}" class="mono">${n.targetUserKey ? `@${escapeHtml(n.targetUserKey)}` : escapeHtml(t("notif_target_all"))}</td>
        <td data-label="${escapeHtml(t("notif_col_reads"))}" class="mono">👁 ${Number(n.readCount || 0)}</td>
        <td data-label="${escapeHtml(t("col_status"))}">
          <span class="status-badge ${n.isActive ? "status-active" : "status-banned"}">
            ${escapeHtml(n.isActive ? t("status_active") : t("btn_pause"))}
          </span>
        </td>
        <td data-label="${escapeHtml(t("col_actions"))}">
          <div class="actions-cell">
            ${isAdmin ? `
              <button type="button" class="btn btn-secondary btn-sm" data-notif-act="toggle" data-id="${n.id}">
                ${escapeHtml(n.isActive ? t("btn_pause") : t("btn_activate"))}
              </button>
              <button type="button" class="btn btn-danger btn-sm" data-notif-act="delete" data-id="${n.id}">
                ${escapeHtml(t("btn_delete"))}
              </button>
            ` : "—"}
          </div>
        </td>
      </tr>
    `).join("");
  }

  function updateNotifPreview() {
    const lang = oState.previewLang || "ar";
    const card = $("notifPhoneCard");
    if (!card) return;
    const type = ($("notifTypeInput")?.value || "INFO").toUpperCase();
    const arTitle = $("notifTitleInput")?.value.trim() || "REYZO";
    const arBody = $("notifBodyInput")?.value.trim() || "...";
    const enTitle = $("notifTitleEn")?.value.trim() || arTitle;
    const enBody = $("notifBodyEn")?.value.trim() || arBody;
    const frTitle = $("notifTitleFr")?.value.trim() || arTitle;
    const frBody = $("notifBodyFr")?.value.trim() || arBody;

    const title = lang === "en" ? enTitle : lang === "fr" ? frTitle : arTitle;
    const body = lang === "en" ? enBody : lang === "fr" ? frBody : arBody;

    card.className = `phone-notif-card type-${type}`;
    card.dir = lang === "ar" ? "rtl" : "ltr";
    $("previewNotifTitle").textContent = title;
    $("previewNotifBody").textContent = body;
    const badge = $("previewNotifType");
    badge.textContent = type;
    badge.className = `role-badge ${notifTypeClass(type)}`;
  }

  function applyNotifTemplate(key) {
    const tpl = NOTIF_TEMPLATES[key];
    if (!tpl) return;
    $("notifTypeInput").value = tpl.type;
    $("notifTitleInput").value = tpl.ar.title;
    $("notifBodyInput").value = tpl.ar.body;
    if ($("notifTitleEn")) $("notifTitleEn").value = tpl.en.title;
    if ($("notifBodyEn")) $("notifBodyEn").value = tpl.en.body;
    if ($("notifTitleFr")) $("notifTitleFr").value = tpl.fr.title;
    if ($("notifBodyFr")) $("notifBodyFr").value = tpl.fr.body;
    updateNotifPreview();
  }

  function openNewNotifModal(prefillTarget = "") {
    $("notifTitleInput").value = "";
    $("notifBodyInput").value = "";
    if ($("notifTitleEn")) $("notifTitleEn").value = "";
    if ($("notifBodyEn")) $("notifBodyEn").value = "";
    if ($("notifTitleFr")) $("notifTitleFr").value = "";
    if ($("notifBodyFr")) $("notifBodyFr").value = "";
    $("notifTypeInput").value = "INFO";
    $("notifTargetInput").value = prefillTarget || "";
    $("notifUrlInput").value = "";
    $("notifExpiresInput").value = "0";
    oState.previewLang = "ar";
    document.querySelectorAll("[data-preview-lang]").forEach((b) => {
      b.classList.toggle("active", b.getAttribute("data-preview-lang") === "ar");
    });
    updateNotifPreview();
    openModal("notificationModal");
  }

  // ==================== WIRE EVENTS ====================
  function bindEvents() {
    $("btnReloadRooms")?.addEventListener("click", () => loadRooms(false));
    $("roomsTableBody")?.addEventListener("click", (e) => {
      const ctrlBtn = e.target.closest("button[data-room-control]");
      if (ctrlBtn) {
        openRoomControlModal(ctrlBtn.getAttribute("data-room-control"));
        return;
      }
      const closeBtn = e.target.closest("button[data-room-close]");
      if (closeBtn) {
        openCloseRoomModal(closeBtn.getAttribute("data-room-close"));
      }
    });

    $("btnRoomControlRefresh")?.addEventListener("click", () => {
      const code = $("roomControlCode").value.trim();
      if (code) refreshRoomParticipants(code);
    });

    $("btnRoomMuteAll")?.addEventListener("click", async () => {
      const code = $("roomControlCode").value.trim();
      if (!code) return;
      try {
        await AdminApi.muteAllRoom(code);
        showToast(t("toast_mute_all_sent"), "success");
      } catch (err) {
        showToast(err.message, "error");
      }
    });

    $("roomBroadcastForm")?.addEventListener("submit", async (e) => {
      e.preventDefault();
      const code = $("roomControlCode").value.trim();
      const text = $("roomBroadcastInput").value.trim();
      if (!code || !text) return;
      try {
        await AdminApi.broadcastRoomMessage(code, text);
        $("roomBroadcastInput").value = "";
        showToast(t("toast_broadcast_sent"), "success");
      } catch (err) {
        showToast(err.message, "error");
      }
    });

    $("roomParticipantsList")?.addEventListener("click", async (e) => {
      const btn = e.target.closest("button[data-kick-uid]");
      if (!btn) return;
      const code = $("roomControlCode").value.trim();
      const userId = btn.getAttribute("data-kick-uid") || "";
      const userName = btn.getAttribute("data-kick-uname") || "";
      if (!code || (!userId && !userName)) return;
      try {
        await AdminApi.kickRoomUser(code, { userId, userName, reason: "Kicked by admin" });
        showToast(t("toast_user_kicked"), "success");
        await refreshRoomParticipants(code);
        loadRooms(true);
      } catch (err) {
        showToast(err.message, "error");
      }
    });

    $("closeRoomForm")?.addEventListener("submit", async (e) => {
      e.preventDefault();
      const code = $("closeRoomCode").value.trim();
      const reason = $("closeRoomReasonInput").value.trim();
      try {
        await AdminApi.forceCloseRoom(code, reason);
        closeModal("closeRoomModal");
        showToast(t("toast_room_closed"), "success");
        loadRooms(false);
      } catch (err) {
        showToast(err.message, "error");
      }
    });

    $("btnNewNotification")?.addEventListener("click", () => openNewNotifModal(""));
    $("btnReloadNotifications")?.addEventListener("click", () => loadNotifications());

    // Templates & live phone preview listeners
    document.querySelectorAll("[data-notif-tpl]").forEach((btn) => {
      btn.addEventListener("click", () => applyNotifTemplate(btn.getAttribute("data-notif-tpl")));
    });
    document.querySelectorAll("[data-preview-lang]").forEach((btn) => {
      btn.addEventListener("click", () => {
        oState.previewLang = btn.getAttribute("data-preview-lang") || "ar";
        document.querySelectorAll("[data-preview-lang]").forEach((x) => {
          x.classList.toggle("active", x === btn);
        });
        updateNotifPreview();
      });
    });
    ["notifTitleInput", "notifBodyInput", "notifTypeInput", "notifTitleEn", "notifBodyEn", "notifTitleFr", "notifBodyFr"].forEach((id) => {
      $(id)?.addEventListener("input", updateNotifPreview);
      $(id)?.addEventListener("change", updateNotifPreview);
    });

    $("notificationsTableBody")?.addEventListener("click", async (e) => {
      const btn = e.target.closest("button[data-notif-act]");
      if (!btn) return;
      const act = btn.getAttribute("data-notif-act");
      const id = parseInt(btn.getAttribute("data-id"), 10);
      const n = oState.notifications.find((x) => x.id === id);
      if (!n) return;
      if (act === "toggle") {
        try {
          await AdminApi.updateNotification(id, { isActive: !n.isActive });
          showToast(t("toast_notif_updated"), "success");
          loadNotifications();
        } catch (err) { showToast(err.message, "error"); }
      } else if (act === "delete") {
        if (!window.confirm(t("confirm_delete_generic"))) return;
        try {
          await AdminApi.deleteNotification(id);
          showToast(t("toast_notif_deleted"), "success");
          loadNotifications();
        } catch (err) { showToast(err.message, "error"); }
      }
    });

    $("notificationForm")?.addEventListener("submit", async (e) => {
      e.preventDefault();
      const i18n = {};
      const enT = $("notifTitleEn")?.value.trim() || "";
      const enB = $("notifBodyEn")?.value.trim() || "";
      const frT = $("notifTitleFr")?.value.trim() || "";
      const frB = $("notifBodyFr")?.value.trim() || "";
      if (enT || enB) i18n.en = { title: enT, body: enB };
      if (frT || frB) i18n.fr = { title: frT, body: frB };

      const payload = {
        title: $("notifTitleInput").value.trim(),
        body: $("notifBodyInput").value.trim(),
        type: $("notifTypeInput").value,
        targetUserKey: $("notifTargetInput").value.trim(),
        actionUrl: $("notifUrlInput").value.trim(),
        expiresInHours: parseInt($("notifExpiresInput").value, 10) || 0,
        i18n
      };
      try {
        await AdminApi.createNotification(payload);
        closeModal("notificationModal");
        showToast(t("toast_notif_sent"), "success");
        loadNotifications();
      } catch (err) {
        showToast(err.message, "error");
      }
    });
  }

  return {
    bindEvents,
    loadRooms,
    loadNotifications,
    openTargetedNotification(targetKey) {
      openNewNotifModal(targetKey);
    }
  };
}
