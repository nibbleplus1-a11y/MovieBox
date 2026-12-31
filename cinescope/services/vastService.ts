import AsyncStorage from '@react-native-async-storage/async-storage';
import { getAdConfig, logAdEvent } from './admobPolicy';
import { BASE } from './api';

export interface VastAd {
  videoUrl: string;
  clickUrl: string;
  skipOffsetSec: number;
  durationSec: number;
  adTitle: string;
  impressions: string[];
  tracking: Record<string, string[]>;
  errors: string[];
  clickTracking: string[];
}

const LAST_PREROLL_KEY = '@mv_last_preroll_vast_ms';
const LAST_EXIT_KEY = '@mv_last_exit_vast_ms';
const MOBILE_UA =
  'Mozilla/5.0 (Linux; Android 10; K) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/131.0.0.0 Mobile Safari/537.36';

function isHttp(u?: string | null): boolean {
  const s = String(u || '').trim();
  return s.startsWith('https://') || s.startsWith('http://');
}

function unwrapCdata(s: string): string {
  const trimmed = String(s || '').trim();
  const m = trimmed.match(/^<!\[CDATA\[([\s\S]*?)\]\]>$/);
  return (m ? m[1] : trimmed).trim();
}

function parseTimeSec(raw: string | undefined, fallback: number): number {
  const s = String(raw || '').trim();
  if (!s || s.endsWith('%')) return fallback;
  const parts = s.split(':');
  if (parts.length === 3) {
    const n = Number(parts[0]) * 3600 + Number(parts[1]) * 60 + Number(parts[2]);
    return Number.isFinite(n) ? n : fallback;
  }
  const n = Number(s);
  return Number.isFinite(n) ? n : fallback;
}

function getAttr(attrStr: string, name: string): string {
  const re = new RegExp(`\\b${name}\\s*=\\s*["']([^"']*)["']`, 'i');
  const m = attrStr.match(re);
  return m ? m[1].trim() : '';
}

function extractFirstBlock(xml: string, tagName: string): string | null {
  const re = new RegExp(`<([a-zA-Z0-9_-]+:)?${tagName}(?:\\s[^>]*)?>([\\s\\S]*?)<\\/([a-zA-Z0-9_-]+:)?${tagName}>`, 'i');
  const m = xml.match(re);
  return m ? m[2] : null;
}

function extractAllBlocks(xml: string, tagName: string): Array<{ attrs: string; body: string }> {
  const re = new RegExp(`<([a-zA-Z0-9_-]+:)?${tagName}(\\s[^>]*)?>([\\s\\S]*?)<\\/([a-zA-Z0-9_-]+:)?${tagName}>`, 'gi');
  const out: Array<{ attrs: string; body: string }> = [];
  let m: RegExpExecArray | null;
  while ((m = re.exec(xml)) !== null) {
    out.push({ attrs: m[2] || '', body: m[3] || '' });
  }
  return out;
}

interface ParsedHop {
  wrapperUrl?: string;
  videoUrl?: string;
  clickUrl: string;
  skipOffsetSec: number;
  durationSec: number;
  adTitle: string;
  impressions: string[];
  tracking: Record<string, string[]>;
  errors: string[];
  clickTracking: string[];
}

