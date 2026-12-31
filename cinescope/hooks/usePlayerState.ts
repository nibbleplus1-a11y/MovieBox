import { useEffect, useState, useRef, useCallback } from 'react';
import { Animated, Alert } from 'react-native';
import AsyncStorage from '@react-native-async-storage/async-storage';
import * as ScreenOrientation from 'expo-screen-orientation';
import { useNavigation, useRoute } from '@react-navigation/native';
import { api, BASE, resolveSportStreams, setStreamProxyBase, StreamData, StreamSource } from '../services/api';
import { WatchProgressService } from '../services/watchProgress';

export type BottomSheetType = 'none' | 'audio' | 'quality' | 'speed' | 'episodes' | 'servers' | 'subtitles';

export interface InStreamAudioTrack {
  id: number;
  name: string;
  lang?: string;
  isDescriptive?: boolean;
}

export interface SeasonData {
  season: number;
  season_number?: number;
  episodes: EpisodeData[];
}

export interface EpisodeData {
  season: number;
  episode: number;
  title?: string;
}

export interface SubtitleItem {
  id: string;
  language: string;
  url: string;
  code?: string;
  isOnline?: boolean;
}

interface RouteParams {
  id?: string;
  title?: string;
  cover?: string;
  initialDub?: string;
  season?: number;
  episode?: number;
  initialSeek?: number;
  type?: string;
  isOffline?: boolean;
  streamUrl?: string; // offline playback: local URI passed directly
  subtitleUrl?: string; // offline subtitle URI
  subtitleLang?: string;
}

/** FIX P4 #22: single shared predicate — no duplicated DASH/placeholder filter logic */
export const isPlayableStream = (s: StreamSource): boolean => {
  const u = (s.url || '').toLowerCase();
  if (!u || s.format === 'DASH' || u.includes('.mpd')) return false;
  const durationSec = Number(s.duration_sec || 0);
  if (durationSec > 0 && durationSec <= 45) return false;
  if (
    u.includes('80da52722ee7de7a4303290af6783424') ||
    u.includes('b164fbfb4347792950bdfbfb563d39d9') ||
    u.includes('/other/') ||
    u.includes('movieboxdownload')
  ) {
    return false;
  }
  if (typeof s.size_mb === 'number' && s.size_mb > 0 && s.size_mb <= 3) return false;
  return true;
};

/** Sanitize referer: hakunaymatata CDN rejects aoneroom.com with 429 */
export const sanitizeReferer = (raw?: string): string => {
  if (!raw || raw.includes('aoneroom.com')) return 'https://sflix.film/';
  return raw;
};

/** Pick best mobile-friendly MP4 stream (prefer 1080p/720p H.264 <= 1.4GB -> 480p H.264 -> 1080p -> 720p -> 480p -> others) */
export const pickBestDirectStream = (streams: StreamSource[]): StreamSource => {
  const isH264 = (s: StreamSource) => !s.codec || s.codec.toLowerCase().includes('h264') || s.codec.toLowerCase().includes('avc');
  const fitsBudget = (s: StreamSource) => !s.size_mb || s.size_mb <= 1400;
  return (
    streams.find(s => s.quality === '1080p' && isH264(s) && fitsBudget(s)) ||
    streams.find(s => s.quality === '720p' && isH264(s) && fitsBudget(s)) ||
    streams.find(s => s.quality === '480p' && isH264(s) && fitsBudget(s)) ||
    streams.find(s => s.quality === '720p' && isH264(s)) ||
    streams.find(s => s.quality === '1080p') ||
    streams.find(s => s.quality === '720p') ||
    streams.find(s => s.quality === '480p') ||
    streams[0]
  );
};

const isValidMbSlug = (dp?: string): boolean => {
  if (!dp || typeof dp !== 'string') return false;
  const s = dp.trim();
  if (!s || s.startsWith('subject-') || !s.includes('-')) return false;
  const suf = s.split('-').pop() || '';
  if (suf.length < 7 || !/^[A-Za-z0-9]+$/.test(suf)) return false;
  return /[A-Z]/.test(suf) || (suf.length >= 8 && /[a-z]/.test(suf) && /\d/.test(suf));
};

/** Resolve MovieBox web streams from the device while the backend is resolving in parallel. */
async function resolveDeviceStreams(subjectId: string, season: number, episode: number, detailPath: string): Promise<StreamSource[]> {
  if (!subjectId || subjectId.startsWith('t2m:') || subjectId.startsWith('tt')) return [];
  let path = isValidMbSlug(detailPath) ? detailPath : '';
  if (!path) {
    try {
      const det = await api.detail(subjectId);
      if (det?.detail_path && isValidMbSlug(det.detail_path)) {
        path = det.detail_path;
      }
    } catch { }
  }
  if (!isValidMbSlug(path)) return [];
  const domains = ['https://h5-api.aoneroom.com', 'https://h5.aoneroom.com', 'https://movie-box.co', 'https://movieboxonline.net'];
  return new Promise((resolve) => {
    let remaining = domains.length;
    let settled = false;
    const finishEmpty = () => {
      remaining -= 1;
      if (remaining === 0 && !settled) {
        settled = true;
        resolve([]);
      }
    };
    for (const domain of domains) {
      const controller = new AbortController();
      const timer = setTimeout(() => controller.abort(), 8000);
      const url = domain.includes('h5-api.')
        ? `${domain}/wefeed-h5api-bff/subject/play?subjectId=${encodeURIComponent(subjectId)}&se=${season}&ep=${episode}&detailPath=${encodeURIComponent(path)}&streamSignType=1&supportCodecs[hevc]=1&supportCodecs[h264]=1`
        : `${domain}/wefeed-h5-bff/web/subject/play?subjectId=${encodeURIComponent(subjectId)}&se=${season}&ep=${episode}&detailPath=${encodeURIComponent(path)}`;
      fetch(url, {
        signal: controller.signal,
        headers: {
          Accept: 'application/json',
          'X-Client-Info': '{"timezone":"Asia/Calcutta"}',
          'X-Request-Lang': 'en',
          'X-Source': domain.includes('h5-api.') ? 'moviebox' : '',
          Referer: `${domain}/movies/${encodeURIComponent(path)}?id=${encodeURIComponent(subjectId)}`,
        },
      }).then(async (response) => {
        if (!response.ok) return [];
        const payload = await response.json();
        const raw = payload?.data?.streams || [];
        const mapped: StreamSource[] = [];
        for (const stream of raw) {
          const streamUrl = String(stream?.url || '');
          const durationSec = Number(stream?.duration || 0);
          const sizeBytes = Number(stream?.size || 0);
          if (!streamUrl || (durationSec > 0 && durationSec <= 45) || (sizeBytes > 0 && sizeBytes <= 3 * 1024 * 1024)) continue;
          const lower = streamUrl.toLowerCase();
          if (['80da52722ee7de7a4303290af6783424', 'b164fbfb4347792950bdfbfb563d39d9', '/other/', 'movieboxdownload'].some(part => lower.includes(part))) continue;
          const resolution = String(stream?.resolutions || '1080');
          const qualityValue = [2160, 1440, 1080, 720, 480, 360].find(q => resolution.includes(String(q))) || 1080;
          mapped.push({
            source: `Web CDN (${domain.replace('https://', '')})`,
            format: stream?.format || 'MP4',
            quality: `${qualityValue}p`,
            quality_value: qualityValue,
            resolution_tag: `${qualityValue}p`,
            url: streamUrl,
            size_mb: sizeBytes > 0 ? sizeBytes / (1024 * 1024) : 0,
            duration_sec: durationSec || undefined,
            codec: stream?.codecName || 'h264',
            headers: { Referer: `${domain}/` },
          });
        }
        return mapped;
      }).then((mapped) => {
        clearTimeout(timer);
        if (mapped.length > 0 && !settled) {
          settled = true;
          resolve(mapped.sort((a, b) => (b.quality_value || 0) - (a.quality_value || 0)));
        } else {
          finishEmpty();
        }
      }).catch(() => {
        clearTimeout(timer);
        finishEmpty();
      });
    }
  });
}

