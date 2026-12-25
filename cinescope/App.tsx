import React, { useState, useEffect } from 'react';
import { Platform, PermissionsAndroid, AppState, Text, TextInput, View, TouchableOpacity } from 'react-native';

// Cap Android/iOS system font scaling so large accessibility fonts never overflow buttons/cards
(Text as any).defaultProps = { ...((Text as any).defaultProps || {}), maxFontSizeMultiplier: 1.15 };
(TextInput as any).defaultProps = { ...((TextInput as any).defaultProps || {}), maxFontSizeMultiplier: 1.15 };
import Ionicons from '@expo/vector-icons/Ionicons';
import { StatusBar } from 'expo-status-bar';
import { NavigationContainer, DefaultTheme } from '@react-navigation/native';
import { createBottomTabNavigator } from '@react-navigation/bottom-tabs';
import { createNativeStackNavigator } from '@react-navigation/native-stack';
import { SafeAreaProvider, useSafeAreaInsets } from 'react-native-safe-area-context';

import SplashScreen from './components/SplashScreen';
import HomeScreen from './screens/HomeScreen';
import SearchScreen from './screens/SearchScreen';
import DownloadsScreen from './screens/DownloadsScreen';
import WatchlistScreen from './screens/WatchlistScreen';
import LiveSportsScreen from './screens/LiveSportsScreen';
import SettingsScreen from './screens/SettingsScreen';
import DetailScreen from './screens/DetailScreen';
import PlayerScreen from './screens/PlayerScreen';
import { UpdateModal } from './components/UpdateModal';
import { checkForAppUpdate, cleanupUpdateInstallers, UpdateInfo } from './services/updateService';
import { checkNewReleaseNotifications } from './services/notificationService';
import { initMobileAdsWithConsent } from './services/admobPolicy';
import { api } from './services/api';
import { useDownloads } from './services/downloadService';
import { CONFIG } from './config';
import { useTVDetect } from './hooks/useTVDetect';
import TVApp from './screens/tv/TVApp';

const Tab = createBottomTabNavigator();
const Stack = createNativeStackNavigator();

const NavTheme = {
  ...DefaultTheme,
  colors: {
    ...DefaultTheme.colors,
    background: CONFIG.COLORS.bg,
    card: CONFIG.COLORS.nav,
    border: 'rgba(255,255,255,0.06)',
    text: CONFIG.COLORS.text,
    primary: CONFIG.COLORS.accent,
    notification: CONFIG.COLORS.accent,
  },
};

const TAB_LABELS: Record<string, string> = {
  Home: 'Home',
  Search: 'Search',
  Sports: 'Sports',
  Downloads: 'Saved',
  Watchlist: 'My list',
};

function FloatingPillTabBar({ state, navigation, activeCount }: any) {
  const insets = useSafeAreaInsets();
  return (
    <View
      pointerEvents="box-none"
      style={{
        position: 'absolute',
        left: 16,
        right: 16,
        bottom: Math.max(insets.bottom, 12),
        alignItems: 'center',
      }}
    >
      <View
        style={{
          flexDirection: 'row',
          alignItems: 'center',
          justifyContent: 'space-between',
          backgroundColor: '#181422',
          borderRadius: 999,
          padding: 6,
          width: '100%',
          borderWidth: 1,
          borderColor: 'rgba(255,255,255,0.08)',
          elevation: 24,
          shadowColor: '#000',
          shadowOffset: { width: 0, height: 10 },
          shadowOpacity: 0.55,
          shadowRadius: 20,
        }}
      >
        {state.routes.map((route: any, index: number) => {
          const isFocused = state.index === index;
          const label = TAB_LABELS[route.name] || route.name;
          const onPress = () => {
            const event = navigation.emit({
              type: 'tabPress',
              target: route.key,
              canPreventDefault: true,
            });
            if (!isFocused && !event.defaultPrevented) {
              navigation.navigate(route.name);
            }
          };
          return (
            <TouchableOpacity
              key={route.key}
              accessibilityRole="button"
              accessibilityState={isFocused ? { selected: true } : {}}
              onPress={onPress}
              activeOpacity={0.85}
              style={{
                flex: 1,
                alignItems: 'center',
                justifyContent: 'center',
                paddingVertical: 11,
                borderRadius: 999,
                backgroundColor: isFocused ? CONFIG.COLORS.accent : 'transparent',
                flexDirection: 'row',
                gap: 4,
              }}
            >
              <Text
                numberOfLines={1}
                style={{
                  fontSize: 12,
                  fontWeight: isFocused ? '700' : '600',
                  color: isFocused ? '#FFFFFF' : '#A6A1B5',
                }}
              >
                {label}
              </Text>
              {route.name === 'Downloads' && activeCount > 0 && (
                <View
                  style={{
                    width: 6,
                    height: 6,
                    borderRadius: 3,
                    backgroundColor: isFocused ? '#FFFFFF' : '#38BDF8',
                  }}
                />
              )}
            </TouchableOpacity>
          );
        })}
      </View>
    </View>
  );
}

