import React, { useEffect, useState, useCallback, useMemo } from 'react';
import {
  View, Text, ScrollView, Image,
  TouchableOpacity, StyleSheet, Dimensions, ActivityIndicator,
  RefreshControl, FlatList, Platform,
} from 'react-native';
import { StatusBar } from 'expo-status-bar';
import { useSafeAreaInsets } from 'react-native-safe-area-context';
import { useNavigation, useFocusEffect } from '@react-navigation/native';
import { LinearGradient } from 'expo-linear-gradient';
import Ionicons from '@expo/vector-icons/Ionicons';
import AsyncStorage from '@react-native-async-storage/async-storage';
import { CONFIG } from '../config';
import { api, MovieCard as MovieCardData, Feed, CollectionItem, resolvePoster } from '../services/api';
import { WatchProgressService, WatchProgressItem } from '../services/watchProgress';
import { AdBannerPlaceholder } from '../components/ads/AdBannerPlaceholder';
import { SponsoredCard } from '../components/ads/SponsoredCard';
import { adManager } from '../services/adManager';
import { SafeAdBanner } from '../components/SafeAdBanner';

const { width } = Dimensions.get('window');
const HERO_H = 430;

const CATEGORIES = ['All', 'Movies', 'TV Series', 'Franchises', 'Anime', 'Trending'] as const;
type Category = typeof CATEGORIES[number];

const CACHE_KEY = 'cinescope_feed_cache_v1';
const REGION_PREF_KEY = '@mv_region_pref_v1';

const REGION_OPTIONS = [
  { code: 'auto', short: 'Auto', region: 'auto' },
  { code: 'US', short: 'EN', region: 'global' },
  { code: 'PK', short: 'PK', region: 'pk' },
  { code: 'IN', short: 'IN', region: 'in' },
  { code: 'KR', short: 'KR', region: 'kr' },
  { code: 'AE', short: 'ME', region: 'me' },
] as const;

const DUB_TAG_RE = /\[(hindi|tamil|telugu|malayalam|kannada|bengali|marathi|punjabi|urdu|dub|dubbed|multi[- ]?audio)\]/i;
const CAM_TAG_RE = /\[(cam|hdcam|ts|hdts|telesync|camrip)\]/i;

const cleanBaseTitle = (title?: string) =>
  String(title || '')
    .replace(/\[.*?\]/g, '')
    .replace(/\(.*?\)/g, '')
    .replace(/\s+/g, ' ')
    .trim()
    .toLowerCase();

const stripDubBadges = (title?: string) =>
  String(title || '')
    .replace(/\s*\[(hindi|tamil|telugu|malayalam|kannada|bengali|marathi|punjabi|urdu|dub|dubbed|multi[- ]?audio|cam|hdcam)\]/gi, '')
    .replace(/\s+/g, ' ')
    .trim();

const hashString = (s: string) => {
  let h = 2166136261;
  for (let i = 0; i < s.length; i += 1) {
    h ^= s.charCodeAt(i);
    h = Math.imul(h, 16777619);
  }
  return h >>> 0;
};

const seededShuffle = <T,>(arr: T[], seed: number): T[] => {
  const copy = [...arr];
  let s = seed >>> 0;
  for (let i = copy.length - 1; i > 0; i -= 1) {
    s = (Math.imul(s, 1664525) + 1013904223) >>> 0;
    const j = s % (i + 1);
    const tmp = copy[i];
    copy[i] = copy[j];
    copy[j] = tmp;
  }
  return copy;
};

const preferVersionForRegion = (item: MovieCardData, preferEnglish: boolean): MovieCardData => {
  if (!preferEnglish) return item;
  const origDub = (item.dubs || []).find((d) => d && d.original && d.subject_id);
  if (origDub && String(origDub.subject_id) !== String(item.subject_id)) {
    return {
      ...item,
      subject_id: String(origDub.subject_id),
      title: stripDubBadges(item.title) || item.title,
      detail_path: origDub.detail_path || item.detail_path,
    };
  }
  return item;
};

const localizeCardList = (items: MovieCardData[], preferEnglish: boolean): MovieCardData[] => {
  if (!Array.isArray(items) || items.length === 0) return [];
  const seen = new Set<string>();
  const out: MovieCardData[] = [];
  const ordered = preferEnglish
    ? [...items].sort((a, b) => {
        const aDub = DUB_TAG_RE.test(a.title || '') ? 1 : 0;
        const bDub = DUB_TAG_RE.test(b.title || '') ? 1 : 0;
        const aCam = CAM_TAG_RE.test(a.title || '') ? 1 : 0;
        const bCam = CAM_TAG_RE.test(b.title || '') ? 1 : 0;
        return (aCam - bCam) || (aDub - bDub);
      })
    : items;

  for (const raw of ordered) {
    if (!raw || !raw.subject_id || !raw.title) continue;
    const card = preferVersionForRegion(raw, preferEnglish);
    const key = cleanBaseTitle(card.title) || String(card.subject_id);
    if (seen.has(key)) continue;
    seen.add(key);
    out.push(card);
  }
  return out;
};

const formatRating = (val?: string | number) => {
  if (!val || val === 'N/A') return null;
  const num = typeof val === 'number' ? val : parseFloat(val);
  return isNaN(num) ? null : num.toFixed(1);
};

const ShelfCard = React.memo(({ item, onPress }: { item: MovieCardData; onPress: (item: MovieCardData) => void }) => {
  const itemRating = formatRating(item.rating || item.imdb_rating);
  return (
    <TouchableOpacity
      style={styles.shelfCard}
      onPress={() => onPress(item)}
      activeOpacity={0.78}
    >
      <View style={styles.posterWrapper}>
        <Image
          source={{ uri: resolvePoster(item.cover) }}
          style={styles.shelfPoster}
          resizeMode="cover"
        />
        {itemRating ? (
          <View style={styles.ratingBadge}>
            <Ionicons name="star" size={9} color="#eab308" style={{ marginRight: 3 }} />
            <Text style={styles.ratingBadgeText}>{itemRating}</Text>
          </View>
        ) : null}
        <View style={styles.qualityTag}>
          <Text style={styles.qualityTagText}>1080p</Text>
        </View>
      </View>
      <Text style={styles.shelfTitle} numberOfLines={2}>
        {item.title}
      </Text>
    </TouchableOpacity>
  );
});

