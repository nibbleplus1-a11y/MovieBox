const express = require('express');
const torrentStream = require('torrent-stream');
const fs = require('fs');
const path = require('path');
const { spawn } = require('child_process');
const { findCandidates, findDubs } = require('./scrapers');
const { inspectMedia, validateAndClassify, normalizeLangTag } = require('./media_inspector');
const { HlsManager } = require('./hls_manager');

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
const hlsManager = new HlsManager(CACHE_DIR);

const EXCLUDE_VIDEO_RE = /\b(sample|trailer|featurette|bonus|extras?|deleted[.\s_-]*scenes?|promo)\b/i;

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

function pickVideoFile(files, season, episode, isSeries = false) {
  const videoFiles = (files || [])
    .map((f, idx) => ({ file: f, idx }))
    .filter((x) => VIDEO_EXT_RE.test(x.file.name) && !EXCLUDE_VIDEO_RE.test(x.file.name));

  if (videoFiles.length === 0) return { picked: null, reason: 'video_missing' };

  const seNum = Number(season || 0);
  const epNum = Number(episode || 0);
  if (isSeries || seNum > 0 || epNum > 0) {
    const targetSe = Math.max(1, seNum);
    const targetEp = Math.max(1, epNum);
    const sePad = String(targetSe).padStart(2, '0');
    const epPad = String(targetEp).padStart(2, '0');
    const patterns = [
      new RegExp(`s0?${targetSe}[\\s._-]*e0?${targetEp}(?!\\d)`, 'i'),
      new RegExp(`s${sePad}[\\s._-]*e${epPad}(?!\\d)`, 'i'),
      new RegExp(`\\b0?${targetSe}x0?${targetEp}(?!\\d)`, 'i'),
      new RegExp(`season\\s*0?${targetSe}\\b[^\\n]*episode\\s*0?${targetEp}(?!\\d)`, 'i'),
    ];
    const folderSeasonRe = new RegExp(`(?:season\\s*0?${targetSe}\\b|\\bs${sePad}\\b|\\bs0?${targetSe}\\b)`, 'i');
    const epOnlyRe = new RegExp(`(?:^|[\\s._\\-/\\\\])(?:e|ep|episode)[\\s._-]*0?${targetEp}(?!\\d)`, 'i');

    for (const pat of patterns) {
      const hit = videoFiles.find((x) => pat.test(x.file.name));
      if (hit) return { picked: hit, reason: 'matched' };
    }
    const folderHit = videoFiles.find((x) => folderSeasonRe.test(x.file.name) && epOnlyRe.test(x.file.name));
    if (folderHit) return { picked: folderHit, reason: 'matched' };

    // Never fall back to largest file for a series/season pack
    return { picked: null, reason: 'requested_episode_not_found' };
  }

  // Movie: largest verified video file (excluding samples/extras)
  videoFiles.sort((a, b) => b.file.length - a.file.length);
  return { picked: videoFiles[0], reason: 'matched' };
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

async function resolveCandidateList(candidates, opts = {}) {
  const {
    season = 0,
    episode = 0,
    isSeries = false,
    preferredLang = null,
    maxRetries = 4,
    getEngineFn = (m) => getOrCreateEngine(m, 7500),
    inspectFn = (f) => inspectMedia(f, 8000),
  } = opts;

  const diagnostics = [];
  if (!Array.isArray(candidates) || candidates.length === 0) {
    return { ok: false, reason: 'no_torrents_found', streams: [], diagnostics };
  }

  const prefNorm = preferredLang ? normalizeLangTag(preferredLang).name : null;
  let lastFailureReason = 'torrent_metadata_unavailable';

  const limit = Math.min(candidates.length, maxRetries);
  for (let i = 0; i < limit; i += 1) {
    const cand = candidates[i];
    const diag = {
      retry: i + 1,
      source: cand.source,
      title: cand.title,
      seeds: cand.seeds,
      requestedEpisode: isSeries ? `S${season}E${episode}` : 'movie',
    };
    let rec;
    try {
      rec = await getEngineFn(cand.magnet);
    } catch (err) {
      lastFailureReason = 'torrent_metadata_unavailable';
      diag.rejectionReason = `${lastFailureReason}: ${err.message}`;
      diagnostics.push(diag);
      console.warn('[torrent-bridge] reject', JSON.stringify(diag));
      continue;
    }

    const pickRes = pickVideoFile(rec.engine.files, season, episode, isSeries);
    if (!pickRes.picked) {
      lastFailureReason = pickRes.reason || 'requested_episode_not_found';
      diag.rejectionReason = lastFailureReason;
      diagnostics.push(diag);
      console.warn('[torrent-bridge] reject', JSON.stringify(diag));
      continue;
    }

    const picked = pickRes.picked;
    diag.selectedFile = picked.file.name;
    rec.engine.files.forEach((f, idx) => {
      if (idx !== picked.idx) f.deselect();
    });
    picked.file.select();

    const inspection = await inspectFn(picked.file);
    diag.container = inspection.format?.format_name || null;
    diag.videoCodec = inspection.video?.codec_name || null;
    diag.audioCount = (inspection.audioStreams || []).length;
    diag.audioCodecs = (inspection.audioStreams || []).map((a) => a.codec_name);
    diag.audioLanguages = (inspection.audioStreams || []).map((a) => a.language_name || a.language_code);
    diag.duration = inspection.duration || 0;

    const check = validateAndClassify(inspection, { requireAudio: true });
    if (!check.valid) {
      lastFailureReason = check.reason;
      diag.rejectionReason = check.reason;
      diagnostics.push(diag);
      console.warn('[torrent-bridge] reject', JSON.stringify(diag));
      continue;
    }

    if (prefNorm) {
      const hasLang = inspection.audioStreams.some(
        (a) => a.language_name && a.language_name.toLowerCase() === prefNorm.toLowerCase()
      );
      if (!hasLang) {
        lastFailureReason = 'requested_language_unavailable';
        diag.rejectionReason = lastFailureReason;
        diagnostics.push(diag);
        console.warn('[torrent-bridge] reject', JSON.stringify(diag));
        continue;
      }
    }

    diag.status = 'media_successfully_verified';
    diag.playbackMode = check.playbackMode;
    diagnostics.push(diag);
    console.log('[torrent-bridge] verified', JSON.stringify(diag));

    const firstAudio = inspection.audioStreams[0];
    return {
      ok: true,
      reason: 'media_successfully_verified',
      diagnostics,
      streams: [
        {
          infoHash: rec.hash,
          fileIndex: picked.idx,
          fileName: picked.file.name,
          size: picked.file.length,
          quality: cand.quality || '720p',
          source: cand.source,
          seeds: cand.seeds,
          playbackMode: check.playbackMode,
          needsRemux: check.playbackMode === 'hls_remux',
          container: inspection.format.format_name,
          videoCodec: inspection.video.codec_name,
          audioCodec: firstAudio.codec_name,
          durationSec: inspection.duration,
          audioTracks: inspection.audioStreams,
          inspection,
        },
      ],
    };
  }

  return { ok: false, reason: lastFailureReason, streams: [], diagnostics };
}

app.post('/resolve', async (req, res) => {
  try {
    const { title, year, type, season = 0, episode = 0, imdbId, preferredLang } = req.body || {};
    if (!title) return res.status(400).json({ ok: false, error: 'Missing title' });
    const isSeries = type === 'series' || Number(season) > 0 || Number(episode) > 0;

    const [candidates, dubs] = await Promise.all([
      findCandidates({ title, year, type, season, episode, imdbId, preferredLang }),
      findDubs({ title, year, type, season, episode }).catch(() => []),
    ]);
    const resolved = await resolveCandidateList(candidates, { season, episode, isSeries, preferredLang });
    res.json({ ...resolved, dubs });
  } catch (err) {
    res.status(500).json({ ok: false, reason: 'internal_error', error: err.message, streams: [], dubs: [] });
  }
});

app.post('/resolve-magnet', async (req, res) => {
  try {
    const { magnet, infoHash, season = 0, episode = 0, quality = '720p', source = 'Dub', preferredLang = null, isSeries = false } = req.body || {};
    const targetMagnet = magnet || (infoHash ? `magnet:?xt=urn:btih:${String(infoHash).toLowerCase()}${DEFAULT_TRACKERS}` : '');
    if (!targetMagnet) return res.status(400).json({ ok: false, error: 'Missing magnet or infoHash' });

    const seriesFlag = Boolean(isSeries || Number(season) > 0 || Number(episode) > 0);
    const resolved = await resolveCandidateList(
      [{ magnet: targetMagnet, quality, source, title: source, seeds: 1 }],
      {
        season,
        episode,
        isSeries: seriesFlag,
        preferredLang,
        maxRetries: 1,
        getEngineFn: (m) => getOrCreateEngine(m, 14000),
      }
    );
    res.json(resolved);
  } catch (err) {
    res.status(500).json({ ok: false, reason: 'internal_error', error: err.message, streams: [] });
  }
});

app.get('/hls/:infoHash/:fileIndex/:audioIndex/index.m3u8', async (req, res) => {
  try {
    const hash = String(req.params.infoHash || '').toLowerCase();
    const fileIndex = Number(req.params.fileIndex);
    const audioIndex = Number(req.params.audioIndex);
    let rec = engines.get(hash);
    if (!rec || !rec.ready) {
      const magnet = magnetByHash.get(hash) || `magnet:?xt=urn:btih:${hash}${DEFAULT_TRACKERS}`;
      rec = await getOrCreateEngine(magnet, 10000);
    }
    const file = rec.engine.files[fileIndex];
    if (!file) return res.status(404).send('File not found');
    const inspection = await inspectMedia(file, 8000);
    const check = validateAndClassify(inspection, { requireAudio: true });
    if (!check.valid) return res.status(422).send(check.reason);

    const hasIdx = inspection.audioStreams.some((a) => a.index === audioIndex);
    const chosenIdx = hasIdx ? audioIndex : inspection.audioStreams[0].index;
    const sessionKey = `${hash}_${fileIndex}_${chosenIdx}`;
    const session = hlsManager.getOrCreateSession({
      sessionKey,
      fileOrPath: file,
      duration: inspection.duration,
      videoCodec: inspection.video.codec_name,
      audioStreamIndex: chosenIdx,
    });
    res.setHeader('Content-Type', 'application/vnd.apple.mpegurl');
    res.setHeader('Cache-Control', 'no-cache');
    res.send(hlsManager.buildVodPlaylist(session));
  } catch (err) {
    res.status(500).send(err.message);
  }
});

app.get('/hls/:infoHash/:fileIndex/:audioIndex/seg_:segIdx.ts', async (req, res) => {
  try {
    const hash = String(req.params.infoHash || '').toLowerCase();
    const fileIndex = Number(req.params.fileIndex);
    const audioIndex = Number(req.params.audioIndex);
    const segIdx = parseInt(req.params.segIdx, 10);
    if (Number.isNaN(segIdx) || segIdx < 0) return res.status(400).send('Invalid segment');
    const sessionKey = `${hash}_${fileIndex}_${audioIndex}`;
    const session = hlsManager.sessions.get(sessionKey);
    if (!session) return res.status(404).send('HLS session expired');
    const buf = await hlsManager.getSegmentBuffer(session, segIdx);
    res.setHeader('Content-Type', 'video/mp2t');
    res.setHeader('Content-Length', buf.length);
    res.send(buf);
  } catch (err) {
    res.status(500).send(err.message);
  }
});

app.delete('/hls/:sessionPrefix', (req, res) => {
  const prefix = String(req.params.sessionPrefix || '');
  for (const key of Array.from(hlsManager.sessions.keys())) {
    if (key.startsWith(prefix)) hlsManager.destroySession(key);
  }
  res.json({ ok: true });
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

if (require.main === module) {
  app.listen(PORT, '127.0.0.1', () => {
    console.log(`MovieVerse torrent-bridge listening on 127.0.0.1:${PORT} (cache: ${CACHE_DIR})`);
  });
}

module.exports = { app, pickVideoFile, resolveCandidateList, hlsManager };