function MainTabs() {
  const { activeCount } = useDownloads();

  return (
    <Tab.Navigator
      backBehavior="history"
      tabBar={(props: any) => <FloatingPillTabBar {...props} activeCount={activeCount} />}
      screenOptions={{
        headerShown: false,
      }}
    >
      <Tab.Screen name="Home" component={HomeScreen} />
      <Tab.Screen name="Search" component={SearchScreen} />
      <Tab.Screen name="Sports" component={LiveSportsScreen} />
      <Tab.Screen name="Downloads" component={DownloadsScreen} />
      <Tab.Screen name="Watchlist" component={WatchlistScreen} />
    </Tab.Navigator>
  );
}

export default function App() {
  const [showSplash, setShowSplash] = useState(true);
  const [updateInfo, setUpdateInfo] = useState<UpdateInfo | null>(null);
  const { isTVDevice } = useTVDetect();

  useEffect(() => {
    // Clean up any leftover APK installers from previous in-app updates
    cleanupUpdateInstallers();

    // Pre-fetch home feed immediately while splash animation plays
    api.prefetchFeed();

    // Request notification permission on Android 13+ for download progress notifications
    if (Platform.OS === 'android' && Platform.Version >= 33) {
      PermissionsAndroid.request(
        PermissionsAndroid.PERMISSIONS.POST_NOTIFICATIONS
      ).catch(() => {});
    }
    // Check for updates on startup
    const runUpdateCheck = () => {
      checkForAppUpdate().then((info) => {
        if (info && info.available) {
          setUpdateInfo(info);
        }
      });
    };

    runUpdateCheck();
    checkNewReleaseNotifications();

    // Also check when app comes back to foreground
    const sub = AppState.addEventListener('change', (nextState) => {
      if (nextState === 'active') {
        cleanupUpdateInstallers();
        runUpdateCheck();
        checkNewReleaseNotifications();
      }
    });

    return () => {
      sub.remove();
    };
  }, []);

  const handleSplashFinish = () => {
    setShowSplash(false);
    checkForAppUpdate().then((info) => {
      if (info && info.available) {
        setUpdateInfo(info);
      }
    });
  };

  useEffect(() => {
    initMobileAdsWithConsent().catch(() => {});
  }, []);

  if (showSplash) {
    return (
      <SafeAreaProvider>
        <StatusBar style="light" />
        <SplashScreen onFinish={handleSplashFinish} />
      </SafeAreaProvider>
    );
  }

  // ─── Android TV / Android Box ─────────────────────────────────
  if (isTVDevice) {
    return <TVApp />;
  }

  // ─── Phone / Tablet ───────────────────────────────────────────

  return (
    <SafeAreaProvider>
      <StatusBar style="light" />
      <NavigationContainer theme={NavTheme}>
        <Stack.Navigator screenOptions={{ headerShown: false }}>
          <Stack.Screen name="Main" component={MainTabs} />
          <Stack.Screen
            name="Detail"
            component={DetailScreen}
            options={{
              animation: 'slide_from_right',
              gestureEnabled: true,
              animationDuration: 220,
            }}
          />
          <Stack.Screen
            name="Settings"
            component={SettingsScreen}
            options={{
              animation: 'slide_from_right',
              gestureEnabled: true,
              animationDuration: 220,
            }}
          />
          <Stack.Screen
            name="Player"
            component={PlayerScreen}
            options={{
              animation: 'fade',
              gestureEnabled: false,
              animationDuration: 250,
            }}
          />
        </Stack.Navigator>

        {/* In-app update prompt */}
        {updateInfo && (
          <UpdateModal
            updateInfo={updateInfo}
            onDismiss={() => setUpdateInfo(null)}
          />
        )}
      </NavigationContainer>
    </SafeAreaProvider>
  );
}