const ShelfSection = React.memo(({
  section,
  onPressItem,
}: {
  section: { id: string; title: string; icon: string; data: MovieCardData[] };
  onPressItem: (item: MovieCardData) => void;
}) => {
  // Seamlessly inject sponsored card into high-engagement shelves
  const shelfData = useMemo(() => {
    if (!section.data || section.data.length < 4) return section.data;
    if (section.id === 'trending' || section.id === 'cinema' || section.id === 'action' || section.id === 'series') {
      const campaign = adManager.selectCampaign(section.title);
      const copy = [...section.data];
      copy.splice(3, 0, {
        subject_id: `sponsored_${section.id}_${campaign.id}`,
        isSponsored: true,
        campaign,
      } as any);
      return copy;
    }
    return section.data;
  }, [section.data, section.id, section.title]);

  const renderItem = useCallback(
    ({ item }: { item: any }) => {
      if (item.isSponsored) {
        return <SponsoredCard campaign={item.campaign} />;
      }
      return <ShelfCard item={item} onPress={onPressItem} />;
    },
    [onPressItem]
  );
  const keyExtractor = useCallback((item: any) => item.subject_id, []);

  return (
    <View style={styles.section}>
      <View style={styles.sectionHeader}>
        <View style={{ flexDirection: 'row', alignItems: 'center', gap: 7 }}>
          <Ionicons name={section.icon as any} size={16} color="#E50914" />
          <Text style={styles.sectionTitle}>{section.title}</Text>
        </View>
        <Text style={styles.sectionCount}>{section.data.length} Titles</Text>
      </View>
      <FlatList
        horizontal
        data={shelfData}
        renderItem={renderItem}
        keyExtractor={keyExtractor}
        showsHorizontalScrollIndicator={false}
        contentContainerStyle={styles.shelf}
        initialNumToRender={4}
        maxToRenderPerBatch={4}
        windowSize={3}
        removeClippedSubviews={true}
      />
    </View>
  );
});

