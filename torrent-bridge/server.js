const express = require('express');
const torrentStream = require('torrent-stream');
const fs = require('fs');
const path = require('path');
const { spawn } = require('child_process');
const { findCandidates, findDubs } = require('./scrapers');

const PORT = Number(process.env.TORRENT_BRIDGE_PORT || 4001);
const CACHE_DIR = process.env.TORRENT_CACHE_DIR || '/var/cache/mv_torrents';
const MAX_ACTIVE_ENGINES = 2;
const MAX_CACHE_BYTES = 12 * 1024 * 1024 * 1024; // 12 GB hard cap
const IDLE_EVICT_MS = 10 * 60 * 1000; // 10 minutes idle eviction
const VIDEO_EXT_RE = /\.(mp4|m4v|mkv|webm|avi)$/i;

const DEFAULT_TRACKERS = [
  'udp://open.demonii.com:1337/announce',
  'udp://tracker.openbittorrent.com:80/announce',
  'udp://tracker.opentrackr.org:1337/announce',
  'udp://open.stealth.si:80/announce',
  'udp://tracker.torrent.eu.org:451/announce',
  'udp://p4p.net:6969/announce',
]
  .map((t) => `&tr=${encodeURIComponent(t)}`)
  .join('');

fs.mkdirSync(CACHE_DIR, { recursive: true });

// Active engines keyed by lowercase infoHash, plus magnet lookup for auto-revive after eviction
const engines = new Map();
const magnetByHash = new Map();

function extractInfoHash(magnet) {
  const m = String(magnet || '').match(/btih:([a-fA-F0-9]{40}|[a-zA-Z2-7]{32})/i);
  return m ? m[1].toLowerCase() : null;
}

function getDirSize(dirPath) {
  let total = 0;
  try {
    for (const entry of fs.readdirSync(dirPath, { withFileTypes: true })) {
      const full = path.join(dirPath, entry.name);
      if (entry.isDirectory()) total += getDirSize(full);
      else total += fs.statSync(full).size;
    }
  } catch {
    // ignore
  }
  return total;
}

function destroyEngine(infoHash) {
  const item = engines.get(infoHash);
  if (!item) return;
  engines.delete(infoHash);
  try {
    item.engine.destroy(() => {
      try {
        fs.rmSync(item.tmpPath, { recursive: true, force: true });
      } catch {}
    });
  } catch {
    try {
      fs.rmSync(item.tmpPath, { recursive: true, force: true });
    } catch {}
  }
}

function evictIfNeeded() {
  const now = Date.now();
  // 1. Evict idle engines
  for (const [hash, item] of engines.entries()) {
    if (item.activeStreams <= 0 && now - item.lastAccess > IDLE_EVICT_MS) {
      console.log(`[evict] Idle torrent ${hash}`);
      destroyEngine(hash);
    }
  }
  // 2. Enforce MAX_ACTIVE_ENGINES
  while (engines.size >= MAX_ACTIVE_ENGINES) {
    let oldestHash = null;
    let oldestTime = Infinity;
    for (const [hash, item] of engines.entries()) {
      if (item.activeStreams <= 0 && item.lastAccess < oldestTime) {
        oldestTime = item.lastAccess;
        oldestHash = hash;
      }
    }
    if (!oldestHash) {
      oldestHash = engines.keys().next().value;
    }
    if (oldestHash) destroyEngine(oldestHash);
    else break;
  }
  // 3. Enforce disk cache cap
  try {
    let totalBytes = getDirSize(CACHE_DIR);
    if (totalBytes > MAX_CACHE_BYTES) {
      const dirs = fs
        .readdirSync(CACHE_DIR, { withFileTypes: true })
        .filter((d) => d.isDirectory() && !engines.has(d.name))
        .map((d) => {
          const p = path.join(CACHE_DIR, d.name);
          return { path: p, mtime: fs.statSync(p).mtimeMs };
        })
        .sort((a, b) => a.mtime - b.mtime);

      for (const d of dirs) {
        if (totalBytes <= MAX_CACHE_BYTES * 0.8) break;
        const sz = getDirSize(d.path);
        fs.rmSync(d.path, { recursive: true, force: true });
        totalBytes -= sz;
      }
    }
  } catch {
    // ignore
  }
}

setInterval(evictIfNeeded, 2 * 60 * 1000).unref();

