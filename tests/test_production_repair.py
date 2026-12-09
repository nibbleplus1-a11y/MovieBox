import os
import sys
import json
import time
import shutil
import socket
import tempfile
import threading
import subprocess
from unittest.mock import patch, MagicMock, AsyncMock

sys.path.insert(0, os.path.dirname(os.path.dirname(os.path.abspath(__file__))))

from fastapi.testclient import TestClient
import api


def _clear_caches():
    api.app_cache.cache.clear()
    if api.app_cache._db is not None:
        try:
            api.app_cache._db.execute("DELETE FROM kv")
            api.app_cache._db.commit()
        except Exception:
            pass


def test_k_dhamaal_false_english_prevention():
    _clear_caches()
    eng = api.engine
    orig_req = eng.api_request
    orig_search = eng.search
    orig_streams = eng.get_streams

    try:
        def fake_api_request(method, path, *args, **kwargs):
            if "subjectId=901" in path:
                return {
                    "data": {
                        "subjectId": "901",
                        "title": "Dhamaal",
                        "releaseDate": "2007-09-07",
                        "subjectType": 1,
                        "language": "Hindi",
                        "dubs": [
                            {"subjectId": "901", "original": "true", "lanName": "Hindi", "lanCode": "hi", "type": 0},
                            # Missing language + string "false" -> must NOT default to English
                            {"subjectId": "902", "original": "false", "type": 0},
                            # Subtitle-only entry with string type "1" -> must be excluded
                            {"subjectId": "904", "original": "false", "lanName": "English", "type": "1"},
                            # Dead subject ID returning 0 streams -> must NOT appear as available
                            {"subjectId": "903", "original": "false", "lanName": "Tamil", "lanCode": "ta", "type": 0},
                        ],
                    }
                }
            return {"data": {}}

        def fake_search(q, page=1, per_page=20, **kwargs):
            return [
                {"subject_id": "905", "title": "Dhamaal 4 [English]", "release_date": "2026-01-01", "subject_type": 1},
                {"subject_id": "906", "title": "Total Dhamaal [English]", "release_date": "2019-02-22", "subject_type": 1},
            ]

        def fake_get_streams(sid, season=0, episode=0, detail_path=None, client_ip=None):
            if str(sid) == "901":
                return [{"url": "https://cdn.example/dhamaal_hi.mp4", "quality": "720p", "format": "MP4"}]
            return []  # 902, 903, 904 have 0 streams

        eng.api_request = fake_api_request
        eng.search = fake_search
        eng.get_streams = fake_get_streams

        dubs = eng.discover_all_audio_versions("901", detail_path="")
        sids = [d["subject_id"] for d in dubs]
        langs = [d["lang_name"].lower() for d in dubs]

        assert sids == ["901"], f"Expected only ['901'], got {dubs}"
        assert dubs[0]["original"] is True
        assert dubs[0]["language"] == "hi" or dubs[0]["language"] == "hindi"
        assert not any("english" in l for l in langs), f"Invented English Dub found: {dubs}"
        assert "902" not in sids, "Missing-language dub must not be published"
        assert "903" not in sids, "Unavailable 0-stream dub must not be published"
        assert "905" not in sids and "906" not in sids, "Dhamaal 4 / Total Dhamaal must not leak into Dhamaal dubs"
        print("PASS Test K: Dhamaal Hindi original preserved, no fake English or dead/sequel dubs")
    finally:
        eng.api_request = orig_req
        eng.search = orig_search
        eng.get_streams = orig_streams


def test_l_python_sibling_sequels():
    assert api._is_sibling_title_match("Dhamaal", "Dhamaal [Hindi]") is True
    assert api._is_sibling_title_match("Dhamaal", "Dhamaal 4") is False
    assert api._is_sibling_title_match("Dhamaal", "Total Dhamaal") is False
    assert api._is_sibling_title_match("Drishyam", "Drishyam 2") is False
    print("PASS Test L (Python): Sequel & remake sibling separation verified")


