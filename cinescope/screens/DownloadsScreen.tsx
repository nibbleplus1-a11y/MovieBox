import React, { useState, useEffect, useRef } from 'react';
import {
  View, Text, StyleSheet, FlatList, Image,
  TouchableOpacity, Alert, StatusBar, ScrollView,
  Platform, Linking, Animated,
} from 'react-native';
import { LinearGradient } from 'expo-linear-gradient';
import { useSafeAreaInsets } from 'react-native-safe-area-context';
import Ionicons from '@expo/vector-icons/Ionicons';
import * as FileSystem from 'expo-file-system/legacy';
import * as IntentLauncher from 'expo-intent-launcher';
import { useDownloads, DownloadTask, getPlayableLocalUri } from '../services/downloadService';
import { PlayerAdModal } from '../components/ads/PlayerAdModal';
import { resolvePoster } from '../services/api';

interface DownloadsScreenProps { navigation: any; }

function AnimatedProgressBar({ progress }: { progress: number }) {
  const shimmerAnim = useRef(new Animated.Value(0)).current;
  useEffect(() => {
    Animated.loop(
      Animated.timing(shimmerAnim, { toValue: 1, duration: 1400, useNativeDriver: true })
    ).start();
  }, []);
  const translateX = shimmerAnim.interpolate({ inputRange: [0, 1], outputRange: [-80, 220] });
  const pct = Math.max(0, Math.min(100, Math.round(progress * 100)));
  return (
    <View style={P.track}>
      <View style={[P.fill, { width: `${pct}%` as any }]}>
        <Animated.View style={[P.shimmer, { transform: [{ translateX }] }]} />
      </View>
    </View>
  );
}

