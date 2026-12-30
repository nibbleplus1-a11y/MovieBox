import React, { useEffect, useRef, useState } from 'react';
import { Linking, StyleSheet, Text, TouchableOpacity, View } from 'react-native';
import { WebView } from 'react-native-webview';
import { logAdEvent } from '../../services/admobPolicy';
import { fireVastPixels, VastAd } from '../../services/vastService';

interface VastVideoOverlayProps {
  ad: VastAd;
  placement: 'mobile_vast_preroll' | 'mobile_vast_exit';
  skipLabelPrefix?: string;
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

/**
 * YouTube-style in-player VAST 3.0 MP4 video overlay (zero external JS / zero VPAID).
 * - Uses 100% local HTML5 <video playsinline> to play the resolved MP4/WebM directly
 * - Honors VAST skipoffset strictly with a flush bottom-right Skip button
 * - 4.5s stall fail-open so mobile playback is never blocked
 */
export const VastVideoOverlay: React.FC<VastVideoOverlayProps> = ({
  ad,
  placement,
  skipLabelPrefix = 'Skip Ad',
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

  const fireOnce = (key: string, urls?: string[]) => {
    if (!urls?.length || firedRef.current.has(key)) return;
    firedRef.current.add(key);
    fireVastPixels(urls);
  };

  const finish = (skipped: boolean) => {
    if (doneRef.current) return;
    doneRef.current = true;
    onFinished(skipped);
  };

  useEffect(() => {
    onSkipAllowedChanged?.(false);
    const stallTimer = setTimeout(() => {
      if (!startedRef.current && !doneRef.current) {
        logAdEvent({ event: 'ad_no_fill', placement: `${placement}_stall` });
        finish(false);
      }
    }, 4500);
    return () => clearTimeout(stallTimer);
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

  const html = `<!DOCTYPE html><html><head><meta name="viewport" content="width=device-width,initial-scale=1,maximum-scale=1,user-scalable=no"><style>html,body{margin:0;padding:0;width:100%;height:100%;background:#000;overflow:hidden;display:flex;align-items:center;justify-content:center}video{width:100%;height:100%;object-fit:contain;background:#000}</style></head><body><video id="v" src="${escapeHtmlAttr(ad.videoUrl)}" playsinline muted autoplay preload="auto"></video><script>(function(){var v=document.getElementById('v');var send=function(o){try{window.ReactNativeWebView&&window.ReactNativeWebView.postMessage(JSON.stringify(o));}catch(e){}};v.addEventListener('play',function(){send({t:'play'});});v.addEventListener('timeupdate',function(){if(v.duration>0){send({t:'prog',r:Math.min(1,Math.max(0,v.currentTime/v.duration))});}});v.addEventListener('ended',function(){send({t:'ended'});});v.addEventListener('error',function(){send({t:'err'});});v.play().catch(function(){send({t:'err'});});window.__setMuted=function(m){v.muted=!!m;if(!m){v.play().catch(function(){});}};})();</script></body></html>`;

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

  const canSkip = secondsLeft <= 0;

  return (
    <View style={styles.root}>
      <WebView
        ref={webRef}
        source={{ html, baseUrl: 'https://movieverse.click' }}
        style={styles.webview}
        javaScriptEnabled
        domStorageEnabled={false}
        allowsInlineMediaPlayback
        mediaPlaybackRequiresUserAction={false}
        scrollEnabled={false}
        bounces={false}
        onMessage={(ev) => handleMessage(ev.nativeEvent.data)}
        onError={() => finish(false)}
        onShouldStartLoadWithRequest={(req) => {
          const u = req?.url || '';
          return u === 'about:blank' || u.startsWith('https://movieverse.click') || u === ad.videoUrl;
        }}
      />

      {/* Top-left yellow Ad pill */}
      <View style={styles.adPill}>
        <Text style={styles.adPillText}>{secondsLeft > 0 ? `Ad · ${secondsLeft}s` : 'Ad'}</Text>
      </View>

      {/* Top-right mute toggle */}
      <TouchableOpacity style={styles.muteBtn} onPress={toggleMute} activeOpacity={0.8}>
        <Text style={styles.muteText}>{muted ? '🔇 Unmute' : '🔊 Sound'}</Text>
      </TouchableOpacity>

      {/* Bottom-left sponsor link (explicit tap only) */}
      {ad.clickUrl ? (
        <TouchableOpacity style={styles.learnBtn} onPress={handleClick} activeOpacity={0.85}>
          <Text style={styles.learnText}>Learn More ↗</Text>
        </TouchableOpacity>
      ) : null}

      {/* Bottom-right YouTube-style flush Skip button */}
      <TouchableOpacity
        style={[styles.skipBtn, canSkip && styles.skipBtnActive]}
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
      <View style={styles.progressTrack}>
        <View style={[styles.progressFill, { width: `${Math.round(progress * 100)}%` }]} />
      </View>
    </View>
  );
};

const styles = StyleSheet.create({
  root: {
    ...StyleSheet.absoluteFillObject,
    backgroundColor: '#000',
    zIndex: 90,
  },
  webview: {
    flex: 1,
    backgroundColor: '#000',
  },
  adPill: {
    position: 'absolute',
    top: 8,
    left: 8,
    backgroundColor: 'rgba(0,0,0,0.72)',
    borderColor: 'rgba(250,204,21,0.45)',
    borderWidth: 1,
    borderRadius: 6,
    paddingHorizontal: 8,
    paddingVertical: 3,
  },
  adPillText: {
    color: '#FACC15',
    fontSize: 11,
    fontWeight: '800',
  },
  muteBtn: {
    position: 'absolute',
    top: 8,
    right: 8,
    backgroundColor: 'rgba(0,0,0,0.72)',
    borderColor: 'rgba(255,255,255,0.28)',
    borderWidth: 1,
    borderRadius: 6,
    paddingHorizontal: 8,
    paddingVertical: 3,
  },
  muteText: {
    color: '#FFF',
    fontSize: 11,
    fontWeight: '700',
  },
  learnBtn: {
    position: 'absolute',
    bottom: 12,
    left: 8,
    backgroundColor: 'rgba(229,9,20,0.92)',
    borderRadius: 6,
    paddingHorizontal: 10,
    paddingVertical: 5,
  },
  learnText: {
    color: '#FFF',
    fontSize: 11,
    fontWeight: '800',
  },
  skipBtn: {
    position: 'absolute',
    bottom: 12,
    right: 0,
    backgroundColor: 'rgba(15,17,26,0.88)',
    borderColor: 'rgba(255,255,255,0.32)',
    borderWidth: 1,
    borderRightWidth: 0,
    borderTopLeftRadius: 6,
    borderBottomLeftRadius: 6,
    paddingHorizontal: 12,
    paddingVertical: 7,
  },
  skipBtnActive: {
    backgroundColor: 'rgba(229,9,20,0.95)',
    borderColor: 'rgba(229,9,20,0.95)',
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
    bottom: 0,
    height: 3,
    backgroundColor: 'rgba(255,255,255,0.22)',
  },
  progressFill: {
    height: '100%',
    backgroundColor: '#FACC15',
  },
});