function parseVastXml(xml: string, defaultSkipSec: number, defaultDurationSec: number): ParsedHop | null {
  const firstAd = extractFirstBlock(xml, 'Ad');
  if (!firstAd) return null;

  const collectCommon = (block: string) => {
    const impressions: string[] = [];
    const errors: string[] = [];
    const clickTracking: string[] = [];
    const tracking: Record<string, string[]> = {};
    extractAllBlocks(block, 'Impression').forEach((b) => {
      const u = unwrapCdata(b.body);
      if (isHttp(u)) impressions.push(u);
    });
    extractAllBlocks(block, 'Error').forEach((b) => {
      const u = unwrapCdata(b.body);
      if (isHttp(u)) errors.push(u);
    });
    extractAllBlocks(block, 'ClickTracking').forEach((b) => {
      const u = unwrapCdata(b.body);
      if (isHttp(u)) clickTracking.push(u);
    });
    extractAllBlocks(block, 'Tracking').forEach((b) => {
      const ev = getAttr(b.attrs, 'event');
      const u = unwrapCdata(b.body);
      if (ev && isHttp(u)) {
        tracking[ev] = tracking[ev] || [];
        tracking[ev].push(u);
      }
    });
    return { impressions, errors, clickTracking, tracking };
  };

  const wrapper = extractFirstBlock(firstAd, 'Wrapper');
  if (wrapper) {
    const common = collectCommon(wrapper);
    const uriBlocks = extractAllBlocks(wrapper, 'VASTAdTagURI');
    const nextUrl = uriBlocks[0] ? unwrapCdata(uriBlocks[0].body) : '';
    if (!isHttp(nextUrl)) return null;
    return {
      wrapperUrl: nextUrl,
      clickUrl: '',
      skipOffsetSec: defaultSkipSec,
      durationSec: defaultDurationSec,
      adTitle: 'Sponsored',
      ...common,
    };
  }

  const inline = extractFirstBlock(firstAd, 'InLine');
  if (!inline) return null;
  const common = collectCommon(inline);

  const media = extractAllBlocks(inline, 'MediaFile')
    .map((b) => {
      const fw = getAttr(b.attrs, 'apiFramework').toUpperCase();
      if (fw.includes('VPAID') || fw.includes('SIMID')) return null;
      const mime = getAttr(b.attrs, 'type').toLowerCase();
      if (mime !== 'video/mp4' && mime !== 'video/webm' && mime !== 'video/x-mp4') return null;
      const url = unwrapCdata(b.body);
      if (!isHttp(url)) return null;
      const w = Number(getAttr(b.attrs, 'width') || 0);
      const br = Number(getAttr(b.attrs, 'bitrate') || 0);
      const score = (mime.includes('mp4') ? 10 : 0) + (w >= 360 && w <= 854 ? 5 : 1) - Math.abs(br - 600) / 10000;
      return { score, url };
    })
    .filter(Boolean)
    .sort((a, b) => (b!.score - a!.score)) as Array<{ score: number; url: string }>;

  if (!media.length) return null;

  const linearBlocks = extractAllBlocks(inline, 'Linear');
  const skipRaw = linearBlocks[0] ? getAttr(linearBlocks[0].attrs, 'skipoffset') : '';
  const skipOffsetSec = Math.round(Math.max(5, Math.min(15, parseTimeSec(skipRaw, defaultSkipSec) || defaultSkipSec)));
  const durBlocks = extractAllBlocks(inline, 'Duration');
  const durationSec = Math.round(Math.max(1, parseTimeSec(durBlocks[0] ? unwrapCdata(durBlocks[0].body) : '', defaultDurationSec)));
  const ctBlocks = extractAllBlocks(inline, 'ClickThrough');
  const ctCandidate = ctBlocks[0] ? unwrapCdata(ctBlocks[0].body) : '';
  const titleBlocks = extractAllBlocks(inline, 'AdTitle');
  const adTitle = (titleBlocks[0] ? unwrapCdata(titleBlocks[0].body) : 'Sponsored').slice(0, 80) || 'Sponsored';

  return {
    videoUrl: media[0].url,
    clickUrl: isHttp(ctCandidate) ? ctCandidate : '',
    skipOffsetSec,
    durationSec,
    adTitle,
    ...common,
  };
}

export function fireVastPixels(urls?: string[]): void {
  if (!Array.isArray(urls) || !urls.length) return;
  Array.from(new Set(urls.filter(isHttp))).forEach((u) => {
    fetch(u, {
      method: 'GET',
      headers: { 'User-Agent': MOBILE_UA, Referer: 'https://movieverse.click/' },
    }).catch(() => {});
  });
}

export interface VastWebViewFetchResult {
  ok: boolean;
  status: number;
  body: string;
  err: string;
}

type VastWebViewFetcherFn = (url: string, timeoutMs: number) => Promise<VastWebViewFetchResult>;
let activeWebViewFetcher: VastWebViewFetcherFn | null = null;

export function registerVastWebViewFetcher(fn: VastWebViewFetcherFn): () => void {
  activeWebViewFetcher = fn;
  return () => {
    if (activeWebViewFetcher === fn) activeWebViewFetcher = null;
  };
}

async function fetchWithTimeout(url: string, timeoutMs: number): Promise<{ body: string | null; reason: string }> {
  const ctrl = new AbortController();
  const timer = setTimeout(() => ctrl.abort(), timeoutMs);
  try {
    const res = await fetch(url, {
      method: 'GET',
      headers: {
        'User-Agent': MOBILE_UA,
        Referer: 'https://movieverse.click/',
        Origin: 'https://movieverse.click',
        Accept: 'application/xml, text/xml, */*;q=0.8',
        'Accept-Language': 'en-US,en;q=0.9',
      },
      signal: ctrl.signal,
    });
    if (!res.ok) return { body: null, reason: `h${res.status}` };
    const text = await res.text();
    if (!text.trim()) return { body: null, reason: 'empty' };
    return { body: text, reason: 'ok' };
  } catch (e: any) {
    return { body: null, reason: e?.name === 'AbortError' ? 'to' : 'io' };
  } finally {
    clearTimeout(timer);
  }
}