export default function HomeScreen() {
  const insets = useSafeAreaInsets();
  const navigation = useNavigation<any>();
  const [feed, setFeed] = useState<Feed | null>(null);
  const [loading, setLoading] = useState(true);
  const [error, setError] = useState<string | null>(null);
  const [refreshing, setRefreshing] = useState(false);
  const [heroIndex, setHeroIndex] = useState(0);
  const [selectedCategory, setSelectedCategory] = useState<Category>('All');
  const [continueWatching, setContinueWatching] = useState<WatchProgressItem[]>([]);
  const [regionPref, setRegionPref] = useState<string>('auto');
  const [refreshNonce, setRefreshNonce] = useState(0);
  const [franchises, setFranchises] = useState<CollectionItem[]>([]);
  const [seasonalCol, setSeasonalCol] = useState<CollectionItem | null>(null);

  // Reload continue watching every time screen is focused — deduplicate & backfill posters
  useFocusEffect(
    useCallback(() => {
      let active = true;
      WatchProgressService.getAll()
        .then((items) => {
          if (!active) return;
          const valid = (items || []).filter((p) => p && p.currentTime > 5 && !String(p.subject_id || '').startsWith('sport_'));
          valid.sort((a, b) => (b.savedAt || 0) - (a.savedAt || 0));

          // 1. Deduplicate by clean title to avoid duplicate dub entries
          const seen = new Set<string>();
          const deduped: WatchProgressItem[] = [];
          for (const item of valid) {
            const normTitle = (item.title || '')
              .replace(/\[.*?\]/g, '')
              .replace(/\(.*?\)/g, '')
              .trim()
              .toLowerCase();
            const key = normTitle || String(item.subject_id);
            if (!seen.has(key)) {
              seen.add(key);
              deduped.push(item);
            }
          }

          // 2. Poster backfill from feed if missing or placeholder
          const allFeedCards: MovieCardData[] = [];
          if (feed) {
            Object.values(feed).forEach((val) => {
              if (Array.isArray(val)) allFeedCards.push(...val);
            });
          }

          const enriched = deduped.slice(0, 10).map((cw) => {
            const hasPlaceholder = !cw.cover || cw.cover.includes('photo-1489599849927') || cw.cover.includes('placeholder');
            if (hasPlaceholder) {
              const normCwTitle = (cw.title || '').replace(/\[.*?\]/g, '').replace(/\(.*?\)/g, '').trim().toLowerCase();
              const match = allFeedCards.find(
                (f) =>
                  String(f.subject_id) === String(cw.subject_id) ||
                  (f.title && f.title.trim().toLowerCase() === normCwTitle)
              );
              if (match && match.cover) {
                cw.cover = match.cover;
                WatchProgressService.save(cw).catch(() => { });
              }
            }
            return cw;
          });

          setContinueWatching(enriched);
        })
        .catch(() => {
          if (active) setContinueWatching([]);
        });
      return () => {
        active = false;
      };
    }, [feed])
  );

  const loadFeed = useCallback(async (isSilent = false, countryOverride?: string) => {
    try {
      if (!isSilent) setError(null);
      const data = await api.feed(countryOverride ?? regionPref);
      setFeed(data);
      setError(null);
      if ((countryOverride ?? regionPref) === 'auto') {
        AsyncStorage.setItem(CACHE_KEY, JSON.stringify(data)).catch(() => { });
      }
    } catch (e: any) {
      if (!feed) {
        setError('Could not connect to streaming server. Please verify network connection.');
      }
    } finally {
      setLoading(false);
      setRefreshing(false);
    }
  }, [feed, regionPref]);

  useEffect(() => {
    let mounted = true;
    Promise.all([
      AsyncStorage.getItem(CACHE_KEY).catch(() => null),
      AsyncStorage.getItem(REGION_PREF_KEY).catch(() => null),
    ]).then(([raw, savedRegion]) => {
      if (!mounted) return;
      const pref = savedRegion && REGION_OPTIONS.some((o) => o.code === savedRegion) ? savedRegion : 'auto';
      setRegionPref(pref);
      if (raw) {
        try {
          const parsed = JSON.parse(raw);
          if (parsed && (parsed.trending?.length || parsed.cinema?.length)) {
            setFeed(parsed);
            setLoading(false);
          }
        } catch { }
      }
      loadFeed(true, pref);
    });
    api.collections()
      .then((res) => {
        if (!mounted || !res) return;
        setSeasonalCol(res.seasonal || null);
        setFranchises(Array.isArray(res.franchises) ? res.franchises : []);
      })
      .catch(() => { });
    return () => { mounted = false; };
  }, []);

  const cycleRegionPref = useCallback(() => {
    const idx = REGION_OPTIONS.findIndex((o) => o.code === regionPref);
    const next = REGION_OPTIONS[(idx + 1) % REGION_OPTIONS.length];
    setRegionPref(next.code);
    setHeroIndex(0);
    setRefreshNonce((n) => n + 1);
    AsyncStorage.setItem(REGION_PREF_KEY, next.code).catch(() => { });
    loadFeed(true, next.code);
  }, [regionPref, loadFeed]);

  const activeRegion = useMemo(() => {
    if (regionPref !== 'auto') {
      const opt = REGION_OPTIONS.find((o) => o.code === regionPref);
      if (opt && opt.region !== 'auto') return opt.region;
    }
    return feed?.geo?.region || 'global';
  }, [regionPref, feed?.geo?.region]);

  const preferEnglish = activeRegion === 'global' || activeRegion === 'kr';

  const regionBadgeLabel = useMemo(() => {
    if (regionPref !== 'auto') {
      return REGION_OPTIONS.find((o) => o.code === regionPref)?.short || regionPref;
    }
    const r = feed?.geo?.region || 'global';
    if (r === 'global') return 'EN';
    return (feed?.geo?.country || r).toUpperCase().slice(0, 2);
  }, [regionPref, feed?.geo]);

  const heroCats = useMemo<string[]>(() => {
    if (activeRegion === 'pk') return ['hollywood', 'pakistani_dramas', 'bollywood', 'cinema', 'trending'];
    if (activeRegion === 'in') return ['bollywood', 'south_indian', 'hollywood', 'new_releases', 'trending'];
    if (activeRegion === 'kr') return ['kdrama', 'asian_drama', 'hollywood', 'anime_series', 'trending'];
    if (activeRegion === 'me') return ['hollywood', 'bollywood', 'trending', 'pakistani_dramas', 'south_indian'];
    return ['hollywood', 'cinema', 'new_releases', 'trending', 'action'];
  }, [activeRegion]);

  // Regularly rotate featured hero posters (every 6 hours + on refresh/region switch)
  const heroSlides = useMemo<MovieCardData[]>(() => {
    if (!feed) return [];
    const feedRecord = feed as unknown as Record<string, any>;
    const rawPool: MovieCardData[] = [];
    heroCats.forEach((cat) => {
      const list = feedRecord[cat];
      if (Array.isArray(list)) {
        rawPool.push(...list.slice(0, 10));
      }
    });
    if (rawPool.length < 6 && Array.isArray(feed.trending)) {
      rawPool.push(...feed.trending);
    }

    const deduped: MovieCardData[] = [];
    const seen = new Set<string>();
    for (const raw of rawPool) {
      if (!raw || !raw.subject_id || !raw.cover || !raw.title) continue;
      if (CAM_TAG_RE.test(raw.title)) continue;
      if (preferEnglish && DUB_TAG_RE.test(raw.title)) continue;
      const card = preferVersionForRegion(raw, preferEnglish);
      const key = cleanBaseTitle(card.title) || String(card.subject_id);
      if (seen.has(key)) continue;
      seen.add(key);
      deduped.push(card);
    }

    // Fallback if strict language filter left too few posters
    if (deduped.length < 4) {
      for (const raw of rawPool) {
        if (!raw || !raw.subject_id || !raw.cover || !raw.title || CAM_TAG_RE.test(raw.title)) continue;
        const card = preferVersionForRegion(raw, preferEnglish);
        const key = cleanBaseTitle(card.title) || String(card.subject_id);
        if (seen.has(key)) continue;
        seen.add(key);
        deduped.push(card);
      }
    }

    const sixHourBucket = Math.floor(Date.now() / (6 * 60 * 60 * 1000));
    const seed = hashString(`${activeRegion}:${sixHourBucket}:${refreshNonce}`);
    return seededShuffle(deduped, seed).slice(0, 6);
  }, [feed, heroCats, activeRegion, preferEnglish, refreshNonce]);

  useEffect(() => {
    setHeroIndex((i) => (heroSlides.length ? i % heroSlides.length : 0));
  }, [heroSlides.length]);

  // Auto-rotate hero spotlight every 5.5s
  useEffect(() => {
    if (!heroSlides.length) return;
    const timer = setInterval(() => {
      setHeroIndex((i) => (i + 1) % heroSlides.length);
    }, 5500);
    return () => clearInterval(timer);
  }, [heroSlides.length]);

  const openDetail = (movie: MovieCardData) => {
    navigation.navigate('Detail', {
      id: movie.subject_id,
      title: movie.title,
      cover: movie.cover,
    });
  };

  const openPlayer = (movie: MovieCardData) => {
    navigation.navigate('Player', {
      id: movie.subject_id,
      title: movie.title,
      cover: movie.cover,
      type: 'Movie',
    });
  };

  const handleRemoveContinueWatching = useCallback((subjectId: string) => {
    setContinueWatching((prev) => prev.filter((it) => String(it.subject_id) !== String(subjectId)));
    WatchProgressService.remove(subjectId).catch(() => { });
  }, []);

  const allSections = useMemo(() => {
    const seasonalRow = seasonalCol?.items?.length
      ? [{ id: 'seasonal', title: `${seasonalCol.icon || '✨'} ${seasonalCol.title}`, icon: 'sparkles-outline', category: 'Trending', data: seasonalCol.items }]
      : [];
    const franchiseRows = franchises
      .filter((f) => Array.isArray(f.preview) && f.preview.length > 0)
      .slice(0, 8)
      .map((f) => ({
        id: `fr_${f.slug}`,
        title: `${f.icon || '🎬'} ${f.title}`,
        icon: 'albums-outline',
        category: 'Franchises',
        data: f.preview || [],
      }));
    const raw = [
      ...seasonalRow,
      { id: 'trending', title: 'Trending Now', icon: 'trending-up-outline', category: 'Trending', data: localizeCardList(feed?.trending || [], preferEnglish) },
      { id: 'top_rated', title: '⭐ Highest Rated', icon: 'star-outline', category: 'Trending', data: localizeCardList((feed as any)?.top_rated || [], preferEnglish) },
      { id: 'new_releases', title: '🆕 Brand New Releases', icon: 'sparkles-outline', category: 'Trending', data: localizeCardList((feed as any)?.new_releases || [], preferEnglish) },
      { id: 'cinema', title: 'In Cinema', icon: 'film-outline', category: 'Movies', data: localizeCardList(feed?.cinema || [], preferEnglish) },
      { id: 'hollywood', title: 'Hollywood Blockbusters', icon: 'sparkles-outline', category: 'Movies', data: localizeCardList(feed?.hollywood || [], preferEnglish) },
      { id: 'action', title: '💥 Action & Thrillers', icon: 'flash-outline', category: 'Movies', data: localizeCardList((feed as any)?.action || [], preferEnglish) },
      { id: 'scifi', title: '🚀 Sci-Fi & Mind-Benders', icon: 'planet-outline', category: 'Movies', data: localizeCardList((feed as any)?.scifi || [], preferEnglish) },
      { id: 'comedy', title: '😂 Comedy & Romance', icon: 'happy-outline', category: 'Movies', data: localizeCardList((feed as any)?.comedy || [], preferEnglish) },
      { id: 'horror', title: '👻 Horror & Mystery', icon: 'skull-outline', category: 'Movies', data: localizeCardList((feed as any)?.horror || [], preferEnglish) },
      { id: 'series', title: 'Top TV Series', icon: 'tv-outline', category: 'TV Series', data: localizeCardList(feed?.series || [], preferEnglish) },
      { id: 'pakistani_dramas', title: 'Pakistani Dramas', icon: 'heart-outline', category: 'TV Series', data: feed?.pakistani_dramas || [] },
      { id: 'indian_dramas', title: 'Indian Dramas', icon: 'sparkles-outline', category: 'TV Series', data: feed?.indian_dramas || [] },
      { id: 'kdrama', title: 'K-Dramas', icon: 'heart-half-outline', category: 'TV Series', data: feed?.kdrama || [] },
      { id: 'anime', title: 'Popular Anime', icon: 'color-wand-outline', category: 'Anime', data: localizeCardList(feed?.anime || [], preferEnglish) },
      { id: 'anime_series', title: '🔥 Top Anime Series', icon: 'tv-outline', category: 'Anime', data: localizeCardList((feed as any)?.anime_series || [], preferEnglish) },
      { id: 'anime_movies', title: '🎬 Iconic Anime Movies', icon: 'film-outline', category: 'Anime', data: localizeCardList((feed as any)?.anime_movies || [], preferEnglish) },
      { id: 'anime_classic', title: '⭐ All-Time Classic Anime', icon: 'star-outline', category: 'Anime', data: localizeCardList((feed as any)?.anime_classic || [], preferEnglish) },
      { id: 'cartoons', title: '🧸 Cartoons & Animation', icon: 'planet-outline', category: 'Cartoons', data: localizeCardList((feed as any)?.cartoons || [], preferEnglish) },
      { id: 'bollywood', title: 'Bollywood Hits', icon: 'star-outline', category: 'Movies', data: feed?.bollywood || [] },
      { id: 'south_indian', title: 'South Indian Cinema', icon: 'flash-outline', category: 'Movies', data: feed?.south_indian || [] },
      { id: 'asian_drama', title: 'Asian & K-Drama', icon: 'heart-outline', category: 'TV Series', data: feed?.asian_drama || [] },
      ...franchiseRows,
    ];
    // Reorder shelves so active region's preferred categories surface first
    return [...raw].sort((a, b) => {
      if (a.id === 'seasonal') return -1;
      if (b.id === 'seasonal') return 1;
      const ia = heroCats.indexOf(a.id);
      const ib = heroCats.indexOf(b.id);
      const pa = ia === -1 ? 99 : ia;
      const pb = ib === -1 ? 99 : ib;
      return pa - pb;
    });
  }, [feed, preferEnglish, heroCats, franchises, seasonalCol]);

  const filteredSections = useMemo(() => {
    return allSections.filter(s => {
      if (!s.data || s.data.length === 0) return false;
      if (selectedCategory === 'All') return !['anime_series', 'anime_movies', 'anime_classic', 'cartoons'].includes(s.id) && !s.id.startsWith('fr_');
      if (selectedCategory === 'Franchises') return s.id.startsWith('fr_') || s.id === 'seasonal';
      if (selectedCategory === 'Trending') return ['seasonal', 'trending', 'top_rated', 'new_releases'].includes(s.id);
      if (selectedCategory === 'Movies') return ['cinema', 'hollywood', 'action', 'scifi', 'comedy', 'horror', 'bollywood', 'south_indian'].includes(s.id);
      if (selectedCategory === 'TV Series') return ['series', 'pakistani_dramas', 'indian_dramas', 'kdrama', 'asian_drama'].includes(s.id);
      if (selectedCategory === 'Anime') return ['anime_series', 'anime_movies', 'anime_classic', 'cartoons'].includes(s.id);
      return true;
    });
  }, [allSections, selectedCategory]);

  if (loading) {
    return (
      <View style={styles.center}>
        <ActivityIndicator size="large" color="#E50914" />
        <Text style={styles.loadingText}>Initializing Cinema Engine…</Text>
      </View>
    );
  }

  if (error) {
    return (
      <View style={styles.center}>
        <Ionicons name="cloud-offline-outline" size={54} color="#ef4444" style={{ marginBottom: 12 }} />
        <Text style={styles.errorTitle}>Connection Offline</Text>
        <Text style={styles.errorText}>{error}</Text>
        <TouchableOpacity
          style={styles.retryBtn}
          onPress={() => { setLoading(true); loadFeed(); }}
          activeOpacity={0.85}
        >
          <Text style={styles.retryText}>Reconnect Server</Text>
        </TouchableOpacity>
      </View>
    );
  }

  const hero = heroSlides[heroIndex] || heroSlides[0];
  const heroRating = hero ? formatRating(hero.rating || hero.imdb_rating) : null;

  return (
    <View style={[styles.container, { paddingTop: insets.top }]}>
      <StatusBar style="light" />

      {/* Modern Spatial Navbar */}
      <View style={styles.navbar}>
        <Text style={styles.brandText}>MovieVerse</Text>

        <View style={{ flexDirection: 'row', alignItems: 'center', gap: 8 }}>
          {/* Region / Language poster switcher (Auto / EN / PK / IN / KR / ME) */}
          <TouchableOpacity
            onPress={cycleRegionPref}
            style={{
              flexDirection: 'row',
              alignItems: 'center',
              gap: 4,
              paddingHorizontal: 11,
              paddingVertical: 7,
              borderRadius: 999,
              backgroundColor: '#181422',
              borderWidth: 1,
              borderColor: 'rgba(255,255,255,0.12)',
            }}
            activeOpacity={0.75}
          >
            <Ionicons name="globe-outline" size={13} color="#F8FAFC" />
            <Text style={{ color: '#F8FAFC', fontSize: 11, fontWeight: '800' }}>{regionBadgeLabel}</Text>
          </TouchableOpacity>

          {/* Settings pill */}
          <TouchableOpacity
            onPress={() => navigation.navigate('Settings')}
            style={{
              paddingHorizontal: 14,
              paddingVertical: 7,
              borderRadius: 999,
              backgroundColor: '#181422',
              alignItems: 'center',
              justifyContent: 'center',
              borderWidth: 1,
              borderColor: 'rgba(255,255,255,0.08)',
            }}
            activeOpacity={0.75}
          >
            <Text style={{ color: '#FFFFFF', fontSize: 12, fontWeight: '700' }}>Settings</Text>
          </TouchableOpacity>
        </View>
      </View>

      {/* Category Pills Bar */}
      <View style={styles.categoryBar}>
        <ScrollView
          horizontal
          showsHorizontalScrollIndicator={false}
          contentContainerStyle={styles.categoryScroll}
        >
          {CATEGORIES.map(cat => {
            const isActive = selectedCategory === cat;
            return (
              <TouchableOpacity
                key={cat}
                style={[styles.categoryChip, isActive && styles.categoryChipActive]}
                onPress={() => setSelectedCategory(cat)}
                activeOpacity={0.75}
              >
                <Text style={[styles.categoryChipText, isActive && styles.categoryChipTextActive]}>
                  {cat}
                </Text>
              </TouchableOpacity>
            );
          })}
        </ScrollView>
      </View>

      {/* Main Fluid Scroll Area */}
      <ScrollView
        showsVerticalScrollIndicator={false}
        nestedScrollEnabled
        bounces
        contentContainerStyle={{ paddingBottom: 120 }}
        refreshControl={
          <RefreshControl
            refreshing={refreshing}
            onRefresh={() => {
              setRefreshing(true);
              setRefreshNonce((n) => n + 1);
              setHeroIndex(0);
              loadFeed(true, regionPref);
            }}
            tintColor="#E50914"
            colors={['#E50914']}
          />
        }
      >
        {/* Apple TV+ / Netflix Hero Spotlight */}
        {hero && (
          <View style={styles.heroWrapper}>
            <TouchableOpacity
              style={styles.hero}
              activeOpacity={0.92}
              onPress={() => openDetail(hero)}
            >
              <Image
                source={{ uri: resolvePoster(hero.cover) }}
                style={styles.heroImage}
                resizeMode="cover"
              />
              <LinearGradient
                colors={['transparent', 'rgba(8,10,15,0.4)', '#080A0F']}
                style={styles.heroGradient}
                pointerEvents="none"
              />

              <View style={styles.heroContent} pointerEvents="box-none">
                {/* Hero Title */}
                <Text style={styles.heroTitle} numberOfLines={2}>
                  {hero.title}
                </Text>

                {/* Concise Meta Line */}
                <Text style={styles.heroGenre} numberOfLines={1}>
                  {[
                    heroRating ? `★ ${heroRating}` : null,
                    hero.genre ? hero.genre.split(',').slice(0, 2).join(', ') : null,
                    '1080p',
                  ]
                    .filter(Boolean)
                    .join(' · ')}
                </Text>

                {/* Action Buttons */}
                <View style={styles.heroButtons}>
                  <TouchableOpacity
                    style={styles.playBtnPrimary}
                    onPress={() => openPlayer(hero)}
                    activeOpacity={0.85}
                  >
                    <Ionicons name="play" size={15} color="#fff" style={{ marginRight: 4 }} />
                    <Text style={styles.playBtnText}>Watch now</Text>
                  </TouchableOpacity>

                  <TouchableOpacity
                    style={styles.infoBtnSecondary}
                    onPress={() => openDetail(hero)}
                    activeOpacity={0.85}
                  >
                    <Text style={styles.infoBtnText} numberOfLines={1} adjustsFontSizeToFit minimumFontScale={0.8}>Details and dubs</Text>
                  </TouchableOpacity>
                </View>
              </View>

              {/* Spotlight Indicators */}
              <View style={styles.heroDots} pointerEvents="none">
                {heroSlides.map((_, i) => (
                  <View
                    key={i}
                    style={[styles.dot, i === heroIndex && styles.dotActive]}
                  />
                ))}
              </View>
            </TouchableOpacity>
          </View>
        )}

        {/* Continue Watching Section */}
        {continueWatching.length > 0 && (
          <View style={styles.section}>
            <View style={styles.sectionHeader}>
              <View style={{ flexDirection: 'row', alignItems: 'center', gap: 7 }}>
                <Ionicons name="play-circle-outline" size={17} color="#E50914" />
                <Text style={styles.sectionTitle}>Continue Watching</Text>
              </View>
              <Text style={styles.sectionCount}>{continueWatching.length} Titles</Text>
            </View>
            <ScrollView
              horizontal
              showsHorizontalScrollIndicator={false}
              contentContainerStyle={styles.shelf}
            >
              {continueWatching.map((item) => {
                const dur = item.duration || 1;
                const pct = Math.min(100, Math.max(5, item.progress || Math.round((item.currentTime / dur) * 100)));
                const isSeries = item.type === 'TV Series' || item.type === 'Series' || (item.season && item.season > 0);
                const epLabel = isSeries && item.season && item.episode ? `S${item.season} E${item.episode}` : null;
                return (
                  <TouchableOpacity
                    key={`cw_${item.subject_id}`}
                    style={styles.shelfCard}
                    onPress={() => {
                      navigation.navigate('Player', {
                        id: item.subject_id,
                        title: item.title,
                        cover: item.cover,
                        season: item.season || 0,
                        episode: item.episode || 0,
                        initialSeek: item.currentTime || 0,
                        type: isSeries ? 'TV Series' : 'Movie',
                      });
                    }}
                    activeOpacity={0.78}
                  >
                    <View style={styles.posterWrapper}>
                      <Image
                        source={{ uri: resolvePoster(item.cover) }}
                        style={styles.shelfPoster}
                        resizeMode="cover"
                      />
                      <View style={styles.cwPlayOverlay}>
                        <View style={styles.cwPlayIconCircle}>
                          <Ionicons name="play" size={16} color="#fff" style={{ marginLeft: 2 }} />
                        </View>
                      </View>
                      {epLabel ? (
                        <View style={styles.cwEpBadge}>
                          <Text style={styles.cwEpBadgeText}>{epLabel}</Text>
                        </View>
                      ) : null}
                      <TouchableOpacity
                        style={styles.cwRemoveBtn}
                        onPress={(e) => {
                          e.stopPropagation();
                          handleRemoveContinueWatching(item.subject_id);
                        }}
                        hitSlop={{ top: 8, bottom: 8, left: 8, right: 8 }}
                        accessibilityLabel="Remove from Continue Watching"
                      >
                        <Ionicons name="close" size={13} color="#FFFFFF" />
                      </TouchableOpacity>
                      {/* Watch Progress bar */}
                      <View style={styles.cwProgressTrack}>
                        <View style={[styles.cwProgressFill, { width: `${pct}%` }]} />
                      </View>
                    </View>
                    <Text style={styles.shelfTitle} numberOfLines={2}>
                      {item.title}
                    </Text>
                  </TouchableOpacity>
                );
              })}
            </ScrollView>
          </View>
        )}

        {/* Dynamic Content Shelves (Memoized FlatList per shelf) */}
        {filteredSections.map((section, idx) => (
          <React.Fragment key={section.id}>
            <ShelfSection section={section} onPressItem={openDetail} />

            {/* In-Feed Native Ad Banner Slot between shelves */}
            {idx === 1 && (
              <AdBannerPlaceholder
                title="Ultra VPN & Streaming Shield · 82% Off"
                subtitle="Stream securely with zero ISP throttling, unlimited bandwidth & privacy."
                ctaText="Claim Offer"
              />
            )}
            {idx === 3 && (
              <AdBannerPlaceholder
                variant="compact"
                title="Play 10,000+ Cloud Games Free Online"
                subtitle="Instant play with zero downloads & real player cash rewards."
                ctaText="Play Free"
              />
            )}
          </React.Fragment>
        ))}

        <View style={{ height: 80 }} />
      </ScrollView>
      <SafeAdBanner placement="browse" />
    </View>
  );
}

