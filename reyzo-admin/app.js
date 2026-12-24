import { AdminApi, getToken, setToken } from "./api.js";
import { applyLanguage, getLang, t } from "./i18n.js";
import { createContentManager } from "./content-ui.js";
import { createOpsManager } from "./ops-ui.js";

const ROLE_RANK = { USER: 0, MODERATOR: 1, ADMIN: 2, SUPER_ADMIN: 3 };

const state = {
  me: null,
  activeView: "dashboard",
  dashTimer: null,
  usersPage: 1,
  usersTotalPages: 1,
  usersCache: [],
  auditPage: 1,
  auditTotalPages: 1,
  lastStats: null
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

function fmtDate(ts) {
  if (!ts || Number(ts) <= 0) return "—";
  try {
    const locale = getLang() === "ar" ? "ar-DZ" : getLang() === "fr" ? "fr-FR" : "en-US";
    return new Date(Number(ts)).toLocaleString(locale, {
      year: "numeric",
      month: "short",
      day: "numeric",
      hour: "2-digit",
      minute: "2-digit"
    });
  } catch (_) {
    return new Date(Number(ts)).toISOString().slice(0, 16).replace("T", " ");
  }
}

function roleBadgeClass(role) {
  switch (role) {
    case "SUPER_ADMIN": return "role-super";
    case "ADMIN": return "role-admin";
    case "MODERATOR": return "role-mod";
    default: return "role-user";
  }
}

function showToast(message, type = "success") {
  const container = $("toastContainer");
  const el = document.createElement("div");
  el.className = `toast ${type}`;
  el.textContent = message;
  container.appendChild(el);
  setTimeout(() => {
    el.style.opacity = "0";
    el.style.transition = "opacity 0.25s ease";
    setTimeout(() => el.remove(), 260);
  }, 3400);
}

function showAuthAlert(message, type = "error") {
  const box = $("authAlert");
  if (!message) {
    box.className = "inline-alert hidden";
    box.textContent = "";
    return;
  }
  box.className = `inline-alert ${type}`;
  box.textContent = message;
}

function openModal(id) {
  $(id)?.classList.remove("hidden");
}

function closeModal(id) {
  $(id)?.classList.add("hidden");
}

function closeSidebarMobile() {
  $("sidebar")?.classList.remove("open");
  $("sidebarBackdrop")?.classList.add("hidden");
}

// ==================== AUTH FLOW ====================
function showAuthScreen() {
  clearInterval(state.dashTimer);
  state.me = null;
  $("appShell").classList.add("hidden");
  $("authView").classList.remove("hidden");
}

function enterAppShell(user) {
  state.me = user;
  $("authView").classList.add("hidden");
  $("appShell").classList.remove("hidden");

  $("sidebarAdminName").textContent = user.fullName || user.username || user.email;
  $("sidebarAvatar").textContent = (user.fullName || user.username || "R").trim().slice(0, 1).toUpperCase();
  const roleEl = $("sidebarAdminRole");
  roleEl.textContent = user.role;
  roleEl.className = `role-badge ${roleBadgeClass(user.role)}`;

  // Moderators have read-only config view
  const canEditConfig = (ROLE_RANK[user.role] || 0) >= ROLE_RANK.ADMIN;
  $("btnSaveConfig").disabled = !canEditConfig;

  switchView("dashboard");
  startAutoRefresh();
}

async function restoreSession() {
  const token = getToken();
  if (!token) {
    showAuthScreen();
    return;
  }
  try {
    const res = await AdminApi.me();
    if (res.success && res.user) {
      enterAppShell(res.user);
    } else {
      setToken("");
      showAuthScreen();
    }
  } catch (_) {
    setToken("");
    showAuthScreen();
  }
}

const contentManager = createContentManager({
  getMe: () => state.me,
  showToast,
  openModal,
  closeModal
});

const opsManager = createOpsManager({
  getMe: () => state.me,
  fmtDate,
  showToast,
  openModal,
  closeModal
});

// ==================== VIEW NAVIGATION ====================
const VIEW_META = {
  dashboard: { titleKey: "nav_dashboard", subKey: "dash_subtitle" },
  users: { titleKey: "nav_users", subKey: "users_subtitle" },
  config: { titleKey: "nav_config", subKey: "config_subtitle" },
  audit: { titleKey: "nav_audit", subKey: "audit_subtitle" },
  content: { titleKey: "nav_content", subKey: "content_subtitle" },
  rooms: { titleKey: "nav_rooms", subKey: "rooms_subtitle" },
  notifications: { titleKey: "nav_notifications", subKey: "notifications_subtitle" }
};

function updateHeaderForView(view) {
  const meta = VIEW_META[view] || VIEW_META.dashboard;
  $("pageTitle").textContent = t(meta.titleKey);
  $("pageSubtitle").textContent = t(meta.subKey);
}

function switchView(view) {
  state.activeView = view;
  closeSidebarMobile();

  document.querySelectorAll(".nav-item").forEach((btn) => {
    btn.classList.toggle("active", btn.getAttribute("data-view") === view);
  });
  document.querySelectorAll(".view-section").forEach((sec) => {
    sec.classList.toggle("hidden", sec.id !== `view-${view}`);
  });

  updateHeaderForView(view);

  if (view === "dashboard") loadDashboard();
  else if (view === "users") loadUsers();
  else if (view === "content") contentManager.load();
  else if (view === "rooms") opsManager.loadRooms();
  else if (view === "notifications") opsManager.loadNotifications();
  else if (view === "config") loadConfig();
  else if (view === "audit") loadAuditLogs();
}

function startAutoRefresh() {
  clearInterval(state.dashTimer);
  state.dashTimer = setInterval(() => {
    if (!$("autoRefreshToggle")?.checked) return;
    if (state.activeView === "dashboard") loadDashboard(true);
    else if (state.activeView === "rooms") opsManager.loadRooms(true);
  }, 4000);
}

// ==================== DASHBOARD ====================
async function loadDashboard(silent = false) {
  try {
    const data = await AdminApi.stats();
    state.lastStats = data;
    renderDashboard(data);
  } catch (err) {
    if (err.status === 401) {
      setToken("");
      showAuthScreen();
      return;
    }
    if (!silent) showToast(err.message, "error");
  }
}

function renderDashboard(data) {
  if (!data) return;
  const u = data.users || {};
  const p = data.presence || {};
  const r = data.rooms || {};
  const c = data.config || {};

  $("lastUpdatedLabel").textContent = t("last_updated", { time: fmtDate(data.timestamp || Date.now()) });
  $("kpiTotalUsers").textContent = String(u.total ?? 0);
  $("kpiNewUsers").textContent = t("meta_new_users", { d1: u.new24h ?? 0, d7: u.new7d ?? 0 });

  $("kpiOnlineNow").textContent = String(p.onlineCount ?? 0);
  $("kpiActive24h").textContent = t("meta_active_24h", { n: u.active24h ?? 0 });

  $("kpiActiveRooms").textContent = String(r.activeCount ?? 0);
  $("kpiRoomViewers").textContent = t("meta_room_viewers", { n: r.totalViewers ?? 0 });

  $("kpiBannedUsers").textContent = t("meta_banned_count", { n: u.banned ?? 0 });
  const maintText = c.maintenanceMode ? t("sys_maint_on") : t("sys_maint_off");
  const updText = c.forceUpdate ? t("sys_update_on", { v: c.minVersionCode || 1 }) : t("sys_update_off");
  $("kpiSystemBadges").textContent = `${maintText} • ${updText}`;

  // Online users list
  const onlineList = p.onlineUsers || [];
  $("onlineCountBadge").textContent = String(onlineList.length);
  const onlineEl = $("onlineUsersList");
  if (onlineList.length === 0) {
    onlineEl.innerHTML = `<div class="empty-state">${escapeHtml(t("empty_online"))}</div>`;
  } else {
    onlineEl.innerHTML = onlineList.map((ou) => `
      <div class="list-row">
        <div>
          <div class="list-row-title">${escapeHtml(ou.displayName || ou.username)} <span class="muted-text mono">@${escapeHtml(ou.username)}</span></div>
          <div class="list-row-sub">${ou.activeRoomCode ? `🎬 ${escapeHtml(ou.activeRoomTitle || ou.activeRoomCode)} (#${escapeHtml(ou.activeRoomCode)})` : escapeHtml(ou.email || "Online")}</div>
        </div>
        <span class="status-badge status-active">LIVE</span>
      </div>
    `).join("");
  }

  // Recent audit logs
  const logs = data.recentAuditLogs || [];
  const auditEl = $("dashAuditList");
  if (logs.length === 0) {
    auditEl.innerHTML = `<div class="empty-state">${escapeHtml(t("empty_audit"))}</div>`;
  } else {
    auditEl.innerHTML = logs.map((lg) => `
      <div class="list-row">
        <div>
          <div class="list-row-title"><span class="mono">${escapeHtml(lg.action)}</span></div>
          <div class="list-row-sub">${escapeHtml(lg.adminEmail)} • ${escapeHtml(lg.targetType)} #${escapeHtml(lg.targetId)}</div>
        </div>
        <span class="muted-text">${escapeHtml(fmtDate(lg.createdAt))}</span>
      </div>
    `).join("");
  }

  // Live rooms preview (also visible in Rooms nav)
  const rooms = r.rooms || [];
  const roomsEl = $("liveRoomsPreview");
  if (roomsEl) {
    if (rooms.length === 0) {
      roomsEl.innerHTML = `<div class="empty-state">${escapeHtml(t("empty_rooms"))}</div>`;
    } else {
      roomsEl.innerHTML = rooms.map((rm) => `
        <div class="list-row">
          <div>
            <div class="list-row-title">${escapeHtml(rm.room_name)} <span class="mono muted-text">#${escapeHtml(rm.room_code)}</span></div>
            <div class="list-row-sub">Host: ${escapeHtml(rm.host_name)} • ${escapeHtml(rm.content_title)}</div>
          </div>
          <span class="count-chip">${rm.participant_count} 👥</span>
        </div>
      `).join("");
    }
  }
}

// ==================== USERS MANAGEMENT ====================
async function loadUsers() {
  const q = $("usersSearchInput").value.trim();
  const role = $("usersRoleFilter").value;
  const status = $("usersStatusFilter").value;
  const tbody = $("usersTableBody");
  tbody.innerHTML = `<tr><td colspan="6" class="empty-cell">...</td></tr>`;

  try {
    const res = await AdminApi.listUsers({ q, role, status, page: state.usersPage, limit: 20 });
    state.usersCache = res.users || [];
    state.usersTotalPages = res.totalPages || 1;
    renderUsersTable(res);
  } catch (err) {
    tbody.innerHTML = `<tr><td colspan="6" class="empty-cell">${escapeHtml(err.message)}</td></tr>`;
    showToast(err.message, "error");
  }
}

function renderUsersTable(res) {
  const tbody = $("usersTableBody");
  const users = res.users || [];
  const myRank = ROLE_RANK[state.me?.role] || 0;

  if (users.length === 0) {
    tbody.innerHTML = `<tr><td colspan="6" class="empty-cell">${escapeHtml(t("empty_users"))}</td></tr>`;
  } else {
    tbody.innerHTML = users.map((u) => {
      const targetRank = ROLE_RANK[u.role] || 0;
      const isSelf = u.id === state.me?.id;
      const canEdit = myRank >= ROLE_RANK.ADMIN && (isSelf || state.me?.role === "SUPER_ADMIN" || targetRank < myRank);
      const canBan = !isSelf && u.role !== "SUPER_ADMIN" && targetRank < myRank;
      const canDelete = !isSelf && u.role !== "SUPER_ADMIN" && myRank >= ROLE_RANK.ADMIN && (u.role !== "ADMIN" || state.me?.role === "SUPER_ADMIN");

      const authTags = [
        u.isGoogleLinked ? "Google" : "",
        u.hasPassword ? "Password" : ""
      ].filter(Boolean).join(" + ") || "—";

      const statusHtml = u.isBanned
        ? `<span class="status-badge status-banned" title="${escapeHtml(u.banReason)}">${escapeHtml(t("status_banned"))}</span>`
        : `<span class="status-badge status-active">${escapeHtml(t("status_active"))}</span>`;

      return `
        <tr>
          <td>
            <div class="user-cell">
              <span class="user-cell-name">${escapeHtml(u.fullName || u.username)}</span>
              <span class="user-cell-meta">@${escapeHtml(u.username)} • ${escapeHtml(u.email)}</span>
              ${u.isBanned && u.banReason ? `<span class="muted-text">⚠ ${escapeHtml(u.banReason)}</span>` : ""}
            </div>
          </td>
          <td><span class="role-badge ${roleBadgeClass(u.role)}">${escapeHtml(u.role)}</span></td>
          <td>${statusHtml}</td>
          <td class="mono muted-text">${escapeHtml(authTags)}</td>
          <td>
            <div class="user-cell">
              <span>${escapeHtml(fmtDate(u.lastLoginAt))}</span>
              <span class="muted-text">${escapeHtml(fmtDate(u.createdAt))}</span>
            </div>
          </td>
          <td>
            <div class="actions-cell">
              ${canEdit ? `<button type="button" class="btn btn-secondary btn-sm" data-action="edit" data-id="${u.id}">${escapeHtml(t("btn_edit"))}</button>` : ""}
              ${canBan ? `<button type="button" class="btn ${u.isBanned ? "btn-success" : "btn-danger"} btn-sm" data-action="ban" data-id="${u.id}">${escapeHtml(u.isBanned ? t("btn_unban") : t("btn_ban"))}</button>` : ""}
              ${canDelete ? `<button type="button" class="btn btn-ghost btn-sm" data-action="delete" data-id="${u.id}">${escapeHtml(t("btn_delete"))}</button>` : ""}
            </div>
          </td>
        </tr>
      `;
    }).join("");
  }

  $("usersPaginationInfo").textContent = t("pagination_text", {
    page: res.page || 1,
    pages: res.totalPages || 1,
    total: res.total || 0
  });
  $("btnUsersPrev").disabled = (res.page || 1) <= 1;
  $("btnUsersNext").disabled = (res.page || 1) >= (res.totalPages || 1);
}

function openEditUserModal(userId) {
  const u = state.usersCache.find((x) => x.id === userId);
  if (!u) return;
  $("editUserId").value = String(u.id);
  $("editFullName").value = u.fullName || "";
  $("editUsername").value = u.username || "";
  $("editEmail").value = u.email || "";
  $("editNewPassword").value = "";

  const roleSel = $("editRole");
  const isSuper = state.me?.role === "SUPER_ADMIN";
  Array.from(roleSel.options).forEach((opt) => {
    if (opt.value === "ADMIN" || opt.value === "SUPER_ADMIN") {
      opt.disabled = !isSuper;
    }
  });
  roleSel.value = u.role || "USER";
  roleSel.disabled = u.id === state.me?.id;
  openModal("editUserModal");
}

function openBanUserModal(userId) {
  const u = state.usersCache.find((x) => x.id === userId);
  if (!u) return;
  const willBan = !u.isBanned;
  $("banUserId").value = String(u.id);
  $("banTargetState").value = willBan ? "1" : "0";
  $("banModalTitle").textContent = willBan ? t("modal_ban_user") : t("modal_unban_user");
  $("banModalTargetInfo").textContent = `${u.fullName || u.username} (@${u.username} • ${u.email})`;
  $("banReasonWrap").classList.toggle("hidden", !willBan);
  $("banReasonInput").value = u.banReason || "";
  $("btnBanConfirm").className = `btn ${willBan ? "btn-danger" : "btn-success"}`;
  openModal("banUserModal");
}

function openDeleteUserModal(userId) {
  const u = state.usersCache.find((x) => x.id === userId);
  if (!u) return;
  $("deleteUserId").value = String(u.id);
  $("deleteModalTargetInfo").textContent = t("delete_warning", { user: `${u.fullName || u.username} (${u.email})` });
  openModal("deleteUserModal");
}

// ==================== REMOTE APP CONFIG ====================
async function loadConfig() {
  try {
    const res = await AdminApi.getConfig();
    const c = res.config || {};
    $("cfgMaintenanceMode").checked = !!c.maintenance_mode;
    $("cfgMaintenanceMsg").value = c.maintenance_message || "";
    if ($("cfgMaintenanceMsgEn")) $("cfgMaintenanceMsgEn").value = c.maintenance_message_en || "";
    if ($("cfgMaintenanceMsgFr")) $("cfgMaintenanceMsgFr").value = c.maintenance_message_fr || "";
    $("cfgAnnouncementText").value = c.announcement_text || "";
    if ($("cfgAnnouncementTextEn")) $("cfgAnnouncementTextEn").value = c.announcement_text_en || "";
    if ($("cfgAnnouncementTextFr")) $("cfgAnnouncementTextFr").value = c.announcement_text_fr || "";

    $("cfgForceUpdate").checked = !!c.force_update;
    $("cfgMinVersionCode").value = String(c.min_version_code || 1);
    $("cfgLatestVersionName").value = c.latest_version_name || "3.0.0";
    $("cfgUpdateUrl").value = c.update_url || "";
    $("cfgUpdateMsg").value = c.update_message || "";
    if ($("cfgUpdateMsgEn")) $("cfgUpdateMsgEn").value = c.update_message_en || "";
    if ($("cfgUpdateMsgFr")) $("cfgUpdateMsgFr").value = c.update_message_fr || "";

    const ff = c.feature_flags || {};
    $("flagWatchTogether").checked = ff.watch_together_enabled !== false;
    $("flagRegistration").checked = ff.registration_enabled !== false;
    $("flagGuestMode").checked = ff.guest_mode_enabled !== false;
    $("flagGoogleSignIn").checked = ff.google_signin_enabled !== false;

    $("cfgAdsEnabled").checked = c.ads_enabled !== false;
    $("cfgAdSeconds").value = String(c.ad_seconds ?? 10);
    $("cfgAdUrl").value = c.ad_url || "";
    $("cfgBannerBadge").value = c.banner_badge || "";
    $("cfgBannerTitle").value = c.banner_title || "";
    $("cfgBannerStreamId").value = c.banner_stream_id || "";

    if ($("cfgTelegramChannelUrl")) $("cfgTelegramChannelUrl").value = c.telegram_channel_url || "https://t.me/reyzo_official";
    if ($("cfgSupportUrl")) $("cfgSupportUrl").value = c.support_url || "https://t.me/REYZO_Support";

    $("cfgXtreamHost").value = c.xtream_host || "";
    $("cfgXtreamUser").value = c.xtream_username || "";
    $("cfgXtreamPass").value = c.xtream_password || "";

    $("configUpdatedMeta").textContent = c.updated_at
      ? t("config_updated_by", { by: c.updated_by || "system", time: fmtDate(c.updated_at) })
      : "—";
  } catch (err) {
    showToast(err.message, "error");
  }
}

async function saveConfig(e) {
  e.preventDefault();
  const btn = $("btnSaveConfig");
  btn.disabled = true;
  try {
    const payload = {
      maintenance_mode: $("cfgMaintenanceMode").checked,
      maintenance_message: $("cfgMaintenanceMsg").value.trim(),
      maintenance_message_en: $("cfgMaintenanceMsgEn")?.value.trim() || "",
      maintenance_message_fr: $("cfgMaintenanceMsgFr")?.value.trim() || "",
      announcement_text: $("cfgAnnouncementText").value.trim(),
      announcement_text_en: $("cfgAnnouncementTextEn")?.value.trim() || "",
      announcement_text_fr: $("cfgAnnouncementTextFr")?.value.trim() || "",
      force_update: $("cfgForceUpdate").checked,
      min_version_code: parseInt($("cfgMinVersionCode").value, 10) || 1,
      latest_version_name: $("cfgLatestVersionName").value.trim(),
      update_url: $("cfgUpdateUrl").value.trim(),
      update_message: $("cfgUpdateMsg").value.trim(),
      update_message_en: $("cfgUpdateMsgEn")?.value.trim() || "",
      update_message_fr: $("cfgUpdateMsgFr")?.value.trim() || "",
      ads_enabled: $("cfgAdsEnabled").checked,
      ad_seconds: parseInt($("cfgAdSeconds").value, 10) || 0,
      ad_url: $("cfgAdUrl").value.trim(),
      banner_badge: $("cfgBannerBadge").value.trim(),
      banner_title: $("cfgBannerTitle").value.trim(),
      banner_stream_id: $("cfgBannerStreamId").value.trim(),
      telegram_channel_url: $("cfgTelegramChannelUrl")?.value.trim() || "",
      support_url: $("cfgSupportUrl")?.value.trim() || "",
      xtream_host: $("cfgXtreamHost").value.trim(),
      xtream_username: $("cfgXtreamUser").value.trim(),
      xtream_password: $("cfgXtreamPass").value.trim(),
      feature_flags: {
        watch_together_enabled: $("flagWatchTogether").checked,
        registration_enabled: $("flagRegistration").checked,
        guest_mode_enabled: $("flagGuestMode").checked,
        google_signin_enabled: $("flagGoogleSignIn").checked
      }
    };
    const res = await AdminApi.saveConfig(payload);
    const c = res.config || {};
    $("configUpdatedMeta").textContent = t("config_updated_by", {
      by: c.updated_by || state.me?.email || "admin",
      time: fmtDate(c.updated_at || Date.now())
    });
    showToast(t("toast_config_saved"), "success");
  } catch (err) {
    showToast(err.message, "error");
  } finally {
    btn.disabled = (ROLE_RANK[state.me?.role] || 0) < ROLE_RANK.ADMIN;
  }
}

// ==================== AUDIT LOGS ====================
async function loadAuditLogs() {
  const action = $("auditActionFilter").value;
  const tbody = $("auditTableBody");
  tbody.innerHTML = `<tr><td colspan="5" class="empty-cell">...</td></tr>`;

  try {
    const res = await AdminApi.listAuditLogs({ action, page: state.auditPage, limit: 30 });
    state.auditTotalPages = res.totalPages || 1;
    const logs = res.logs || [];
    if (logs.length === 0) {
      tbody.innerHTML = `<tr><td colspan="5" class="empty-cell">${escapeHtml(t("empty_audit"))}</td></tr>`;
    } else {
      tbody.innerHTML = logs.map((lg) => `
        <tr>
          <td class="muted-text">${escapeHtml(fmtDate(lg.createdAt))}</td>
          <td>
            <div class="user-cell">
              <span>${escapeHtml(lg.adminEmail)}</span>
              <span class="role-badge ${roleBadgeClass(lg.adminRole)}">${escapeHtml(lg.adminRole)}</span>
            </div>
          </td>
          <td class="mono">${escapeHtml(lg.action)}</td>
          <td class="mono muted-text">${escapeHtml(lg.targetType)} #${escapeHtml(lg.targetId)}</td>
          <td class="mono muted-text" style="max-width:300px;word-break:break-word">${escapeHtml(JSON.stringify(lg.details || {}))}</td>
        </tr>
      `).join("");
    }
    $("auditPaginationInfo").textContent = t("pagination_text", {
      page: res.page || 1,
      pages: res.totalPages || 1,
      total: res.total || 0
    });
    $("btnAuditPrev").disabled = (res.page || 1) <= 1;
    $("btnAuditNext").disabled = (res.page || 1) >= (res.totalPages || 1);
  } catch (err) {
    tbody.innerHTML = `<tr><td colspan="5" class="empty-cell">${escapeHtml(err.message)}</td></tr>`;
    showToast(err.message, "error");
  }
}

// ==================== EVENT WIRING ====================
function bindEvents() {
  // Language switchers
  document.querySelectorAll(".lang-btn").forEach((btn) => {
    btn.addEventListener("click", () => {
      applyLanguage(btn.getAttribute("data-lang"));
      updateHeaderForView(state.activeView);
      if (state.lastStats) renderDashboard(state.lastStats);
      if (state.activeView === "users" && state.usersCache.length) loadUsers();
      if (state.activeView === "content") contentManager.load();
      if (state.activeView === "rooms") opsManager.loadRooms();
      if (state.activeView === "notifications") opsManager.loadNotifications();
    });
  });

  // Auth tabs
  $("tabBtnLogin").addEventListener("click", () => {
    showAuthAlert("");
    $("tabBtnLogin").classList.add("active");
    $("tabBtnOwner").classList.remove("active");
    $("loginForm").classList.remove("hidden");
    $("ownerForm").classList.add("hidden");
  });

  $("tabBtnOwner").addEventListener("click", () => {
    showAuthAlert("");
    $("tabBtnOwner").classList.add("active");
    $("tabBtnLogin").classList.remove("active");
    $("ownerForm").classList.remove("hidden");
    $("loginForm").classList.add("hidden");
  });

  // Login submit
  $("loginForm").addEventListener("submit", async (e) => {
    e.preventDefault();
    showAuthAlert("");
    const btn = $("btnLoginSubmit");
    btn.disabled = true;
    try {
      const loginRes = await AdminApi.login($("loginIdentifier").value.trim(), $("loginPassword").value);
      if (!loginRes.token) throw new Error("Missing token");
      setToken(loginRes.token);
      const meRes = await AdminApi.me();
      enterAppShell(meRes.user);
    } catch (err) {
      setToken("");
      const msg = err.status === 403 && err.data?.errorType === "FORBIDDEN"
        ? t("err_not_admin")
        : (err.message || "Login failed");
      showAuthAlert(msg, "error");
    } finally {
      btn.disabled = false;
    }
  });

  // Owner send OTP code
  $("btnOwnerSendCode").addEventListener("click", async () => {
    showAuthAlert("");
    const btn = $("btnOwnerSendCode");
    btn.disabled = true;
    try {
      const email = $("ownerEmail").value.trim();
      const res = await AdminApi.ownerRequestCode(email);
      $("ownerStep2").classList.remove("hidden");
      showAuthAlert(t("owner_code_sent", { email: res.maskedEmail || email }), "success");
    } catch (err) {
      showAuthAlert(err.message, "error");
    } finally {
      btn.disabled = false;
    }
  });

  // Owner activate submit
  $("ownerForm").addEventListener("submit", async (e) => {
    e.preventDefault();
    showAuthAlert("");
    const btn = $("btnOwnerActivate");
    btn.disabled = true;
    try {
      const res = await AdminApi.ownerActivate({
        email: $("ownerEmail").value.trim(),
        code: $("ownerCode").value.trim(),
        fullName: $("ownerFullName").value.trim(),
        password: $("ownerNewPassword").value
      });
      setToken(res.token);
      const meRes = await AdminApi.me();
      enterAppShell(meRes.user);
      showToast(t("toast_saved"), "success");
    } catch (err) {
      showAuthAlert(err.message, "error");
    } finally {
      btn.disabled = false;
    }
  });

  // Logout
  $("btnLogout").addEventListener("click", () => {
    setToken("");
    showAuthScreen();
  });

  // Sidebar mobile toggle
  $("btnOpenSidebar").addEventListener("click", () => {
    $("sidebar").classList.add("open");
    $("sidebarBackdrop").classList.remove("hidden");
  });
  $("btnCloseSidebar").addEventListener("click", closeSidebarMobile);
  $("sidebarBackdrop").addEventListener("click", closeSidebarMobile);

  // Navigation
  document.querySelectorAll(".nav-item").forEach((btn) => {
    btn.addEventListener("click", () => switchView(btn.getAttribute("data-view")));
  });
  document.querySelectorAll("[data-jump]").forEach((btn) => {
    btn.addEventListener("click", () => switchView(btn.getAttribute("data-jump")));
  });

  // Dashboard refresh
  $("btnRefreshDash").addEventListener("click", () => loadDashboard(false));

  // Users filters & pagination
  let searchTimer = null;
  $("usersSearchInput").addEventListener("input", () => {
    clearTimeout(searchTimer);
    searchTimer = setTimeout(() => {
      state.usersPage = 1;
      loadUsers();
    }, 300);
  });
  $("usersRoleFilter").addEventListener("change", () => { state.usersPage = 1; loadUsers(); });
  $("usersStatusFilter").addEventListener("change", () => { state.usersPage = 1; loadUsers(); });
  $("btnReloadUsers").addEventListener("click", () => loadUsers());
  $("btnUsersPrev").addEventListener("click", () => {
    if (state.usersPage > 1) { state.usersPage--; loadUsers(); }
  });
  $("btnUsersNext").addEventListener("click", () => {
    if (state.usersPage < state.usersTotalPages) { state.usersPage++; loadUsers(); }
  });

  // Users table row actions
  $("usersTableBody").addEventListener("click", (e) => {
    const btn = e.target.closest("button[data-action]");
    if (!btn) return;
    const action = btn.getAttribute("data-action");
    const id = parseInt(btn.getAttribute("data-id"), 10);
    if (action === "edit") openEditUserModal(id);
    else if (action === "ban") openBanUserModal(id);
    else if (action === "delete") openDeleteUserModal(id);
  });

  // Edit User submit
  $("editUserForm").addEventListener("submit", async (e) => {
    e.preventDefault();
    const id = parseInt($("editUserId").value, 10);
    const payload = {
      fullName: $("editFullName").value.trim(),
      username: $("editUsername").value.trim(),
      email: $("editEmail").value.trim(),
      role: $("editRole").value
    };
    const newPass = $("editNewPassword").value;
    if (newPass) payload.newPassword = newPass;

    try {
      await AdminApi.updateUser(id, payload);
      closeModal("editUserModal");
      showToast(t("toast_user_updated"), "success");
      loadUsers();
    } catch (err) {
      showToast(err.message, "error");
    }
  });

  // Ban/Unban submit
  $("banUserForm").addEventListener("submit", async (e) => {
    e.preventDefault();
    const id = parseInt($("banUserId").value, 10);
    const willBan = $("banTargetState").value === "1";
    const reason = $("banReasonInput").value.trim();
    try {
      await AdminApi.banUser(id, willBan, reason);
      closeModal("banUserModal");
      showToast(willBan ? t("toast_user_banned") : t("toast_user_unbanned"), "success");
      loadUsers();
    } catch (err) {
      showToast(err.message, "error");
    }
  });

  // Delete user submit
  $("deleteUserForm").addEventListener("submit", async (e) => {
    e.preventDefault();
    const id = parseInt($("deleteUserId").value, 10);
    try {
      await AdminApi.deleteUser(id);
      closeModal("deleteUserModal");
      showToast(t("toast_user_deleted"), "success");
      loadUsers();
    } catch (err) {
      showToast(err.message, "error");
    }
  });

  // Remote config submit
  $("configForm").addEventListener("submit", saveConfig);

  // Audit filters & pagination
  $("auditActionFilter").addEventListener("change", () => { state.auditPage = 1; loadAuditLogs(); });
  $("btnReloadAudit").addEventListener("click", () => loadAuditLogs());
  $("btnAuditPrev").addEventListener("click", () => {
    if (state.auditPage > 1) { state.auditPage--; loadAuditLogs(); }
  });
  $("btnAuditNext").addEventListener("click", () => {
    if (state.auditPage < state.auditTotalPages) { state.auditPage++; loadAuditLogs(); }
  });

  // Modal close buttons & backdrop click
  document.querySelectorAll("[data-close-modal]").forEach((btn) => {
    btn.addEventListener("click", () => closeModal(btn.getAttribute("data-close-modal")));
  });
  document.querySelectorAll(".modal-backdrop").forEach((backdrop) => {
    backdrop.addEventListener("click", (e) => {
      if (e.target === backdrop) backdrop.classList.add("hidden");
    });
  });
}

// ==================== INIT ====================
applyLanguage(getLang());
bindEvents();
contentManager.bindEvents();
opsManager.bindEvents();
restoreSession();
