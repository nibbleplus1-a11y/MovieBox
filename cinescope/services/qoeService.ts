import { CONFIG } from '../config';

const BASE = CONFIG.APP_URL.replace(/\/$/, '');

export function reportQoE(payload: {
  event: 'start' | 'rebuffer' | 'error' | 'exit' | 'resolve_ok' | 'resolve_fail';
  subject_id?: string;
  quality?: string;
  source?: string;
  mode?: string;
  ttff_ms?: number;
  rebuffer_ms?: number;
  error_code?: string;
}): void {
  try {
    fetch(`${BASE}/api/qoe`, {
      method: 'POST',
      headers: { 'Content-Type': 'application/json' },
      body: JSON.stringify({
        platform: 'mobile',
        app_version: CONFIG.APP_VERSION,
        ...payload,
      }),
    }).catch(() => {});
  } catch {
    // Non-blocking telemetry
  }
}