def test_s_t_u_strict_switching_and_t2m():
    _clear_caches()
    client = TestClient(api.app)

    orig_hash = "1" * 40
    hindi_hash = "2" * 40

    class MockResp:
        def __init__(self, status_code, payload):
            self.status_code = status_code
            self._payload = payload

        def json(self):
            return self._payload

    async def fake_post(self, url, json=None, **kwargs):
        if url.endswith("/resolve"):
            return MockResp(200, {
                "ok": True,
                "reason": "media_successfully_verified",
                "streams": [{
                    "infoHash": orig_hash,
                    "fileIndex": 0,
                    "quality": "720p",
                    "source": "YTS",
                    "playbackMode": "direct",
                    "videoCodec": "h264",
                    "audioCodec": "aac",
                    "detectedLanguage": "English",
                    "durationSec": 3600,
                    "size": 700 * 1024 * 1024,
                    "audioTracks": [{"index": 1, "codec_name": "aac", "language_code": "eng", "language_name": "English"}],
                }],
                "dubs": [{
                    "language": "Hindi",
                    "infoHash": hindi_hash,
                    "magnet": f"magnet:?xt=urn:btih:{hindi_hash}",
                    "title": "Test.Movie.2024.Hindi.720p",
                    "quality": "720p",
                    "verification_status": "verified",
                }],
            })
        if url.endswith("/resolve-magnet"):
            ih = (json or {}).get("infoHash")
            if ih == hindi_hash:
                return MockResp(200, {
                    "ok": True,
                    "reason": "media_successfully_verified",
                    "streams": [{
                        "infoHash": hindi_hash,
                        "fileIndex": 0,
                        "quality": "720p",
                        "source": "Hindi",
                        "playbackMode": "direct",
                        "videoCodec": "h264",
                        "audioCodec": "aac",
                        "primaryAudioIndex": 1,
                        "durationSec": 3600,
                        "size": 750 * 1024 * 1024,
                        "audioTracks": [{"index": 1, "codec_name": "aac", "language_code": "hin", "language_name": "Hindi"}],
                    }],
                })
            return MockResp(200, {"ok": False, "reason": "requested_language_unavailable", "streams": []})
        return MockResp(404, {})

    import asyncio
    with patch("httpx.AsyncClient.post", new=fake_post):
        streams, t2_dubs = asyncio.run(api._resolve_torrent_streams(
            title="Test Movie", year="2024", is_series=False, season=0, episode=0,
            imdb_id="tt1234567", base_url="http://127.0.0.1:8000", parent_subject_id="8801"
        ))
        assert len(streams) == 1
        assert len(t2_dubs) == 2
        hindi_entry = [d for d in t2_dubs if "hindi" in d["lang_name"].lower()][0]
        assert hindi_entry["verification_status"] == "verified"
        t2m_id = hindi_entry["subject_id"]
        assert t2m_id.startswith("t2m:8801:")

        # Simulate a separate Uvicorn worker (fresh SimpleCache reading the same SQLite DB)
        api.app_cache.cache.clear()
        meta_from_sqlite = api.app_cache.get(f"t2magnet:{hindi_hash}")
        assert meta_from_sqlite is not None and meta_from_sqlite["language"] == "Hindi"

        r = client.get(f"/api/stream/{t2m_id}")
        assert r.status_code == 200
        d = r.json()
        assert d["count"] == 1
        assert d["resolved_subject_id"] == t2m_id
        assert d["verification_status"] == "verified"
        assert hindi_hash in d["streams"][0]["url"]
        print("PASS Test S: t2m: full resolution & cross-worker SQLite persistence verified")

    # --- Test T & U: strict=1 forbids language substitution ---
    orig_get_streams = api.engine.get_streams
    orig_get_details = api.engine.get_details
    try:
        api.engine.get_details = lambda sid: {
            "subject_id": str(sid),
            "title": "Sample Movie",
            "subject_type": 1,
            "type": "Movie",
            "release_date": "2024-01-01",
            "dubs": [
                {"subject_id": "910", "lang_name": "Original Audio", "language": "en", "original": True, "verification_status": "verified"},
                {"subject_id": "911", "lang_name": "Hindi Dub", "language": "hi", "original": False, "verification_status": "verified"},
                {"subject_id": "912", "lang_name": "Tamil Dub", "language": "ta", "original": False, "verification_status": "verified"},
            ],
        }
        api.engine.get_streams = lambda sid, season=0, episode=0, detail_path=None, client_ip=None: (
            [{"url": "https://cdn.example/en.mp4", "quality": "720p", "format": "MP4"}] if str(sid) == "910"
            else ([{"url": "https://cdn.example/hi.mp4", "quality": "720p", "format": "MP4"}] if str(sid) == "911" else [])
        )
        r_fail = client.get("/api/stream/912?strict=1").json()
        assert r_fail["count"] == 0
        assert r_fail["resolved_subject_id"] is None
        assert r_fail["strict_mode"] is True
        assert r_fail["verification_status"] == "unavailable"

        r_en = client.get("/api/stream/910?strict=1").json()
        r_hi = client.get("/api/stream/911?strict=1").json()
        assert r_en["resolved_subject_id"] == "910" and "en.mp4" in r_en["streams"][0]["url"]
        assert r_hi["resolved_subject_id"] == "911" and "hi.mp4" in r_hi["streams"][0]["url"]
        print("PASS Test T & U: strict=1 rejects missing version cleanly and resolves separate MovieBox versions independently")
    finally:
        api.engine.get_streams = orig_get_streams
        api.engine.get_details = orig_get_details


