import json
import os
import re
import threading
import time
from datetime import datetime, timezone
from typing import Any, Dict, List, Optional, Tuple

CACHE_FILE = os.path.join(os.path.dirname(os.path.abspath(__file__)), "data", "collections_cache.json")
CACHE_TTL_SECONDS = 86400  # 24 hours

_lock = threading.Lock()
_mem_cache: Dict[str, Any] = {}
_building = False


def _norm(s: str) -> str:
    return re.sub(r"[^a-z0-9]+", " ", (s or "").lower()).strip()


def _strip_dub_tag(title: str) -> str:
    return re.sub(r"\s*[\[\(][^\]\)]*(hindi|tamil|telugu|dub|cam|4k|hd)[^\]\)]*[\]\)]\s*", " ", title or "", flags=re.I).strip()


# ─── SEASONAL / HOLIDAY AUTO-PROMOTION RULES ─────────────────────────────────
# Dates are (start_month, start_day, end_month, end_day) inclusive.
SEASONAL_EVENTS: List[Dict[str, Any]] = [
    {
        "slug": "christmas-favorites",
        "title": "Christmas Favorites",
        "icon": "🎄",
        "description": "Cozy holiday classics and family favorites for Christmas.",
        "windows": [(12, 15, 12, 28)],
        "titles": [
            {"q": "Home Alone", "year": "1990", "type": 1},
            {"q": "Home Alone 2: Lost in New York", "year": "1992", "type": 1},
            {"q": "Elf", "year": "2003", "type": 1},
            {"q": "The Grinch", "year": "2018", "type": 1},
            {"q": "How the Grinch Stole Christmas", "year": "2000", "type": 1},
            {"q": "The Polar Express", "year": "2004", "type": 1},
            {"q": "Klaus", "year": "2019", "type": 1},
            {"q": "Die Hard", "year": "1988", "type": 1},
            {"q": "A Christmas Carol", "year": "2009", "type": 1},
            {"q": "Love Actually", "year": "2003", "type": 1},
            {"q": "Spirited", "year": "2022", "type": 1},
            {"q": "The Holiday", "year": "2006", "type": 1},
        ],
    },
    {
        "slug": "new-year-marathon",
        "title": "New Year Marathon",
        "icon": "🎆",
        "description": "Feel-good crowd-pleasers and iconic binges to ring in the New Year.",
        "windows": [(12, 29, 12, 31), (1, 1, 1, 5)],
        "titles": [
            {"q": "The Great Gatsby", "year": "2013", "type": 1},
            {"q": "Forrest Gump", "year": "1994", "type": 1},
            {"q": "About Time", "year": "2013", "type": 1},
            {"q": "Knives Out", "year": "2019", "type": 1},
            {"q": "The Secret Life of Walter Mitty", "year": "2013", "type": 1},
            {"q": "Ocean's Eleven", "year": "2001", "type": 1},
            {"q": "Catch Me If You Can", "year": "2002", "type": 1},
            {"q": "Inception", "year": "2010", "type": 1},
        ],
    },
    {
        "slug": "valentines-romance",
        "title": "Valentine's Romance",
        "icon": "❤️",
        "description": "Timeless love stories and romantic favorites.",
        "windows": [(2, 10, 2, 16)],
        "titles": [
            {"q": "La La Land", "year": "2016", "type": 1},
            {"q": "The Notebook", "year": "2004", "type": 1},
            {"q": "Titanic", "year": "1997", "type": 1},
            {"q": "Pride & Prejudice", "year": "2005", "type": 1},
            {"q": "Crazy Rich Asians", "year": "2018", "type": 1},
            {"q": "Before Sunrise", "year": "1995", "type": 1},
            {"q": "Dilwale Dulhania Le Jayenge", "year": "1995", "type": 1},
            {"q": "10 Things I Hate About You", "year": "1999", "type": 1},
        ],
    },
    {
        "slug": "halloween-spooky",
        "title": "Halloween & Spooky Nights",
        "icon": "🎃",
        "description": "Horror hits, supernatural thrillers, and spooky classics.",
        "windows": [(10, 20, 11, 2)],
        "titles": [
            {"q": "The Conjuring", "year": "2013", "type": 1},
            {"q": "It", "year": "2017", "type": 1},
            {"q": "A Quiet Place", "year": "2018", "type": 1},
            {"q": "Get Out", "year": "2017", "type": 1},
            {"q": "Scream", "year": "1996", "type": 1},
            {"q": "The Nightmare Before Christmas", "year": "1993", "type": 1},
            {"q": "Hocus Pocus", "year": "1993", "type": 1},
            {"q": "Wednesday", "year": "2022", "type": 2},
        ],
    },
    {
        "slug": "summer-blockbusters",
        "title": "Summer Blockbusters",
        "icon": "☀️",
        "description": "Big-screen action spectacles and adrenaline hits.",
        "windows": [(6, 1, 8, 15)],
        "titles": [
            {"q": "Top Gun: Maverick", "year": "2022", "type": 1},
            {"q": "Jurassic Park", "year": "1993", "type": 1},
            {"q": "Mad Max: Fury Road", "year": "2015", "type": 1},
            {"q": "Interstellar", "year": "2014", "type": 1},
            {"q": "Gladiator", "year": "2000", "type": 1},
            {"q": "Avatar", "year": "2009", "type": 1},
            {"q": "The Dark Knight", "year": "2008", "type": 1},
            {"q": "Dune: Part Two", "year": "2024", "type": 1},
        ],
    },
]