export function usePlayerState() {
  const navigation = useNavigation<any>();
  const route = useRoute<any>();
  const rawParams = (route.params as any) || {};
  const initialId: string = rawParams.id || rawParams.subjectId || '';
  const {
    title,
    cover,
    initialDub,
    season: initialSeason = 0,
    episode: initialEpisode = 0,
    initialSeek: routeParamsInitialSeek = 0,
    type: initialType = 'Movie',
    isOffline = false,
    streamUrl: offlineStreamUrl = '',
    subtitleUrl: offlineSubtitleUrl = '',
    subtitleLang: offlineSubtitleLang = '',
    detailPath = '',
  } = (route.params as any) || {};

  const sanitizeTitleForSearch = (t?: string): string => {
    if (!t) return '';
    return t
      .replace(/\[.*?\]/g, '')
      .replace(/\(.*?\)/g, '')
      .replace(/\b(?:hindi|tamil|telugu|kannada|malayalam|bengali|marathi|punjabi|urdu|korean|japanese|spanish|french|german|italian|chinese|russian|arabic|portuguese|english|dual audio|multi audio)\s*(?:dub|dubbed|audio)?\b/gi, '')
      .replace(/\b(?:dubbed|dub|subbed|sub)\b/gi, '')
      .replace(/\s+/g, ' ')
      .trim();
  };

  const cleanLanguageTag = (t?: string) => {
    if (!t) return '';
    return sanitizeTitleForSearch(t);
  };

  const isSeriesType = initialType === 'Series' || initialType === 'TV Series';

  const [playerTitle, setPlayerTitle] = useState<string>(() => {
    const raw = title || '';
    const clean = sanitizeTitleForSearch(raw);
    return initialDub && !initialDub.toLowerCase().includes('original')
      ? `${clean} [${initialDub}]`
      : clean || raw;
  });
  const [currentId, setCurrentId] = useState<string>(initialId || '');
  const [currentSeason, setCurrentSeason] = useState<number>(initialSeason);
  const [currentEpisode, setCurrentEpisode] = useState<number>(initialEpisode);
  const [streamReferer, setStreamReferer] = useState<string>('https://movie-box.co/');
  const [streamData, setStreamData] = useState<StreamData | null>(null);
  const [activeStream, setActiveStream] = useState<StreamSource | null>(null);
  const [selectedServer, setSelectedServer] = useState<string>('direct');
  const [streamUrl, setStreamUrl] = useState<string>('');
  const activeStreamRef = useRef<StreamSource | null>(null);
  const streamUrlRef = useRef<string>('');
  const playableStreamsRef = useRef<StreamSource[]>([]);
  const failedStreamUrlsRef = useRef<Set<string>>(new Set());
  const hasBustedStreamRef = useRef<boolean>(false);
  const [useIframe, setUseIframe] = useState<boolean>(false);
  const [iframeServerName, setIframeServerName] = useState<string>('');
  const [loading, setLoading] = useState<boolean>(true);
  const [error, setError] = useState<string | null>(null);

  // FIX P2 #12: start false — actual state is synced from WebView 'playing'/'pause' events
  const [isPlaying, setIsPlaying] = useState<boolean>(false);
  const [currentTime, setCurrentTime] = useState<number>(0);
  const [duration, setDuration] = useState<number>(0);
  const [isBuffering, setIsBuffering] = useState<boolean>(true);
  const [playbackSpeed, setPlaybackSpeed] = useState<number>(1.0);
  const [selectedDubName, setSelectedDubName] = useState<string>(initialDub || 'Original Audio');
  const [hasEnded, setHasEnded] = useState<boolean>(false);

  const [controlsVisible, setControlsVisible] = useState<boolean>(true);
  const [isLocked, setIsLocked] = useState<boolean>(false);
  const [isFullscreen, setIsFullscreen] = useState<boolean>(false);
  const [bottomSheet, setBottomSheet] = useState<BottomSheetType>('none');
  const [seasonsData, setSeasonsData] = useState<SeasonData[]>([]);
  const [sheetSeason, setSheetSeason] = useState<number>(initialSeason || 1);
  const [subtitlesList, setSubtitlesList] = useState<SubtitleItem[]>([]);
  const [activeSubtitle, setActiveSubtitle] = useState<SubtitleItem | null>(null);
  const [isSearchingOnlineSubs, setIsSearchingOnlineSubs] = useState<boolean>(false);
  const [subOffsetSec, setSubOffsetSec] = useState<number>(0);
  const [subSdhFilter, setSubSdhFilter] = useState<boolean>(false);
  const [autoplayNext, setAutoplayNext] = useState<boolean>(true);
  const [showNextCountdown, setShowNextCountdown] = useState<boolean>(false);
  const [nextCountdownSec, setNextCountdownSec] = useState<number>(5);
  const [skipIntroDismissed, setSkipIntroDismissed] = useState<boolean>(false);
  const nextEpTimerRef = useRef<ReturnType<typeof setInterval> | null>(null);
  const nextEpTargetRef = useRef<{ season: number; episode: number } | null>(null);
  const [inStreamAudioTracks, setInStreamAudioTracks] = useState<InStreamAudioTrack[]>([]);
  const [activeAudioTrackIndex, setActiveAudioTrackIndex] = useState<number>(0);
  const [isAudioDescriptionEnabled, setIsAudioDescriptionEnabled] = useState<boolean>(false);
  const cachedSubsRef = useRef<Map<string, SubtitleItem>>(new Map());
  /** FIX P1 #4: measured width from onLayout — replaces (screenWidth - magic_number) */
  const [trackWidth, setTrackWidth] = useState<number>(300);

  const webViewRef = useRef<any>(null);
  const controlsTimerRef = useRef<ReturnType<typeof setTimeout> | null>(null);
  const loadTokenRef = useRef<symbol>(Symbol());
  const coverRef = useRef<string>(cover || '');

  // Ensure cover is always fetched for progress saving even if not passed in route
  useEffect(() => {
    if (!coverRef.current && currentId) {
      api.detail(currentId).then((d) => {
        if (d && d.cover) coverRef.current = d.cover;
      }).catch(() => { });
    }
  }, [currentId]);

  useEffect(() => {
    AsyncStorage.multiGet(['mv_sub_offset_sec', 'mv_sub_sdh_filter', 'mv_autoplay_next'])
      .then((pairs) => {
        const off = parseFloat(pairs[0]?.[1] || '0');
        if (Number.isFinite(off)) setSubOffsetSec(Math.max(-5, Math.min(5, off)));
        if (pairs[1]?.[1] === '1') setSubSdhFilter(true);
        if (pairs[2]?.[1] === '0') setAutoplayNext(false);
      })
      .catch(() => { });
    return () => {
      if (nextEpTimerRef.current) clearInterval(nextEpTimerRef.current);
    };
  }, []);
  const fadeAnim = useRef(new Animated.Value(1)).current;
  const lastSaveTimeRef = useRef<number>(0);
  const hasAppliedInitialSeekRef = useRef<boolean>(false);
  /** Stores the playback position to resume after a dub/stream switch so the video doesn't restart from 0 */
  const resumePositionRef = useRef<number>(0);

  const epLabel = isSeriesType && currentSeason > 0 ? `S${currentSeason} E${currentEpisode}` : null;
  const allStreams = streamData?.streams || [];
  const mp4Streams = allStreams.filter(isPlayableStream);
  const playableStreams = mp4Streams;
  const dubsList = streamData?.dubs || [];
  const fallbackServers: any[] = [];
  const progressRatio = duration > 0 ? Math.min(1, Math.max(0, currentTime / duration)) : 0;
  const sheetSeasonEpisodes: EpisodeData[] =
    seasonsData.find(s => Number(s.season) === Number(sheetSeason))?.episodes ||
    seasonsData[0]?.episodes ||
    [];

  const formatTime = (seconds: number): string => {
    if (isNaN(seconds) || seconds < 0) return '00:00';
    const hrs = Math.floor(seconds / 3600);
    const mins = Math.floor((seconds % 3600) / 60);
    const secs = Math.floor(seconds % 60);
    if (hrs > 0) return `${hrs}:${mins < 10 ? '0' : ''}${mins}:${secs < 10 ? '0' : ''}${secs}`;
    return `${mins < 10 ? '0' : ''}${mins}:${secs < 10 ? '0' : ''}${secs}`;
  };

  useEffect(() => {
    ScreenOrientation.lockAsync(ScreenOrientation.OrientationLock.PORTRAIT_UP);
    const subscription = ScreenOrientation.addOrientationChangeListener((evt) => {
      const o = evt.orientationInfo.orientation;
      if (o === ScreenOrientation.Orientation.LANDSCAPE_LEFT || o === ScreenOrientation.Orientation.LANDSCAPE_RIGHT) {
        setIsFullscreen(true);
      } else if (o === ScreenOrientation.Orientation.PORTRAIT_UP || o === ScreenOrientation.Orientation.PORTRAIT_DOWN) {
        setIsFullscreen(false);
      }
    });
    return () => {
      ScreenOrientation.removeOrientationChangeListener(subscription);
      ScreenOrientation.lockAsync(ScreenOrientation.OrientationLock.PORTRAIT_UP);
    };
  }, []);

  const resetControlsTimer = useCallback(() => {
    if (controlsTimerRef.current) clearTimeout(controlsTimerRef.current);
    setControlsVisible(true);
    Animated.timing(fadeAnim, { toValue: 1, duration: 200, useNativeDriver: true }).start();
    if (!isLocked && isPlaying) {
      controlsTimerRef.current = setTimeout(() => {
        Animated.timing(fadeAnim, { toValue: 0, duration: 300, useNativeDriver: true }).start(() => {
          setControlsVisible(false);
        });
      }, 3500);
    }
  }, [fadeAnim, isLocked, isPlaying]);

  useEffect(() => {
    resetControlsTimer();
    return () => { if (controlsTimerRef.current) clearTimeout(controlsTimerRef.current); };
  }, [resetControlsTimer, isPlaying]);

  const toggleControls = () => {
    if (controlsVisible) {
      Animated.timing(fadeAnim, { toValue: 0, duration: 200, useNativeDriver: true }).start(() => {
        setControlsVisible(false);
      });
      if (controlsTimerRef.current) clearTimeout(controlsTimerRef.current);
    } else {
      resetControlsTimer();
    }
  };

  const toggleFullscreen = useCallback(async () => {
    try {
      if (isFullscreen) {
        await ScreenOrientation.lockAsync(ScreenOrientation.OrientationLock.PORTRAIT_UP);
        setIsFullscreen(false);
      } else {
        await ScreenOrientation.lockAsync(ScreenOrientation.OrientationLock.LANDSCAPE_RIGHT);
        setIsFullscreen(true);
      }
    } catch (err) {
      console.warn('Orientation lock error:', err);
    }
    resetControlsTimer();
  }, [isFullscreen, resetControlsTimer]);

  const loadStreams = useCallback(async (subjectId: string, se = 0, ep = 0, bust = false) => {
    // FIX P4 #25: cancel any previous in-flight load
    const token = Symbol();
    loadTokenRef.current = token;
    setLoading(true);
    setError(null);
    setIsBuffering(true);
    setHasEnded(false);
    setIsPlaying(false); // FIX P2 #12: reset while loading
    if (!bust) {
      failedStreamUrlsRef.current.clear();
      hasBustedStreamRef.current = false;
    }

    try {
      if (subjectId.startsWith('sport_')) {
        const spRes = await resolveSportStreams(subjectId);
        if (loadTokenRef.current !== token) return;
        const rawList = Array.isArray(spRes?.streams) ? spRes.streams : [];
        const mapped: StreamSource[] = rawList
          .filter((s: any) => s && s.url)
          .map((s: any) => ({
            source: s.name || s.source || 'Live HD',
            format: s.format || 'HLS',
            quality: s.quality || 'HD Live',
            quality_value: s.quality_value || 1080,
            url: String(s.url).startsWith('http') ? s.url : `${BASE}${s.url}`,
            size_mb: 0,
            headers: s.headers || {},
            healthy: Boolean(s.healthy),
          } as any));
        if (mapped.length === 0) {
          setError('No live stream available for this match right now.');
          setLoading(false);
          setIsBuffering(false);
          return;
        }
        // Prefer healthy streams first, then keep remaining servers for automatic failover
        const orderedSports = [
          ...mapped.filter((s: any) => s.healthy),
          ...mapped.filter((s: any) => !s.healthy),
        ];
        const firstSport = orderedSports[0];
        playableStreamsRef.current = orderedSports;
        activeStreamRef.current = firstSport;
        streamUrlRef.current = firstSport.url;
        setStreamData({
          subject_id: subjectId,
          title,
          streams: orderedSports,
          dubs: [],
          captions: [],
        } as any);
        setActiveStream(firstSport);
        setSelectedServer(firstSport.source || 'S1');
        setUseIframe(false);
        setIframeServerName('');
        setStreamReferer('');
        setStreamUrl(firstSport.url);
        setIsPlaying(true);
        setLoading(false);
        return;
      }

      const effectiveDetailPath = subjectId === initialId && isValidMbSlug(detailPath) ? detailPath : '';
      const backendPromise = api.streams(subjectId, se, ep, effectiveDetailPath, bust).catch(() => ({ streams: [] } as StreamData));
      const devicePromise = resolveDeviceStreams(subjectId, se, ep, effectiveDetailPath);
      let completed = 0;
      let deviceWon = false;
      let backendData: StreamData | null = null;
      const selection = await new Promise<{ data: StreamData; playable: StreamSource[] }>((resolve) => {
        const noPlayable = (data: StreamData) => {
          completed += 1;
          if (completed === 2) resolve({ data, playable: [] });
        };
        backendPromise.then((data) => {
          backendData = data;
          if (data?.proxy_base_url !== undefined) {
            setStreamProxyBase(data.proxy_base_url);
          }
          if (deviceWon) {
            if (loadTokenRef.current === token && data) {
              setStreamData((prev) => {
                if (!prev) return data;
                return {
                  ...prev,
                  title: data.title || prev.title,
                  dubs: (data.dubs && data.dubs.length > 0) ? data.dubs : prev.dubs,
                  detail_path: data.detail_path || prev.detail_path,
                };
              });
            }
            return;
          }
          const playable = (data.streams || []).filter(isPlayableStream);
          if (playable.length > 0) resolve({ data, playable });
          else noPlayable(data);
        });
        devicePromise.then((playable) => {
          if (playable.length > 0) {
            deviceWon = true;
            resolve({
              data: {
                ...(backendData || {}),
                title: backendData?.title || title || 'Now Playing',
                streams: playable,
              },
              playable,
            });
          } else {
            noPlayable(backendData || { title: title || 'Now Playing', streams: [] });
          }
        });
      });
      if (loadTokenRef.current !== token) return; // stale — discard
      const data = selection.data;
      setStreamData(data);
      const playable = selection.playable;

      playableStreamsRef.current = playable;
      if (playable.length > 0) {
        const best = pickBestDirectStream(playable);
        const ref = sanitizeReferer(best.headers?.Referer);
        activeStreamRef.current = best;
        streamUrlRef.current = best.url;
        setActiveStream(best);
        setSelectedServer('direct');
        setUseIframe(false);
        setIframeServerName('');
        setStreamReferer(ref);
        // Try direct CDN URL first (like Android TV, avoids VPS 61 KB/s bottleneck); onError falls back to proxy
        const initialUrl = best.url;
        setStreamUrl(initialUrl);
        setIsPlaying(true);
      } else {
        setError('Could not load this video right now. Please tap Retry.');
      }

      if (isSeriesType || se > 0 || ep > 0) {
        try {
          const epData = await api.episodes(subjectId);
          if (loadTokenRef.current !== token) return;
          if (epData?.seasons) {
            setSeasonsData(epData.seasons);
            setSheetSeason(se || epData.seasons[0]?.season || 1);
          }
        } catch { }
      }

      const targetCaptionId = initialId || subjectId;
      api.captions(targetCaptionId, se, ep).then((capData) => {
        if (loadTokenRef.current !== token) return;
        if (capData?.captions && capData.captions.length > 0) {
          const formatted: SubtitleItem[] = capData.captions.map((c) => ({
            id: c.id || c.url,
            language: c.language || 'English',
            url: api.proxyCaptionUrl(c.url),
            code: c.code,
            isOnline: false,
          }));
          formatted.forEach(item => cachedSubsRef.current.set(item.id, item));
          const allSubs = Array.from(cachedSubsRef.current.values());
          setSubtitlesList(allSubs);
          const engSub = allSubs.find(s => /english|\beng\b/i.test(s.language)) || allSubs[0];
          if (engSub) {
            setActiveSubtitle(prev => prev || engSub);
          }
        } else {
          // ── Auto-search online subs when backend has none ──────────────
          // Small delay so the stream starts loading first
          setTimeout(() => {
            if (loadTokenRef.current !== token) return;
            const cleanTitle = sanitizeTitleForSearch(title || data?.title || '');
            if (!cleanTitle) return;
            api.onlineSubtitles(cleanTitle, undefined, se, ep).then((res) => {
              if (loadTokenRef.current !== token) return;
              if (res?.subtitles && res.subtitles.length > 0) {
                const online: SubtitleItem[] = res.subtitles.map((s) => ({
                  id: s.id,
                  language: `${s.language || 'English'} (Auto)`,
                  url: s.proxy_url.startsWith('http') ? s.proxy_url : api.proxyCaptionUrl(s.proxy_url),
                  isOnline: true,
                }));
                online.forEach(item => cachedSubsRef.current.set(item.id, item));
                const allSubs = Array.from(cachedSubsRef.current.values());
                setSubtitlesList(allSubs);
                const engSub = allSubs.find(s => /english|\beng\b/i.test(s.language)) || allSubs[0];
                if (engSub) {
                  setActiveSubtitle(prev => prev || engSub);
                }
              }
            }).catch(() => { });
          }, 2500);
        }
      }).catch(() => { });
    } catch (err: unknown) {
      if (loadTokenRef.current !== token) return;
      setError(err instanceof Error ? err.message : 'Failed to load stream');
    } finally {
      if (loadTokenRef.current === token) setLoading(false);
    }
  }, [isSeriesType]);

  // FIX P2 #8: remove `loadStreams` from deps — it's stable (isSeriesType never changes in session)
  useEffect(() => {
    // Offline playback: skip API, use local file directly
    if (isOffline && offlineStreamUrl) {
      setStreamUrl(offlineStreamUrl);
      setStreamReferer(''); // Offline: no remote referer
      setUseIframe(false);
      setLoading(false);
      setIsPlaying(true);
      if (offlineSubtitleUrl) {
        const offlineSub: SubtitleItem = {
          id: 'offline_sub',
          language: offlineSubtitleLang || 'English',
          url: offlineSubtitleUrl,
          isOnline: false,
        };
        setActiveSubtitle(offlineSub);
        setSubtitlesList([offlineSub]);
      }
      return;
    }
    if (!initialId) return;
    loadStreams(currentId, currentSeason, currentEpisode);
    // Cancel any in-flight stream load on unmount
    return () => {
      loadTokenRef.current = Symbol();
    };
  }, [currentId, currentSeason, currentEpisode]);

  const sendVideoCommand = useCallback((jsCode: string) => {
    if (webViewRef.current) webViewRef.current.injectJavaScript(jsCode);
  }, []);

  // Immediately flip isPlaying state and send command to HTML5 video element
  const togglePlayPause = () => {
    const next = !isPlaying;
    setIsPlaying(next);
    sendVideoCommand(
      next
        ? 'if(window.videoEl){ window.videoEl.muted = false; window.videoEl.play(); }'
        : 'if(window.videoEl){ window.videoEl.pause(); }'
    );
    resetControlsTimer();
  };

  const seekRelative = (deltaSeconds: number) => {
    const target = Math.max(0, Math.min(duration, currentTime + deltaSeconds));
    sendVideoCommand(`if(window.videoEl) window.videoEl.currentTime = ${target};`);
    setCurrentTime(target);
    resetControlsTimer();
  };

  const seekAbsolute = (percentage: number) => {
    if (duration > 0) {
      const target = duration * Math.max(0, Math.min(1, percentage));
      sendVideoCommand(`if(window.videoEl) window.videoEl.currentTime = ${target};`);
      setCurrentTime(target);
      resetControlsTimer();
    }
  };

  const jumpToTime = (seconds: number) => {
    const safe = Math.max(0, Number(seconds) || 0);
    const clamped = duration > 0 ? Math.min(Math.max(0, duration - 1), safe) : safe;
    sendVideoCommand(`if(window.videoEl){ window.videoEl.currentTime = ${clamped}; window.videoEl.play().catch(function(){}); }`);
    setCurrentTime(clamped);
    setHasEnded(false);
    setBottomSheet('none');
    resetControlsTimer();
  };

  const restartFromStart = () => {
    if (nextEpTimerRef.current) {
      clearInterval(nextEpTimerRef.current);
      nextEpTimerRef.current = null;
    }
    setShowNextCountdown(false);
    setSkipIntroDismissed(false);
    jumpToTime(0);
  };

  const skipIntro = () => {
    setSkipIntroDismissed(true);
    const target = duration > 0 ? Math.min(duration - 2, currentTime + 85) : currentTime + 85;
    jumpToTime(target);
  };

  const adjustSubOffset = (delta: number) => {
    setSubOffsetSec((prev) => {
      const next = Math.max(-5, Math.min(5, Math.round((prev + delta) * 2) / 2));
      AsyncStorage.setItem('mv_sub_offset_sec', String(next)).catch(() => { });
      sendVideoCommand(`if(window.setSubtitlePrefs) window.setSubtitlePrefs(${next}, ${subSdhFilter ? 'true' : 'false'}); true;`);
      return next;
    });
  };

  const toggleSubSdhFilter = () => {
    setSubSdhFilter((prev) => {
      const next = !prev;
      AsyncStorage.setItem('mv_sub_sdh_filter', next ? '1' : '0').catch(() => { });
      sendVideoCommand(`if(window.setSubtitlePrefs) window.setSubtitlePrefs(${subOffsetSec}, ${next ? 'true' : 'false'}); true;`);
      return next;
    });
  };

  const toggleAutoplayNext = () => {
    setAutoplayNext((prev) => {
      const next = !prev;
      AsyncStorage.setItem('mv_autoplay_next', next ? '1' : '0').catch(() => { });
      return next;
    });
  };

  const cancelNextCountdown = () => {
    if (nextEpTimerRef.current) {
      clearInterval(nextEpTimerRef.current);
      nextEpTimerRef.current = null;
    }
    nextEpTargetRef.current = null;
    setShowNextCountdown(false);
  };

  const playNextNow = () => {
    const target = nextEpTargetRef.current;
    cancelNextCountdown();
    if (target) switchEpisode(target.season, target.episode);
  };

  const changeSpeed = (speed: number) => {
    setPlaybackSpeed(speed);
    sendVideoCommand(`if(window.videoEl) window.videoEl.playbackRate = ${speed};`);
    setBottomSheet('none');
    resetControlsTimer();
  };

  const switchQuality = (stream: StreamSource) => {
    const ref = sanitizeReferer(stream.headers?.Referer);
    activeStreamRef.current = stream;
    streamUrlRef.current = stream.url;
    setActiveStream(stream);
    setSelectedServer('direct');
    setUseIframe(false);
    setStreamReferer(ref);
    setStreamUrl(stream.url);
    setBottomSheet('none');
    resetControlsTimer();
  };

  const switchDub = (dubId: string, dubName: string) => {
    // Save position so the new stream can seek back to where the user was
    if (currentTime > 0) resumePositionRef.current = currentTime;
    setIsPlaying(false);
    sendVideoCommand('var v=document.querySelector("video");if(v)v.pause();');
    setSelectedDubName(dubName);
    setCurrentId(dubId);
    const raw = title || streamData?.title || '';
    const clean = cleanLanguageTag(raw);
    if (dubName && !dubName.toLowerCase().includes('original')) {
      setPlayerTitle(`${clean} [${dubName}]`);
    } else {
      setPlayerTitle(clean || raw);
    }
    setBottomSheet('none');
    resetControlsTimer();
  };

  const switchAudioTrack = useCallback((index: number) => {
    setActiveAudioTrackIndex(index);
    sendVideoCommand(`if(window.setAudioTrack) window.setAudioTrack(${index});`);
    setBottomSheet('none');
    resetControlsTimer();
  }, [sendVideoCommand, resetControlsTimer]);

  const toggleAudioDescription = useCallback((forceVal?: boolean) => {
    setIsAudioDescriptionEnabled(prev => {
      const nextVal = forceVal !== undefined ? forceVal : !prev;
      if (!nextVal) {
        // User wants to DISABLE Audio Description:
        const cleanTrack = inStreamAudioTracks.find(t => !t.isDescriptive);
        if (cleanTrack) {
          setActiveAudioTrackIndex(cleanTrack.id);
          sendVideoCommand(`if(window.setAudioTrack) window.setAudioTrack(${cleanTrack.id});`);
        }
      } else {
        // User wants to ENABLE Audio Description:
        const adTrack = inStreamAudioTracks.find(t => t.isDescriptive);
        if (adTrack) {
          setActiveAudioTrackIndex(adTrack.id);
          sendVideoCommand(`if(window.setAudioTrack) window.setAudioTrack(${adTrack.id});`);
        } else if (useIframe && playableStreams.length > 0) {
          const directStream = playableStreams[0];
          const ref = sanitizeReferer(directStream.headers?.Referer);
          activeStreamRef.current = directStream;
          streamUrlRef.current = directStream.url;
          setActiveStream(directStream);
          setSelectedServer('direct');
          setUseIframe(false);
          setIframeServerName('');
          setStreamReferer(ref);
          setStreamUrl(directStream.url);
          setIsPlaying(true);
        }
      }
      return nextVal;
    });
  }, [inStreamAudioTracks, sendVideoCommand, useIframe, fallbackServers, playableStreams]);

  const switchServer = (serverId: string) => {
    if (serverId === 'direct') {
      setSelectedServer('direct');
      setUseIframe(false);
      setIframeServerName('');
      if (activeStreamRef.current || activeStream) {
        const cur = activeStreamRef.current || activeStream!;
        const ref = sanitizeReferer(cur.headers?.Referer);
        activeStreamRef.current = cur;
        streamUrlRef.current = cur.url;
        setStreamReferer(ref);
        setStreamUrl(cur.url);
        setIsPlaying(true);
      } else if (playableStreams && playableStreams.length > 0) {
        const first = pickBestDirectStream(playableStreams);
        const ref = sanitizeReferer(first.headers?.Referer);
        activeStreamRef.current = first;
        streamUrlRef.current = first.url;
        setActiveStream(first);
        setStreamReferer(ref);
        setStreamUrl(first.url);
        setIsPlaying(true);
      } else {
        // Re-resolve S1 Direct stream natively
        loadStreams(currentId, currentSeason, currentEpisode, true);
      }
    } else {
      const srv = streamData?.fallback_servers?.find(s => s.id === serverId);
      if (srv) {
        streamUrlRef.current = srv.url;
        setSelectedServer(srv.id);
        setIframeServerName(srv.name || srv.id);
        setUseIframe(true);
        setStreamUrl(srv.url);
      }
    }
    setBottomSheet('none');
    resetControlsTimer();
  };

  const switchEpisode = (se: number, ep: number) => {
    cancelNextCountdown();
    setSkipIntroDismissed(false);
    setCurrentSeason(se);
    setCurrentEpisode(ep);
    setSheetSeason(se);
    setBottomSheet('none');
    resetControlsTimer();
    if (!currentId.startsWith('sport_')) {
      WatchProgressService.save({
        subject_id: currentId,
        title: (title || streamData?.title) as string,
        cover: (coverRef.current || cover || '') as string,
        type: 'TV Series',
        season: se,
        episode: ep,
        currentTime: 0,
        duration: 0,
        progress: 0,
      });
    }
  };

  const searchOnlineSubs = useCallback(async () => {
    setIsSearchingOnlineSubs(true);
    try {
      const cleanTitle = sanitizeTitleForSearch(title || streamData?.title || '');
      const res = await api.onlineSubtitles(cleanTitle, undefined, currentSeason, currentEpisode);
      if (res?.subtitles && res.subtitles.length > 0) {
        const formatted: SubtitleItem[] = res.subtitles.map((s) => ({
          id: s.id,
          language: `${s.language || 'English'} (Online)`,
          url: s.proxy_url.startsWith('http') ? s.proxy_url : api.proxyCaptionUrl(s.proxy_url),
          isOnline: true,
        }));
        formatted.forEach(item => cachedSubsRef.current.set(item.id, item));
        setSubtitlesList(Array.from(cachedSubsRef.current.values()));
      }
    } catch (e) {
      console.warn('Online subs error:', e);
    } finally {
      setIsSearchingOnlineSubs(false);
    }
  }, [title, streamData, currentSeason, currentEpisode]);

  const selectSubtitle = useCallback((sub: SubtitleItem | null) => {
    setActiveSubtitle(sub);
    if (sub) {
      sendVideoCommand(`if(window.setSubtitlePrefs) window.setSubtitlePrefs(${subOffsetSec}, ${subSdhFilter ? 'true' : 'false'}); if(window.setSubtitleTrack) window.setSubtitleTrack('${sub.url}', '${sub.language}');`);
    } else {
      sendVideoCommand(`if(window.setSubtitleTrack) window.setSubtitleTrack(null);`);
    }
    setBottomSheet('none');
    resetControlsTimer();
  }, [sendVideoCommand, resetControlsTimer, subOffsetSec, subSdhFilter]);

  // FIX P1 #3: handle 'ended' + auto-advance; FIX P2 #12: sync isPlaying from WebView events
  const handleWebViewMessage = useCallback(
    (event: { nativeEvent: { data: string } }) => {
      try {
        const msg = JSON.parse(event.nativeEvent.data) as {
          type: string; currentTime?: number; duration?: number; error?: string;
        };
        switch (msg.type) {
          case 'timeupdate': {
            const cur = msg.currentTime || 0;
            const dur = msg.duration || duration || 0;
            setCurrentTime(cur);
            if (msg.duration && msg.duration > 0) setDuration(msg.duration);
            if (!currentId.startsWith('sport_') && cur > 5 && Date.now() - lastSaveTimeRef.current > 4000) {
              lastSaveTimeRef.current = Date.now();
              WatchProgressService.save({
                subject_id: currentId,
                title: (title || streamData?.title) as string,
                cover: (coverRef.current || cover || '') as string,
                type: isSeriesType ? 'TV Series' : 'Movie',
                season: isSeriesType ? currentSeason : 0,
                episode: isSeriesType ? currentEpisode : 0,
                currentTime: Math.floor(cur),
                duration: Math.floor(dur),
                progress: dur > 0 ? Math.min(100, Math.round((cur / dur) * 100)) : 0,
              });
            }
            break;
          }
          case 'audioTracks': {
            const tracks = (msg as any).tracks || [];
            if (Array.isArray(tracks) && tracks.length > 0) {
              setInStreamAudioTracks(tracks);
            }
            break;
          }
          case 'audioTrackChanged': {
            const idx = Number((msg as any).index) || 0;
            setActiveAudioTrackIndex(idx);
            break;
          }
          case 'playing':
            setIsPlaying(true);
            setIsBuffering(false);
            setHasEnded(false);
            break;
          case 'pause': {
            setIsPlaying(false);
            if (!currentId.startsWith('sport_') && currentTime > 5) {
              WatchProgressService.save({
                subject_id: currentId,
                title: (title || streamData?.title) as string,
                cover: (coverRef.current || cover || '') as string,
                type: isSeriesType ? 'TV Series' : 'Movie',
                season: isSeriesType ? currentSeason : 0,
                episode: isSeriesType ? currentEpisode : 0,
                currentTime: Math.floor(currentTime),
                duration: Math.floor(duration),
                progress: duration > 0 ? Math.min(100, Math.round((currentTime / duration) * 100)) : 0,
              });
            }
            break;
          }
          case 'waiting':
            setIsBuffering(true);
            break;
          case 'canplay':
            setIsBuffering(false);
            // Resume position after a dub switch — seek to where the user was
            if (resumePositionRef.current > 0) {
              const seekTo = resumePositionRef.current;
              resumePositionRef.current = 0; // clear so it only fires once
              sendVideoCommand(`if(window.videoEl){ window.videoEl.currentTime = ${seekTo}; }`);
            } else if (!hasAppliedInitialSeekRef.current && routeParamsInitialSeek && routeParamsInitialSeek > 10) {
              hasAppliedInitialSeekRef.current = true;
              sendVideoCommand(`if(window.videoEl){ window.videoEl.currentTime = ${routeParamsInitialSeek}; }`);
            }
            break;
          case 'ended': {
            setIsPlaying(false);
            setHasEnded(true);
            if (!currentId.startsWith('sport_')) {
              WatchProgressService.save({
                subject_id: currentId,
                title: (title || streamData?.title) as string,
                cover: (coverRef.current || cover || '') as string,
                type: isSeriesType ? 'TV Series' : 'Movie',
                season: isSeriesType ? currentSeason : 0,
                episode: isSeriesType ? currentEpisode : 0,
                currentTime: Math.floor(duration || currentTime),
                duration: Math.floor(duration),
                progress: 100,
              });
            }
            if (isSeriesType && seasonsData.length > 0 && autoplayNext) {
              const curSeason = seasonsData.find(s => Number(s.season) === Number(currentSeason));
              const hasNextEp = curSeason?.episodes.some(e => Number(e.episode) === Number(currentEpisode) + 1);
              let target: { season: number; episode: number } | null = null;
              if (hasNextEp) {
                target = { season: currentSeason, episode: currentEpisode + 1 };
              } else {
                const nextSeason = seasonsData.find(s => Number(s.season) === Number(currentSeason) + 1);
                if (nextSeason?.episodes.length) {
                  target = { season: currentSeason + 1, episode: 1 };
                }
              }
              if (target) {
                if (nextEpTimerRef.current) clearInterval(nextEpTimerRef.current);
                nextEpTargetRef.current = target;
                setNextCountdownSec(5);
                setShowNextCountdown(true);
                let left = 5;
                nextEpTimerRef.current = setInterval(() => {
                  left -= 1;
                  setNextCountdownSec(left);
                  if (left <= 0) {
                    if (nextEpTimerRef.current) {
                      clearInterval(nextEpTimerRef.current);
                      nextEpTimerRef.current = null;
                    }
                    const go = nextEpTargetRef.current;
                    nextEpTargetRef.current = null;
                    setShowNextCountdown(false);
                    if (go) switchEpisode(go.season, go.episode);
                  }
                }, 1000);
              }
            }
            break;
          }
          case 'buffer_stall': {
            // Auto step-down quality or switch live sports server if buffering stalls
            const cur = activeStreamRef.current;
            if (cur) {
              const curQ = cur.quality_value || 1080;
              const lower = currentId.startsWith('sport_')
                ? playableStreamsRef.current.find(s => s.url !== cur.url && !failedStreamUrlsRef.current.has(s.url))
                : playableStreamsRef.current.find(
                  s => (s.quality_value || 0) > 0 && (s.quality_value || 0) < curQ && !failedStreamUrlsRef.current.has(s.url)
                );
              if (lower) {
                // Only blacklist cur on permanent error, or if other live servers exist
                if (!currentId.startsWith('sport_')) {
                  failedStreamUrlsRef.current.add(cur.url);
                }
                const ref = sanitizeReferer(lower.headers?.Referer);
                const useProxy = streamUrlRef.current.includes('/api/proxy/stream');
                const nextUrl = useProxy ? api.proxyUrl(lower.url, ref) : lower.url;
                activeStreamRef.current = lower;
                streamUrlRef.current = nextUrl;
                setActiveStream(lower);
                setStreamReferer(ref);
                setStreamUrl(nextUrl);
              }
            }
            break;
          }
          case 'cdn_fallback':
          case 'error': {
            if (msg.type === 'error') {
              console.warn('Video error from player:', msg.error);
              setIsBuffering(false);
            }
            const curStream = activeStreamRef.current;
            const curUrl = streamUrlRef.current;
            if (curStream && curUrl && !curUrl.includes('/api/proxy/stream') && !curUrl.includes('/api/sports/')) {
              console.log('Direct CDN error/stall, failing over to proxy stream');
              // Prefer 720p/480p when falling back to VPS proxy to prevent proxy buffering
              const proxyTarget =
                (curStream.size_mb && curStream.size_mb > 1200
                  ? playableStreamsRef.current.find(s => s.quality === '720p' || s.quality === '480p')
                  : null) || curStream;
              const ref = sanitizeReferer(proxyTarget.headers?.Referer);
              const pxUrl = api.proxyUrl(proxyTarget.url, ref) + `&subject_id=${encodeURIComponent(currentId)}`;
              activeStreamRef.current = proxyTarget;
              streamUrlRef.current = pxUrl;
              setActiveStream(proxyTarget);
              setStreamReferer(ref);
              setStreamUrl(pxUrl);
            } else {
              // Proxy failed or no active proxy fallback — try next playable stream quality before erroring
              if (curStream) failedStreamUrlsRef.current.add(curStream.url);
              const nextStream = playableStreamsRef.current.find(s => !failedStreamUrlsRef.current.has(s.url));
              if (nextStream) {
                console.log('Trying next stream mirror/quality:', nextStream.quality, nextStream.source);
                const ref = sanitizeReferer(nextStream.headers?.Referer);
                activeStreamRef.current = nextStream;
                streamUrlRef.current = nextStream.url;
                setActiveStream(nextStream);
                setStreamReferer(ref);
                setStreamUrl(nextStream.url);
              } else if (!hasBustedStreamRef.current) {
                hasBustedStreamRef.current = true;
                failedStreamUrlsRef.current.clear();
                loadStreams(currentId, currentSeason, currentEpisode, true);
              } else {
                setIsBuffering(false);
                setError(msg.error || 'Playback stalled. Please tap retry or switch server.');
              }
            }
            break;
          }
          default:
            break;
        }
      } catch { }
    },
    // eslint-disable-next-line react-hooks/exhaustive-deps
    [isSeriesType, seasonsData, currentSeason, currentEpisode, currentId, title, cover, duration, currentTime, routeParamsInitialSeek, sendVideoCommand],
  );

  const handleBack = () => {
    if (isFullscreen) {
      toggleFullscreen();
    } else {
      loadTokenRef.current = Symbol();
      sendVideoCommand('if(window.videoEl){ try{ window.videoEl.pause(); window.videoEl.removeAttribute("src"); window.videoEl.load(); }catch(e){} }');
      navigation.goBack();
    }
  };

  return {
    title: (playerTitle || title) as string | undefined,
    cover: cover as string | undefined,
    isSeriesType,
    isOffline,
    currentId, currentSeason, currentEpisode,
    streamData, activeStream, selectedServer,
    streamUrl, streamReferer, useIframe, iframeServerName,
    loading, error,
    isPlaying, currentTime, duration, isBuffering,
    playbackSpeed, selectedDubName, hasEnded,
    controlsVisible, isLocked, setIsLocked,
    isFullscreen, bottomSheet, setBottomSheet,
    seasonsData, sheetSeason, setSheetSeason,
    subtitlesList, activeSubtitle, isSearchingOnlineSubs,
    subOffsetSec, adjustSubOffset, subSdhFilter, toggleSubSdhFilter,
    autoplayNext, toggleAutoplayNext,
    showNextCountdown, nextCountdownSec, cancelNextCountdown, playNextNow,
    skipIntroDismissed, skipIntro, restartFromStart, jumpToTime,
    inStreamAudioTracks, activeAudioTrackIndex,
    isAudioDescriptionEnabled, toggleAudioDescription,
    trackWidth, setTrackWidth,
    webViewRef, fadeAnim,
    epLabel, playableStreams, dubsList, fallbackServers,
    progressRatio, sheetSeasonEpisodes,
    loadStreams, formatTime,
    togglePlayPause, seekRelative, seekAbsolute, changeSpeed,
    switchQuality, switchDub, switchAudioTrack, switchServer, switchEpisode,
    searchOnlineSubs, selectSubtitle,
    toggleControls, toggleFullscreen, resetControlsTimer,
    handleWebViewMessage, handleBack, sendVideoCommand,
  };
}