export default function DownloadsScreen({ navigation }: DownloadsScreenProps) {
  const insets = useSafeAreaInsets();
  const { activeTasks, completedTasks, quota, grantQuota, pauseDownload, resumeDownload, cancelDownload, deleteDownload } = useDownloads();
  const [freeDisk, setFreeDisk] = useState<string>('');
  const [showRewardAd, setShowRewardAd] = useState<boolean>(false);
  const headerFade = useRef(new Animated.Value(0)).current;

  useEffect(() => { Animated.timing(headerFade, { toValue: 1, duration: 400, useNativeDriver: true }).start(); }, []);
  useEffect(() => {
    let isMounted = true;
    FileSystem.getFreeDiskStorageAsync().then((b) => { if (!isMounted) return; setFreeDisk(`${(b / 1073741824).toFixed(1)} GB free`); }).catch(() => {});
    return () => { isMounted = false; };
  }, [completedTasks.length]);

  const handlePlayOffline = async (task: DownloadTask) => {
    if (!task.localUri) { Alert.alert('File not ready', 'This download has not finished yet.'); return; }
    const playableUri = await getPlayableLocalUri(task);
    let resolvedSubtitleUri: string | undefined;
    if (task.subtitlePath) {
      try {
        const info = await FileSystem.getInfoAsync(task.subtitlePath);
        if (info.exists) {
          const content = await FileSystem.readAsStringAsync(task.subtitlePath);
          let vtt = content;
          if (!content.trimStart().startsWith('WEBVTT')) {
            vtt = 'WEBVTT\n\n' + content.replace(/\r\n/g, '\n').replace(/^\d+\s*$/gm, '').replace(/,/g, '.').trim();
          }
          resolvedSubtitleUri = `data:text/vtt;base64,${btoa(unescape(encodeURIComponent(vtt)))}`;
        }
      } catch { resolvedSubtitleUri = task.subtitlePath; }
    }
    navigation.navigate('Player', { title: task.episodeTitle ? `${task.title} - ${task.episodeTitle}` : task.title, streamUrl: playableUri, isOffline: true, poster: task.poster, subtitleUrl: resolvedSubtitleUri, subtitleLang: task.subtitleLang || 'English' });
  };

  const handleOpenExternal = async (task: DownloadTask) => {
    try {
      const uri = await getPlayableLocalUri(task);
      if (Platform.OS === 'android') {
        let cUri = uri;
        if (uri.startsWith('file://')) { try { cUri = await FileSystem.getContentUriAsync(uri); } catch { cUri = uri; } }
        await IntentLauncher.startActivityAsync('android.intent.action.VIEW', { data: cUri, type: 'video/mp4', flags: 1 });
      } else { await Linking.openURL(uri); }
    } catch (e: any) { Alert.alert('External Player', 'Could not open: ' + (e?.message || '')); }
  };

  const confirmDelete = (task: DownloadTask) => {
    Alert.alert('Delete Download?', `Remove "${task.title}" from your device?`, [
      { text: 'Cancel', style: 'cancel' },
      { text: 'Delete', style: 'destructive', onPress: () => deleteDownload(task.id) },
    ]);
  };

  const handleRewardAdComplete = () => { setShowRewardAd(false); grantQuota(3); Alert.alert('Unlocked! 🎉', 'You now have 3 more high-speed downloads!'); };

  const renderActiveItem = ({ item }: { item: DownloadTask }) => {
    const isPaused = item.status === 'paused';
    const pct = Math.round(item.progress * 100);
    return (
      <View style={S.activeCard}>
        <View style={S.activePosterWrap}>
          {item.poster ? <Image source={{ uri: resolvePoster(item.poster) }} style={S.activePoster} /> : <View style={[S.activePoster, S.posterPH]}><Ionicons name="film-outline" size={22} color="#38BDF8" /></View>}
          <LinearGradient colors={['transparent', 'rgba(0,0,0,0.75)']} style={S.pGrad} />
          <View style={S.pBadge}><Ionicons name="cloud-download-outline" size={9} color="#38BDF8" /><Text style={S.pBadgeTxt}>{pct}%</Text></View>
        </View>
        <View style={S.activeInfo}>
          <Text style={S.cardTitle} numberOfLines={1}>{item.title}</Text>
          {item.episodeTitle ? <Text style={S.cardSub} numberOfLines={1}>{item.episodeTitle}</Text> : null}
          <AnimatedProgressBar progress={item.progress} />
          <View style={S.metaRow}>
            <Text style={S.metaL}>{isPaused ? '⏸ Paused' : (item.fileSize || 'Downloading…')}</Text>
            <Text style={[S.metaR, isPaused && { color: '#F59E0B' }]}>{pct}%</Text>
          </View>
        </View>
        <View style={S.activeActions}>
          <TouchableOpacity style={[S.circBtn, isPaused ? S.cGreen : S.cAmber]} onPress={() => isPaused ? resumeDownload(item.id) : pauseDownload(item.id)} hitSlop={{ top: 10, bottom: 10, left: 10, right: 10 }}>
            <Ionicons name={isPaused ? 'play' : 'pause'} size={16} color="#FFF" />
          </TouchableOpacity>
          <TouchableOpacity style={[S.circBtn, S.cRed]} onPress={() => cancelDownload(item.id)} hitSlop={{ top: 10, bottom: 10, left: 10, right: 10 }}>
            <Ionicons name="close" size={16} color="#EF4444" />
          </TouchableOpacity>
        </View>
      </View>
    );
  };

  const renderCompletedItem = ({ item }: { item: DownloadTask }) => (
    <View style={S.completedCard}>
      <TouchableOpacity style={S.cPosterWrap} onPress={() => handlePlayOffline(item)} activeOpacity={0.85}>
        {item.poster ? <Image source={{ uri: resolvePoster(item.poster) }} style={S.cPoster} /> : <View style={[S.cPoster, S.posterPH]}><Ionicons name="film-outline" size={28} color="#38BDF8" /></View>}
        <View style={S.playOverlay}><View style={S.playCirc}><Ionicons name="play" size={16} color="#FFF" /></View></View>
      </TouchableOpacity>
      <View style={S.completedInfo}>
        <Text style={S.cardTitle} numberOfLines={1}>{item.title}</Text>
        {item.episodeTitle ? <Text style={S.cardSub} numberOfLines={1}>{item.episodeTitle}</Text> : null}
        <View style={S.badgeRow}>
          <View style={S.offlineBadge}><Ionicons name="checkmark-circle" size={11} color="#10B981" /><Text style={S.offlineBadgeTxt}>Available Offline</Text></View>
          {item.fileSize ? <Text style={S.sizeText}>{item.fileSize}</Text> : null}
        </View>
      </View>
      <View style={S.completedActions}>
        <TouchableOpacity onPress={() => handlePlayOffline(item)} activeOpacity={0.7}><Ionicons name="play-circle" size={36} color="#38BDF8" /></TouchableOpacity>
        <TouchableOpacity style={{ padding: 6 }} onPress={() => handleOpenExternal(item)}><Ionicons name="open-outline" size={19} color="#475569" /></TouchableOpacity>
        <TouchableOpacity style={{ padding: 6 }} onPress={() => confirmDelete(item)}><Ionicons name="trash-outline" size={19} color="#475569" /></TouchableOpacity>
      </View>
    </View>
  );

  const totalItems = activeTasks.length + completedTasks.length;

  return (
    <View style={[S.screen, { paddingTop: insets.top }]}>
      <StatusBar barStyle="light-content" />

      <Animated.View style={[S.header, { opacity: headerFade }]}>
        <View style={S.headerRow}>
          <View>
            <Text style={S.headerTitle}>Downloads</Text>
            <Text style={S.headerSub}>{freeDisk ? `💾 ${freeDisk}` : 'Watch offline, anytime'}</Text>
          </View>
          <TouchableOpacity style={S.quotaWrap} onPress={() => setShowRewardAd(true)} activeOpacity={0.82}>
            <LinearGradient colors={quota > 0 ? ['#92400E', '#78350F'] : ['#1A1F35', '#0F1225']} style={S.quotaGrad} start={{ x: 0, y: 0 }} end={{ x: 1, y: 1 }}>
              <Ionicons name="ticket-outline" size={14} color={quota > 0 ? '#FCD34D' : '#94A3B8'} />
              <Text style={[S.quotaTxt, quota > 0 && S.quotaTxtActive]}>{quota > 0 ? `${quota} Free Left` : '+ Earn 3 Free'}</Text>
            </LinearGradient>
          </TouchableOpacity>
        </View>
      </Animated.View>

      {totalItems === 0 ? (
        <ScrollView contentContainerStyle={S.emptyWrap}>
          <LinearGradient colors={['rgba(56,189,248,0.14)', 'rgba(56,189,248,0.03)']} style={S.emptyRing}>
            <Ionicons name="cloud-download-outline" size={56} color="#38BDF8" />
          </LinearGradient>
          <Text style={S.emptyTitle}>No Downloads Yet</Text>
          <Text style={S.emptyDesc}>Download movies and series to enjoy offline. Perfect for travel or spotty connections.</Text>
          <TouchableOpacity style={S.rewardNudge} onPress={() => setShowRewardAd(true)} activeOpacity={0.88}>
            <LinearGradient colors={['#92400E', '#78350F']} style={S.rewardGrad} start={{ x: 0, y: 0 }} end={{ x: 1, y: 1 }}>
              <Ionicons name="gift-outline" size={17} color="#FCD34D" />
              <Text style={S.rewardTxt}>Watch 1 ad → Earn 3 Free Downloads</Text>
            </LinearGradient>
          </TouchableOpacity>
          <TouchableOpacity style={S.browseBtn} onPress={() => navigation.navigate('Home')} activeOpacity={0.88}>
            <Ionicons name="compass-outline" size={18} color="#FFF" />
            <Text style={S.browseBtnTxt}>Explore Movies</Text>
          </TouchableOpacity>
        </ScrollView>
      ) : (
        <ScrollView style={S.body} showsVerticalScrollIndicator={false} contentContainerStyle={{ paddingBottom: insets.bottom + 24 }}>
          {quota === 0 && (
            <TouchableOpacity style={S.earnBanner} onPress={() => setShowRewardAd(true)} activeOpacity={0.88}>
              <LinearGradient colors={['#92400E', '#78350F']} style={S.earnGrad} start={{ x: 0, y: 0 }} end={{ x: 1, y: 1 }}>
                <Ionicons name="gift-outline" size={18} color="#FCD34D" />
                <View style={{ flex: 1 }}>
                  <Text style={S.earnTitle}>Unlock 3 High-Speed Downloads</Text>
                  <Text style={S.earnSub}>Watch 1 short ad to earn 3 ad-free downloads</Text>
                </View>
                <Ionicons name="chevron-forward" size={18} color="#FCD34D" />
              </LinearGradient>
            </TouchableOpacity>
          )}
          {activeTasks.length > 0 && (
            <View style={S.section}>
              <View style={S.secHead}><View style={S.secDot} /><Text style={S.secTitle}>Downloading ({activeTasks.length})</Text></View>
              <FlatList data={activeTasks} keyExtractor={(i) => i.id} renderItem={renderActiveItem} scrollEnabled={false} ItemSeparatorComponent={() => <View style={{ height: 10 }} />} />
            </View>
          )}
          {completedTasks.length > 0 && (
            <View style={S.section}>
              <View style={S.secHead}><View style={[S.secDot, { backgroundColor: '#10B981' }]} /><Text style={S.secTitle}>Available Offline ({completedTasks.length})</Text></View>
              <FlatList data={completedTasks} keyExtractor={(i) => i.id} renderItem={renderCompletedItem} scrollEnabled={false} ItemSeparatorComponent={() => <View style={{ height: 10 }} />} />
            </View>
          )}
        </ScrollView>
      )}

      {showRewardAd && (
        <PlayerAdModal visible={showRewardAd} mode="download" title="Unlock 3 High-Speed Downloads" onClose={() => setShowRewardAd(false)} onComplete={handleRewardAdComplete} />
      )}
    </View>
  );
}