# ─── CURATED FRANCHISES IN WATCH ORDER ───────────────────────────────────────
FRANCHISES: List[Dict[str, Any]] = [
    {
        "slug": "harry-potter",
        "title": "Harry Potter Wizarding World",
        "icon": "⚡",
        "description": "Complete 8-film Harry Potter saga in chronological order.",
        "titles": [
            {"q": "Harry Potter and the Sorcerer's Stone", "year": "2001", "type": 1},
            {"q": "Harry Potter and the Chamber of Secrets", "year": "2002", "type": 1},
            {"q": "Harry Potter and the Prisoner of Azkaban", "year": "2004", "type": 1},
            {"q": "Harry Potter and the Goblet of Fire", "year": "2005", "type": 1},
            {"q": "Harry Potter and the Order of the Phoenix", "year": "2007", "type": 1},
            {"q": "Harry Potter and the Half-Blood Prince", "year": "2009", "type": 1},
            {"q": "Harry Potter and the Deathly Hallows: Part 1", "year": "2010", "type": 1},
            {"q": "Harry Potter and the Deathly Hallows: Part 2", "year": "2011", "type": 1},
        ],
    },
    {
        "slug": "marvel-mcu",
        "title": "Marvel Cinematic Universe",
        "icon": "🦸",
        "description": "The Avengers & Infinity Saga in essential watch order.",
        "titles": [
            {"q": "Iron Man", "year": "2008", "type": 1},
            {"q": "Captain America: The First Avenger", "year": "2011", "type": 1},
            {"q": "Thor", "year": "2011", "type": 1},
            {"q": "The Avengers", "year": "2012", "type": 1},
            {"q": "Captain America: The Winter Soldier", "year": "2014", "type": 1},
            {"q": "Guardians of the Galaxy", "year": "2014", "type": 1},
            {"q": "Avengers: Age of Ultron", "year": "2015", "type": 1},
            {"q": "Captain America: Civil War", "year": "2016", "type": 1},
            {"q": "Doctor Strange", "year": "2016", "type": 1},
            {"q": "Thor: Ragnarok", "year": "2017", "type": 1},
            {"q": "Black Panther", "year": "2018", "type": 1},
            {"q": "Avengers: Infinity War", "year": "2018", "type": 1},
            {"q": "Avengers: Endgame", "year": "2019", "type": 1},
            {"q": "Spider-Man: No Way Home", "year": "2021", "type": 1},
            {"q": "Deadpool & Wolverine", "year": "2024", "type": 1},
        ],
    },
    {
        "slug": "fast-and-furious",
        "title": "Fast & Furious Saga",
        "icon": "🏎️",
        "description": "High-octane street racing and heist saga from Part 1 to Fast X.",
        "titles": [
            {"q": "The Fast and the Furious", "year": "2001", "type": 1},
            {"q": "2 Fast 2 Furious", "year": "2003", "type": 1},
            {"q": "The Fast and the Furious: Tokyo Drift", "year": "2006", "type": 1},
            {"q": "Fast & Furious", "year": "2009", "type": 1},
            {"q": "Fast Five", "year": "2011", "type": 1},
            {"q": "Fast & Furious 6", "year": "2013", "type": 1},
            {"q": "Furious 7", "year": "2015", "type": 1},
            {"q": "The Fate of the Furious", "year": "2017", "type": 1},
            {"q": "F9", "year": "2021", "type": 1},
            {"q": "Fast X", "year": "2023", "type": 1},
        ],
    },
    {
        "slug": "star-wars",
        "title": "Star Wars Skywalker Saga",
        "icon": "🌌",
        "description": "A galaxy far, far away — episodes I through IX plus Rogue One.",
        "titles": [
            {"q": "Star Wars: Episode I - The Phantom Menace", "year": "1999", "type": 1},
            {"q": "Star Wars: Episode II - Attack of the Clones", "year": "2002", "type": 1},
            {"q": "Star Wars: Episode III - Revenge of the Sith", "year": "2005", "type": 1},
            {"q": "Rogue One: A Star Wars Story", "year": "2016", "type": 1},
            {"q": "Star Wars: Episode IV - A New Hope", "year": "1977", "type": 1},
            {"q": "Star Wars: Episode V - The Empire Strikes Back", "year": "1980", "type": 1},
            {"q": "Star Wars: Episode VI - Return of the Jedi", "year": "1983", "type": 1},
            {"q": "Star Wars: The Force Awakens", "year": "2015", "type": 1},
            {"q": "Star Wars: The Last Jedi", "year": "2017", "type": 1},
            {"q": "Star Wars: The Rise of Skywalker", "year": "2019", "type": 1},
        ],
    },
    {
        "slug": "john-wick",
        "title": "John Wick Collection",
        "icon": "🔫",
        "description": "All 4 chapters of Baba Yaga's relentless action saga.",
        "titles": [
            {"q": "John Wick", "year": "2014", "type": 1},
            {"q": "John Wick: Chapter 2", "year": "2017", "type": 1},
            {"q": "John Wick: Chapter 3 - Parabellum", "year": "2019", "type": 1},
            {"q": "John Wick: Chapter 4", "year": "2023", "type": 1},
        ],
    },
    {
        "slug": "lord-of-the-rings",
        "title": "Middle-earth (LOTR & Hobbit)",
        "icon": "💍",
        "description": "Peter Jackson's epic Middle-earth trilogy and prequel.",
        "titles": [
            {"q": "The Hobbit: An Unexpected Journey", "year": "2012", "type": 1},
            {"q": "The Hobbit: The Desolation of Smaug", "year": "2013", "type": 1},
            {"q": "The Hobbit: The Battle of the Five Armies", "year": "2014", "type": 1},
            {"q": "The Lord of the Rings: The Fellowship of the Ring", "year": "2001", "type": 1},
            {"q": "The Lord of the Rings: The Two Towers", "year": "2002", "type": 1},
            {"q": "The Lord of the Rings: The Return of the King", "year": "2003", "type": 1},
        ],
    },
    {
        "slug": "mission-impossible",
        "title": "Mission: Impossible",
        "icon": "🕶️",
        "description": "Ethan Hunt's impossible IMF missions in release order.",
        "titles": [
            {"q": "Mission: Impossible", "year": "1996", "type": 1},
            {"q": "Mission: Impossible II", "year": "2000", "type": 1},
            {"q": "Mission: Impossible III", "year": "2006", "type": 1},
            {"q": "Mission: Impossible - Ghost Protocol", "year": "2011", "type": 1},
            {"q": "Mission: Impossible - Rogue Nation", "year": "2015", "type": 1},
            {"q": "Mission: Impossible - Fallout", "year": "2018", "type": 1},
            {"q": "Mission: Impossible - Dead Reckoning Part One", "year": "2023", "type": 1},
        ],
    },
    {
        "slug": "dark-knight-dc",
        "title": "DC & The Dark Knight",
        "icon": "🦇",
        "description": "The Dark Knight trilogy, The Batman, Joker, and Justice League.",
        "titles": [
            {"q": "Batman Begins", "year": "2005", "type": 1},
            {"q": "The Dark Knight", "year": "2008", "type": 1},
            {"q": "The Dark Knight Rises", "year": "2012", "type": 1},
            {"q": "Man of Steel", "year": "2013", "type": 1},
            {"q": "Joker", "year": "2019", "type": 1},
            {"q": "The Batman", "year": "2022", "type": 1},
        ],
    },
    {
        "slug": "pirates-of-the-caribbean",
        "title": "Pirates of the Caribbean",
        "icon": "🏴‍☠️",
        "description": "Captain Jack Sparrow's high-seas adventures in order.",
        "titles": [
            {"q": "Pirates of the Caribbean: The Curse of the Black Pearl", "year": "2003", "type": 1},
            {"q": "Pirates of the Caribbean: Dead Man's Chest", "year": "2006", "type": 1},
            {"q": "Pirates of the Caribbean: At World's End", "year": "2007", "type": 1},
            {"q": "Pirates of the Caribbean: On Stranger Tides", "year": "2011", "type": 1},
            {"q": "Pirates of the Caribbean: Dead Men Tell No Tales", "year": "2017", "type": 1},
        ],
    },
]