const styles = StyleSheet.create({
  container: {
    flex: 1,
    backgroundColor: '#0E0A14',
  },
  center: {
    flex: 1,
    alignItems: 'center',
    justifyContent: 'center',
    backgroundColor: '#0E0A14',
    padding: 24,
  },
  loadingText: {
    color: '#94A3B8',
    marginTop: 14,
    fontSize: 14,
    fontWeight: '600',
    letterSpacing: 0.2,
  },
  errorIcon: { fontSize: 44, marginBottom: 12 },
  errorTitle: { color: '#FFFFFF', fontSize: 18, fontWeight: '800', marginBottom: 6 },
  errorText: {
    color: '#94A3B8',
    textAlign: 'center',
    fontSize: 13,
    lineHeight: 20,
    marginBottom: 20,
  },
  retryBtn: {
    backgroundColor: '#E50914',
    paddingHorizontal: 26,
    paddingVertical: 12,
    borderRadius: 10,
    shadowColor: '#E50914',
    shadowOffset: { width: 0, height: 4 },
    shadowOpacity: 0.35,
    shadowRadius: 8,
    elevation: 4,
  },
  retryText: { color: '#FFFFFF', fontWeight: '800', fontSize: 14 },

  // Navbar
  navbar: {
    flexDirection: 'row',
    alignItems: 'center',
    justifyContent: 'space-between',
    paddingHorizontal: 16,
    paddingTop: 10,
    paddingBottom: 10,
    backgroundColor: '#0E0A14',
  },
  brandRow: { flexDirection: 'row', alignItems: 'center', gap: 8 },
  brandBadge: {
    width: 30,
    height: 30,
    borderRadius: 8,
    backgroundColor: '#E11D48',
    alignItems: 'center',
    justifyContent: 'center',
  },
  brandGlyph: { color: '#FFFFFF', fontSize: 13, fontWeight: '900', marginLeft: 2 },
  brandText: { fontSize: 24, fontWeight: '900', color: '#FFFFFF', letterSpacing: -0.5 },
  searchPill: {
    flexDirection: 'row',
    alignItems: 'center',
    backgroundColor: '#121520',
    borderRadius: 22,
    paddingHorizontal: 14,
    paddingVertical: 7,
    borderWidth: 1,
    borderColor: 'rgba(255,255,255,0.08)',
    gap: 6,
  },
  searchPillIcon: { fontSize: 12 },
  searchPillText: { color: '#94A3B8', fontSize: 12, fontWeight: '500' },

  // Category Filter Bar
  categoryBar: {
    paddingVertical: 8,
  },
  categoryScroll: {
    paddingHorizontal: 16,
    gap: 8,
  },
  categoryChip: {
    paddingHorizontal: 16,
    paddingVertical: 8,
    borderRadius: 999,
    backgroundColor: '#181422',
    borderWidth: 1,
    borderColor: 'rgba(255,255,255,0.06)',
  },
  categoryChipActive: {
    backgroundColor: '#E11D48',
    borderColor: '#E11D48',
  },
  categoryChipText: {
    color: '#A6A1B5',
    fontSize: 13,
    fontWeight: '600',
  },
  categoryChipTextActive: {
    color: '#FFFFFF',
    fontWeight: '700',
  },

  // Hero Spotlight
  heroWrapper: {
    marginHorizontal: 16,
    marginTop: 6,
    height: HERO_H - 36,
    borderRadius: 24,
    overflow: 'hidden',
    marginBottom: 14,
  },
  hero: {
    width: '100%',
    height: '100%',
    position: 'relative',
  },
  heroImage: {
    width: '100%',
    height: '100%',
  },
  heroGradient: {
    position: 'absolute',
    top: 0,
    left: 0,
    right: 0,
    bottom: 0,
  },
  heroContent: {
    position: 'absolute',
    bottom: 38,
    left: 16,
    right: 16,
  },
  bentoRow: {
    flexDirection: 'row',
    alignItems: 'center',
    gap: 6,
    flexWrap: 'wrap',
    marginBottom: 8,
  },
  matchBadge: {
    backgroundColor: 'rgba(0, 229, 153, 0.15)',
    borderRadius: 5,
    paddingHorizontal: 7,
    paddingVertical: 3,
    borderWidth: 1,
    borderColor: 'rgba(0, 229, 153, 0.4)',
  },
  matchText: {
    color: '#00E599',
    fontSize: 10,
    fontWeight: '900',
    letterSpacing: 0.4,
  },
  fhdBadge: {
    backgroundColor: 'rgba(255, 255, 255, 0.12)',
    borderRadius: 5,
    paddingHorizontal: 6,
    paddingVertical: 3,
  },
  fhdText: {
    color: '#FFFFFF',
    fontSize: 10,
    fontWeight: '800',
  },
  audioBadge: {
    backgroundColor: 'rgba(255, 255, 255, 0.08)',
    borderRadius: 5,
    paddingHorizontal: 6,
    paddingVertical: 3,
  },
  audioText: {
    color: '#94A3B8',
    fontSize: 10,
    fontWeight: '700',
  },
  starBadge: {
    backgroundColor: 'rgba(251, 191, 36, 0.15)',
    borderRadius: 5,
    paddingHorizontal: 6,
    paddingVertical: 3,
    borderWidth: 1,
    borderColor: 'rgba(251, 191, 36, 0.35)',
  },
  starText: {
    color: '#FBBF24',
    fontSize: 10,
    fontWeight: '800',
  },
  heroTitle: {
    color: '#FFFFFF',
    fontSize: 26,
    fontWeight: '900',
    letterSpacing: -0.4,
    marginBottom: 4,
    textShadowColor: 'rgba(0,0,0,0.9)',
    textShadowOffset: { width: 0, height: 2 },
    textShadowRadius: 8,
  },
  heroGenre: {
    color: '#94A3B8',
    fontSize: 12,
    fontWeight: '500',
    marginBottom: 14,
  },
  heroButtons: {
    flexDirection: 'row',
    gap: 10,
  },
  playBtnPrimary: {
    backgroundColor: '#E11D48',
    borderRadius: 999,
    paddingHorizontal: 20,
    paddingVertical: 11,
    flexDirection: 'row',
    alignItems: 'center',
    justifyContent: 'center',
    gap: 4,
  },
  playBtnIcon: { color: '#FFFFFF', fontSize: 13, fontWeight: '900' },
  playBtnText: { color: '#FFFFFF', fontWeight: '700', fontSize: 13 },
  infoBtnSecondary: {
    backgroundColor: 'rgba(18, 15, 28, 0.85)',
    borderRadius: 999,
    paddingHorizontal: 18,
    paddingVertical: 11,
    flexDirection: 'row',
    alignItems: 'center',
    justifyContent: 'center',
    borderWidth: 1,
    borderColor: 'rgba(255,255,255,0.12)',
  },
  infoBtnIcon: { color: '#FFFFFF', fontSize: 13, fontWeight: '700' },
  infoBtnText: { color: '#FFFFFF', fontWeight: '600', fontSize: 13 },
  heroDots: {
    position: 'absolute',
    bottom: 12,
    left: 0,
    right: 0,
    flexDirection: 'row',
    justifyContent: 'center',
    gap: 6,
  },
  dot: {
    width: 6,
    height: 6,
    borderRadius: 3,
    backgroundColor: 'rgba(255,255,255,0.25)',
  },
  dotActive: {
    backgroundColor: '#E50914',
    width: 20,
  },

  // Shelves
  section: {
    paddingTop: 22,
  },
  sectionHeader: {
    flexDirection: 'row',
    alignItems: 'center',
    justifyContent: 'space-between',
    paddingHorizontal: 16,
    marginBottom: 10,
  },
  sectionTitle: {
    color: '#FFFFFF',
    fontSize: 16,
    fontWeight: '800',
    letterSpacing: -0.2,
  },
  sectionCount: {
    color: '#525866',
    fontSize: 11,
    fontWeight: '600',
  },
  shelf: {
    paddingHorizontal: 16,
    gap: 12,
  },
  shelfCard: {
    width: 116,
  },
  posterWrapper: {
    width: 116,
    height: 172,
    borderRadius: 10,
    overflow: 'hidden',
    backgroundColor: '#10131C',
    borderWidth: 1,
    borderColor: 'rgba(255,255,255,0.07)',
    position: 'relative',
  },
  shelfPoster: {
    width: '100%',
    height: '100%',
  },
  ratingBadge: {
    position: 'absolute',
    top: 6,
    left: 6,
    backgroundColor: 'rgba(8,10,15,0.85)',
    borderRadius: 4,
    paddingHorizontal: 5,
    paddingVertical: 2,
    borderWidth: 1,
    borderColor: 'rgba(251,191,36,0.3)',
  },
  ratingBadgeText: {
    color: '#FBBF24',
    fontSize: 9,
    fontWeight: '800',
  },
  qualityTag: {
    position: 'absolute',
    bottom: 6,
    right: 6,
    backgroundColor: 'rgba(8,10,15,0.85)',
    borderRadius: 4,
    paddingHorizontal: 4,
    paddingVertical: 1,
    borderWidth: 1,
    borderColor: 'rgba(255,255,255,0.15)',
  },
  qualityTagText: {
    color: '#94A3B8',
    fontSize: 8,
    fontWeight: '800',
  },
  shelfTitle: {
    color: '#CBD5E1',
    fontSize: 11,
    fontWeight: '600',
    marginTop: 6,
    lineHeight: 15,
  },
  cwPlayOverlay: {
    ...(StyleSheet.absoluteFill as any),
    backgroundColor: 'rgba(0,0,0,0.35)',
    justifyContent: 'center',
    alignItems: 'center',
  },
  cwPlayIconCircle: {
    width: 34,
    height: 34,
    borderRadius: 17,
    backgroundColor: 'rgba(229,9,20,0.85)',
    justifyContent: 'center',
    alignItems: 'center',
    borderWidth: 1,
    borderColor: 'rgba(255,255,255,0.3)',
  },
  cwEpBadge: {
    position: 'absolute',
    top: 6,
    left: 6,
    backgroundColor: 'rgba(8,10,15,0.85)',
    borderRadius: 4,
    paddingHorizontal: 5,
    paddingVertical: 2,
    borderWidth: 1,
    borderColor: 'rgba(229,9,20,0.5)',
  },
  cwEpBadgeText: {
    color: '#F87171',
    fontSize: 9,
    fontWeight: '800',
  },
  cwProgressTrack: {
    position: 'absolute',
    bottom: 0,
    left: 0,
    right: 0,
    height: 3.5,
    backgroundColor: 'rgba(255,255,255,0.2)',
  },
  cwProgressFill: {
    height: '100%',
    backgroundColor: '#E50914',
    borderRadius: 2,
  },
  dailyBonusToast: {
    marginHorizontal: 16,
    marginTop: 12,
    marginBottom: 4,
    backgroundColor: 'rgba(251, 191, 36, 0.14)',
    borderRadius: 14,
    borderWidth: 1,
    borderColor: 'rgba(251, 191, 36, 0.4)',
    paddingHorizontal: 14,
    paddingVertical: 10,
  },
  dailyBonusContent: {
    flexDirection: 'row',
    alignItems: 'center',
    gap: 12,
  },
  dailyBonusIcon: {
    fontSize: 22,
  },
  dailyBonusTitle: {
    color: '#FBBF24',
    fontSize: 13,
    fontWeight: '800',
  },
  dailyBonusSub: {
    color: '#E2E8F0',
    fontSize: 11,
    marginTop: 2,
    lineHeight: 15,
  },
  rewardsBanner: {
    marginHorizontal: 16,
    marginTop: 14,
    marginBottom: 8,
    borderRadius: 14,
    overflow: 'hidden',
    borderWidth: 1,
    borderColor: 'rgba(245, 158, 11, 0.35)',
  },
  rewardsGradient: {
    flexDirection: 'row',
    alignItems: 'center',
    justifyContent: 'space-between',
    paddingHorizontal: 14,
    paddingVertical: 12,
  },
  rewardsLeft: {
    flexDirection: 'row',
    alignItems: 'center',
    flex: 1,
    gap: 12,
  },
  rewardsCoinCircle: {
    width: 38,
    height: 38,
    borderRadius: 19,
    backgroundColor: 'rgba(245, 158, 11, 0.22)',
    borderWidth: 1,
    borderColor: 'rgba(245, 158, 11, 0.5)',
    justifyContent: 'center',
    alignItems: 'center',
  },
  rewardsCoinEmoji: {
    fontSize: 18,
  },
  rewardsTextCol: {
    flex: 1,
  },
  rewardsHeaderRow: {
    flexDirection: 'row',
    alignItems: 'center',
    gap: 8,
  },
  rewardsTitle: {
    color: '#FFFFFF',
    fontSize: 14,
    fontWeight: '800',
    letterSpacing: 0.2,
  },
  rewardsBadge: {
    backgroundColor: 'rgba(251, 191, 36, 0.2)',
    paddingHorizontal: 6,
    paddingVertical: 2,
    borderRadius: 8,
    borderWidth: 0.5,
    borderColor: '#FBBF24',
  },
  rewardsBadgeText: {
    color: '#FBBF24',
    fontSize: 10,
    fontWeight: '900',
  },
  rewardsSubtitle: {
    color: '#94A3B8',
    fontSize: 11,
    marginTop: 2,
    fontWeight: '500',
  },
  rewardsCtaBtn: {
    flexDirection: 'row',
    alignItems: 'center',
    backgroundColor: '#FBBF24',
    paddingHorizontal: 12,
    paddingVertical: 7,
    borderRadius: 20,
    gap: 4,
    marginLeft: 8,
  },
  rewardsCtaText: {
    color: '#080A0F',
    fontSize: 12,
    fontWeight: '800',
  },
  cwRemoveBtn: {
    position: 'absolute',
    top: 6,
    right: 6,
    width: 24,
    height: 24,
    borderRadius: 12,
    backgroundColor: 'rgba(0,0,0,0.72)',
    borderWidth: 1,
    borderColor: 'rgba(255,255,255,0.28)',
    alignItems: 'center',
    justifyContent: 'center',
    zIndex: 10,
  },
});
