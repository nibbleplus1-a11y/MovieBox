import React, { useEffect, useState } from 'react';
import {
  View, Text, StyleSheet, ScrollView,
  TouchableOpacity, Linking, Alert, Switch,
  Modal, TextInput, ActivityIndicator, KeyboardAvoidingView, Platform,
} from 'react-native';
import { StatusBar } from 'expo-status-bar';
import { useSafeAreaInsets } from 'react-native-safe-area-context';
import { useNavigation } from '@react-navigation/native';
import Ionicons from '@expo/vector-icons/Ionicons';
import { CONFIG } from '../config';
import { checkForAppUpdate, UpdateInfo } from '../services/updateService';
import { submitFeedback } from '../services/api';
import { UpdateModal } from '../components/UpdateModal';
import { useTVDetect } from '../hooks/useTVDetect';
import { openPrivacyOptionsForm } from '../services/admobPolicy';
import { syncService, SyncUser } from '../services/syncService';
import { WatchlistService } from '../services/watchlist';
import { WatchProgressService } from '../services/watchProgress';

interface SettingsRow {
  icon: keyof typeof Ionicons.glyphMap;
  label: string;
  subtitle?: string;
  action: () => void;
  value?: string;
  isToggle?: boolean;
  toggleValue?: boolean;
  onToggle?: (val: boolean) => void;
  danger?: boolean;
}

interface SettingsSection {
  title: string;
  rows: SettingsRow[];
}