def get_active_seasonal_event(now: Optional[datetime] = None) -> Optional[Dict[str, Any]]:
    dt = now or datetime.now(timezone.utc)
    md = (dt.month, dt.day)
    for ev in SEASONAL_EVENTS:
        for sm, sd, em, ed in ev.get("windows", []):
            if (sm, sd) <= md <= (em, ed):
                return ev
    return None


def _pick_best_match(hits: List[Dict[str, Any]], query: str, target_year: str, target_type: int) -> Optional[Dict[str, Any]]:
    if not hits:
        return None
    q_norm = _norm(query)
    best_score = -1
    best_item = None
    for h in hits:
        sid = str(h.get("subject_id") or h.get("subjectId") or "").strip()
        if not sid:
            continue
        raw_title = str(h.get("title") or "")
        clean_title = _strip_dub_tag(raw_title)
        t_norm = _norm(clean_title)
        htype = int(h.get("subject_type") or h.get("subjectType") or 1)
        rel = str(h.get("release_date") or h.get("year") or "")[:4]

        score = 0
        if t_norm == q_norm:
            score += 100
        elif q_norm in t_norm:
            score += 55
        elif all(w in t_norm for w in q_norm.split() if len(w) > 2):
            score += 35

        if htype == target_type:
            score += 30
        if target_year and rel == target_year:
            score += 40
        elif target_year and rel and abs(int(rel) - int(target_year)) <= 1:
            score += 15

        # Prefer original (non-CAM, non-dub) card as primary collection entry
        if "[" not in raw_title:
            score += 15
        if h.get("hasResource") is True or h.get("has_resource") is True:
            score += 20
        if h.get("cover"):
            score += 5

        if score > best_score:
            best_score = score
            best_item = h

    if best_score < 60 or not best_item:
        return None
    return {
        "subject_id": str(best_item.get("subject_id") or best_item.get("subjectId")),
        "title": _strip_dub_tag(str(best_item.get("title") or query)) or query,
        "cover": best_item.get("cover") or "",
        "rating": best_item.get("imdb_rating") or best_item.get("rating") or "",
        "imdb_rating": best_item.get("imdb_rating") or best_item.get("rating") or "",
        "year": str(best_item.get("release_date") or best_item.get("year") or target_year or "")[:4],
        "type": "TV Series" if int(best_item.get("subject_type") or target_type) == 2 else "Movie",
        "subject_type": int(best_item.get("subject_type") or target_type),
        "detail_path": best_item.get("detail_path") or "",
    }


