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

  listAuditLogs: ({ action = "", page = 1, limit = 30 } = {}) => {
    const qs = new URLSearchParams({ action, page: String(page), limit: String(limit) });
    return apiRequest(`/api/admin/audit-logs?${qs.toString()}`);
  }
};