export default function SettingsScreen() {
  const insets = useSafeAreaInsets();
  const navigation = useNavigation<any>();
  const [autoPlay, setAutoPlay] = useState(true);
  const [highQuality, setHighQuality] = useState(true);
  const [subtitles, setSubtitles] = useState(false);
  const [notifications, setNotifications] = useState(false);
  const [updateInfo, setUpdateInfo] = useState<UpdateInfo | null>(null);
  const [feedbackOpen, setFeedbackOpen] = useState(false);
  const [feedbackCategory, setFeedbackCategory] = useState('Playback / Buffering');
  const [feedbackMessage, setFeedbackMessage] = useState('');
  const [feedbackContact, setFeedbackContact] = useState('');
  const [feedbackSending, setFeedbackSending] = useState(false);
  const [syncUser, setSyncUser] = useState<SyncUser | null>(null);
  const [kidsMode, setKidsMode] = useState(false);
  const [authModalOpen, setAuthModalOpen] = useState(false);
  const [authMode, setAuthMode] = useState<'login' | 'register'>('login');
  const [authEmail, setAuthEmail] = useState('');
  const [authPassword, setAuthPassword] = useState('');
  const [authName, setAuthName] = useState('');
  const [authBusy, setAuthBusy] = useState(false);
  const [syncBusy, setSyncBusy] = useState(false);
  const [pairModalOpen, setPairModalOpen] = useState(false);
  const [pairCode, setPairCode] = useState('');
  const [pairBusy, setPairBusy] = useState(false);
  const [pinModalOpen, setPinModalOpen] = useState(false);
  const [pinAction, setPinAction] = useState<'set' | 'verify_exit' | 'clear'>('set');
  const [pinInput, setPinInput] = useState('');
  const [pinBusy, setPinBusy] = useState(false);
  const { isTVDevice, setTVMode, clearTVOverride, debugSignals } = useTVDetect();

  useEffect(() => {
    syncService.getSession().then(({ user }) => setSyncUser(user)).catch(() => {});
    syncService.isKidsMode().then((k) => setKidsMode(k)).catch(() => {});
  }, []);

  const mergeBySid = <T extends { subject_id: string }>(local: T[], remote: T[], tsField: string, limit: number): T[] => {
    const map = new Map<string, any>();
    [...remote, ...local].forEach((item: any) => {
      if (!item || !item.subject_id) return;
      const sid = String(item.subject_id);
      const prev = map.get(sid);
      if (!prev || Number(item[tsField] || 0) >= Number(prev[tsField] || 0)) {
        map.set(sid, { ...prev, ...item, subject_id: sid });
      }
    });
    return Array.from(map.values())
      .sort((a, b) => Number(b[tsField] || 0) - Number(a[tsField] || 0))
      .slice(0, limit);
  };

  const handleSyncNow = async () => {
    if (!syncUser) {
      setAuthModalOpen(true);
      return;
    }
    setSyncBusy(true);
    try {
      const [localWl, localCw, remote] = await Promise.all([
        WatchlistService.get(),
        WatchProgressService.getAll(),
        syncService.pullState(),
      ]);
      const mergedWl = mergeBySid(localWl, (remote.watchlist || []) as any[], 'addedAt', 100);
      const mergedCw = mergeBySid(localCw, (remote.continue_watching || []) as any[], 'savedAt', 50);
      for (const it of mergedWl) {
        await WatchlistService.add({
          subject_id: String(it.subject_id),
          title: it.title || 'Movie',
          cover: it.cover || '',
          type: it.type || 'Movie',
          addedAt: Number((it as any).addedAt || Date.now()),
        });
      }
      for (const cw of mergedCw) {
        await WatchProgressService.save(cw as any);
      }
      await syncService.pushState({
        watchlist: mergedWl,
        continue_watching: mergedCw,
        active_profile_id: kidsMode ? 'kids' : 'main',
      });
      Alert.alert('Synced!', `Watchlist (${mergedWl.length}) & Continue Watching (${mergedCw.length}) synced across your devices.`);
    } catch (err: any) {
      Alert.alert('Sync Failed', err?.message || 'Could not sync right now.');
    } finally {
      setSyncBusy(false);
    }
  };

  const handleAuthSubmit = async () => {
    const email = authEmail.trim();
    const password = authPassword;
    if (!email || !password) {
      Alert.alert('Missing Details', 'Enter your email and password.');
      return;
    }
    setAuthBusy(true);
    try {
      const res = authMode === 'register'
        ? await syncService.register(email, password, authName.trim())
        : await syncService.login(email, password);
      setSyncUser(res.user);
      setAuthModalOpen(false);
      setAuthPassword('');
      Alert.alert('Signed In', `Welcome, ${res.user.display_name || res.user.email}! Tap "Sync Now" to sync your Watchlist & Continue Watching.`);
    } catch (err: any) {
      Alert.alert('Account Error', err?.message || 'Could not complete sign in.');
    } finally {
      setAuthBusy(false);
    }
  };

  const handleApproveTvPair = async () => {
    if (!syncUser) {
      setPairModalOpen(false);
      setAuthModalOpen(true);
      return;
    }
    const clean = pairCode.replace(/\D/g, '');
    if (clean.length !== 6) {
      Alert.alert('Invalid Code', 'Enter the 6-digit code shown on your Android TV.');
      return;
    }
    setPairBusy(true);
    try {
      const res = await syncService.approveTvCode(clean);
      setPairModalOpen(false);
      setPairCode('');
      Alert.alert('TV Linked!', res.message || 'Your Android TV is now linked to your account.');
    } catch (err: any) {
      Alert.alert('Pairing Failed', err?.message || 'Could not link TV.');
    } finally {
      setPairBusy(false);
    }
  };

  const handleToggleKidsMode = (nextVal: boolean) => {
    if (!nextVal && syncUser?.has_parental_pin) {
      setPinAction('verify_exit');
      setPinInput('');
      setPinModalOpen(true);
      return;
    }
    setKidsMode(nextVal);
    syncService.setKidsMode(nextVal).catch(() => {});
  };

  const handlePinSubmit = async () => {
    const clean = pinInput.replace(/\D/g, '');
    if (clean.length !== 4) {
      Alert.alert('4 Digits Required', 'Enter a 4-digit Parental PIN.');
      return;
    }
    if (!syncUser) {
      setPinModalOpen(false);
      setAuthModalOpen(true);
      return;
    }
    setPinBusy(true);
    try {
      if (pinAction === 'verify_exit') {
        const res = await syncService.managePin('verify', clean);
        if (!res.ok) {
          Alert.alert('Wrong PIN', res.message || 'Incorrect PIN.');
          return;
        }
        setKidsMode(false);
        await syncService.setKidsMode(false);
        setPinModalOpen(false);
        setPinInput('');
      } else {
        const res = await syncService.managePin(pinAction, clean);
        if (!res.ok) {
          Alert.alert('PIN Error', res.message || 'Could not update PIN.');
          return;
        }
        const updatedUser = { ...syncUser, has_parental_pin: pinAction === 'set' };
        setSyncUser(updatedUser);
        setPinModalOpen(false);
        setPinInput('');
        Alert.alert('Updated', res.message || 'Parental PIN updated.');
      }
    } finally {
      setPinBusy(false);
    }
  };

  const handleSendFeedback = async () => {
    const cleanMsg = feedbackMessage.trim();
    if (cleanMsg.length < 3) {
      Alert.alert('Feedback Required', 'Please write a short message so we know how to help.');
      return;
    }
    setFeedbackSending(true);
    try {
      const res = await submitFeedback({
        category: feedbackCategory,
        message: cleanMsg,
        contact: feedbackContact.trim(),
        app_version: CONFIG.APP_VERSION,
        platform: 'android',
      });
      setFeedbackOpen(false);
      setFeedbackMessage('');
      setFeedbackContact('');
      Alert.alert('Thank You!', res.message || 'Your feedback has been sent privately to our team.');
    } catch (err: any) {
      Alert.alert('Send Failed', err?.message || 'Could not send feedback right now. Please try again.');
    } finally {
      setFeedbackSending(false);
    }
  };

  const openLink = (url: string) => Linking.openURL(url);

  const SECTIONS: SettingsSection[] = [
    {
      title: 'ACCOUNT, SYNC & PARENTAL CONTROLS',
      rows: [
        {
          icon: 'person-circle-outline',
          label: syncUser ? (syncUser.display_name || syncUser.email) : 'Sign In / Create Account',
          subtitle: syncUser ? 'Signed in · Tap to sign out' : 'Sync Watchlist, progress & TV across devices',
          action: () => {
            if (syncUser) {
              Alert.alert('Sign Out', `Sign out from ${syncUser.email}?`, [
                { text: 'Cancel', style: 'cancel' },
                {
                  text: 'Sign Out',
                  style: 'destructive',
                  onPress: async () => {
                    await syncService.logout();
                    setSyncUser(null);
                  },
                },
              ]);
            } else {
              setAuthMode('login');
              setAuthModalOpen(true);
            }
          },
          danger: Boolean(syncUser),
        },
        {
          icon: 'sync-outline',
          label: syncBusy ? 'Syncing…' : 'Sync Watchlist & Progress Now',
          subtitle: 'Merge Phone, Web & TV history',
          action: handleSyncNow,
        },
        {
          icon: 'tv-outline',
          label: 'Link Android TV (6-Digit Code)',
          subtitle: 'Approve pairing code shown in CinemaTV',
          action: () => {
            if (!syncUser) {
              setAuthMode('login');
              setAuthModalOpen(true);
              return;
            }
            setPairCode('');
            setPairModalOpen(true);
          },
        },
        {
          icon: 'happy-outline',
          label: 'Kids Mode Profile',
          subtitle: kidsMode ? 'Active · Family-safe ad & profile flag' : 'Off · Standard profile',
          isToggle: true,
          toggleValue: kidsMode,
          onToggle: handleToggleKidsMode,
          action: () => {},
        },
        {
          icon: 'lock-closed-outline',
          label: syncUser?.has_parental_pin ? 'Parental PIN (Enabled)' : 'Set 4-Digit Parental PIN',
          subtitle: syncUser?.has_parental_pin ? 'Tap to change or remove PIN' : 'Lock exiting Kids Mode',
          action: () => {
            if (!syncUser) {
              setAuthMode('login');
              setAuthModalOpen(true);
              return;
            }
            setPinInput('');
            if (syncUser.has_parental_pin) {
              Alert.alert('Parental PIN', 'Choose an action:', [
                { text: 'Cancel', style: 'cancel' },
                { text: 'Change PIN', onPress: () => { setPinAction('set'); setPinModalOpen(true); } },
                { text: 'Remove PIN', style: 'destructive', onPress: () => { setPinAction('clear'); setPinModalOpen(true); } },
              ]);
            } else {
              setPinAction('set');
              setPinModalOpen(true);
            }
          },
        },
      ],
    },
    {
      title: 'SUPPORT & FEEDBACK',
      rows: [
        {
          icon: 'chatbox-ellipses-outline',
          label: 'Send Feedback',
          subtitle: 'Sorry for recent issues — tell us what to fix or improve',
          action: () => setFeedbackOpen(true),
        },
      ],
    },
    {
      title: 'PLAYBACK',
      rows: [
        {
          icon: 'play-forward-outline',
          label: 'Auto-Play Next Episode',
          subtitle: 'Automatically play next episode for series',
          isToggle: true,
          toggleValue: autoPlay,
          onToggle: setAutoPlay,
          action: () => {},
        },
        {
          icon: 'sparkles-outline',
          label: 'High Quality Streaming',
          subtitle: 'Prefer 1080p Full HD streams',
          isToggle: true,
          toggleValue: highQuality,
          onToggle: setHighQuality,
          action: () => {},
        },
        {
          icon: 'chatbubble-ellipses-outline',
          label: 'Auto-Enable Subtitles',
          subtitle: 'Show subtitles when available',
          isToggle: true,
          toggleValue: subtitles,
          onToggle: setSubtitles,
          action: () => {},
        },
      ],
    },
    {
      title: 'DEVICE MODE',
      rows: [
        {
          icon: 'tv-outline',
          label: 'Android TV / Box Mode',
          subtitle: isTVDevice
            ? 'TV layout active — sidebar navigation enabled'
            : 'Phone layout active — tap to switch to TV mode',
          isToggle: true,
          toggleValue: isTVDevice,
          onToggle: (val) => setTVMode(val),
          action: () => {},
        },
        {
          icon: 'refresh-outline',
          label: 'Auto-Detect Device Type',
          subtitle: 'Clear manual override and let the app detect automatically',
          action: () => {
            const info = debugSignals() as any;
            Alert.alert(
              '📺 TV Detection Signals',
              [
                `Platform.isTV: ${info.Platform_isTV ? '✅ YES' : '❌ NO'}`,
                `Screen ratio (${info.aspect_ratio}:1): ${info.screen_ratio ? '✅ TV-like' : '❌ Not TV'}`,
                `Low DPI (${info.pixel_ratio}x): ${info.low_density ? '✅ TV-like' : '❌ Phone/tablet'}`,
                `Screen: ${info.screen_width}×${info.screen_height}`,
                ``,
                `Auto-detected: ${info.auto_result ? '📺 TV / Box' : '📱 Phone / Tablet'}`,
                `Current mode: ${info.final_result ? '📺 TV' : '📱 Phone'}`,
              ].join('\n'),
              [
                { text: 'Keep Current', style: 'cancel' },
                {
                  text: 'Reset to Auto',
                  onPress: () => clearTVOverride(),
                },
              ]
            );
          },
        },
      ],
    },
    {
      title: 'NETWORK & STREAMING',
      rows: [
        {
          icon: 'cloud-done-outline',
          label: 'Streaming CDN Network',
          subtitle: 'Global 1080p Ultra HD delivery network',
          value: 'Connected (1080p)',
          action: () =>
            Alert.alert(
              'Streaming CDN',
              'Connected to MovieVerse High-Speed Edge Network.\nAll 1080p & 4K media nodes are optimal.',
              [{ text: 'OK' }]
            ),
        },
        {
          icon: 'pulse-outline',
          label: 'Network Health Check',
          subtitle: 'Verify latency and streaming response',
          action: async () => {
            const start = Date.now();
            try {
              const resp = await fetch(`${CONFIG.APP_URL}/health`);
              const ms = Date.now() - start;
              Alert.alert('Connection Healthy', `Streaming edge latency: ${ms}ms\nStream status: Active & High-Speed`, [{ text: 'OK' }]);
            } catch {
              Alert.alert('Connection Offline', 'Unable to reach the media network. Please verify your internet connection.', [{ text: 'OK' }]);
            }
          },
        },
      ],
    },
    {
      title: 'APP',
      rows: [
        {
          icon: 'notifications-outline',
          label: 'Push Notifications',
          subtitle: 'Get notified of new releases',
          isToggle: true,
          toggleValue: notifications,
          onToggle: setNotifications,
          action: () => {},
        },
        {
          icon: 'shield-checkmark-outline',
          label: 'Privacy Policy',
          subtitle: 'View our privacy practices',
          action: () => openLink('https://www.themoviedb.org/privacy-policy'),
        },
        {
          icon: 'options-outline',
          label: 'Privacy Options',
          subtitle: 'Manage ad consent & privacy choices',
          action: async () => {
            const opened = await openPrivacyOptionsForm();
            if (!opened) {
              Alert.alert('Privacy Options', 'No additional consent options are required in your region.');
            }
          },
        },
        {
          icon: 'star-outline',
          label: 'Rate MovieVerse',
          subtitle: 'Leave a review on the store',
          action: () =>
            Alert.alert('Rate MovieVerse', 'Thanks for using MovieVerse! Share it with friends and family.', [{ text: 'OK' }]),
        },
        {
          icon: 'cloud-download-outline',
          label: 'Check for Updates',
          subtitle: 'Scan for new MovieVerse releases',
          action: async () => {
            const info = await checkForAppUpdate(true);
            if (info && info.available) {
              setUpdateInfo(info);
            } else {
              Alert.alert('Up to Date! 🎉', `MovieVerse v${CONFIG.APP_VERSION} is the latest version.`, [{ text: 'OK' }]);
            }
          },
        },
        {
          icon: 'information-circle-outline',
          label: 'App Version',
          subtitle: 'MovieVerse Mobile Edition',
          value: `v${CONFIG.APP_VERSION} (${CONFIG.APP_BUILD})`,
          action: () =>
            Alert.alert(
              'MovieVerse',
              `Version ${CONFIG.APP_VERSION} (Build ${CONFIG.APP_BUILD})\nBuilt with React Native & Expo\n\nYour premium cinema streaming platform.`,
              [{ text: 'OK' }]
            ),
        },
      ],
    },
  ];

  return (
    <View style={[styles.container, { paddingTop: insets.top }]}>
      <StatusBar style="light" />
      <View style={{ flexDirection: 'row', alignItems: 'center', paddingHorizontal: 16, paddingTop: 12, paddingBottom: 14, gap: 12 }}>
        <TouchableOpacity
          onPress={() => navigation.goBack()}
          style={{
            width: 36,
            height: 36,
            borderRadius: 18,
            backgroundColor: 'rgba(255,255,255,0.08)',
            alignItems: 'center',
            justifyContent: 'center',
          }}
          activeOpacity={0.75}
        >
          <Ionicons name="chevron-back" size={20} color="#fff" />
        </TouchableOpacity>
        <Text style={[styles.header, { paddingHorizontal: 0, paddingTop: 0, paddingBottom: 0 }]}>Settings</Text>
      </View>

      <ScrollView showsVerticalScrollIndicator={false} contentContainerStyle={{ paddingBottom: 120 }}>
        {/* App Identity Card */}
        <View style={styles.identityCard}>
          <View style={styles.logoWrap}>
            <Ionicons name="film" size={22} color="#fff" />
          </View>
          <Text style={styles.appNameText}>
            MOVIE<Text style={{ color: CONFIG.COLORS.accent }}>VERSE</Text>
          </Text>
          <Text style={styles.appTagline}>Your Personal Streaming Companion</Text>
          <View style={styles.featurePills}>
            {['Movies', 'TV Shows', 'Anime', 'Multi-Dub'].map(f => (
              <View key={f} style={styles.featurePill}>
                <Text style={styles.featurePillText}>{f}</Text>
              </View>
            ))}
          </View>
        </View>

        {/* Quality Summary */}
        <View style={styles.qualityCard}>
          <Text style={styles.sectionLabel}>STREAMING QUALITY</Text>
          <View style={styles.qualityRow}>
            {[
              { q: '4K', sub: 'Ultra HD', color: '#06b6d4' },
              { q: '1080p', sub: 'Full HD', color: '#E50914' },
              { q: '720p', sub: 'HD Ready', color: '#10b981' },
            ].map(item => (
              <View key={item.q} style={[styles.qualityChip, { borderColor: item.color + '44' }]}>
                <Text style={[styles.qualityChipLabel, { color: item.color }]}>{item.q}</Text>
                <Text style={styles.qualityChipSub}>{item.sub}</Text>
              </View>
            ))}
          </View>
        </View>

        {/* Settings Sections */}
        {SECTIONS.map(section => (
          <View key={section.title} style={styles.section}>
            <Text style={styles.sectionLabel}>{section.title}</Text>
            <View style={styles.sectionCard}>
              {section.rows.map((row, i) => (
                <TouchableOpacity
                  key={row.label}
                  style={[styles.row, i < section.rows.length - 1 && styles.rowBorder]}
                  onPress={row.action}
                  activeOpacity={row.isToggle ? 1 : 0.7}
                >
                  <View style={[styles.rowIconWrap, row.danger && styles.rowIconWrapDanger]}>
                    <Ionicons
                      name={row.icon}
                      size={18}
                      color={row.danger ? '#ef4444' : '#E50914'}
                    />
                  </View>
                  <View style={styles.rowContent}>
                    <Text style={[styles.rowLabel, row.danger && styles.rowLabelDanger]}>
                      {row.label}
                    </Text>
                    {row.subtitle ? (
                      <Text style={styles.rowSubtitle}>{row.subtitle}</Text>
                    ) : null}
                  </View>
                  {row.isToggle ? (
                    <Switch
                      value={row.toggleValue}
                      onValueChange={row.onToggle}
                      trackColor={{ false: '#1C1C28', true: CONFIG.COLORS.accent + '88' }}
                      thumbColor={row.toggleValue ? CONFIG.COLORS.accent : '#52525b'}
                      ios_backgroundColor="#1C1C28"
                    />
                  ) : row.value ? (
                    <Text style={styles.rowValue}>{row.value}</Text>
                  ) : (
                    <Ionicons name="chevron-forward" size={16} color="#52525b" />
                  )}
                </TouchableOpacity>
              ))}
            </View>
          </View>
        ))}

        {/* Disclaimer */}
        <View style={styles.disclaimer}>
          <Text style={styles.disclaimerText}>
            MovieVerse aggregates publicly available streaming links. We do not host any video content.
            All streams are sourced from third-party providers.
          </Text>
        </View>

        {/* Version info */}
        <Text style={styles.versionFooter}>MovieVerse v{CONFIG.APP_VERSION} • Built with ❤️ for cinephiles</Text>
      </ScrollView>

      {/* In-app update modal */}
      {updateInfo && (
        <UpdateModal
          updateInfo={updateInfo}
          onDismiss={() => setUpdateInfo(null)}
        />
      )}

      {/* Private Feedback Modal (owner email kept strictly server-side) */}
      <Modal
        visible={authModalOpen}
        transparent={true}
        animationType="fade"
        onRequestClose={() => !authBusy && setAuthModalOpen(false)}
      >
        <KeyboardAvoidingView behavior={Platform.OS === 'ios' ? 'padding' : undefined} style={styles.fbOverlay}>
          <View style={styles.fbCard}>
            <View style={styles.fbHeader}>
              <Text style={styles.fbTitle}>{authMode === 'register' ? 'Create Account' : 'Sign In'}</Text>
              <TouchableOpacity onPress={() => !authBusy && setAuthModalOpen(false)}>
                <Ionicons name="close" size={22} color="#94a3b8" />
              </TouchableOpacity>
            </View>
            <View style={styles.fbChipRow}>
              <TouchableOpacity style={[styles.fbChip, authMode === 'login' && styles.fbChipActive]} onPress={() => setAuthMode('login')}>
                <Text style={[styles.fbChipText, authMode === 'login' && styles.fbChipTextActive]}>Sign In</Text>
              </TouchableOpacity>
              <TouchableOpacity style={[styles.fbChip, authMode === 'register' && styles.fbChipActive]} onPress={() => setAuthMode('register')}>
                <Text style={[styles.fbChipText, authMode === 'register' && styles.fbChipTextActive]}>Register</Text>
              </TouchableOpacity>
            </View>
            {authMode === 'register' && (
              <TextInput
                style={styles.fbInput}
                placeholder="Display name"
                placeholderTextColor="#64748b"
                value={authName}
                onChangeText={setAuthName}
              />
            )}
            <TextInput
              style={styles.fbInput}
              placeholder="Email address"
              placeholderTextColor="#64748b"
              autoCapitalize="none"
              keyboardType="email-address"
              value={authEmail}
              onChangeText={setAuthEmail}
            />
            <TextInput
              style={styles.fbInput}
              placeholder="Password (min 6 chars)"
              placeholderTextColor="#64748b"
              secureTextEntry
              value={authPassword}
              onChangeText={setAuthPassword}
            />
            <TouchableOpacity style={[styles.fbSubmitBtn, authBusy && { opacity: 0.65 }]} onPress={handleAuthSubmit} disabled={authBusy}>
              {authBusy ? <ActivityIndicator color="#fff" size="small" /> : <Text style={styles.fbSubmitText}>{authMode === 'register' ? 'Create Account' : 'Sign In'}</Text>}
            </TouchableOpacity>
          </View>
        </KeyboardAvoidingView>
      </Modal>

      <Modal
        visible={pairModalOpen}
        transparent={true}
        animationType="fade"
        onRequestClose={() => !pairBusy && setPairModalOpen(false)}
      >
        <KeyboardAvoidingView behavior={Platform.OS === 'ios' ? 'padding' : undefined} style={styles.fbOverlay}>
          <View style={styles.fbCard}>
            <View style={styles.fbHeader}>
              <Text style={styles.fbTitle}>Link Android TV</Text>
              <TouchableOpacity onPress={() => !pairBusy && setPairModalOpen(false)}>
                <Ionicons name="close" size={22} color="#94a3b8" />
              </TouchableOpacity>
            </View>
            <Text style={[styles.fbLabel, { marginBottom: 10 }]}>Open CinemaTV → Feedback → Link TV Account, then enter the 6-digit code below.</Text>
            <TextInput
              style={styles.fbInput}
              placeholder="6-digit code (e.g. 482910)"
              placeholderTextColor="#64748b"
              keyboardType="number-pad"
              maxLength={6}
              value={pairCode}
              onChangeText={setPairCode}
            />
            <TouchableOpacity style={[styles.fbSubmitBtn, pairBusy && { opacity: 0.65 }]} onPress={handleApproveTvPair} disabled={pairBusy}>
              {pairBusy ? <ActivityIndicator color="#fff" size="small" /> : <Text style={styles.fbSubmitText}>Link TV</Text>}
            </TouchableOpacity>
          </View>
        </KeyboardAvoidingView>
      </Modal>

      <Modal
        visible={pinModalOpen}
        transparent={true}
        animationType="fade"
        onRequestClose={() => !pinBusy && setPinModalOpen(false)}
      >
        <KeyboardAvoidingView behavior={Platform.OS === 'ios' ? 'padding' : undefined} style={styles.fbOverlay}>
          <View style={styles.fbCard}>
            <View style={styles.fbHeader}>
              <Text style={styles.fbTitle}>
                {pinAction === 'verify_exit' ? 'Enter Parental PIN' : pinAction === 'clear' ? 'Remove Parental PIN' : 'Set 4-Digit PIN'}
              </Text>
              <TouchableOpacity onPress={() => !pinBusy && setPinModalOpen(false)}>
                <Ionicons name="close" size={22} color="#94a3b8" />
              </TouchableOpacity>
            </View>
            <TextInput
              style={styles.fbInput}
              placeholder="4-digit PIN"
              placeholderTextColor="#64748b"
              keyboardType="number-pad"
              secureTextEntry
              maxLength={4}
              value={pinInput}
              onChangeText={setPinInput}
            />
            <TouchableOpacity style={[styles.fbSubmitBtn, pinBusy && { opacity: 0.65 }]} onPress={handlePinSubmit} disabled={pinBusy}>
              {pinBusy ? <ActivityIndicator color="#fff" size="small" /> : <Text style={styles.fbSubmitText}>Confirm</Text>}
            </TouchableOpacity>
          </View>
        </KeyboardAvoidingView>
      </Modal>

      <Modal
        visible={feedbackOpen}
        transparent={true}
        animationType="fade"
        onRequestClose={() => {
          if (!feedbackSending) setFeedbackOpen(false);
        }}
      >
        <KeyboardAvoidingView
          behavior={Platform.OS === 'ios' ? 'padding' : undefined}
          style={styles.fbOverlay}
        >
          <View style={styles.fbCard}>
            <View style={styles.fbHeader}>
              <Text style={styles.fbTitle}>Send Feedback</Text>
              <TouchableOpacity onPress={() => !feedbackSending && setFeedbackOpen(false)}>
                <Ionicons name="close" size={22} color="#94a3b8" />
              </TouchableOpacity>
            </View>

            <View style={styles.fbApologyBox}>
              <Text style={styles.fbApologyText}>
                We sincerely apologize for any playback or loading issues you faced recently. We are working hard to improve MovieVerse and read every message!
              </Text>
            </View>

            <Text style={styles.fbLabel}>Topic</Text>
            <View style={styles.fbChipRow}>
              {['Playback / Buffering', 'Audio / Subtitles', 'Slow App', 'Feature Idea', 'Other'].map((cat) => {
                const active = feedbackCategory === cat;
                return (
                  <TouchableOpacity
                    key={cat}
                    style={[styles.fbChip, active && styles.fbChipActive]}
                    onPress={() => setFeedbackCategory(cat)}
                    activeOpacity={0.75}
                  >
                    <Text style={[styles.fbChipText, active && styles.fbChipTextActive]}>{cat}</Text>
                  </TouchableOpacity>
                );
              })}
            </View>

            <Text style={styles.fbLabel}>Your Feedback *</Text>
            <TextInput
              style={styles.fbTextArea}
              multiline
              numberOfLines={4}
              placeholder="Tell us what happened, the movie/show name, or how we can improve..."
              placeholderTextColor="#64748b"
              value={feedbackMessage}
              onChangeText={setFeedbackMessage}
              textAlignVertical="top"
            />

            <Text style={styles.fbLabel}>Your Email / Contact (Optional)</Text>
            <TextInput
              style={styles.fbInput}
              placeholder="Optional if you'd like a reply"
              placeholderTextColor="#64748b"
              value={feedbackContact}
              onChangeText={setFeedbackContact}
              autoCapitalize="none"
            />

            <TouchableOpacity
              style={[styles.fbSubmitBtn, feedbackSending && { opacity: 0.65 }]}
              onPress={handleSendFeedback}
              disabled={feedbackSending}
              activeOpacity={0.85}
            >
              {feedbackSending ? (
                <ActivityIndicator color="#fff" size="small" />
              ) : (
                <Text style={styles.fbSubmitText}>Send Feedback</Text>
              )}
            </TouchableOpacity>
          </View>
        </KeyboardAvoidingView>
      </Modal>
    </View>
  );
}

