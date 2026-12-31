import React, { useEffect, useRef } from 'react';
import { StyleSheet, View } from 'react-native';
import { WebView } from 'react-native-webview';
import { registerVastWebViewFetcher, VastWebViewFetchResult } from '../../services/vastService';

interface PendingReq {
  resolve: (res: VastWebViewFetchResult) => void;
  timer: ReturnType<typeof setTimeout>;
}

const BRIDGE_HTML = `<!DOCTYPE html><html><head><meta charset="utf-8"></head><body><script>
(function(){
  function send(o){ try { window.ReactNativeWebView && window.ReactNativeWebView.postMessage(JSON.stringify(o)); } catch(e){} }
  window.__mvFetchVast = function(id, url, timeoutMs){
    var ctrl = (typeof AbortController !== 'undefined') ? new AbortController() : null;
    var t = setTimeout(function(){ if(ctrl) ctrl.abort(); }, Math.max(1500, Math.min(5000, timeoutMs || 3500)));
    fetch(url, { credentials: 'omit', signal: ctrl ? ctrl.signal : undefined })
      .then(function(r){
        clearTimeout(t);
        return r.text().then(function(txt){
          send({ type: 'vast_res', id: id, ok: !!r.ok, status: r.status || 0, body: txt || '', err: r.ok ? '' : ('h' + (r.status || 0)) });
        });
      })
      .catch(function(e){
        clearTimeout(t);
        send({ type: 'vast_res', id: id, ok: false, status: 0, body: '', err: (e && e.name === 'AbortError') ? 'to' : 'io' });
      });
  };
  send({ type: 'vast_ready' });
})();
</script></body></html>`;

/**
 * Invisible Chromium WebView bridge used strictly to fetch plain VAST 3.0 XML text
 * with real browser TLS/JA3, sec-ch-ua, Sec-Fetch-*, and Origin: https://movieverse.click.
 * Never loads or executes external ad HTML/JS/VPAID.
 */
export const VastFetcherWebView: React.FC = () => {
  const webRef = useRef<WebView | null>(null);
  const readyRef = useRef(false);
  const readyWaitersRef = useRef<Array<() => void>>([]);
  const pendingRef = useRef<Map<string, PendingReq>>(new Map());
  const seqRef = useRef(0);

  useEffect(() => {
    const unregister = registerVastWebViewFetcher(async (url: string, timeoutMs: number): Promise<VastWebViewFetchResult> => {
      if (!readyRef.current) {
        await new Promise<void>((resolve) => {
          const t = setTimeout(resolve, 1500);
          readyWaitersRef.current.push(() => {
            clearTimeout(t);
            resolve();
          });
        });
      }
      if (!readyRef.current || !webRef.current) {
        return { ok: false, status: 0, body: '', err: 'notready' };
      }
      seqRef.current += 1;
      const id = `v${Date.now()}_${seqRef.current}`;
      return new Promise<VastWebViewFetchResult>((resolve) => {
        const timer = setTimeout(() => {
          pendingRef.current.delete(id);
          resolve({ ok: false, status: 0, body: '', err: 'to' });
        }, Math.max(2000, Math.min(6000, timeoutMs + 1200)));
        pendingRef.current.set(id, { resolve, timer });
        const js = `window.__mvFetchVast && window.__mvFetchVast(${JSON.stringify(id)}, ${JSON.stringify(url)}, ${JSON.stringify(timeoutMs)});true;`;
        webRef.current?.injectJavaScript(js);
      });
    });

    return () => {
      unregister();
      pendingRef.current.forEach(({ resolve, timer }) => {
        clearTimeout(timer);
        resolve({ ok: false, status: 0, body: '', err: 'unmount' });
      });
      pendingRef.current.clear();
    };
  }, []);

  const handleMessage = (raw: string) => {
    let msg: any = null;
    try { msg = JSON.parse(raw); } catch { return; }
    if (!msg) return;
    if (msg.type === 'vast_ready') {
      readyRef.current = true;
      const waiters = readyWaitersRef.current.splice(0);
      waiters.forEach((fn) => fn());
      return;
    }
    if (msg.type === 'vast_res' && msg.id) {
      const entry = pendingRef.current.get(String(msg.id));
      if (!entry) return;
      pendingRef.current.delete(String(msg.id));
      clearTimeout(entry.timer);
      entry.resolve({
        ok: !!msg.ok,
        status: Number(msg.status || 0),
        body: String(msg.body || ''),
        err: String(msg.err || ''),
      });
    }
  };

  return (
    <View style={styles.hidden} pointerEvents="none">
      <WebView
        ref={webRef}
        source={{ html: BRIDGE_HTML, baseUrl: 'https://movieverse.click' }}
        javaScriptEnabled
        domStorageEnabled={false}
        allowFileAccess={false}
        mixedContentMode="never"
        cacheEnabled={false}
        onMessage={(ev) => handleMessage(ev.nativeEvent.data)}
        onShouldStartLoadWithRequest={(req) => {
          const u = req?.url || '';
          return u === 'about:blank' || u.startsWith('https://movieverse.click');
        }}
      />
    </View>
  );
};

const styles = StyleSheet.create({
  hidden: {
    position: 'absolute',
    width: 1,
    height: 1,
    opacity: 0,
    left: -10,
    top: -10,
    overflow: 'hidden',
  },
});
