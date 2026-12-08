import sys
import os
sys.path.insert(0, os.path.dirname(os.path.dirname(os.path.abspath(__file__))))

from unittest.mock import patch, AsyncMock
from fastapi.testclient import TestClient
import api

client = TestClient(api.app)

# ── Test F: Dhamaal Hindi-original & bool normalization ─────────────────────
assert api._parse_bool_flag("false") is False
assert api._parse_bool_flag("true") is True
assert api._parse_bool_flag(False) is False
assert api._parse_bool_flag(True) is True

label, code = api._extract_subject_audio({"title": "Dhamaal", "language": "Hindi", "original": True}, "Dhamaal")
assert label == "Original Audio" and code == "orig", f"Unexpected: {label}, {code}"

sub_label, sub_code = api._extract_subject_audio({"original": "false", "lanName": "Subtitle"}, "Dhamaal")
assert sub_label == "Original Audio", f"Subtitle accidentally marked as dub: {sub_label}"

eng_dub_label, eng_dub_code = api._extract_subject_audio({"original": False, "lanName": "English"}, "Dhamaal [English]")
assert eng_dub_label == "English Dub" and eng_dub_code == "english"
print("PASS Test F: Original audio independent of English, bool('false') safe, subtitle excluded")

# ── Test H & I: Unified Search accuracy & /search vs /search/suggest ──────────
MOCK_CATALOG = [
    {"subject_id": "101", "title": "Drishyam", "type": "Movie", "subject_type": 1, "cover": "https://img/d1.jpg", "release_date": "2015"},
    {"subject_id": "102", "title": "Drishyam 2", "type": "Movie", "subject_type": 1, "cover": "https://img/d2.jpg", "release_date": "2022"},
    {"subject_id": "103", "title": "Dhamaal", "type": "Movie", "subject_type": 1, "cover": "https://img/dh1.jpg", "release_date": "2007"},
    {"subject_id": "104", "title": "Dhamaal 4", "type": "Movie", "subject_type": 1, "cover": "https://img/dh4.jpg", "release_date": "2026"},
    {"subject_id": "105", "title": "Total Dhamaal", "type": "Movie", "subject_type": 1, "cover": "https://img/td.jpg", "release_date": "2019"},
    {"subject_id": "106", "title": "Game of Thrones", "type": "TV Series", "subject_type": 2, "cover": "https://img/got.jpg", "release_date": "2011"},
    {"subject_id": "107", "title": "Dhamaal Official Music Video", "type": "Movie", "subject_type": 6, "cover": "https://img/mv.jpg", "release_date": "2020"},
]

def fake_engine_search(q, page=1, per_page=20, force_refresh=False, client_ip=None):
    ql = q.lower()
    if "driysham" in ql:
        return [{"subject_id": "999", "title": "Random Song (Official Audio)", "subject_type": 6, "cover": "x"}]
    if "drishyam" in ql:
        return [MOCK_CATALOG[1], MOCK_CATALOG[0]]  # deliberately reversed order
    if "dhamaal" in ql:
        return [MOCK_CATALOG[4], MOCK_CATALOG[6], MOCK_CATALOG[2], MOCK_CATALOG[3]]  # reversed + music junk
    if "game of thrones" in ql:
        return [MOCK_CATALOG[5]]
    return []

api.app_cache.set("feed:home_v2", {"trending": MOCK_CATALOG}, ttl=300)

with patch.object(api.engine, "search", side_effect=fake_engine_search), \
     patch.object(api, "_search_cinemeta_fallback", return_value=[]):
    for q_clear in ("drishyam", "driysham", "dhamaal", "dhamaal 4", "game of thrones"):
        api.app_cache.delete(f"search_v2:{api._normalize_search_text(q_clear)}:1")

    cases = [
        ("Drishyam", "Drishyam", "101"),
        ("driysham", "Drishyam", "101"),
        ("Dhamaal", "Dhamaal", "103"),
        ("Dhamaal 4", "Dhamaal 4", "104"),
        ("Game of Thrones", "Game of Thrones", "106"),
    ]
    for query, expected_title, expected_id in cases:
        r_full = client.get("/search", params={"q": query}).json()["results"]
        r_sug = client.get("/search/suggest", params={"q": query}).json()["suggestions"]
        assert len(r_full) > 0 and len(r_sug) > 0, f"Empty for {query}"
        assert r_full[0]["title"] == expected_title and r_full[0]["subject_id"] == expected_id, f"{query} full got {r_full[0]}"
        assert r_sug[0]["title"] == expected_title and r_sug[0]["subject_id"] == expected_id, f"{query} suggest got {r_sug[0]}"
        assert all(x["subject_id"] != "107" for x in r_full), "Music junk leaked into /search"
        print(f"PASS Test H/I: {query!r} -> #1 {r_full[0]['title']!r} ({r_full[0]['subject_id']}) consistent in /search & /search/suggest")

# ── Test J: Failed Tier-2 t2m: dub returns unavailable, never fabricates stream ─
api.app_cache.set("t2magnet:deadhash1234", {"magnet": "magnet:?xt=urn:btih:deadhash1234", "language": "Hindi", "title": "Movie"}, ttl=300)
with patch("httpx.AsyncClient.post", new_callable=AsyncMock) as mock_post:
    class FakeResp:
        status_code = 200
        def json(self):
            return {"ok": False, "reason": "requested_language_unavailable", "streams": []}
    mock_post.return_value = FakeResp()
    resp_j = client.get("/api/stream/t2m:103:deadhash1234:0:0").json()
    assert resp_j["count"] == 0
    assert resp_j["verification_status"] == "unavailable"
    assert resp_j["reason"] == "requested_language_unavailable"
    print("PASS Test J: Failed t2m: dub returns count=0 and verification_status=unavailable")

print("ALL PYTHON API TESTS PASSED!")