export async function resolveVastIfEligible(kind: 'preroll' | 'exit'): Promise<VastAd | null> {
  try {
    const cfg = await getAdConfig();
    if (!cfg.enabled) return null;
    const vp = cfg.video_preroll;
    if (!vp || vp.enabled === false) return null;
    if (kind === 'exit' && vp.exit_vast_enabled === false) return null;

    const tags: string[] = [];
    if (kind === 'exit' && isHttp(vp.vast_exit_tag_url)) tags.push(String(vp.vast_exit_tag_url).trim());
    if (isHttp(vp.vast_tag_url) && !tags.includes(String(vp.vast_tag_url).trim())) {
      tags.push(String(vp.vast_tag_url).trim());
    }
    if (Array.isArray(vp.vast_fallback_urls)) {
      vp.vast_fallback_urls.forEach((u) => {
        const clean = String(u || '').trim();
        if (isHttp(clean) && !tags.includes(clean)) tags.push(clean);
      });
    }
    if (!tags.length) return null;

    const storageKey = kind === 'exit' ? LAST_EXIT_KEY : LAST_PREROLL_KEY;
    const cooldownSec = kind === 'exit'
      ? Math.max(60, Number(vp.exit_vast_cooldown_seconds || 180))
      : Math.max(60, Number(vp.preroll_vast_cooldown_seconds || 600));
    const lastMs = Number((await AsyncStorage.getItem(storageKey)) || '0');
    if (Date.now() - lastMs < cooldownSec * 1000) return null;

    const timeoutMs = Math.max(1500, Math.min(4500, Number(vp.preroll_vast_timeout_ms || 3500)));
    const defaultSkip = Math.max(5, Number(vp.skip_delay_seconds || 5));
    const defaultDur = Math.max(1, Number(vp.duration_seconds || 15));

    // Try real Chromium WebView fetch first (real TLS/JA3, sec-ch-ua, Sec-Fetch-*), then RN fetch.
    const modes: boolean[] = activeWebViewFetcher ? [true, false] : [false];
    let lastReason = 'empty';

    for (const useWebView of modes) {
      const prefix = useWebView ? 'wv' : '';
      for (const startTag of tags) {
        const impressions: string[] = [];
        const errors: string[] = [];
        const clickTracking: string[] = [];
        const tracking: Record<string, string[]> = {};
        let currentUrl = startTag;

        for (let hop = 0; hop < 3; hop += 1) {
          let xml: string | null = null;
          if (useWebView && activeWebViewFetcher) {
            const wv = await activeWebViewFetcher(currentUrl, timeoutMs);
            if (!wv.ok) {
              lastReason = `${prefix}${wv.err || `h${wv.status}`}`;
              break;
            }
            xml = wv.body.trim() || null;
            if (!xml) {
              lastReason = `${prefix}empty`;
              break;
            }
          } else {
            const f = await fetchWithTimeout(currentUrl, timeoutMs);
            if (!f.body) {
              lastReason = `${prefix}${f.reason}`;
              break;
            }
            xml = f.body;
          }

          if (!/<Ad\b/i.test(xml)) {
            lastReason = `${prefix}empty`;
            break;
          }
          const parsed = parseVastXml(xml, defaultSkip, defaultDur);
          if (!parsed) {
            lastReason = `${prefix}parse`;
            break;
          }
          impressions.push(...parsed.impressions);
          errors.push(...parsed.errors);
          clickTracking.push(...parsed.clickTracking);
          Object.entries(parsed.tracking).forEach(([k, arr]) => {
            tracking[k] = (tracking[k] || []).concat(arr);
          });
          if (parsed.wrapperUrl) {
            currentUrl = parsed.wrapperUrl;
            lastReason = `${prefix}wrap`;
            continue;
          }
          if (parsed.videoUrl) {
            await AsyncStorage.setItem(storageKey, String(Date.now())).catch(() => {});
            return {
              videoUrl: parsed.videoUrl,
              clickUrl: parsed.clickUrl,
              skipOffsetSec: parsed.skipOffsetSec,
              durationSec: parsed.durationSec,
              adTitle: parsed.adTitle,
              impressions: impressions.slice(0, 8),
              tracking,
              errors: errors.slice(0, 4),
              clickTracking: clickTracking.slice(0, 6),
            };
          }
          lastReason = `${prefix}nomedia`;
          break;
        }
      }
      if (useWebView && lastReason === 'wvempty') break;
    }

    // Fallback: backend SSRF-safe resolver.
    const srvCtrl = new AbortController();
    const srvTimer = setTimeout(() => srvCtrl.abort(), timeoutMs);
    try {
      const res = await fetch(`${BASE}/api/ads/vast/resolve?kind=${kind}&index=0`, { signal: srvCtrl.signal });
      if (res.ok) {
        const j = await res.json();
        if (j && j.ok && isHttp(j.video_url)) {
          await AsyncStorage.setItem(storageKey, String(Date.now())).catch(() => {});
          return {
            videoUrl: j.video_url,
            clickUrl: isHttp(j.click_url) ? j.click_url : '',
            skipOffsetSec: Math.round(Math.max(5, Number(j.skip_offset || defaultSkip))),
            durationSec: Math.round(Math.max(1, Number(j.duration || defaultDur))),
            adTitle: String(j.ad_title || 'Sponsored'),
            impressions: Array.isArray(j.impressions) ? j.impressions : [],
            tracking: j.tracking || {},
            errors: Array.isArray(j.errors) ? j.errors : [],
            clickTracking: Array.isArray(j.click_tracking) ? j.click_tracking : [],
          };
        }
      }
    } catch {} finally {
      clearTimeout(srvTimer);
    }

    const basePlacement = kind === 'exit' ? 'mobile_vast_exit' : 'mobile_vast_preroll';
    logAdEvent({ event: 'ad_no_fill', placement: `${basePlacement}_${lastReason.slice(0, 12)}` });
    return null;
  } catch {
    return null;
  }
}