def test_v_search_regression():
    _clear_caches()
    client = TestClient(api.app)
    orig_search = api.engine.search
    orig_cm = api._search_cinemeta_fallback

    fake_db = [
        {"subject_id": "101", "title": "Drishyam", "release_date": "2015-07-31", "subject_type": 1, "type": "Movie", "imdb_rating": 8.2},
        {"subject_id": "102", "title": "Drishyam 2", "release_date": "2022-11-18", "subject_type": 1, "type": "Movie", "imdb_rating": 8.2},
        {"subject_id": "103", "title": "Dhamaal", "release_date": "2007-09-07", "subject_type": 1, "type": "Movie", "imdb_rating": 7.5},
        {"subject_id": "104", "title": "Dhamaal 4", "release_date": "2026-01-01", "subject_type": 1, "type": "Movie", "imdb_rating": 7.0},
        {"subject_id": "106", "title": "Game of Thrones", "release_date": "2011-04-17", "subject_type": 2, "type": "TV Series", "imdb_rating": 9.2},
    ]

    def fake_search(q, page=1, per_page=20, **kwargs):
        ql = q.lower()
        if "driysham" in ql:
            return []
        return [dict(x) for x in fake_db if any(tok in x["title"].lower() for tok in ql.split() if len(tok) >= 3)]

    try:
        api.engine.search = fake_search
        api._search_cinemeta_fallback = lambda q, limit=20: []
        api.app_cache.set("feed:home_v2", {"trending": fake_db}, ttl=3600)
        for item in fake_db:
            api.app_cache.set(f"card:{item['subject_id']}", item, ttl=3600)

        for q, exp in [("Drishyam", "Drishyam"), ("driysham", "Drishyam"), ("driysham 2", "Drishyam 2"), ("Dhamaal", "Dhamaal"), ("Dhamaal 4", "Dhamaal 4"), ("Game of Thrones", "Game of Thrones")]:
            rs = client.get(f"/search?q={q}").json()["results"]
            rg = client.get(f"/search/suggest?q={q}").json()["suggestions"]
            assert rs[0]["title"] == exp, f"/search {q} got {rs[0]['title']}"
            assert rg[0]["title"] == exp, f"/search/suggest {q} got {rg[0]['title']}"
        print("PASS Test V: Search regression passed for all 5 queries in /search and /search/suggest")
    finally:
        api.engine.search = orig_search
        api._search_cinemeta_fallback = orig_cm


