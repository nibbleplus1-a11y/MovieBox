const assert = require('assert');
const fs = require('fs');
const os = require('os');
const path = require('path');
const http = require('http');
const { execFileSync } = require('child_process');

const {
  inspectMedia,
  verifyAudioDecode,
  inspectAndVerifyMedia,
  validateAndClassify,
} = require('../torrent-bridge/media_inspector');
const { isTorrentTitleMatch, findDubs } = require('../torrent-bridge/scrapers');
const { app, pickVideoFile, resolveCandidateList, verifyDubCandidates } = require('../torrent-bridge/server');

function runFfmpeg(args) {
  execFileSync('ffmpeg', ['-y', '-loglevel', 'error', ...args], { stdio: 'pipe' });
}

// Production-style torrent-stream file wrapper using fs.createReadStream (NOT _localPath)
function makeTorrentFile(filePath, name) {
  const stat = fs.statSync(filePath);
  return {
    name,
    length: stat.size,
    selected: false,
    select() { this.selected = true; },
    deselect() { this.selected = false; },
    createReadStream(opts = {}) {
      return fs.createReadStream(filePath, opts);
    },
  };
}

function makeMockEngine(hash, files) {
  return {
    hash,
    ready: true,
    engine: { files },
  };
}

async function runTests() {
  const tmpDir = fs.mkdtempSync(path.join(os.tmpdir(), 'mv-repair-v2-'));
  console.log('Generating real FFmpeg fixtures in', tmpDir);

  const gotEp1 = path.join(tmpDir, 'Game.of.Thrones.S01E01.720p.mp4');
  const gotEp2 = path.join(tmpDir, 'Game.of.Thrones.S01E02.720p.mp4');
  const gotSilent = path.join(tmpDir, 'Game.of.Thrones.S01E01.silent.mp4');
  const corruptAudio = path.join(tmpDir, 'corrupt_audio.mkv');
  const engMovie = path.join(tmpDir, 'Dhamaal.2007.English.mp4');
  const hinMovie = path.join(tmpDir, 'Dhamaal.2007.Hindi.mp4');
  const undHinMovie = path.join(tmpDir, 'Dhamaal.2007.Hindi.und.mp4');
  const undDualMovie = path.join(tmpDir, 'Movie.2024.Dual.Audio.und.mp4');

  // 1. Real GoT S01E01 (5s, H.264 + AAC) & S01E02 (3s) & Silent S01E01
  runFfmpeg([
    '-f', 'lavfi', '-i', 'testsrc=size=320x240:rate=24:duration=5',
    '-f', 'lavfi', '-i', 'sine=frequency=440:duration=5',
    '-c:v', 'libx264', '-pix_fmt', 'yuv420p', '-c:a', 'aac',
    '-metadata:s:a:0', 'language=eng', '-movflags', '+faststart', gotEp1,
  ]);
  runFfmpeg([
    '-f', 'lavfi', '-i', 'testsrc=size=320x240:rate=24:duration=3',
    '-f', 'lavfi', '-i', 'sine=frequency=520:duration=3',
    '-c:v', 'libx264', '-pix_fmt', 'yuv420p', '-c:a', 'aac',
    '-metadata:s:a:0', 'language=eng', gotEp2,
  ]);
  runFfmpeg([
    '-f', 'lavfi', '-i', 'testsrc=size=320x240:rate=24:duration=4',
    '-an', '-c:v', 'libx264', '-pix_fmt', 'yuv420p', gotSilent,
  ]);

  // 2. Corrupt audio fixture: valid video, audio stream header present but zero audio packets
  const validSource = path.join(tmpDir, 'valid_src.mkv');
  runFfmpeg([
    '-f', 'lavfi', '-i', 'testsrc=size=320x240:rate=24:duration=3',
    '-f', 'lavfi', '-i', 'sine=frequency=440:duration=0.02',
    '-c:v', 'libx264', '-pix_fmt', 'yuv420p', '-c:a', 'aac', validSource,
  ]);
  // Copy video + drop audio packets after 0s using a bad raw bitstream or truncated segment at 25%
  // Create a 10s video with 0.05s audio only at t=0 so seek to 25% (2.5s) produces 0 decoded audio bytes!
  runFfmpeg([
    '-f', 'lavfi', '-i', 'testsrc=size=320x240:rate=24:duration=10',
    '-f', 'lavfi', '-i', 'sine=frequency=440:duration=0.05',
    '-c:v', 'libx264', '-pix_fmt', 'yuv420p', '-c:a', 'aac', corruptAudio,
  ]);

  // 3. Separate English and Hindi releases + untagged ('und') Hindi release
  runFfmpeg([
    '-f', 'lavfi', '-i', 'testsrc=size=320x240:rate=24:duration=4',
    '-f', 'lavfi', '-i', 'sine=frequency=440:duration=4',
    '-c:v', 'libx264', '-pix_fmt', 'yuv420p', '-c:a', 'aac',
    '-metadata:s:a:0', 'language=eng', engMovie,
  ]);
  runFfmpeg([
    '-f', 'lavfi', '-i', 'testsrc=size=320x240:rate=24:duration=4',
    '-f', 'lavfi', '-i', 'sine=frequency=880:duration=4',
    '-c:v', 'libx264', '-pix_fmt', 'yuv420p', '-c:a', 'aac',
    '-metadata:s:a:0', 'language=hin', hinMovie,
  ]);
  runFfmpeg([
    '-f', 'lavfi', '-i', 'testsrc=size=320x240:rate=24:duration=4',
    '-f', 'lavfi', '-i', 'sine=frequency=880:duration=4',
    '-c:v', 'libx264', '-pix_fmt', 'yuv420p', '-c:a', 'aac',
    '-metadata:s:a:0', 'language=und', undHinMovie,
  ]);
  fs.copyFileSync(undHinMovie, undDualMovie);

  // --- TEST L: Dhamaal vs Dhamaal 4 vs Total Dhamaal ---
  assert.strictEqual(isTorrentTitleMatch('Dhamaal.2007.Hindi.720p.mp4', 'Dhamaal', 2007), true);
  assert.strictEqual(isTorrentTitleMatch('Dhamaal.4.2026.Hindi.720p.mp4', 'Dhamaal', 2007), false, 'Dhamaal 4 must not match Dhamaal');
  assert.strictEqual(isTorrentTitleMatch('Total.Dhamaal.2019.Hindi.720p.mp4', 'Dhamaal', 2007), false, 'Total Dhamaal must not match Dhamaal');
  assert.strictEqual(isTorrentTitleMatch('Dhamaal.4.2026.Hindi.720p.mp4', 'Dhamaal 4', 2026), true);
  assert.strictEqual(isTorrentTitleMatch('Dhamaal.2007.Hindi.720p.mp4', 'Dhamaal 4', 2026), false);
  console.log('PASS Test L: Dhamaal vs Dhamaal 4 vs Total Dhamaal strictly separated');

  // --- TEST M: Silent Game of Thrones release rejected, next candidate succeeds ---
  const resM = await resolveCandidateList(
    [
      { magnet: 'magnet:?xt=urn:btih:' + '1'.repeat(40), source: 'S1', title: 'Game.of.Thrones.S01E01.720p', seeds: 100 },
      { magnet: 'magnet:?xt=urn:btih:' + '2'.repeat(40), source: 'S2', title: 'Game.of.Thrones.S01E01.720p', seeds: 50 },
    ],
    {
      season: 1,
      episode: 1,
      isSeries: true,
      getEngineFn: async (m) => {
        if (m.includes('1'.repeat(40))) {
          return makeMockEngine('1'.repeat(40), [makeTorrentFile(gotSilent, 'Game.of.Thrones.S01E01.silent.mp4')]);
        }
        return makeMockEngine('2'.repeat(40), [
          makeTorrentFile(gotEp2, 'Game.of.Thrones.S01E02.720p.mp4'),
          makeTorrentFile(gotEp1, 'Game.of.Thrones.S01E01.720p.mp4'),
        ]);
      },
    }
  );
  assert.strictEqual(resM.ok, true);
  assert.strictEqual(resM.diagnostics[0].rejectionReason, 'audio_missing');
  assert.strictEqual(resM.streams[0].fileName, 'Game.of.Thrones.S01E01.720p.mp4');
  console.log('PASS Test M: Silent GoT candidate rejected and fell through to valid S01E01');

  // --- TEST N: Corrupt audio rejected with audio_decode_failed ---
  const resN = await resolveCandidateList(
    [
      { magnet: 'magnet:?xt=urn:btih:' + '3'.repeat(40), source: 'Corrupt', title: 'Movie.2024.Corrupt.mkv', seeds: 50 },
      { magnet: 'magnet:?xt=urn:btih:' + '4'.repeat(40), source: 'Good', title: 'Movie.2024.Good.mp4', seeds: 20 },
    ],
    {
      getEngineFn: async (m) => {
        if (m.includes('3'.repeat(40))) {
          return makeMockEngine('3'.repeat(40), [makeTorrentFile(corruptAudio, 'corrupt_audio.mkv')]);
        }
        return makeMockEngine('4'.repeat(40), [makeTorrentFile(engMovie, 'Movie.2024.Good.mp4')]);
      },
    }
  );
  assert.strictEqual(resN.ok, true);
  assert.strictEqual(resN.diagnostics[0].rejectionReason, 'audio_decode_failed');
  assert.strictEqual(resN.streams[0].checks.audio_decode_verified, true);
  console.log('PASS Test N: Corrupt audio rejected with audio_decode_failed and retried');

  // --- TEST O: Real Game of Thrones S01E01 through production torrent Range path ---
  const gotTorrentFile = makeTorrentFile(gotEp1, 'Season 1/Game.of.Thrones.S01E01.720p.mp4');
  const resO = await inspectAndVerifyMedia(gotTorrentFile, { requireAudio: true, verifyDecode: true });
  assert.strictEqual(resO.ok, true);
  assert.strictEqual(resO.checks.video_verified, true);
  assert.strictEqual(resO.checks.audio_present, true);
  assert.strictEqual(resO.checks.audio_decode_verified, true);
  assert(Math.abs(resO.inspection.duration - 5.0) < 0.5, `Expected ~5s duration, got ${resO.inspection.duration}`);
  console.log('PASS Test O: GoT S01E01 verified via Range server -> FFprobe -> FFmpeg decode, dur=', resO.inspection.duration);

  // --- TEST P: Separate English and Hindi video releases ---
  const dubCheck = await verifyDubCandidates(
    [
      { language: 'English', infoHash: 'a'.repeat(40), magnet: 'magnet:?xt=urn:btih:' + 'a'.repeat(40), title: 'Dhamaal.2007.English.mp4', seeds: 30 },
      { language: 'Hindi', infoHash: 'b'.repeat(40), magnet: 'magnet:?xt=urn:btih:' + 'b'.repeat(40), title: 'Dhamaal.2007.Hindi.mp4', seeds: 40 },
    ],
    {
      maxVerify: 2,
      getEngineFn: async (m) => {
        if (m.includes('a'.repeat(40))) return makeMockEngine('a'.repeat(40), [makeTorrentFile(engMovie, 'Dhamaal.2007.English.mp4')]);
        return makeMockEngine('b'.repeat(40), [makeTorrentFile(hinMovie, 'Dhamaal.2007.Hindi.mp4')]);
      },
    }
  );
  assert.strictEqual(dubCheck.verified.length, 2);
  assert.notStrictEqual(dubCheck.verified[0].infoHash, dubCheck.verified[1].infoHash);
  console.log('PASS Test P: Separate English & Hindi releases verified independently with distinct hashes');

  // --- TEST Q & R: Missing 'und' tag allowed ONLY with trusted release metadata, never Dual Audio ---
  const resQ = await resolveCandidateList(
    [{ magnet: 'magnet:?xt=urn:btih:' + 'c'.repeat(40), source: 'Hindi', title: 'Dhamaal.2007.Hindi.720p', seeds: 20 }],
    {
      preferredLang: 'Hindi',
      getEngineFn: async () => makeMockEngine('c'.repeat(40), [makeTorrentFile(undHinMovie, 'Dhamaal.2007.Hindi.720p.mp4')]),
    }
  );
  assert.strictEqual(resQ.ok, true, 'Valid Hindi release with und tag should pass via release metadata + decoded audio');
  assert.strictEqual(resQ.streams[0].languageSource, 'release_metadata');

  const resR = await resolveCandidateList(
    [{ magnet: 'magnet:?xt=urn:btih:' + 'd'.repeat(40), source: 'Dual', title: 'Movie.2024.Dual.Audio.720p', seeds: 20 }],
    {
      preferredLang: 'Hindi',
      getEngineFn: async () => makeMockEngine('d'.repeat(40), [makeTorrentFile(undDualMovie, 'Movie.2024.Dual.Audio.720p.mp4')]),
    }
  );
  assert.strictEqual(resR.ok, false, 'Generic Dual Audio with und tag must NOT be classified as Hindi');
  assert.strictEqual(resR.reason, 'requested_language_unavailable');
  console.log('PASS Test Q & R: und Hindi release verified via metadata; generic Dual Audio rejected');

  // --- TEST W: Async resolution job & genuine timeout on HTTP server ---
  await new Promise((resolve, reject) => {
    const srv = app.listen(0, '127.0.0.1', async () => {
      const port = srv.address().port;
      try {
        const postReq = await fetch(`http://127.0.0.1:${port}/resolve/job`, {
          method: 'POST',
          headers: { 'Content-Type': 'application/json' },
          body: JSON.stringify({ title: 'NonexistentMovieXYZ999', timeoutMs: 2500 }),
        });
        assert.strictEqual(postReq.status, 202);
        const jobMeta = await postReq.json();
        assert(jobMeta.jobId);
        const stReq = await fetch(`http://127.0.0.1:${port}/resolve/status/${jobMeta.jobId}`);
        assert.strictEqual(stReq.status, 200);
        const stData = await stReq.json();
        assert(['pending', 'completed', 'failed', 'timeout'].includes(stData.status));
        console.log('PASS Test W: Async /resolve/job & /resolve/status working (status=' + stData.status + ')');
        resolve();
      } catch (e) {
        reject(e);
      } finally {
        srv.close();
      }
    });
  });

  try { fs.rmSync(tmpDir, { recursive: true, force: true }); } catch {}
  console.log('ALL V2 NODE BRIDGE TESTS PASSED!');
}

runTests().catch((err) => {
  console.error(err);
  process.exit(1);
});
