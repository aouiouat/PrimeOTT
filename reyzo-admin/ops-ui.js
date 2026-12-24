/**
 * REYZO Admin Panel — Phase 3 Live Operations UI Controller
 * Handles:
 *  1) Active Watch Together Rooms monitor + Force-Close modal with custom reason
 *  2) In-App Notifications Manager (Global or Targeted send, Pause/Activate, Delete, Read counters)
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
    notifications: []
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
        <td>
          <div class="user-cell">
            <span class="user-cell-name">${escapeHtml(rm.room_name)}</span>
            <span class="user-cell-meta">#${escapeHtml(rm.room_code)} • ${escapeHtml(fmtDate(rm.created_at))}</span>
          </div>
        </td>
        <td>
          <div class="user-cell">
            <span>${escapeHtml(rm.host_name)}</span>
            ${rm.host_handle ? `<span class="user-cell-meta">@${escapeHtml(rm.host_handle)}</span>` : ""}
          </div>
        </td>
        <td>
          <div class="user-cell">
            <span>${escapeHtml(rm.content_title || "—")}</span>
            <span class="role-badge ${isLive ? "badge-urgent" : "badge-info"}" style="width:fit-content;margin-top:3px">
              ${isLive ? "📺 LIVE TV" : "🎬 MOVIE / VOD"}
            </span>
          </div>
        </td>
        <td class="mono"><span class="count-chip">${Number(rm.participant_count || 0)}</span></td>
        <td>
          <span class="status-badge ${rm.is_private ? "badge-warn" : "status-active"}">
            ${escapeHtml(rm.is_private ? t("room_private") : t("room_public"))}
          </span>
        </td>
        <td>
          <button type="button" class="btn btn-danger btn-sm" data-room-close="${escapeHtml(rm.room_code)}">
            ${escapeHtml(t("btn_force_close"))}
          </button>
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
        <td>
          <div class="user-cell">
            <span class="user-cell-name">${escapeHtml(n.title)}</span>
            <span class="muted-text" style="max-width:340px">${escapeHtml(n.body)}</span>
            ${n.actionUrl ? `<span class="user-cell-meta">🔗 ${escapeHtml(n.actionUrl)}</span>` : ""}
          </div>
        </td>
        <td><span class="role-badge ${notifTypeClass(n.type)}">${escapeHtml(n.type)}</span></td>
        <td class="mono">${n.targetUserKey ? `@${escapeHtml(n.targetUserKey)}` : escapeHtml(t("notif_target_all"))}</td>
        <td class="mono">👁 ${Number(n.readCount || 0)}</td>
        <td>
          <span class="status-badge ${n.isActive ? "status-active" : "status-banned"}">
            ${escapeHtml(n.isActive ? t("status_active") : t("btn_pause"))}
          </span>
        </td>
        <td>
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

  function openNewNotifModal() {
    $("notifTitleInput").value = "";
    $("notifBodyInput").value = "";
    if ($("notifTitleEn")) $("notifTitleEn").value = "";
    if ($("notifBodyEn")) $("notifBodyEn").value = "";
    if ($("notifTitleFr")) $("notifTitleFr").value = "";
    if ($("notifBodyFr")) $("notifBodyFr").value = "";
    $("notifTypeInput").value = "INFO";
    $("notifTargetInput").value = "";
    $("notifUrlInput").value = "";
    $("notifExpiresInput").value = "0";
    openModal("notificationModal");
  }

  // ==================== WIRE EVENTS ====================
  function bindEvents() {
    $("btnReloadRooms")?.addEventListener("click", () => loadRooms(false));
    $("roomsTableBody")?.addEventListener("click", (e) => {
      const btn = e.target.closest("button[data-room-close]");
      if (!btn) return;
      openCloseRoomModal(btn.getAttribute("data-room-close"));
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

    $("btnNewNotification")?.addEventListener("click", () => openNewNotifModal());
    $("btnReloadNotifications")?.addEventListener("click", () => loadNotifications());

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
    loadNotifications
  };
}