def test_x_playwright_browser_playback_transition():
    from playwright.sync_api import sync_playwright
    from fastapi.responses import FileResponse
    import uvicorn

    tmp_dir = tempfile.mkdtemp(prefix="mv-pw-")
    eng_mp4 = os.path.join(tmp_dir, "eng.mp4")
    hin_mp4 = os.path.join(tmp_dir, "hin.mp4")
    for freq, out in [(440, eng_mp4), (880, hin_mp4)]:
        subprocess.run([
            "ffmpeg", "-y", "-loglevel", "error",
            "-f", "lavfi", "-i", "testsrc=size=320x240:rate=24:duration=8",
            "-f", "lavfi", "-i", f"sine=frequency={freq}:duration=8",
            "-c:v", "libx264", "-pix_fmt", "yuv420p", "-c:a", "aac",
            "-movflags", "+faststart", out
        ], check=True)

    # Pick free port
    sock = socket.socket()
    sock.bind(("127.0.0.1", 0))
    port = sock.getsockname()[1]
    sock.close()

    # Add temporary test media routes on api.app
    @api.app.get("/__test_media/{name}")
    def _serve_test_media(name: str):
        path = eng_mp4 if name == "eng.mp4" else hin_mp4
        return FileResponse(path, media_type="video/mp4")

    orig_get_streams = api.engine.get_streams
    orig_get_details = api.engine.get_details

    api.engine.get_details = lambda sid: {
        "subject_id": "5001",
        "title": "Playwright Test Movie",
        "subject_type": 1,
        "type": "Movie",
        "release_date": "2024-01-01",
        "dubs": [
            {"subject_id": "5001", "lang_name": "Original Audio", "language": "en", "original": True, "verification_status": "verified"},
            {"subject_id": "5002", "lang_name": "Hindi Dub", "language": "hi", "original": False, "verification_status": "verified"},
            {"subject_id": "5003", "lang_name": "Tamil Dub", "language": "ta", "original": False, "verification_status": "verified"},
        ],
    }
    api.engine.get_streams = lambda sid, season=0, episode=0, detail_path=None, client_ip=None: (
        [{"url": f"http://127.0.0.1:{port}/__test_media/eng.mp4", "quality": "720p", "format": "MP4", "codec": "h264/aac"}] if str(sid) == "5001"
        else ([{"url": f"http://127.0.0.1:{port}/__test_media/hin.mp4", "quality": "720p", "format": "MP4", "codec": "h264/aac"}] if str(sid) == "5002" else [])
    )

    config = uvicorn.Config(api.app, host="127.0.0.1", port=port, log_level="error")
    server = uvicorn.Server(config)
    t = threading.Thread(target=server.run, daemon=True)
    t.start()
    for _ in range(40):
        try:
            with socket.create_connection(("127.0.0.1", port), timeout=0.2):
                break
        except OSError:
            time.sleep(0.1)

    try:
        with sync_playwright() as p:
            browser = p.chromium.launch(headless=True, args=["--autoplay-policy=no-user-gesture-required"])
            page = browser.new_page()
            page.goto(f"http://127.0.0.1:{port}/", wait_until="domcontentloaded")
            page.wait_for_function("typeof switchAudioDub === 'function' && typeof playInCinemaModal === 'function'")

            # Initialize player directly with English version (5001)
            page.evaluate("""async () => {
                const det = await fetch('/detail/5001').then(r => r.json());
                const st = await fetch('/api/stream/5001').then(r => r.json());
                activeMediaMeta = det;
                activeOriginalSubjectId = '5001';
                currentPlayingSubjectId = '5001';
                activeDubsList = det.dubs;
                currentTitleDubs = det.dubs;
                activeStreamList = st.streams;
                playInCinemaModal(encodeURIComponent(JSON.stringify(st.streams[0])));
            }""")
            page.wait_for_function("""() => {
                const v = document.getElementById('cinemaVideo') || document.querySelector('video');
                return v && v.currentSrc && v.currentSrc.includes('eng.mp4') && v.readyState >= 2;
            }""", timeout=15000)

            # Advance playback time slightly
            page.evaluate("""() => {
                const v = document.getElementById('cinemaVideo') || document.querySelector('video');
                v.muted = true;
                v.play().catch(() => {});
                v.currentTime = 2.0;
            }""")
            time.sleep(0.4)

            # Switch to verified Hindi Dub (5002)
            page.evaluate("switchAudioDub('5002', 'Hindi Dub')")
            page.wait_for_function("""() => {
                const v = document.getElementById('cinemaVideo') || document.querySelector('video');
                const badge = document.getElementById('inPlayerDubBadge');
                return v && v.currentSrc && v.currentSrc.includes('hin.mp4') && badge && badge.textContent.includes('Hindi');
            }""", timeout=15000)
            hin_time = page.evaluate("""() => {
                const v = document.getElementById('cinemaVideo') || document.querySelector('video');
                return { src: v.currentSrc, time: v.currentTime, subId: currentPlayingSubjectId };
            }""")
            assert "hin.mp4" in hin_time["src"]
            assert hin_time["subId"] == "5002"
            assert hin_time["time"] >= 1.5, f"Expected restored playback time >= 1.5s, got {hin_time['time']}"

            # Attempt failed switch to Tamil Dub (5003 -> 0 streams)
            page.evaluate("switchAudioDub('5003', 'Tamil Dub')")
            time.sleep(1.0)
            after_fail = page.evaluate("""() => {
                const v = document.getElementById('cinemaVideo') || document.querySelector('video');
                const badge = document.getElementById('inPlayerDubBadge');
                return { src: v.currentSrc, badge: badge ? badge.textContent : '', subId: currentPlayingSubjectId };
            }""")
            assert "hin.mp4" in after_fail["src"], f"Original video lost on failed switch: {after_fail}"
            assert "Hindi" in after_fail["badge"], f"Badge corrupted on failed switch: {after_fail}"
            assert after_fail["subId"] == "5002"
            browser.close()
        print("PASS Test X: Playwright browser playback transition & failed-switch preservation verified!")
    finally:
        server.should_exit = True
        api.engine.get_streams = orig_get_streams
        api.engine.get_details = orig_get_details
        shutil.rmtree(tmp_dir, ignore_errors=True)


if __name__ == "__main__":
    test_k_dhamaal_false_english_prevention()
    test_l_python_sibling_sequels()
    test_s_t_u_strict_switching_and_t2m()
    test_v_search_regression()
    test_x_playwright_browser_playback_transition()
    print("ALL PRODUCTION REPAIR TESTS (K, L, S, T, U, V, X) PASSED!")