const P = StyleSheet.create({
  track: { height: 4, backgroundColor: 'rgba(255,255,255,0.08)', borderRadius: 2, overflow: 'hidden', marginTop: 8 },
  fill: { height: '100%', backgroundColor: '#38BDF8', borderRadius: 2, overflow: 'hidden' },
  shimmer: { position: 'absolute', top: 0, bottom: 0, width: 50, backgroundColor: 'rgba(255,255,255,0.3)', borderRadius: 2 },
});

const S = StyleSheet.create({
  screen: { flex: 1, backgroundColor: '#090A10' },
  header: { paddingHorizontal: 18, paddingVertical: 14, borderBottomWidth: 1, borderBottomColor: 'rgba(255,255,255,0.05)' },
  headerRow: { flexDirection: 'row', alignItems: 'center', justifyContent: 'space-between' },
  headerTitle: { color: '#F8FAFC', fontSize: 24, fontWeight: '900', letterSpacing: -0.5 },
  headerSub: { color: '#475569', fontSize: 12, marginTop: 2, fontWeight: '500' },
  quotaWrap: { borderRadius: 20, overflow: 'hidden' },
  quotaGrad: { flexDirection: 'row', alignItems: 'center', gap: 6, paddingHorizontal: 14, paddingVertical: 8 },
  quotaTxt: { color: '#94A3B8', fontSize: 12, fontWeight: '700' },
  quotaTxtActive: { color: '#FCD34D' },
  body: { flex: 1, paddingHorizontal: 16 },
  earnBanner: { marginTop: 16, marginBottom: 4, borderRadius: 14, overflow: 'hidden' },
  earnGrad: { flexDirection: 'row', alignItems: 'center', gap: 12, padding: 14 },
  earnTitle: { color: '#FCD34D', fontSize: 13, fontWeight: '800' },
  earnSub: { color: 'rgba(252,211,77,0.65)', fontSize: 11, marginTop: 1 },
  section: { marginTop: 20 },
  secHead: { flexDirection: 'row', alignItems: 'center', gap: 8, marginBottom: 12 },
  secDot: { width: 8, height: 8, borderRadius: 4, backgroundColor: '#38BDF8' },
  secTitle: { color: '#CBD5E1', fontSize: 12, fontWeight: '800', letterSpacing: 0.6, textTransform: 'uppercase' },
  activeCard: { flexDirection: 'row', alignItems: 'center', backgroundColor: '#0E1120', borderRadius: 14, padding: 12, borderWidth: 1, borderColor: 'rgba(56,189,248,0.18)', gap: 12 },
  activePosterWrap: { position: 'relative', width: 56, height: 76, borderRadius: 10, overflow: 'hidden' },
  activePoster: { width: '100%', height: '100%', backgroundColor: '#1E293B' },
  pGrad: { position: 'absolute', left: 0, right: 0, bottom: 0, height: 36 },
  pBadge: { position: 'absolute', bottom: 4, left: 0, right: 0, flexDirection: 'row', alignItems: 'center', justifyContent: 'center', gap: 2 },
  pBadgeTxt: { color: '#38BDF8', fontSize: 9, fontWeight: '800' },
  activeInfo: { flex: 1 },
  metaRow: { flexDirection: 'row', justifyContent: 'space-between', marginTop: 4 },
  metaL: { color: '#475569', fontSize: 11 },
  metaR: { color: '#38BDF8', fontSize: 11, fontWeight: '800' },
  activeActions: { flexDirection: 'column', alignItems: 'center', gap: 6 },
  circBtn: { width: 32, height: 32, borderRadius: 16, alignItems: 'center', justifyContent: 'center' },
  cGreen: { backgroundColor: '#059669' },
  cAmber: { backgroundColor: '#B45309' },
  cRed: { backgroundColor: 'rgba(239,68,68,0.12)', borderWidth: 1, borderColor: 'rgba(239,68,68,0.35)' },
  completedCard: { flexDirection: 'row', alignItems: 'center', backgroundColor: '#0C0E1A', borderRadius: 14, padding: 10, borderWidth: 1, borderColor: 'rgba(255,255,255,0.05)', gap: 12 },
  cPosterWrap: { position: 'relative', width: 68, height: 92, borderRadius: 10, overflow: 'hidden' },
  cPoster: { width: '100%', height: '100%', backgroundColor: '#1E293B' },
  playOverlay: { position: 'absolute', top: 0, left: 0, right: 0, bottom: 0, backgroundColor: 'rgba(0,0,0,0.3)', alignItems: 'center', justifyContent: 'center' },
  playCirc: { width: 36, height: 36, borderRadius: 18, backgroundColor: 'rgba(0,0,0,0.6)', borderWidth: 1.5, borderColor: 'rgba(255,255,255,0.65)', alignItems: 'center', justifyContent: 'center' },
  completedInfo: { flex: 1 },
  badgeRow: { flexDirection: 'row', alignItems: 'center', gap: 8, marginTop: 8, flexWrap: 'wrap' },
  offlineBadge: { flexDirection: 'row', alignItems: 'center', gap: 4, backgroundColor: 'rgba(16,185,129,0.12)', paddingHorizontal: 8, paddingVertical: 3, borderRadius: 6, borderWidth: 1, borderColor: 'rgba(16,185,129,0.25)' },
  offlineBadgeTxt: { color: '#10B981', fontSize: 10, fontWeight: '700' },
  sizeText: { color: '#475569', fontSize: 11, fontWeight: '500' },
  completedActions: { flexDirection: 'column', alignItems: 'center', gap: 4 },
  posterPH: { alignItems: 'center', justifyContent: 'center' },
  cardTitle: { color: '#F1F5F9', fontSize: 14, fontWeight: '700' },
  cardSub: { color: '#64748B', fontSize: 12, marginTop: 2 },
  emptyWrap: { flex: 1, alignItems: 'center', justifyContent: 'center', paddingHorizontal: 36, paddingTop: 40 },
  emptyRing: { width: 120, height: 120, borderRadius: 60, alignItems: 'center', justifyContent: 'center', borderWidth: 1, borderColor: 'rgba(56,189,248,0.2)', marginBottom: 24 },
  emptyTitle: { color: '#F8FAFC', fontSize: 22, fontWeight: '900', marginBottom: 10, letterSpacing: -0.4 },
  emptyDesc: { color: '#475569', fontSize: 13, textAlign: 'center', lineHeight: 20, marginBottom: 28 },
  rewardNudge: { borderRadius: 14, overflow: 'hidden', marginBottom: 14, width: '100%' },
  rewardGrad: { flexDirection: 'row', alignItems: 'center', gap: 10, padding: 14 },
  rewardTxt: { color: '#FCD34D', fontSize: 13, fontWeight: '800' },
  browseBtn: { flexDirection: 'row', alignItems: 'center', gap: 8, backgroundColor: '#E50914', paddingHorizontal: 24, paddingVertical: 13, borderRadius: 28, shadowColor: '#E50914', shadowOffset: { width: 0, height: 4 }, shadowOpacity: 0.4, shadowRadius: 10, elevation: 8 },
  browseBtnTxt: { color: '#FFF', fontSize: 15, fontWeight: '800' },
});
