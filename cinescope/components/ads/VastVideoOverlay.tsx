import React, { useEffect, useRef, useState } from 'react';
import { Linking, StyleSheet, Text, TouchableOpacity, View } from 'react-native';
import { WebView } from 'react-native-webview';
import { logAdEvent } from '../../services/admobPolicy';
import { fireVastPixels, VastAd } from '../../services/vastService';

interface VastVideoOverlayProps {
  ad: VastAd;
  placement: 'mobile_vast_preroll' | 'mobile_vast_exit';
  skipLabelPrefix?: string;
  safeTop?: number;
  safeBottom?: number;
  onSkipAllowedChanged?: (allowed: boolean) => void;
  onFinished: (skipped: boolean) => void;
}

function escapeHtmlAttr(val: string): string {
  return String(val || '')
    .replace(/&/g, '&amp;')
    .replace(/"/g, '&quot;')
    .replace(/</g, '&lt;')
    .replace(/>/g, '&gt;');
}

const MOBILE_AD_UA =
  'Mozilla/5.0 (Linux; Android 13; SM-A546B) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/131.0.0.0 Mobile Safari/537.36';

/**
 * YouTube-style in-player VAST 3.0 MP4 video overlay (zero external JS / zero VPAID).
 * - Uses 100% local HTML5 <video playsinline> to play the resolved MP4/WebM directly
 * - Waits for an actual decoded frame (videoWidth > 0 / playing) before starting countdown
 *   so GPU/WebView black-frame failures fail open within 4.5s
 * - Respects safeTop / safeBottom insets so buttons never overlap Android status/gesture bars
 * - Honors VAST skipoffset strictly with a flush bottom-right Skip button
 */
export const VastVideoOverlay: React.FC<VastVideoOverlayProps> = ({
  ad,
  placement,
  skipLabelPrefix = 'Skip Ad',
  safeTop = 0,
  safeBottom = 0,
  onSkipAllowedChanged,
  onFinished,
}) => {
  const webRef = useRef<WebView | null>(null);
  const firedRef = useRef<Set<string>>(new Set());
  const doneRef = useRef(false);
  const startedRef = useRef(false);
  const [secondsLeft, setSecondsLeft] = useState(Math.max(5, ad.skipOffsetSec || 5));
  const [muted, setMuted] = useState(true);
  const [progress, setProgress] = useState(0);
  const [started, setStarted] = useState(false);
  const [forceSkip, setForceSkip] = useState(false);

  const fireOnce = (key: string, urls?: string[]) => {
    if (!urls?.length || firedRef.current.has(key)) return;
    firedRef.current.add(key);
    fireVastPixels(urls);
  };

  const finish = (skipped: boolean) => {
    if (doneRef.current) return;
    doneRef.current = true;
    try {
      webRef.current?.injectJavaScript(`(function(){var v=document.getElementById('v');if(v){v.pause();v.removeAttribute('src');v.load();}})();true;`);
    } catch {}
    onFinished(skipped);
  };

  useEffect(() => {
    onSkipAllowedChanged?.(false);
    // If no real video frame arrives within 4.5s, unlock Skip immediately so users are never trapped.
    const unlockTimer = setTimeout(() => {
      if (!startedRef.current && !doneRef.current) {
        setForceSkip(true);
        onSkipAllowedChanged?.(true);
      }
    }, 4500);
    // Auto-close cleanly at 6.5s if the VAST media still hasn't decoded a frame.
    const stallTimer = setTimeout(() => {
      if (!startedRef.current && !doneRef.current) {
        logAdEvent({ event: 'ad_no_fill', placement: `${placement}_stall` });
        finish(false);
      }
    }, 6500);
    return () => {
      clearTimeout(unlockTimer);
      clearTimeout(stallTimer);
    };
  }, [ad.videoUrl]);

  useEffect(() => {
    if (!started) return;
    const iv = setInterval(() => {
      setSecondsLeft((prev) => {
        if (prev <= 1) {
          clearInterval(iv);
          onSkipAllowedChanged?.(true);
          return 0;
        }
        return prev - 1;
      });
    }, 1000);
    return () => clearInterval(iv);
  }, [started]);

  const html = `<!DOCTYPE html><html><head><meta name="viewport" content="width=device-width,initial-scale=1,maximum-scale=1,user-scalable=no"><style>html,body{margin:0;padding:0;width:100vw;height:100vh;background:#000;overflow:hidden}video{position:fixed;inset:0;width:100%;height:100%;object-fit:contain;background:#000}</style></head><body><video id="v" src="${escapeHtmlAttr(ad.videoUrl)}" playsinline webkit-playsinline muted autoplay preload="auto"></video><script>(function(){var v=document.getElementById('v');var sentStart=false;var send=function(o){try{window.ReactNativeWebView&&window.ReactNativeWebView.postMessage(JSON.stringify(o));}catch(e){}};var checkStart=function(){if(!sentStart&&v.videoWidth>0&&v.readyState>=2){sentStart=true;send({t:'play'});}};v.addEventListener('loadeddata',checkStart);v.addEventListener('playing',checkStart);v.addEventListener('timeupdate',function(){if(!sentStart&&v.currentTime>0.04&&v.videoWidth>0){checkStart();}if(v.duration>0){send({t:'prog',r:Math.min(1,Math.max(0,v.currentTime/v.duration))});}});v.addEventListener('ended',function(){send({t:'ended'});});v.addEventListener('error',function(){send({t:'err'});});v.play().catch(function(){send({t:'err'});});window.__setMuted=function(m){v.muted=!!m;if(!m){v.play().catch(function(){});}};})();</script></body></html>`;

  const handleMessage = (raw: string) => {
    let msg: any = null;
    try { msg = JSON.parse(raw); } catch { return; }
    if (!msg || doneRef.current) return;
    if (msg.t === 'play') {
      if (!startedRef.current) {
        startedRef.current = true;
        setStarted(true);
        fireOnce('imp', ad.impressions);
        fireOnce('start', ad.tracking?.start);
        logAdEvent({ event: 'ad_impression', placement });
      }
    } else if (msg.t === 'prog') {
      const r = Number(msg.r || 0);
      setProgress(r);
      if (r >= 0.25) fireOnce('q1', ad.tracking?.firstQuartile);
      if (r >= 0.5) fireOnce('q2', ad.tracking?.midpoint);
      if (r >= 0.75) fireOnce('q3', ad.tracking?.thirdQuartile);
    } else if (msg.t === 'ended') {
      fireOnce('complete', ad.tracking?.complete);
      finish(false);
    } else if (msg.t === 'err') {
      fireVastPixels((ad.errors || []).map((u) => u.replace('[ERRORCODE]', '400')));
      logAdEvent({ event: 'ad_no_fill', placement: `${placement}_error` });
      finish(false);
    }
  };

  const toggleMute = () => {
    const next = !muted;
    setMuted(next);
    webRef.current?.injectJavaScript(`if(window.__setMuted)window.__setMuted(${next ? 'true' : 'false'});true;`);
  };

  const handleClick = () => {
    if (!ad.clickUrl) return;
    fireVastPixels(ad.clickTracking);
    logAdEvent({ event: 'ad_show', placement: `${placement}_click` });
    Linking.openURL(ad.clickUrl).catch(() => {});
  };

  const canSkip = forceSkip || secondsLeft <= 0;
  const bottomPad = Math.max(safeBottom, 12);
  const topPad = Math.max(safeTop, 8);

  // NOTE: Do NOT wrap Android WebView in renderToHardwareTextureAndroid or force androidLayerType="hardware" —
  // Chromium SurfaceView/TextureView inside RN Modals renders a black frame on many Android devices.
  return (
    <View style={styles.root} collapsable={false}>
      <View style={styles.videoWrap}>
        <WebView
          ref={webRef}
          source={{ html, baseUrl: 'https://movieverse.click' }}
          originWhitelist={['*']}
          userAgent={MOBILE_AD_UA}
          style={styles.webview}
          containerStyle={styles.webviewContainer}
          javaScriptEnabled
          domStorageEnabled
          thirdPartyCookiesEnabled
          allowsInlineMediaPlayback
          allowsFullscreenVideo={false}
          mixedContentMode="compatibility"
          mediaPlaybackRequiresUserAction={false}
          scrollEnabled={false}
          bounces={false}
          onMessage={(ev) => handleMessage(ev.nativeEvent.data)}
          onError={() => finish(false)}
          onHttpError={() => finish(false)}
          onRenderProcessGone={() => finish(false)}
          onShouldStartLoadWithRequest={(req) => {
            const u = req?.url || '';
            return u === 'about:blank' || u.startsWith('https://movieverse.click') || u === ad.videoUrl;
          }}
        />
      </View>

      {/* Sibling overlay layer rendered after WebView so Skip & controls always composite above video */}
      <View style={styles.overlayLayer} pointerEvents="box-none" collapsable={false}>
        {!started ? (
          <View style={styles.loadingWrap} pointerEvents="none">
            <Text style={styles.loadingText}>Loading Sponsor…</Text>
          </View>
        ) : null}

        {/* Top-left yellow Ad pill */}
        <View style={[styles.adPill, { top: topPad }]}>
          <Text style={styles.adPillText}>{!canSkip ? `Ad · ${secondsLeft}s` : 'Ad'}</Text>
        </View>

        {/* Top-right mute toggle */}
        <TouchableOpacity style={[styles.muteBtn, { top: topPad }]} onPress={toggleMute} activeOpacity={0.8}>
          <Text style={styles.muteText}>{muted ? '🔇 Unmute' : '🔊 Sound'}</Text>
        </TouchableOpacity>

        {/* Bottom-left sponsor link (explicit tap only) */}
        {ad.clickUrl ? (
          <TouchableOpacity style={[styles.learnBtn, { bottom: bottomPad + 10 }]} onPress={handleClick} activeOpacity={0.85}>
            <Text style={styles.learnText}>Learn More ↗</Text>
          </TouchableOpacity>
        ) : null}

        {/* Bottom-right YouTube-style Skip button (always visible & composited above WebView) */}
        <TouchableOpacity
          style={[styles.skipBtn, { bottom: bottomPad + 10 }, canSkip && styles.skipBtnActive]}
          disabled={!canSkip}
          onPress={() => {
            if (!canSkip) return;
            fireOnce('skip', ad.tracking?.skip);
            finish(true);
          }}
          activeOpacity={0.85}
        >
          <Text style={styles.skipText}>
            {canSkip ? `${skipLabelPrefix} ▸|` : `Skip in ${secondsLeft}s`}
          </Text>
        </TouchableOpacity>

        {/* Thin yellow bottom progress bar */}
        <View style={[styles.progressTrack, { bottom: bottomPad }]}>
          <View style={[styles.progressFill, { width: `${Math.round(progress * 100)}%` }]} />
        </View>
      </View>
    </View>
  );
};

const styles = StyleSheet.create({
  root: {
    ...StyleSheet.absoluteFillObject,
    backgroundColor: '#000',
    zIndex: 100,
  },
  videoWrap: {
    ...StyleSheet.absoluteFillObject,
    backgroundColor: '#000',
  },
  overlayLayer: {
    ...StyleSheet.absoluteFillObject,
    zIndex: 110,
  },
  webviewContainer: {
    flex: 1,
    backgroundColor: '#000',
  },
  webview: {
    flex: 1,
    backgroundColor: '#000',
  },
  loadingWrap: {
    ...StyleSheet.absoluteFillObject,
    alignItems: 'center',
    justifyContent: 'center',
    backgroundColor: '#000',
  },
  loadingText: {
    color: '#CBD5E1',
    fontSize: 12,
    fontWeight: '700',
  },
  adPill: {
    position: 'absolute',
    left: 10,
    backgroundColor: 'rgba(0,0,0,0.78)',
    borderColor: 'rgba(250,204,21,0.55)',
    borderWidth: 1,
    borderRadius: 6,
    paddingHorizontal: 9,
    paddingVertical: 4,
    zIndex: 110,
    elevation: 110,
  },
  adPillText: {
    color: '#FACC15',
    fontSize: 11,
    fontWeight: '800',
  },
  muteBtn: {
    position: 'absolute',
    right: 10,
    backgroundColor: 'rgba(0,0,0,0.78)',
    borderColor: 'rgba(255,255,255,0.32)',
    borderWidth: 1,
    borderRadius: 6,
    paddingHorizontal: 9,
    paddingVertical: 4,
    zIndex: 110,
    elevation: 110,
  },
  muteText: {
    color: '#FFF',
    fontSize: 11,
    fontWeight: '700',
  },
  learnBtn: {
    position: 'absolute',
    left: 10,
    backgroundColor: 'rgba(229,9,20,0.94)',
    borderRadius: 6,
    paddingHorizontal: 11,
    paddingVertical: 6,
    zIndex: 110,
    elevation: 110,
  },
  learnText: {
    color: '#FFF',
    fontSize: 11,
    fontWeight: '800',
  },
  skipBtn: {
    position: 'absolute',
    right: 0,
    backgroundColor: 'rgba(15,17,26,0.92)',
    borderColor: 'rgba(255,255,255,0.35)',
    borderWidth: 1,
    borderRightWidth: 0,
    borderTopLeftRadius: 6,
    borderBottomLeftRadius: 6,
    paddingHorizontal: 13,
    paddingVertical: 8,
    zIndex: 110,
    elevation: 110,
  },
  skipBtnActive: {
    backgroundColor: 'rgba(229,9,20,0.96)',
    borderColor: 'rgba(229,9,20,0.96)',
  },
  skipText: {
    color: '#FFF',
    fontSize: 12,
    fontWeight: '800',
  },
  progressTrack: {
    position: 'absolute',
    left: 0,
    right: 0,
    height: 3,
    backgroundColor: 'rgba(255,255,255,0.24)',
    zIndex: 110,
    elevation: 110,
  },
  progressFill: {
    height: '100%',
    backgroundColor: '#FACC15',
  },
});