function getOrCreateEngine(magnet, timeoutMs = 8000) {
  return new Promise((resolve, reject) => {
    const hash = extractInfoHash(magnet);
    if (!hash) return reject(new Error('Invalid magnet link'));
    magnetByHash.set(hash, magnet);

    if (engines.has(hash)) {
      const existing = engines.get(hash);
      existing.lastAccess = Date.now();
      if (existing.ready) return resolve(existing);
    }

    evictIfNeeded();
    const tmpPath = path.join(CACHE_DIR, hash);
    fs.mkdirSync(tmpPath, { recursive: true });

    const engine = torrentStream(magnet, {
      connections: 22,
      uploads: 0,
      tmp: CACHE_DIR,
      path: tmpPath,
      verify: false,
    });

    const record = {
      hash,
      engine,
      tmpPath,
      ready: false,
      lastAccess: Date.now(),
      activeStreams: 0,
    };
    engines.set(hash, record);

    const timer = setTimeout(() => {
      if (!record.ready) {
        destroyEngine(hash);
        reject(new Error('Metadata timeout'));
      }
    }, timeoutMs);

    engine.on('ready', () => {
      clearTimeout(timer);
      record.ready = true;
      record.lastAccess = Date.now();
      resolve(record);
    });

    engine.on('error', (err) => {
      clearTimeout(timer);
      if (!record.ready) {
        destroyEngine(hash);
        reject(err);
      }
    });
  });
}

function pickVideoFile(files, season, episode) {
  const videoFiles = files
    .map((f, idx) => ({ file: f, idx }))
    .filter((x) => VIDEO_EXT_RE.test(x.file.name) && !/\bsample\b/i.test(x.file.name));

  if (videoFiles.length === 0) return null;

  if (Number(season) > 0 && Number(episode) > 0) {
    const se = String(Number(season)).padStart(2, '0');
    const ep = String(Number(episode)).padStart(2, '0');
    const epRe = new RegExp(`(?:s0?${Number(season)}e0?${Number(episode)}\\b|s${se}e${ep}|\\b${Number(season)}x${ep}\\b)`, 'i');
    const matched = videoFiles.find((x) => epRe.test(x.file.name));
    if (matched) return matched;
  }

  // Largest video file (main feature)
  videoFiles.sort((a, b) => b.file.length - a.file.length);
  return videoFiles[0];
}

const app = express();
app.use(express.json());

app.get('/health', (req, res) => {
  const mem = process.memoryUsage();
  res.json({
    status: 'ok',
    activeEngines: engines.size,
    rssMB: Math.round(mem.rss / 1024 / 1024),
    cacheDir: CACHE_DIR,
  });
});

function prewarmFileEdges(file) {
  try {
    const len = file.length;
    if (!len) return;
    const headEnd = Math.min(512 * 1024 - 1, len - 1);
    const s1 = file.createReadStream({ start: 0, end: headEnd });
    s1.on('data', () => {});
    s1.on('error', () => {});
    if (len > 1024 * 1024) {
      const tailStart = Math.max(0, len - 512 * 1024);
      const s2 = file.createReadStream({ start: tailStart, end: len - 1 });
      s2.on('data', () => {});
      s2.on('error', () => {});
    }
  } catch {
    // ignore prewarm errors
  }
}

function probeMediaMeta(file) {
  return new Promise((resolve) => {
    let done = false;
    const finish = (val) => {
      if (done) return;
      done = true;
      resolve(val);
    };
    const timer = setTimeout(() => finish({ audioCodec: '', durationSec: 0 }), 2500);
    try {
      const ff = spawn('ffprobe', [
        '-v', 'quiet',
        '-print_format', 'json',
        '-show_streams',
        '-show_format',
        '-i', 'pipe:0',
      ]);
      let out = '';
      ff.stdout.on('data', (d) => { out += d.toString(); });
      ff.on('close', () => {
        clearTimeout(timer);
        try {
          const parsed = JSON.parse(out || '{}');
          const a = (parsed.streams || []).find((s) => s.codec_type === 'audio');
          const dur = Math.round(Number(parsed.format?.duration || 0));
          finish({ audioCodec: String(a?.codec_name || '').toLowerCase(), durationSec: isFinite(dur) ? dur : 0 });
        } catch {
          finish({ audioCodec: '', durationSec: 0 });
        }
      });
      ff.on('error', () => { clearTimeout(timer); finish({ audioCodec: '', durationSec: 0 }); });
      const end = Math.min(2 * 1024 * 1024 - 1, Math.max(0, file.length - 1));
      const rs = file.createReadStream({ start: 0, end });
      rs.on('error', () => {});
      rs.pipe(ff.stdin);
      ff.stdin.on('error', () => {});
    } catch {
      clearTimeout(timer);
      finish({ audioCodec: '', durationSec: 0 });
    }
  });
}