def _resolve_collection(engine: Any, spec: Dict[str, Any]) -> Dict[str, Any]:
    items: List[Dict[str, Any]] = []
    seen_ids = set()
    for idx, entry in enumerate(spec.get("titles", []), 1):
        try:
            hits = engine.search(entry["q"], page=1, per_page=10) or []
            matched = _pick_best_match(hits, entry["q"], entry.get("year", ""), entry.get("type", 1))
            if matched and matched["subject_id"] not in seen_ids:
                seen_ids.add(matched["subject_id"])
                matched["order"] = idx
                items.append(matched)
        except Exception:
            continue
    return {
        "slug": spec["slug"],
        "title": spec["title"],
        "icon": spec.get("icon", "🎬"),
        "description": spec.get("description", ""),
        "count": len(items),
        "banner": items[0]["cover"] if items else "",
        "items": items,
    }


def _load_disk_cache() -> Dict[str, Any]:
    try:
        if os.path.exists(CACHE_FILE):
            with open(CACHE_FILE, "r", encoding="utf-8") as f:
                data = json.load(f)
                if isinstance(data, dict):
                    return data
    except Exception:
        pass
    return {}


def _save_disk_cache(data: Dict[str, Any]) -> None:
    try:
        os.makedirs(os.path.dirname(CACHE_FILE), exist_ok=True)
        tmp = CACHE_FILE + ".tmp"
        with open(tmp, "w", encoding="utf-8") as f:
            json.dump(data, f, ensure_ascii=False)
        os.replace(tmp, CACHE_FILE)
    except Exception:
        pass


