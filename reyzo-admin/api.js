export const API_BASE = "https://reyzo-api.reyzo-app.workers.dev";
const TOKEN_KEY = "reyzo_admin_jwt";

export function getToken() {
  return localStorage.getItem(TOKEN_KEY) || "";
}

export function setToken(token) {
  if (token) localStorage.setItem(TOKEN_KEY, token);
  else localStorage.removeItem(TOKEN_KEY);
}

export async function apiRequest(path, options = {}) {
  const token = getToken();
  const headers = {
    "Content-Type": "application/json",
    ...(options.headers || {})
  };
  if (token && !options.noAuth) {
    headers["Authorization"] = `Bearer ${token}`;
  }

  const resp = await fetch(`${API_BASE}${path}`, {
    method: options.method || "GET",
    headers,
    body: options.body !== undefined ? JSON.stringify(options.body) : undefined
  });

  let data = {};
  try {
    data = await resp.json();
  } catch (_) {}

  if (!resp.ok) {
    const err = new Error(data.message || `HTTP ${resp.status}`);
    err.status = resp.status;
    err.data = data;
    throw err;
  }
  return data;
}

export const AdminApi = {
  login: (identifier, password) =>
    apiRequest("/auth/login", {
      method: "POST",
      noAuth: true,
      body: { username: identifier, email: identifier, password }
    }),

  ownerRequestCode: (email) =>
    apiRequest("/api/admin/owner/request-code", {
      method: "POST",
      noAuth: true,
      body: { email }
    }),

  ownerActivate: (payload) =>
    apiRequest("/api/admin/owner/activate", {
      method: "POST",
      noAuth: true,
      body: payload
    }),

  me: () => apiRequest("/api/admin/me"),
  stats: () => apiRequest("/api/admin/stats"),

  listUsers: ({ q = "", role = "ALL", status = "ALL", page = 1, limit = 20 } = {}) => {
    const qs = new URLSearchParams({ q, role, status, page: String(page), limit: String(limit) });
    return apiRequest(`/api/admin/users?${qs.toString()}`);
  },

  getUserDetails: (id) => apiRequest(`/api/admin/users/${id}`),
  exportUsers: () => apiRequest("/api/admin/users/export"),

  updateUser: (id, payload) =>
    apiRequest(`/api/admin/users/${id}`, { method: "PATCH", body: payload }),

  banUser: (id, isBanned, banReason = "") =>
    apiRequest(`/api/admin/users/${id}/ban`, {
      method: "POST",
      body: { isBanned, banReason }
    }),

  deleteUser: (id) =>
    apiRequest(`/api/admin/users/${id}`, { method: "DELETE" }),

  getConfig: () => apiRequest("/api/admin/config"),

  saveConfig: (payload) =>
    apiRequest("/api/admin/config", { method: "PUT", body: payload }),

  rollbackRelease: (releaseId) =>
    apiRequest("/api/admin/releases/rollback", { method: "POST", body: { releaseId } }),

  latestGithubRelease: () => apiRequest("/api/admin/tools/latest-github-release"),

  testUrl: (url) =>
    apiRequest("/api/admin/tools/test-url", { method: "POST", body: { url } }),

  listAuditLogs: ({ action = "", page = 1, limit = 30 } = {}) => {
    const qs = new URLSearchParams({ action, page: String(page), limit: String(limit) });
    return apiRequest(`/api/admin/audit-logs?${qs.toString()}`);
  },

  // Phase 2: Content Management (Categories, Channels, Import/Export, VOD Overrides)
  listCategories: () => apiRequest("/api/admin/categories"),
  createCategory: (payload) => apiRequest("/api/admin/categories", { method: "POST", body: payload }),
  updateCategory: (id, payload) => apiRequest(`/api/admin/categories/${encodeURIComponent(id)}`, { method: "PATCH", body: payload }),
  deleteCategory: (id, deleteChannels = false) =>
    apiRequest(`/api/admin/categories/${encodeURIComponent(id)}?deleteChannels=${deleteChannels ? "true" : "false"}`, { method: "DELETE" }),

  listChannels: ({ q = "", category_id = "ALL", status = "ALL", page = 1, limit = 30 } = {}) => {
    const qs = new URLSearchParams({ q, category_id, status, page: String(page), limit: String(limit) });
    return apiRequest(`/api/admin/channels?${qs.toString()}`);
  },
  createChannel: (payload) => apiRequest("/api/admin/channels", { method: "POST", body: payload }),
  updateChannel: (id, payload) => apiRequest(`/api/admin/channels/${encodeURIComponent(id)}`, { method: "PATCH", body: payload }),
  deleteChannel: (id) => apiRequest(`/api/admin/channels/${encodeURIComponent(id)}`, { method: "DELETE" }),
  clearAllChannels: (includeCategories = false) =>
    apiRequest(`/api/admin/channels/clear-all?includeCategories=${includeCategories ? "true" : "false"}`, { method: "DELETE" }),

  importCatalogJson: (payload, replaceExisting = false) =>
    apiRequest("/api/admin/catalog/import-json", { method: "POST", body: { payload, replaceExisting } }),
  importCatalogM3u: (m3uText, replaceExisting = false) =>
    apiRequest("/api/admin/catalog/import-m3u", { method: "POST", body: { m3uText, replaceExisting } }),
  autoOrganizeCatalog: () => apiRequest("/api/admin/catalog/auto-organize", { method: "POST" }),
  listChannelHosts: () => apiRequest("/api/admin/channels/hosts"),
  bulkReplaceServer: (oldPrefix, newPrefix, resetBroken = true) =>
    apiRequest("/api/admin/channels/bulk-replace-server", {
      method: "POST",
      body: { oldPrefix, newPrefix, resetBroken }
    }),
  exportCatalog: () => apiRequest("/api/admin/catalog/export"),

  listVodOverrides: ({ q = "", media_type = "ALL" } = {}) => {
    const qs = new URLSearchParams({ q, media_type });
    return apiRequest(`/api/admin/vod-overrides?${qs.toString()}`);
  },
  saveVodOverride: (payload) => apiRequest("/api/admin/vod-overrides", { method: "POST", body: payload }),
  updateVodOverride: (id, payload) => apiRequest(`/api/admin/vod-overrides/${id}`, { method: "PATCH", body: payload }),
  deleteVodOverride: (id) => apiRequest(`/api/admin/vod-overrides/${id}`, { method: "DELETE" }),
  clearAllVodOverrides: () => apiRequest("/api/admin/vod-overrides/clear-all", { method: "DELETE" }),

  // Phase 3: Active Watch Rooms & In-App Notifications
  listRooms: () => apiRequest("/api/admin/rooms"),
  getRoomParticipants: (code) => apiRequest(`/api/admin/rooms/${encodeURIComponent(code)}/participants`),
  broadcastRoomMessage: (code, text) =>
    apiRequest(`/api/admin/rooms/${encodeURIComponent(code)}/broadcast`, { method: "POST", body: { text } }),
  muteAllRoom: (code) =>
    apiRequest(`/api/admin/rooms/${encodeURIComponent(code)}/mute-all`, { method: "POST" }),
  kickRoomUser: (code, { userId = "", userName = "", reason = "" } = {}) =>
    apiRequest(`/api/admin/rooms/${encodeURIComponent(code)}/kick`, {
      method: "POST",
      body: { userId, userName, reason }
    }),
  forceCloseRoom: (code, reason = "") =>
    apiRequest(`/api/admin/rooms/${encodeURIComponent(code)}/close`, {
      method: "POST",
      body: { reason }
    }),

  listNotifications: () => apiRequest("/api/admin/notifications"),
  createNotification: (payload) => apiRequest("/api/admin/notifications", { method: "POST", body: payload }),
  updateNotification: (id, payload) => apiRequest(`/api/admin/notifications/${id}`, { method: "PATCH", body: payload }),
  deleteNotification: (id) => apiRequest(`/api/admin/notifications/${id}`, { method: "DELETE" })
};
