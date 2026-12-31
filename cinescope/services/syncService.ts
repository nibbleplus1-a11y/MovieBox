import AsyncStorage from '@react-native-async-storage/async-storage';
import { CONFIG } from '../config';

const BASE = CONFIG.APP_URL.replace(/\/$/, '');
const TOKEN_KEY = '@mv_sync_token_v1';
const USER_KEY = '@mv_sync_user_v1';
const KIDS_PROFILE_KEY = '@mv_kids_mode_v1';

export interface SyncUser {
  id: string;
  email: string;
  display_name: string;
  has_parental_pin?: boolean;
}

export interface SyncProfile {
  id: string;
  name: string;
  is_kids: boolean;
  avatar?: string;
}

export interface SyncStatePayload {
  watchlist?: any[];
  continue_watching?: any[];
  preferred_audio_lang?: string;
  subtitle_offset_sec?: number;
  profiles?: SyncProfile[];
  active_profile_id?: string;
  has_parental_pin?: boolean;
}

async function authHeaders(): Promise<Record<string, string>> {
  const token = (await AsyncStorage.getItem(TOKEN_KEY)) || '';
  return {
    'Content-Type': 'application/json',
    ...(token ? { Authorization: `Bearer ${token}` } : {}),
  };
}

export const syncService = {
  getSession: async (): Promise<{ token: string; user: SyncUser | null }> => {
    const token = (await AsyncStorage.getItem(TOKEN_KEY)) || '';
    const rawUser = await AsyncStorage.getItem(USER_KEY);
    let user: SyncUser | null = null;
    if (rawUser) {
      try { user = JSON.parse(rawUser); } catch { user = null; }
    }
    return { token, user };
  },

  register: async (email: string, password: string, displayName = '') => {
    const res = await fetch(`${BASE}/api/auth/register`, {
      method: 'POST',
      headers: { 'Content-Type': 'application/json' },
      body: JSON.stringify({ email, password, display_name: displayName, device_label: 'mobile' }),
    });
    const data = await res.json().catch(() => ({}));
    if (!res.ok) throw new Error(data?.detail || `HTTP ${res.status}`);
    if (data.token) {
      await AsyncStorage.setItem(TOKEN_KEY, data.token);
      await AsyncStorage.setItem(USER_KEY, JSON.stringify(data.user || {}));
    }
    return data as { token: string; user: SyncUser };
  },

  login: async (email: string, password: string) => {
    const res = await fetch(`${BASE}/api/auth/login`, {
      method: 'POST',
      headers: { 'Content-Type': 'application/json' },
      body: JSON.stringify({ email, password, device_label: 'mobile' }),
    });
    const data = await res.json().catch(() => ({}));
    if (!res.ok) throw new Error(data?.detail || `HTTP ${res.status}`);
    if (data.token) {
      await AsyncStorage.setItem(TOKEN_KEY, data.token);
      await AsyncStorage.setItem(USER_KEY, JSON.stringify(data.user || {}));
    }
    return data as { token: string; user: SyncUser };
  },

  logout: async () => {
    try {
      const headers = await authHeaders();
      await fetch(`${BASE}/api/auth/logout`, { method: 'POST', headers }).catch(() => {});
    } finally {
      await AsyncStorage.multiRemove([TOKEN_KEY, USER_KEY]).catch(() => {});
    }
  },

  pullState: async (): Promise<SyncStatePayload> => {
    const headers = await authHeaders();
    const res = await fetch(`${BASE}/api/sync/state`, { headers });
    const data = await res.json().catch(() => ({}));
    if (!res.ok) throw new Error(data?.detail || `HTTP ${res.status}`);
    return data as SyncStatePayload;
  },

  pushState: async (patch: SyncStatePayload): Promise<SyncStatePayload> => {
    const headers = await authHeaders();
    const res = await fetch(`${BASE}/api/sync/state`, {
      method: 'PUT',
      headers,
      body: JSON.stringify(patch),
    });
    const data = await res.json().catch(() => ({}));
    if (!res.ok) throw new Error(data?.detail || `HTTP ${res.status}`);
    return data as SyncStatePayload;
  },

  approveTvCode: async (code: string): Promise<{ ok: boolean; message: string }> => {
    const headers = await authHeaders();
    const res = await fetch(`${BASE}/api/auth/pair/approve`, {
      method: 'POST',
      headers,
      body: JSON.stringify({ code }),
    });
    const data = await res.json().catch(() => ({}));
    if (!res.ok) throw new Error(data?.detail || `HTTP ${res.status}`);
    return data as { ok: boolean; message: string };
  },

  managePin: async (action: 'set' | 'verify' | 'clear', pin: string): Promise<{ ok: boolean; message: string }> => {
    const headers = await authHeaders();
    const res = await fetch(`${BASE}/api/sync/pin`, {
      method: 'POST',
      headers,
      body: JSON.stringify({ action, pin }),
    });
    return (await res.json().catch(() => ({ ok: false, message: 'Request failed' }))) as { ok: boolean; message: string };
  },

  isKidsMode: async (): Promise<boolean> => {
    return (await AsyncStorage.getItem(KIDS_PROFILE_KEY)) === '1';
  },

  setKidsMode: async (enabled: boolean) => {
    await AsyncStorage.setItem(KIDS_PROFILE_KEY, enabled ? '1' : '0').catch(() => {});
  },
};