app.post('/resolve', async (req, res) => {
  try {
    const { title, year, type, season = 0, episode = 0, imdbId, preferredLang } = req.body || {};
    if (!title) return res.status(400).json({ ok: false, error: 'Missing title' });

    const [candidates, dubs] = await Promise.all([
      findCandidates({ title, year, type, season, episode, imdbId, preferredLang }),
      findDubs({ title, year, type, season, episode }).catch(() => []),
    ]);
    if (candidates.length === 0) {
      return res.json({ ok: false, streams: [], dubs: [], reason: 'no_torrents_found' });
    }

    // Only resolve the single best candidate to keep 1-vCPU VPS fast and responsive
    const primaryCand = candidates[0];
    const resolvedStreams = [];
    if (primaryCand) {
      try {
        const rec = await getOrCreateEngine(primaryCand.magnet, 7500);
        const picked = pickVideoFile(rec.engine.files, season, episode);
        if (picked) {
          const isMp4 = /\.mp4$/i.test(picked.file.name);
          rec.engine.files.forEach((f, i) => {
            if (i !== picked.idx) f.deselect();
          });
          picked.file.select();
          const probed = await probeMediaMeta(picked.file);
          const badCodecs = ['ac3', 'eac3', 'dts', 'truehd', 'mlp'];
          const goodCodecs = ['aac', 'mp3', 'opus', 'vorbis'];
          let needsRemux = false;
          if (badCodecs.includes(probed.audioCodec)) {
            needsRemux = true;
          } else if (goodCodecs.includes(probed.audioCodec)) {
            needsRemux = false;
          } else if (!isMp4 && /\b(ac3|eac3|ddp?5\.1|dd5\.1|dts|truehd|atmos)\b/i.test(picked.file.name)) {
            needsRemux = true;
          }
          resolvedStreams.push({
            infoHash: rec.hash,
            fileIndex: picked.idx,
            fileName: picked.file.name,
            size: picked.file.length,
            quality: primaryCand.quality || '720p',
            source: primaryCand.source,
            seeds: primaryCand.seeds,
            isMp4,
            needsRemux,
            audioCodec: probed.audioCodec || (isMp4 ? 'aac' : ''),
            durationSec: probed.durationSec || 0,
          });
        }
      } catch (err) {
        console.warn(`[resolve] candidate failed (${primaryCand.title}):`, err.message);
      }
    }

    res.json({ ok: resolvedStreams.length > 0, streams: resolvedStreams, dubs });
  } catch (err) {
    res.status(500).json({ ok: false, error: err.message });
  }
});

app.post('/resolve-magnet', async (req, res) => {
  try {
    const { magnet, infoHash, season = 0, episode = 0, quality = '720p', source = 'Dub' } = req.body || {};
    const targetMagnet = magnet || (infoHash ? `magnet:?xt=urn:btih:${String(infoHash).toLowerCase()}${DEFAULT_TRACKERS}` : '');
    if (!targetMagnet) return res.status(400).json({ ok: false, error: 'Missing magnet or infoHash' });

    const rec = await getOrCreateEngine(targetMagnet, 14000);
    const picked = pickVideoFile(rec.engine.files, season, episode);
    if (!picked) return res.json({ ok: false, streams: [] });

    const isMp4 = /\.mp4$/i.test(picked.file.name);
    rec.engine.files.forEach((f, i) => {
      if (i !== picked.idx) f.deselect();
    });
    picked.file.select();
    const probed = await probeMediaMeta(picked.file);
    const badCodecs = ['ac3', 'eac3', 'dts', 'truehd', 'mlp'];
    const goodCodecs = ['aac', 'mp3', 'opus', 'vorbis'];
    const needsRemux = badCodecs.includes(probed.audioCodec)
      ? true
      : goodCodecs.includes(probed.audioCodec)
      ? false
      : (!isMp4 && /\b(ac3|eac3|ddp?5\.1|dd5\.1|dts|truehd|atmos)\b/i.test(picked.file.name));

    res.json({
      ok: true,
      streams: [
        {
          infoHash: rec.hash,
          fileIndex: picked.idx,
          fileName: picked.file.name,
          size: picked.file.length,
          quality,
          source,
          isMp4,
          needsRemux,
          audioCodec: probed.audioCodec || (isMp4 ? 'aac' : ''),
          durationSec: probed.durationSec || 0,
        },
      ],
    });
  } catch (err) {
    res.status(500).json({ ok: false, error: err.message });
  }
});