def ensure_collections_cache(engine: Any, background: bool = False) -> Dict[str, Any]:
    global _mem_cache, _building
    now = time.time()

    with _lock:
        if not _mem_cache:
            _mem_cache = _load_disk_cache()
        is_fresh = bool(_mem_cache.get("updated_at") and (now - _mem_cache["updated_at"] < CACHE_TTL_SECONDS) and _mem_cache.get("franchises"))
        if is_fresh:
            return _mem_cache
        if background and _building:
            return _mem_cache

    def _build():
        global _mem_cache, _building
        with _lock:
            if _building:
                return
            _building = True
        try:
            seasonal_map: Dict[str, Any] = {}
            active_ev = get_active_seasonal_event()
            if active_ev:
                seasonal_map[active_ev["slug"]] = _resolve_collection(engine, active_ev)

            franchises_list: List[Dict[str, Any]] = []
            for spec in FRANCHISES:
                resolved = _resolve_collection(engine, spec)
                if resolved["items"]:
                    franchises_list.append(resolved)

            new_cache = {
                "updated_at": time.time(),
                "seasonal": seasonal_map,
                "franchises": franchises_list,
            }
            with _lock:
                _mem_cache = new_cache
            _save_disk_cache(new_cache)
        finally:
            with _lock:
                _building = False

    if background:
        t = threading.Thread(target=_build, daemon=True)
        t.start()
        return _mem_cache
    _build()
    return _mem_cache


def get_collections_overview(engine: Any) -> Dict[str, Any]:
    cache = ensure_collections_cache(engine, background=False)
    active_ev = get_active_seasonal_event()
    seasonal_obj = None
    if active_ev:
        seasonal_obj = (cache.get("seasonal") or {}).get(active_ev["slug"])
        if not seasonal_obj:
            seasonal_obj = _resolve_collection(engine, active_ev)
            cache.setdefault("seasonal", {})[active_ev["slug"]] = seasonal_obj
            _save_disk_cache(cache)

    franchises_summary = []
    for f in cache.get("franchises") or []:
        franchises_summary.append({
            "slug": f["slug"],
            "title": f["title"],
            "icon": f.get("icon", "🎬"),
            "description": f.get("description", ""),
            "count": f["count"],
            "banner": f.get("banner", ""),
            "preview": f["items"][:4],
        })

    return {
        "seasonal": seasonal_obj,
        "franchises": franchises_summary,
    }


def get_collection_detail(engine: Any, slug: str) -> Optional[Dict[str, Any]]:
    cache = ensure_collections_cache(engine, background=False)
    for f in cache.get("franchises") or []:
        if f.get("slug") == slug:
            return f
    for s in (cache.get("seasonal") or {}).values():
        if s.get("slug") == slug:
            return s
    for spec in SEASONAL_EVENTS + FRANCHISES:
        if spec["slug"] == slug:
            return _resolve_collection(engine, spec)
    return None


def get_seasonal_feed_payload(engine: Any) -> Optional[Dict[str, Any]]:
    """Fast non-blocking seasonal payload for /api/feed injection (reads disk/memory cache only)."""
    active_ev = get_active_seasonal_event()
    if not active_ev:
        return None
    with _lock:
        if not _mem_cache:
            _mem_cache.update(_load_disk_cache())
        seasonal_obj = (_mem_cache.get("seasonal") or {}).get(active_ev["slug"])
    if seasonal_obj and seasonal_obj.get("items"):
        return seasonal_obj
    return None
