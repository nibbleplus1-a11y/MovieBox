const http = require('http');
const fs = require('fs');
const path = require('path');
const { spawn } = require('child_process');

const BROWSER_SAFE_VIDEO_CODECS = new Set(['h264', 'avc', 'avc1', 'vp8', 'vp9']);
const BROWSER_SAFE_AUDIO_CODECS = new Set(['aac', 'mp3', 'opus', 'vorbis', 'mp4a']);
const UNSUPPORTED_AUDIO_CODECS = new Set(['ac3', 'eac3', 'dts', 'truehd', 'mlp', 'dca', 'flac', 'pcm_s16le', 'pcm_s24le']);
const BROWSER_SAFE_CONTAINERS = new Set(['mp4', 'mov', 'm4v', 'webm']);

const LANG_CODE_MAP = {
  en: 'English', eng: 'English', english: 'English',
  hi: 'Hindi', hin: 'Hindi', hindi: 'Hindi',
  ur: 'Urdu', urd: 'Urdu', urdu: 'Urdu',
  ta: 'Tamil', tam: 'Tamil', tamil: 'Tamil',
  te: 'Telugu', tel: 'Telugu', telugu: 'Telugu',
  ml: 'Malayalam', mal: 'Malayalam',
  bn: 'Bengali', ben: 'Bengali',
  pa: 'Punjabi', pan: 'Punjabi',
  es: 'Spanish', spa: 'Spanish', esl: 'Spanish',
  fr: 'French', fre: 'French', fra: 'French',
  de: 'German', ger: 'German', deu: 'German',
  ja: 'Japanese', jpn: 'Japanese',
  ko: 'Korean', kor: 'Korean',
  zh: 'Chinese', chi: 'Chinese', zho: 'Chinese',
  ar: 'Arabic', ara: 'Arabic',
  ru: 'Russian', rus: 'Russian',
  pt: 'Portuguese', por: 'Portuguese',
  it: 'Italian', ita: 'Italian',
  id: 'Indonesian', ind: 'Indonesian',
};

function normalizeLangTag(raw) {
  const s = String(raw || '').trim().toLowerCase();
  if (!s || s === 'und' || s === 'unk' || s === 'unknown') return { code: 'und', name: null };
  if (LANG_CODE_MAP[s]) return { code: s, name: LANG_CODE_MAP[s] };
  return { code: s, name: s.charAt(0).toUpperCase() + s.slice(1) };
}

/**
 * Starts a short-lived local HTTP Range server for a torrent-stream file so ffprobe
 * can seek to trailing moov atoms in MP4 or cues in MKV without downloading the whole file.
 */
function withRangeUrl(fileOrPath, fn) {
  if (typeof fileOrPath === 'string') {
    return fn(fileOrPath);
  }
  const file = fileOrPath;
  const total = Number(file.length || 0);
  return new Promise((resolve, reject) => {
    const server = http.createServer((req, res) => {
      const range = req.headers.range;
      if (range) {
        const m = range.replace(/bytes=/, '').split('-');
        const start = parseInt(m[0], 10) || 0;
        const end = m[1] ? Math.min(parseInt(m[1], 10), total - 1) : Math.min(start + 1024 * 1024 - 1, total - 1);
        if (start >= total || end < start) {
          res.writeHead(416, { 'Content-Range': `bytes */${total}` });
          return res.end();
        }
        res.writeHead(206, {
          'Content-Range': `bytes ${start}-${end}/${total}`,
          'Accept-Ranges': 'bytes',
          'Content-Length': end - start + 1,
          'Content-Type': 'application/octet-stream',
        });
        const rs = file.createReadStream({ start, end });
        rs.on('error', () => { try { res.end(); } catch {} });
        req.on('close', () => { try { rs.destroy(); } catch {} });
        rs.pipe(res);
      } else {
        res.writeHead(200, {
          'Accept-Ranges': 'bytes',
          'Content-Length': total,
          'Content-Type': 'application/octet-stream',
        });
        const rs = file.createReadStream();
        rs.on('error', () => { try { res.end(); } catch {} });
        req.on('close', () => { try { rs.destroy(); } catch {} });
        rs.pipe(res);
      }
    });
    server.listen(0, '127.0.0.1', async () => {
      const addr = server.address();
      const url = `http://127.0.0.1:${addr.port}/media`;
      try {
        const result = await fn(url);
        resolve(result);
      } catch (err) {
        reject(err);
      } finally {
        try { server.close(); } catch {}
      }
    });
    server.on('error', reject);
  });
}

/**
 * Inspects a local media file path or torrent-stream file via seekable FFprobe JSON output.
 * Never fabricates codecs or audio presence on failure/timeout.
 */