app.get('/stream/:infoHash/:fileIndex', async (req, res) => {
  const hash = String(req.params.infoHash || '').toLowerCase();
  const fileIndex = Number(req.params.fileIndex);
  const remux = req.query.remux === '1';

  let rec = engines.get(hash);
  if (!rec || !rec.ready) {
    try {
      const magnet = magnetByHash.get(hash) || `magnet:?xt=urn:btih:${hash}${DEFAULT_TRACKERS}`;
      rec = await getOrCreateEngine(magnet, 10000);
    } catch (err) {
      return res.status(404).json({ error: `Torrent session unavailable: ${err.message}` });
    }
  }

  const file = rec.engine.files[fileIndex];
  if (!file) {
    return res.status(404).json({ error: 'File index not found' });
  }
  rec.engine.files.forEach((f, i) => {
    if (i !== fileIndex) f.deselect();
  });
  file.select();

  rec.lastAccess = Date.now();
  rec.activeStreams += 1;

  let cleaned = false;
  const onDone = () => {
    if (cleaned) return;
    cleaned = true;
    rec.activeStreams = Math.max(0, rec.activeStreams - 1);
    rec.lastAccess = Date.now();
  };

  if (remux) {
    res.writeHead(200, {
      'Content-Type': 'video/mp4',
      'Transfer-Encoding': 'chunked',
      'Cache-Control': 'no-cache',
    });
    if (typeof res.flushHeaders === 'function') res.flushHeaders();
    const stream = file.createReadStream();
    const ff = spawn('ffmpeg', [
      '-hide_banner',
      '-loglevel', 'error',
      '-analyzeduration', '500000',
      '-probesize', '500000',
      '-i', 'pipe:0',
      '-c:v', 'copy',
      '-c:a', 'aac',
      '-ac', '2',
      '-b:a', '128k',
      '-movflags', 'frag_keyframe+empty_moov+default_base_moof',
      '-f', 'mp4',
      'pipe:1',
    ]);

    stream.pipe(ff.stdin);
    ff.stdout.pipe(res);

    const cleanup = () => {
      onDone();
      try { stream.destroy(); } catch {}
      try { ff.kill('SIGKILL'); } catch {}
    };
    req.on('close', cleanup);
    ff.on('close', cleanup);
    stream.on('error', cleanup);
    return;
  }

  const total = file.length;
  const ext = path.extname(file.name).toLowerCase();
  const contentType = ext === '.mkv' ? 'video/x-matroska' : ext === '.webm' ? 'video/webm' : 'video/mp4';

  const rangeHeader = req.headers.range;
  const MAX_RANGE_CHUNK = 2 * 1024 * 1024; // 2 MB cap per 206 chunk prevents 2GB open pipes & lets moov/seek finish fast
  if (rangeHeader) {
    const match = rangeHeader.replace(/bytes=/, '').split('-');
    const start = parseInt(match[0], 10);
    const requestedEnd = match[1] ? Math.min(parseInt(match[1], 10), total - 1) : total - 1;
    const end = Math.min(requestedEnd, start + MAX_RANGE_CHUNK - 1, total - 1);

    if (isNaN(start) || start >= total || end < start) {
      onDone();
      return res.status(416).set('Content-Range', `bytes */${total}`).end();
    }

    const chunkSize = end - start + 1;
    res.writeHead(206, {
      'Content-Range': `bytes ${start}-${end}/${total}`,
      'Accept-Ranges': 'bytes',
      'Content-Length': chunkSize,
      'Content-Type': contentType,
    });

    const stream = file.createReadStream({ start, end });
    stream.pipe(res);
    req.on('close', () => {
      onDone();
      try { stream.destroy(); } catch {}
    });
    stream.on('end', onDone);
    stream.on('error', onDone);
  } else {
    res.writeHead(200, {
      'Accept-Ranges': 'bytes',
      'Content-Length': total,
      'Content-Type': contentType,
    });
    const stream = file.createReadStream();
    stream.pipe(res);
    req.on('close', () => {
      onDone();
      try { stream.destroy(); } catch {}
    });
    stream.on('end', onDone);
    stream.on('error', onDone);
  }
});

app.listen(PORT, '127.0.0.1', () => {
  console.log(`MovieVerse torrent-bridge listening on 127.0.0.1:${PORT} (cache: ${CACHE_DIR})`);
});
