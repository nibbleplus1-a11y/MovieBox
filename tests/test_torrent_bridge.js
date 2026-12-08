const assert = require('assert');
const fs = require('fs');
const os = require('os');
const path = require('path');
const { execFileSync } = require('child_process');

const { inspectMedia, validateAndClassify } = require('../torrent-bridge/media_inspector');
const { HlsManager } = require('../torrent-bridge/hls_manager');
const { isTorrentTitleMatch, DUB_LANG_RULES } = require('../torrent-bridge/scrapers');
const { pickVideoFile, resolveCandidateList } = require('../torrent-bridge/server');

const tmpDir = fs.mkdtempSync(path.join(os.tmpdir(), 'mv-bridge-test-'));

function makeFixture(filename, args) {
  const outPath = path.join(tmpDir, filename);
  execFileSync('ffmpeg', ['-y', '-hide_banner', '-loglevel', 'error', ...args, outPath]);
  return outPath;
}

async function run() {
  console.log('Generating real FFmpeg test fixtures in', tmpDir);

  // Test A: Silent MP4 (video only, 0 audio streams)
  const silentMp4 = makeFixture('silent.mp4', [
    '-f', 'lavfi', '-i', 'color=c=black:s=320x240:d=3',
    '-c:v', 'libx264', '-pix_fmt', 'yuv420p',
  ]);
  const silentInsp = await inspectMedia(silentMp4);
  const silentCheck = validateAndClassify(silentInsp, { requireAudio: true });
  assert.strictEqual(silentInsp.verified, true);
  assert.strictEqual(silentInsp.audioStreams.length, 0);
  assert.strictEqual(silentCheck.valid, false);
  assert.strictEqual(silentCheck.reason, 'audio_missing');
  console.log('PASS Test A1: Silent torrent rejected (reason=audio_missing)');

  // Test B: Valid H.264/AAC MP4
  const validMp4 = makeFixture('valid_aac.mp4', [
    '-f', 'lavfi', '-i', 'color=c=blue:s=320x240:d=4',
    '-f', 'lavfi', '-i', 'sine=frequency=440:duration=4',
    '-c:v', 'libx264', '-pix_fmt', 'yuv420p', '-c:a', 'aac',
  ]);
  const validInsp = await inspectMedia(validMp4);
  const validCheck = validateAndClassify(validInsp, { requireAudio: true });
  assert.strictEqual(validInsp.verified, true);
  assert.strictEqual(validInsp.video.codec_name, 'h264');
  assert.strictEqual(validInsp.audioStreams.length, 1);
  assert.strictEqual(validInsp.audioStreams[0].codec_name, 'aac');
  assert(validInsp.duration >= 3.5 && validInsp.duration <= 4.5);
  assert.strictEqual(validCheck.valid, true);
  assert.strictEqual(validCheck.playbackMode, 'direct');
  console.log('PASS Test B: Valid H.264/AAC MP4 verified for direct playback, duration=', validInsp.duration);

  // Test A2: Retry next candidate when candidate 0 is silent & candidate 1 is valid
  const retryRes = await resolveCandidateList(
    [
      { source: 'Mock1', title: 'Silent.Movie.2024.1080p', seeds: 50, magnet: 'magnet:?xt=urn:btih:1111111111111111111111111111111111111111' },
      { source: 'Mock2', title: 'Valid.Movie.2024.1080p.AAC', seeds: 20, magnet: 'magnet:?xt=urn:btih:2222222222222222222222222222222222222222' },
    ],
    {
      getEngineFn: async (m) => ({
        hash: m.includes('1111') ? '1111' : '2222',
        engine: {
          files: [{
            name: m.includes('1111') ? 'silent.mp4' : 'valid_aac.mp4',
            length: fs.statSync(m.includes('1111') ? silentMp4 : validMp4).size,
            select: () => {},
            deselect: () => {},
            _localPath: m.includes('1111') ? silentMp4 : validMp4,
          }],
        },
      }),
      inspectFn: async (f) => inspectMedia(f._localPath),
    }
  );
  assert.strictEqual(retryRes.ok, true);
  assert.strictEqual(retryRes.streams[0].infoHash, '2222');
  assert.strictEqual(retryRes.diagnostics[0].rejectionReason, 'audio_missing');
  console.log('PASS Test A2: Resolver rejected silent candidate 0 and succeeded on candidate 1');

  // Test C: Unsupported AC3 MKV -> hls_remux + seekable VOD playlist + segment generation
  const ac3Mkv = makeFixture('unsupported_ac3.mkv', [
    '-f', 'lavfi', '-i', 'color=c=red:s=320x240:d=6',
    '-f', 'lavfi', '-i', 'sine=frequency=520:duration=6',
    '-c:v', 'libx264', '-pix_fmt', 'yuv420p', '-c:a', 'ac3', '-b:a', '192k',
  ]);
  const ac3Insp = await inspectMedia(ac3Mkv);
  const ac3Check = validateAndClassify(ac3Insp, { requireAudio: true });
  assert.strictEqual(ac3Insp.audioStreams[0].codec_name, 'ac3');
  assert.strictEqual(ac3Check.valid, true);
  assert.strictEqual(ac3Check.playbackMode, 'hls_remux');

  const hlsMgr = new HlsManager(tmpDir);
  const ses = hlsMgr.getOrCreateSession({
    sessionKey: 'test_ac3',
    fileOrPath: ac3Mkv,
    duration: ac3Insp.duration,
    videoCodec: ac3Insp.video.codec_name,
    audioStreamIndex: ac3Insp.audioStreams[0].index,
  });
  const m3u8 = hlsMgr.buildVodPlaylist(ses);
  assert(m3u8.includes('#EXT-X-PLAYLIST-TYPE:VOD'));
  assert(m3u8.includes('#EXT-X-ENDLIST'));
  assert(m3u8.includes('seg_00001.ts'));
  // Seek directly to segment 1 (t=4s) and verify MPEG-TS output
  const seg1Buf = await hlsMgr.getSegmentBuffer(ses, 1);
  assert(seg1Buf.length > 1000, 'Seeked HLS segment must be non-empty');
  console.log('PASS Test C: AC3 MKV detected, classified hls_remux, VOD HLS seek segment rendered:', seg1Buf.length, 'bytes');

  // Test D: Multi-audio MKV (Hindi + English)
  const multiMkv = makeFixture('multi_audio.mkv', [
    '-f', 'lavfi', '-i', 'color=c=green:s=320x240:d=4',
    '-f', 'lavfi', '-i', 'sine=frequency=330:duration=4',
    '-f', 'lavfi', '-i', 'sine=frequency=660:duration=4',
    '-map', '0:v:0', '-map', '1:a:0', '-map', '2:a:0',
    '-c:v', 'libx264', '-pix_fmt', 'yuv420p',
    '-c:a:0', 'aac', '-metadata:s:a:0', 'language=hin', '-metadata:s:a:0', 'title=Hindi',
    '-c:a:1', 'aac', '-metadata:s:a:1', 'language=eng', '-metadata:s:a:1', 'title=English',
  ]);
  const multiInsp = await inspectMedia(multiMkv);
  const multiCheck = validateAndClassify(multiInsp, { requireAudio: true });
  assert.strictEqual(multiInsp.audioStreams.length, 2);
  assert.strictEqual(multiInsp.audioStreams[0].language_name, 'Hindi');
  assert.strictEqual(multiInsp.audioStreams[1].language_name, 'English');
  assert.strictEqual(multiCheck.playbackMode, 'hls_remux');

  const sesHin = hlsMgr.getOrCreateSession({
    sessionKey: 'multi_hi',
    fileOrPath: multiMkv,
    duration: multiInsp.duration,
    videoCodec: multiInsp.video.codec_name,
    audioStreamIndex: multiInsp.audioStreams[0].index,
  });
  const sesEng = hlsMgr.getOrCreateSession({
    sessionKey: 'multi_en',
    fileOrPath: multiMkv,
    duration: multiInsp.duration,
    videoCodec: multiInsp.video.codec_name,
    audioStreamIndex: multiInsp.audioStreams[1].index,
  });
  const bufHi = await hlsMgr.getSegmentBuffer(sesHin, 0);
  const bufEn = await hlsMgr.getSegmentBuffer(sesEng, 0);
  assert(bufHi.length > 500 && bufEn.length > 500);
  console.log('PASS Test D: Multi-audio MKV detected Hindi & English tracks and muxed both via exact stream indexes');

  // Test E: Game of Thrones S01E01 strict episode selection
  const gotFiles = [
    { name: 'Game.of.Thrones.S01/Sample.S01E01.mkv', length: 50_000_000 },
    { name: 'Game.of.Thrones.S01/Game.of.Thrones.S01E02.1080p.mkv', length: 2_000_000_000 },
    { name: 'Game.of.Thrones.S01/Game.of.Thrones.S01E01.720p.mkv', length: 900_000_000 },
  ];
  const gotPick = pickVideoFile(gotFiles, 1, 1, true);
  assert(gotPick.picked && gotPick.picked.file.name.includes('S01E01.720p.mkv'));
  const wrongPick = pickVideoFile([{ name: 'Game.of.Thrones.S01E02.1080p.mkv', length: 2_000_000_000 }], 1, 1, true);
  assert.strictEqual(wrongPick.picked, null);
  assert.strictEqual(wrongPick.reason, 'requested_episode_not_found');
  console.log('PASS Test E: GoT S01E01 matched cleanly, sample excluded, missing episode never falls back to E02');

  // Test G: Generic Dual Audio does NOT classify as Hindi
  const hindiRule = DUB_LANG_RULES.find((r) => r.language === 'Hindi');
  assert.strictEqual(hindiRule.re.test('Dhamaal.2007.Dual.Audio.1080p.mkv'), false);
  assert.strictEqual(hindiRule.re.test('Dhamaal.2007.Hindi.1080p.mp4'), true);
  assert.strictEqual(isTorrentTitleMatch('Dhamaal.2007.1080p.mp4', 'Dhamaal 4', null), false);
  assert.strictEqual(isTorrentTitleMatch('Dhamaal.4.2026.1080p.mp4', 'Dhamaal 4', null), true);
  console.log('PASS Test G: Dual Audio is never classified as Hindi, and Dhamaal vs Dhamaal 4 stay distinct');

  fs.rmSync(tmpDir, { recursive: true, force: true });
  console.log('ALL NODE BRIDGE TESTS PASSED!');
}

run().catch((err) => {
  console.error('TEST FAILED:', err);
  try { fs.rmSync(tmpDir, { recursive: true, force: true }); } catch {}
  process.exit(1);
});