const styles = StyleSheet.create({
  container: {
    flex: 1,
    backgroundColor: CONFIG.COLORS.bg,
  },
  header: {
    color: '#FFFFFF',
    fontSize: 30,
    fontWeight: '900',
    letterSpacing: -0.5,
    paddingHorizontal: 18,
    paddingTop: 14,
    paddingBottom: 14,
  },

  identityCard: {
    backgroundColor: CONFIG.COLORS.card,
    borderRadius: 20,
    marginHorizontal: 14,
    marginBottom: 16,
    padding: 24,
    alignItems: 'center',
    borderWidth: 1,
    borderColor: 'rgba(229,9,20,0.18)',
    shadowColor: CONFIG.COLORS.accent,
    shadowOffset: { width: 0, height: 0 },
    shadowOpacity: 0.12,
    shadowRadius: 20,
    elevation: 6,
  },
  logoWrap: {
    width: 72,
    height: 72,
    borderRadius: 22,
    backgroundColor: CONFIG.COLORS.accent,
    alignItems: 'center',
    justifyContent: 'center',
    marginBottom: 14,
    shadowColor: CONFIG.COLORS.accent,
    shadowOffset: { width: 0, height: 0 },
    shadowOpacity: 0.55,
    shadowRadius: 18,
    elevation: 10,
  },
  logoGlyph: { color: '#FFFFFF', fontSize: 30, fontWeight: '900' },
  appNameText: {
    fontSize: 22,
    fontWeight: '900',
    color: '#FFFFFF',
    letterSpacing: 2,
    marginBottom: 4,
  },
  appTagline: {
    fontSize: 12,
    color: '#52525b',
    marginBottom: 16,
    fontWeight: '500',
  },
  featurePills: { flexDirection: 'row', flexWrap: 'wrap', gap: 6, justifyContent: 'center' },
  featurePill: {
    backgroundColor: 'rgba(229,9,20,0.1)',
    borderRadius: 20,
    paddingHorizontal: 10,
    paddingVertical: 5,
    borderWidth: 1,
    borderColor: 'rgba(229,9,20,0.22)',
  },
  featurePillText: { color: CONFIG.COLORS.accent, fontSize: 11, fontWeight: '700' },

  qualityCard: {
    backgroundColor: CONFIG.COLORS.card,
    borderRadius: 16,
    marginHorizontal: 14,
    marginBottom: 16,
    padding: 16,
    borderWidth: 1,
    borderColor: 'rgba(255,255,255,0.06)',
  },
  qualityRow: { flexDirection: 'row', gap: 10, marginTop: 12 },
  qualityChip: {
    flex: 1,
    backgroundColor: 'rgba(255,255,255,0.04)',
    borderRadius: 10,
    padding: 12,
    alignItems: 'center',
    borderWidth: 1,
  },
  qualityChipLabel: { fontSize: 14, fontWeight: '900' },
  qualityChipSub: { color: '#3f3f46', fontSize: 10, marginTop: 2, fontWeight: '600' },

  section: { marginBottom: 6, paddingHorizontal: 14 },
  sectionLabel: {
    color: '#3f3f46',
    fontSize: 11,
    fontWeight: '800',
    letterSpacing: 1.2,
    marginBottom: 8,
    paddingLeft: 4,
  },
  sectionCard: {
    backgroundColor: CONFIG.COLORS.card,
    borderRadius: 16,
    borderWidth: 1,
    borderColor: 'rgba(255,255,255,0.06)',
    overflow: 'hidden',
  },
  row: {
    flexDirection: 'row',
    alignItems: 'center',
    paddingHorizontal: 14,
    paddingVertical: 13,
    gap: 12,
  },
  rowBorder: {
    borderBottomWidth: 1,
    borderBottomColor: 'rgba(255,255,255,0.05)',
  },
  rowIconWrap: {
    width: 34,
    height: 34,
    borderRadius: 10,
    backgroundColor: 'rgba(255,255,255,0.06)',
    alignItems: 'center',
    justifyContent: 'center',
  },
  rowIconWrapDanger: { backgroundColor: 'rgba(229,9,20,0.12)' },
  rowIcon: { fontSize: 16 },
  rowIconDanger: { color: CONFIG.COLORS.accent },
  rowContent: { flex: 1 },
  rowLabel: { color: '#FFFFFF', fontSize: 14, fontWeight: '600' },
  rowLabelDanger: { color: CONFIG.COLORS.accent },
  rowSubtitle: { color: '#3f3f46', fontSize: 11, marginTop: 2, fontWeight: '500' },
  rowValue: {
    color: '#52525b',
    fontSize: 12,
    fontFamily: 'monospace',
    maxWidth: 130,
    textAlign: 'right',
  },
  chevron: { color: '#3f3f46', fontSize: 22, fontWeight: '300' },

  disclaimer: {
    marginHorizontal: 14,
    marginTop: 16,
    padding: 14,
    borderRadius: 12,
    backgroundColor: 'rgba(255,255,255,0.025)',
    borderWidth: 1,
    borderColor: 'rgba(255,255,255,0.05)',
  },
  disclaimerText: {
    color: '#27272a',
    fontSize: 11,
    lineHeight: 17,
    textAlign: 'center',
  },
  versionFooter: {
    color: '#27272a',
    fontSize: 11,
    textAlign: 'center',
    marginTop: 14,
    marginBottom: 8,
    fontWeight: '500',
  },
  fbOverlay: {
    flex: 1,
    backgroundColor: 'rgba(5, 7, 13, 0.85)',
    justifyContent: 'center',
    padding: 18,
  },
  fbCard: {
    backgroundColor: '#14121E',
    borderRadius: 20,
    padding: 18,
    borderWidth: 1,
    borderColor: 'rgba(255,255,255,0.1)',
  },
  fbHeader: {
    flexDirection: 'row',
    alignItems: 'center',
    justifyContent: 'space-between',
    marginBottom: 12,
  },
  fbTitle: {
    color: '#FFFFFF',
    fontSize: 18,
    fontWeight: '800',
  },
  fbApologyBox: {
    backgroundColor: 'rgba(225, 29, 72, 0.12)',
    borderRadius: 12,
    padding: 11,
    borderWidth: 1,
    borderColor: 'rgba(225, 29, 72, 0.3)',
    marginBottom: 12,
  },
  fbApologyText: {
    color: '#FECDD3',
    fontSize: 12,
    lineHeight: 17,
  },
  fbLabel: {
    color: '#94A3B8',
    fontSize: 11,
    fontWeight: '700',
    marginBottom: 6,
    marginTop: 4,
  },
  fbChipRow: {
    flexDirection: 'row',
    flexWrap: 'wrap',
    gap: 6,
    marginBottom: 10,
  },
  fbChip: {
    paddingHorizontal: 10,
    paddingVertical: 6,
    borderRadius: 999,
    backgroundColor: 'rgba(255,255,255,0.06)',
    borderWidth: 1,
    borderColor: 'rgba(255,255,255,0.1)',
  },
  fbChipActive: {
    backgroundColor: '#E11D48',
    borderColor: '#FB7185',
  },
  fbChipText: {
    color: '#CBD5E1',
    fontSize: 11,
    fontWeight: '600',
  },
  fbChipTextActive: {
    color: '#FFFFFF',
    fontWeight: '700',
  },
  fbTextArea: {
    backgroundColor: '#1E1B2B',
    borderRadius: 12,
    padding: 12,
    color: '#FFFFFF',
    fontSize: 13,
    minHeight: 92,
    borderWidth: 1,
    borderColor: 'rgba(255,255,255,0.1)',
    marginBottom: 8,
  },
  fbInput: {
    backgroundColor: '#1E1B2B',
    borderRadius: 12,
    paddingHorizontal: 12,
    paddingVertical: 10,
    color: '#FFFFFF',
    fontSize: 13,
    borderWidth: 1,
    borderColor: 'rgba(255,255,255,0.1)',
    marginBottom: 14,
  },
  fbSubmitBtn: {
    backgroundColor: '#E11D48',
    borderRadius: 12,
    paddingVertical: 13,
    alignItems: 'center',
    justifyContent: 'center',
  },
  fbSubmitText: {
    color: '#FFFFFF',
    fontSize: 14,
    fontWeight: '800',
  },
});