async function inspectMedia(fileOrPath, timeoutMs = 8000) {
  return withRangeUrl(fileOrPath, (inputTarget) => new Promise((resolve) => {
    let settled = false;
    const finish = (res) => {
      if (settled) return;
      settled = true;
      resolve(res);
    };

    const ff = spawn('ffprobe', [
      '-v', 'error',
      '-print_format', 'json',
      '-show_format',
      '-show_streams',
      '-analyzeduration', '4000000',
      '-probesize', '4000000',
      inputTarget,
    ]);

    const timer = setTimeout(() => {
      try { ff.kill('SIGKILL'); } catch {}
      finish({ verified: false, reason: 'ffprobe_timeout', format: null, duration: 0, video: null, audioStreams: [] });
    }, timeoutMs);

    let stdout = '';
    let stderr = '';
    ff.stdout.on('data', (d) => { stdout += d.toString(); });
    ff.stderr.on('data', (d) => { stderr += d.toString(); });
    ff.on('error', (err) => {
      clearTimeout(timer);
      finish({ verified: false, reason: `ffprobe_spawn_error:${err.message}`, format: null, duration: 0, video: null, audioStreams: [] });
    });

    ff.on('close', (code) => {
      clearTimeout(timer);
      if (code !== 0 && !stdout.trim()) {
        return finish({
          verified: false,
          reason: 'ffprobe_failure',
          detail: stderr.slice(0, 200),
          format: null,
          duration: 0,
          video: null,
          audioStreams: [],
        });
      }
      let parsed;
      try {
        parsed = JSON.parse(stdout || '{}');
      } catch {
        return finish({ verified: false, reason: 'ffprobe_malformed_json', format: null, duration: 0, video: null, audioStreams: [] });
      }

      const fmt = parsed.format || {};
      const streams = Array.isArray(parsed.streams) ? parsed.streams : [];
      const formatName = String(fmt.format_name || '').toLowerCase();
      const duration = Number(fmt.duration || 0);

      let video = null;
      const audioStreams = [];
      let audioOrdinal = 0;

      for (const s of streams) {
        if (s.codec_type === 'video' && !video) {
          // Ignore attached cover art / mjpeg thumbnails
          if (s.disposition && s.disposition.attached_pic) continue;
          video = {
            index: Number(s.index),
            codec_name: String(s.codec_name || '').toLowerCase(),
            width: Number(s.width || 0),
            height: Number(s.height || 0),
          };
        } else if (s.codec_type === 'audio') {
          const tags = s.tags || {};
          const disp = s.disposition || {};
          const rawLang = tags.language || tags.LANGUAGE || '';
          const norm = normalizeLangTag(rawLang);
          const titleTag = String(tags.title || tags.TITLE || tags.handler_name || '').trim();
          const isCommentary = Boolean(disp.comment) || /\bcommentary\b/i.test(titleTag);
          const isAd = Boolean(disp.visual_impaired) || /\b(audio description|descriptive|\[ad\])\b/i.test(titleTag);
          audioStreams.push({
            index: Number(s.index),
            audioOrdinal,
            codec_name: String(s.codec_name || '').toLowerCase(),
            language_code: norm.code,
            language_name: norm.name,
            title: titleTag,
            channels: Number(s.channels || 0),
            channel_layout: String(s.channel_layout || '').toLowerCase(),
            sample_rate: Number(s.sample_rate || 0),
            is_default: Boolean(disp.default),
            is_forced: Boolean(disp.forced),
            is_commentary: isCommentary,
            is_audio_description: isAd,
            verified: true,
          });
          audioOrdinal += 1;
        }
      }

      const finalDur = Number.isFinite(duration) && duration > 0
        ? Math.round(duration * 10) / 10
        : 0;

      finish({
        verified: Boolean(formatName && streams.length > 0),
        reason: 'inspected',
        format: {
          format_name: formatName,
          duration: finalDur,
          size: Number(fmt.size || 0),
        },
        duration: finalDur,
        video,
        audioStreams,
      });
    });
  }));
}

/**
 * Validates an FFprobe inspection against playback requirements.
 * Returns { valid: boolean, reason: string, playbackMode: 'direct'|'hls_remux'|null }
 */
function validateAndClassify(inspection, { requireAudio = true } = {}) {
  if (!inspection || !inspection.verified) {
    return { valid: false, reason: inspection?.reason || 'ffprobe_failure', playbackMode: null };
  }
  if (!inspection.video || !inspection.video.codec_name) {
    return { valid: false, reason: 'video_missing', playbackMode: null };
  }
  if (requireAudio && (!inspection.audioStreams || inspection.audioStreams.length === 0)) {
    return { valid: false, reason: 'audio_missing', playbackMode: null };
  }
  if (!inspection.duration || inspection.duration <= 0) {
    return { valid: false, reason: 'invalid_duration', playbackMode: null };
  }

  const containerParts = String(inspection.format?.format_name || '').split(',').map((x) => x.trim());
  const isBrowserSafeContainer = containerParts.some((c) => BROWSER_SAFE_CONTAINERS.has(c));
  const isBrowserSafeVideo = BROWSER_SAFE_VIDEO_CODECS.has(inspection.video.codec_name);

  if (!isBrowserSafeVideo && inspection.video.codec_name !== 'hevc' && inspection.video.codec_name !== 'h265') {
    // Still convertible only if h264/hevc; exotic codecs without conversion path are rejected
    if (!['mpeg4', 'vp9', 'av1'].includes(inspection.video.codec_name)) {
      return { valid: false, reason: 'unsupported_codec', playbackMode: null };
    }
  }

  const audioCount = inspection.audioStreams.length;
  const firstAudio = inspection.audioStreams[0];
  const firstAudioSafe = firstAudio && BROWSER_SAFE_AUDIO_CODECS.has(firstAudio.codec_name);

  // Direct Range playback ONLY when single-track (or browser-safe MP4/WebM) with H264 + AAC/MP3
  if (isBrowserSafeContainer && isBrowserSafeVideo && firstAudioSafe && audioCount === 1) {
    return { valid: true, reason: 'media_successfully_verified', playbackMode: 'direct' };
  }

  // Multi-audio tracks, MKV container, or AC3/EAC3/DTS -> seekable HLS with track mapping + AAC audio
  return { valid: true, reason: 'media_successfully_verified', playbackMode: 'hls_remux' };
}

module.exports = {
  inspectMedia,
  validateAndClassify,
  withRangeUrl,
  normalizeLangTag,
  BROWSER_SAFE_AUDIO_CODECS,
  UNSUPPORTED_AUDIO_CODECS,
};
