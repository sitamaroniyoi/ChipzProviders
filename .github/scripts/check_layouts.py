#!/usr/bin/env python3
"""Monitor perubahan layout/DOM situs sumber seluruh provider aktif.

Lima probe per provider (mirror selector & URL di kode Kotlin):
home page 1 (+ keterjangkauan sampel poster), pagination page 2,
search, detail (load), dan player (loadLinks). Hasil dibandingkan
dengan baseline di layout-state.json memakai hysteresis 2x gagal
berturut-turut sebelum alert Telegram dikirim; status BLOCKED
(Cloudflare/403/429/timeout) bersifat netral.

Privasi: stdout, --summary-md, dan layout-state.json yang di-commit
ke repo publik wajib tersamar (label "Provider NN", key hash, tanpa
URL/nama asli). Laporan --output-json (artifact) dan pesan Telegram
(privat) boleh memuat detail asli. Helper bersama dipakai ulang dari
audit_embeds.py tanpa mengubah perilakunya.
"""

import argparse
import concurrent.futures
import hashlib
import json
import os
import re
import socket
import sys
import urllib.parse
from datetime import datetime, timezone

sys.path.insert(0, os.path.dirname(os.path.abspath(__file__)))

import audit_embeds
import notify
from bs4 import BeautifulSoup

FAILING_STATUSES = {"BROKEN", "DEGRADED", "DRIFT", "SPA_SHELL", "DEAD"}
TIMEOUT = 15
MAX_BODY_BYTES = 1024 * 1024
SPA_MARKERS = (
    "__NEXT_DATA__", 'id="__next"', 'id="root"', 'id="app"',
    "window.__NUXT__", "data-reactroot",
)
EMPTY_MARKERS = (
    "nothing found", "no results found", "no results",
    "no videos found", "no video found", "sorry, but nothing matched",
    "tidak ditemukan", "tidak ada hasil", "0 videos found",
)
STOPWORDS = {
    "the", "and", "for", "with", "from", "this", "that", "video",
    "videos", "watch", "full", "free", "online", "sub", "indo", "eng",
    "english", "japanese", "jav", "hd", "uncensored", "censored",
}
DIRECT_MEDIA_RE = re.compile(r"https?://[^\s\"'\\]+\.(?:m3u8|mp4)(?:\?[^\s\"'\\]*)?")
LOGO_RE = re.compile(r"(?<![a-z])logo(?:final|[-_0-9.]|$)", re.IGNORECASE)
POSTER_REJECT_WORDS = (
    "placeholder", "blank.", "httpnull", "histats", "statcounter",
    "loader", "spinner",
)


# ------------------------------------------------------------------ fetch

def _is_dns_error(exc):
    cause = exc
    seen = set()
    while cause is not None and id(cause) not in seen:
        seen.add(id(cause))
        if isinstance(cause, socket.gaierror):
            return True
        cause = cause.__cause__ or cause.__context__
    return "name or service not known" in str(exc).lower() or \
        "nodename nor servname" in str(exc).lower() or \
        "getaddrinfo failed" in str(exc).lower()


def _classify_error(exc):
    if _is_dns_error(exc):
        return "dns"
    name = type(exc).__name__.lower()
    if "timeout" in name or "timed out" in str(exc).lower():
        return "timeout: %s" % exc
    if "connect" in name:
        return "connection: %s" % exc
    return "request: %s" % exc


def _headers(referer=None, provider_name=None, extra=None):
    headers = {
        "User-Agent": audit_embeds.DESKTOP_UA,
        "Accept-Language": "en-US,en;q=0.9",
        "Accept": "text/html,application/xhtml+xml,*/*;q=0.8",
    }
    if provider_name in audit_embeds.ANDROID_UA_PROVIDERS:
        headers["User-Agent"] = audit_embeds.ANDROID_UA
        headers["Accept-Language"] = "id,en;q=0.8"
    if referer:
        headers["Referer"] = referer
    if extra:
        headers.update(extra)
    return headers


def _fetch_with_requests(url, headers, head_only):
    import requests

    session = requests.Session()
    if head_only:
        resp = session.head(url, headers=headers, timeout=TIMEOUT,
                            allow_redirects=True)
        if resp.status_code in (405, 501):
            range_headers = dict(headers, Range="bytes=0-1023")
            resp = session.get(url, headers=range_headers, timeout=TIMEOUT,
                               stream=True, allow_redirects=True)
            resp.close()
        return audit_embeds.FetchResult(
            resp.status_code, "", resp.url, None,
            resp.headers.get("Content-Type", ""))
    resp = session.get(url, headers=headers, timeout=TIMEOUT,
                       stream=True, allow_redirects=True)
    try:
        body = resp.raw.read(MAX_BODY_BYTES, decode_content=True) or b""
    except Exception:
        body = b""
    finally:
        resp.close()
    text = body.decode(resp.encoding or "utf-8", errors="replace")
    return audit_embeds.FetchResult(
        resp.status_code, text, resp.url, None,
        resp.headers.get("Content-Type", ""))


def _fetch_with_curl_cffi(url, headers, head_only):
    from curl_cffi import requests as curl_requests

    if head_only:
        resp = curl_requests.head(url, headers=headers, timeout=TIMEOUT,
                                  allow_redirects=True,
                                  impersonate="chrome131")
        if resp.status_code in (405, 501):
            range_headers = dict(headers, Range="bytes=0-1023")
            resp = curl_requests.get(url, headers=range_headers,
                                     timeout=TIMEOUT, allow_redirects=True,
                                     impersonate="chrome131")
        return audit_embeds.FetchResult(
            resp.status_code, "", str(resp.url), None,
            resp.headers.get("Content-Type", ""))
    resp = curl_requests.get(url, headers=headers, timeout=TIMEOUT,
                             allow_redirects=True, impersonate="chrome131")
    body = (resp.content or b"")[:MAX_BODY_BYTES]
    text = body.decode(resp.encoding or "utf-8", errors="replace")
    return audit_embeds.FetchResult(
        resp.status_code, text, str(resp.url), None,
        resp.headers.get("Content-Type", ""))


def fetch_page(url, referer=None, provider_name=None, head_only=False):
    """Fetch satu halaman; curl_cffi (impersonate Chrome) bila tersedia,
    fallback requests. Error diklasifikasikan agar kompatibel dengan
    audit_embeds.page_problem()."""
    headers = _headers(referer=referer, provider_name=provider_name)
    try:
        return _fetch_with_curl_cffi(url, headers, head_only)
    except ImportError:
        pass
    except Exception:
        # curl_cffi ada tapi gagal inisialisasi/runtime: coba requests
        # sekali; bila itu pun gagal, error requests yang dilaporkan.
        pass
    try:
        return _fetch_with_requests(url, headers, head_only)
    except Exception as exc:
        return audit_embeds.FetchResult(None, "", url, _classify_error(exc))


def _problem_status(result):
    """page_problem() -> status monitor (DELETED menjadi DEAD)."""
    problem = audit_embeds.page_problem(result)
    if problem is None:
        return None
    return "DEAD" if problem == "DELETED" else problem


# ------------------------------------------------------------------ cards

def provider_kind(provider_name):
    if provider_name == "MissAV":
        return "missav"
    if provider_name == "NJav":
        return "njav"
    if provider_name == "SupJav":
        return "supjav"
    return "generic"


def _resolve(url, main_url, page_url=None):
    value = (url or "").strip()
    if not value or value.startswith(("data:", "javascript:", "mailto:", "#")):
        return None
    resolved = urllib.parse.urljoin(page_url or (main_url.rstrip("/") + "/"),
                                    value)
    if not resolved.startswith(("http://", "https://")):
        return None
    return resolved


def _text(element):
    return element.get_text(" ", strip=True) if element is not None else ""


def _poster_url_of(img, main_url, page_url=None):
    """Mirror GenericProvider.posterUrlOf()."""
    if img is None:
        return None
    classes = " ".join(img.get("class") or [])
    if "logo" in classes.lower():
        return None
    candidates = [
        img.get("data-front-lazy-src"),
        img.get("data-src"),
        img.get("data-original"),
        img.get("data-lazy-src"),
        (img.get("srcset") or "").split(" ")[0].strip(),
        (img.get("data-srcset") or "").split(" ")[0].strip(),
        img.get("src"),
    ]
    for raw in candidates:
        url = _resolve(raw, main_url, page_url)
        if not url:
            continue
        lowered = url.lower()
        if any(word in lowered for word in POSTER_REJECT_WORDS):
            continue
        if LOGO_RE.search(url):
            continue
        return url
    return None


def _javhana_poster(url):
    if url and "img.javhana.com/" in url:
        bare = re.sub(r"^https?://", "", url)
        return "https://i0.wp.com/%s?ssl=1" % bare
    return url


def _generic_card(element, provider_name, main_url, page_url=None):
    link = element if element.name == "a" else element.select_one("a[href]")
    if link is None:
        return None
    href = _resolve(link.get("href"), main_url, page_url)
    if not href or href in (main_url, main_url.rstrip("/") + "/"):
        return None
    if any(seg in href for seg in ("/category/", "/tag/", "/genre/", "/page/")):
        return None
    img = element.select_one("img")
    title = ""
    for candidate in (
            _text(element.select_one("p.clamp-2")),
            (img.get("alt") or "").strip() if img is not None else "",
            (link.get("title") or "").strip(),
            _text(element.select_one("h2, h3, .title"))):
        if candidate:
            title = candidate
            break
    poster = _poster_url_of(img, main_url, page_url)
    if not poster and provider_name == "JavMost":
        code = href.rstrip("/").rsplit("/", 1)[-1]
        if code:
            poster = "https://img2.javmost.ws/file_image/%s.jpg" % code
    if provider_name == "JavHana":
        poster = _javhana_poster(poster)
    return {"url": href, "title": title, "poster": poster or ""}


def _missav_card(element, main_url, page_url=None):
    link = element.select_one("a.text-secondary") or \
        element.select_one("a[href]")
    if link is None:
        return None
    href = _resolve(link.get("href"), main_url, page_url)
    if not href:
        return None
    img = element.select_one("img")
    title = _text(link)
    if not title and img is not None:
        title = (img.get("alt") or "").strip()
    badge = _text(element.select_one(".bg-blue-800"))
    if badge and title:
        title = "[%s] %s" % (badge, title)
    poster = None
    if img is not None:
        for attr in ("data-src", "data-original", "src"):
            poster = _resolve(img.get(attr), main_url, page_url)
            if poster:
                break
    return {"url": href, "title": title, "poster": poster or ""}


def _supjav_card(element, main_url, page_url=None):
    link = element if element.name == "a" else element.select_one("a[href]")
    if link is None:
        return None
    href = _resolve(link.get("href"), main_url, page_url)
    if not href or "/category/" in href or "/tag/" in href:
        return None
    img = element.select_one("img")
    title = ""
    for candidate in (
            (img.get("alt") or "").strip() if img is not None else "",
            (link.get("title") or "").strip(),
            _text(element.select_one("h2, h3, .title"))):
        if candidate:
            title = candidate
            break
    poster = None
    if img is not None:
        for attr in ("data-original", "data-src", "src"):
            poster = _resolve(img.get(attr), main_url, page_url)
            if poster:
                break
    return {"url": href, "title": title, "poster": poster or ""}


def _dedupe(cards):
    seen = set()
    out = []
    for card in cards:
        if card and card["url"] not in seen:
            seen.add(card["url"])
            out.append(card)
    return out


GENERIC_PRIMARY = (
    "div.post, article.post, article, div.item, div.video-item, div.thumb, "
    "div.card, div.video-card, a.vid-card, div.group.relative, li.post, "
    "div.movie-item, div.entry"
)
SUPJAV_PRIMARY = (
    "div.post, article.post, div.item, div.video-item, div.thumb, "
    "div.posts article, div.content article, li.post"
)


def _parse_cards(provider_name, soup, main_url, page_url=None):
    kind = provider_kind(provider_name)
    if kind in ("missav", "njav"):
        cards = _dedupe([_missav_card(el, main_url, page_url)
                         for el in soup.select(".thumbnail")])
        return cards, ("primary" if cards else "none")
    if kind == "supjav":
        cards = _dedupe([_supjav_card(el, main_url, page_url)
                         for el in soup.select(SUPJAV_PRIMARY)])
        if cards:
            return cards, "primary"
        fallback = []
        for img in soup.select("a[href] img"):
            parent = img.parent
            if parent is not None:
                fallback.append(_supjav_card(parent, main_url, page_url))
        cards = _dedupe(fallback)
        return cards, ("fallback" if cards else "none")
    # generic: fallback hanya bila hasil primary < 3 (mirror Kotlin).
    cards = _dedupe([_generic_card(el, provider_name, main_url, page_url)
                     for el in soup.select(GENERIC_PRIMARY)])
    if len(cards) >= 3:
        return cards, "primary"
    fallback = []
    for img in soup.select("a[href] img"):
        node = img
        while node is not None and node.name != "a":
            node = node.parent
        target = node if node is not None else img.parent
        if target is not None:
            fallback.append(
                _generic_card(target, provider_name, main_url, page_url))
    cards = _dedupe(fallback)
    return cards, ("fallback" if cards else "none")


def parse_home_cards(provider_name, html, main_url, page_url=None):
    soup = BeautifulSoup(html or "", "html.parser")
    return _parse_cards(provider_name, soup, main_url, page_url)


# ------------------------------------------------------------------- home

def is_spa_shell(html, card_count=0, result=None):
    if card_count != 0:
        return False
    if result is not None and audit_embeds.page_problem(result) is not None:
        return False
    if not any(marker in (html or "") for marker in SPA_MARKERS):
        return False
    soup = BeautifulSoup(html or "", "html.parser")
    for tag in soup(["script", "style", "noscript"]):
        tag.decompose()
    visible = soup.get_text(" ", strip=True)
    return len(visible) < 200


def probe_poster_urls(urls, main_url, provider_name=None, fetcher=None):
    """True hanya bila SEMUA sampel gagal definitif (404/410 atau
    Content-Type text/html). 403/429/503/timeout/error tidak dihitung."""
    fetcher = fetcher or fetch_page
    samples = [u for u in (urls or []) if u][:2]
    if not samples:
        return False
    for url in samples:
        result = fetcher(url, referer=main_url.rstrip("/") + "/",
                         provider_name=provider_name, head_only=True)
        if result.error:
            return False
        if result.status in (404, 410):
            continue
        if result.status in (403, 429, 503):
            return False
        content_type = (result.content_type or "").lower()
        if content_type.startswith("text/html"):
            continue
        return False
    return True


def probe_home(provider, baseline=None, fetcher=None, poster_fetcher=None):
    fetcher = fetcher or fetch_page
    name = provider["name"]
    main_url = provider["main_url"]
    base_url = provider.get("base_url") or main_url
    result = fetcher(base_url, referer=main_url.rstrip("/") + "/",
                     provider_name=name)
    probe = {
        "status": "OK", "reason": "", "card_count": 0,
        "selector_mode": "none", "title_coverage": 0.0,
        "poster_coverage": 0.0, "poster_probe_broken": False,
        "cards": [], "http_status": result.status,
        "final_url": result.final_url or base_url,
    }
    problem = _problem_status(result)
    if problem:
        probe["status"] = problem
        probe["reason"] = "home page %s" % problem.lower()
        return probe

    cards, mode = parse_home_cards(name, result.text, main_url,
                                   result.final_url or base_url)
    probe["cards"] = cards
    probe["card_count"] = len(cards)
    probe["selector_mode"] = mode
    if cards:
        probe["title_coverage"] = round(
            sum(1 for c in cards if c["title"]) / len(cards), 4)
        probe["poster_coverage"] = round(
            sum(1 for c in cards if c["poster"]) / len(cards), 4)

    if not cards and is_spa_shell(result.text, card_count=0, result=result):
        probe["status"] = "SPA_SHELL"
        probe["reason"] = "home page is an empty SPA shell"
        return probe
    if not cards:
        probe["status"] = "BROKEN"
        probe["reason"] = "no cards found on home page"
        return probe

    poster_urls = [c["poster"] for c in cards if c["poster"]]
    probe["poster_probe_broken"] = probe_poster_urls(
        poster_urls, main_url, name, fetcher=poster_fetcher or fetcher)

    if probe["poster_coverage"] < 0.5 or probe["title_coverage"] < 0.5 \
            or probe["poster_probe_broken"]:
        probe["status"] = "DEGRADED"
        reasons = []
        if probe["title_coverage"] < 0.5:
            reasons.append("title coverage %.0f%%"
                           % (probe["title_coverage"] * 100))
        if probe["poster_coverage"] < 0.5:
            reasons.append("poster coverage %.0f%%"
                           % (probe["poster_coverage"] * 100))
        if probe["poster_probe_broken"]:
            reasons.append("poster samples unreachable")
        probe["reason"] = "; ".join(reasons)
        return probe

    baseline_count = (baseline or {}).get("card_count") or 0
    if mode == "fallback":
        probe["status"] = "DRIFT"
        probe["reason"] = "primary selector missed, fallback used"
    elif baseline_count >= 5 and len(cards) < baseline_count * 0.4:
        probe["status"] = "DRIFT"
        probe["reason"] = "card count dropped vs baseline"
    return probe


# -------------------------------------------------------------- pagination

def probe_pagination(provider, page1_urls, fetcher=None):
    fetcher = fetcher or fetch_page
    name = provider["name"]
    main_url = provider["main_url"]
    base_url = provider.get("base_url") or main_url
    url = audit_embeds.paged_url(name, base_url, 2)
    result = fetcher(url, referer=base_url, provider_name=name)
    probe = {"status": "OK", "reason": "", "url": url,
             "card_count": 0, "overlap": 0.0,
             "http_status": result.status}
    problem = _problem_status(result)
    if problem:
        probe["status"] = problem
        probe["reason"] = "page 2 %s" % problem.lower()
        return probe
    cards, _ = parse_home_cards(name, result.text, main_url,
                                result.final_url or url)
    page2_urls = {c["url"] for c in cards}
    probe["card_count"] = len(cards)
    if not page2_urls:
        probe["status"] = "DEGRADED"
        probe["reason"] = "page 2 empty"
        return probe
    overlap = len(set(page1_urls or []) & page2_urls) / len(page2_urls)
    probe["overlap"] = round(overlap, 4)
    if overlap >= 0.5:
        probe["status"] = "DEGRADED"
        probe["reason"] = "page 2 overlaps page 1"
    return probe


# ------------------------------------------------------------------ search

def pick_search_query(cards):
    titles = [c.get("title", "") for c in (cards or [])[:3]]
    for title in titles:
        match = re.search(r"[A-Za-z]{2,6}-\d{2,5}", title or "")
        if match:
            return match.group(0)
    for title in titles:
        for token in re.findall(r"[A-Za-z0-9]+", title or ""):
            if 4 <= len(token) <= 12 and token.lower() not in STOPWORDS:
                return token
    return "sub"


def search_url_for(provider_name, main_url, query):
    main_url = main_url.rstrip("/")
    q = urllib.parse.quote_plus((query or "").strip())
    q_path = q.replace("+", "%20")
    if provider_name in ("MissAV", "NJav"):
        return "%s/en/search/%s?page=1" % (main_url, q_path)
    if provider_name == "FreePornVideos":
        return "%s/search/?q=%s" % (main_url, q)
    if provider_name in ("FullPorner", "Javtiful", "LtxJav"):
        return "%s/search?q=%s" % (main_url, q)
    if provider_name == "JavHana":
        return "%s/id/search?q=%s" % (main_url, q)
    if provider_name == "JavHey":
        return "%s/search?s=%s" % (main_url, q)
    if provider_name == "JavMost":
        return "%s/search/%s/" % (main_url, q_path)
    if provider_name == "PornHD8K":
        return "%s/search/%s" % (main_url, q_path)
    return "%s/?s=%s" % (main_url, q)


def parse_search_results(provider_name, html, main_url, page_url=None):
    kind = provider_kind(provider_name)
    if kind in ("missav", "njav"):
        cards, _ = parse_home_cards(provider_name, html, main_url, page_url)
        return cards
    soup = BeautifulSoup(html or "", "html.parser")
    if kind == "supjav":
        # Mirror SupJavProvider.search(): cleanup & marker lebih sempit.
        for node in soup.select(
                "aside, #sidebar, .sidebar, .widget-area, header, footer, "
                "nav, .related"):
            node.decompose()
        text = soup.get_text(" ", strip=True).lower()
        if "nothing found" in text or "no results" in text:
            return []
        cards, _ = _parse_cards(provider_name, soup, main_url, page_url)
        return cards
    # generic: mirror GenericProvider.toSearchResultsOnly()
    for node in soup.select(
            "aside, #sidebar, .sidebar, .widget-area, header, footer, nav, "
            ".related, .related-videos, .related-posts, .recommended, "
            ".popular-videos"):
        node.decompose()
    scope = soup.select_one("#primary, main, #main, .content-area, #content") \
        or soup.body or soup
    scope_text = scope.get_text(" ", strip=True).lower()
    cards, _ = _parse_cards(provider_name, scope, main_url, page_url)
    if any(marker in scope_text for marker in EMPTY_MARKERS) and (
            not cards or "nothing found" in scope_text
            or "sorry, but nothing matched" in scope_text):
        return []
    return cards


def probe_search(provider, cards, fetcher=None):
    fetcher = fetcher or fetch_page
    name = provider["name"]
    main_url = provider["main_url"]
    query = pick_search_query(cards)
    url = search_url_for(name, main_url, query)
    result = fetcher(url, referer=main_url.rstrip("/") + "/",
                     provider_name=name)
    probe = {"status": "OK", "reason": "", "query": query, "url": url,
             "result_count": 0, "http_status": result.status}
    problem = _problem_status(result)
    if problem:
        probe["status"] = problem
        probe["reason"] = "search %s" % problem.lower()
        return probe
    results = parse_search_results(name, result.text, main_url,
                                   result.final_url or url)
    probe["result_count"] = len(results)
    if not results:
        probe["status"] = "DEGRADED"
        probe["reason"] = "search returned no results"
    return probe


# ----------------------------------------------------------- detail/player

def _meta_content(soup, selector):
    tag = soup.select_one(selector)
    if tag is None:
        return ""
    return (tag.get("content") or "").strip()


def _valid_detail_poster(url, main_url, page_url=None):
    resolved = _resolve(url, main_url, page_url)
    if not resolved:
        return None
    if LOGO_RE.search(resolved) or "httpnull" in resolved.lower():
        return None
    return resolved


def parse_detail(provider_name, html, url, main_url):
    """Mirror load() tiap kind provider."""
    kind = provider_kind(provider_name)
    soup = BeautifulSoup(html or "", "html.parser")
    page_url = url

    if kind in ("missav", "njav"):
        title = _meta_content(soup, "meta[property='og:title']") or \
            _text(soup.select_one("h1"))
        poster = _resolve(_meta_content(soup, "meta[property='og:image']"),
                          main_url, page_url)
        if not poster:
            video = soup.select_one("video")
            if video is not None:
                poster = _resolve(video.get("poster"), main_url, page_url)
        plot = _meta_content(soup, "meta[property='og:description']") or \
            _meta_content(soup, "meta[name='description']")
        return {"title": title, "poster": poster or "", "plot": plot}

    if kind == "supjav":
        title = _text(soup.select_one("h1")) or \
            _meta_content(soup, "meta[property='og:title']")
        poster = _resolve(_meta_content(soup, "meta[property='og:image']"),
                          main_url, page_url) or \
            _resolve(_meta_content(soup, "meta[name='twitter:image']"),
                     main_url, page_url)
        if not poster:
            img = soup.select_one("article img, .entry-content img, main img")
            if img is not None:
                for attr in ("data-src", "data-original", "src"):
                    candidate = _resolve(img.get(attr), main_url, page_url)
                    if candidate and "placeholder" not in candidate.lower():
                        poster = candidate
                        break
        plot = _meta_content(soup, "meta[property='og:description']") or \
            _meta_content(soup, "meta[name='description']")
        if not plot:
            for p in soup.select(".entry-content p, article p, main p"):
                text = _text(p)
                if len(text) >= 40:
                    plot = text
                    break
        return {"title": title, "poster": poster or "", "plot": plot}

    # generic: mirror GenericProvider.load()
    title = ""
    if provider_name != "JavMost":
        title = _meta_content(soup, "meta[property='og:title']")
    if not title:
        for h1 in soup.select("h1"):
            text = _text(h1)
            if text and text.lower() != provider_name.lower():
                title = text
                break
    if not title and soup.title is not None:
        title = _text(soup.title).split(" | ")[0].strip()

    poster = None
    if provider_name == "JavMost":
        code = (url or "").rstrip("/").rsplit("/", 1)[-1]
        if code:
            poster = "https://img2.javmost.ws/file_image/%s.jpg" % code
    if not poster:
        poster = _valid_detail_poster(
            _meta_content(soup, "meta[property='og:image']"),
            main_url, page_url)
    if not poster:
        poster = _valid_detail_poster(
            _meta_content(soup, "meta[name='twitter:image']"),
            main_url, page_url)
    if not poster:
        video = soup.select_one("video[poster]")
        if video is not None:
            poster = _resolve(video.get("poster"), main_url, page_url)
    if not poster and provider_name == "FullPorner":
        match = re.search(r"/player/([A-Za-z0-9]+)/\d+", html or "")
        if match:
            poster = "https://xiaoshenke.net/vid/%s/720/i" % \
                match.group(1)[::-1]
    if not poster:
        img = soup.select_one(".large-screenimg img, .large-screenshot img")
        poster = _poster_url_of(img, main_url, page_url)
    if not poster:
        for img in soup.select(
                "article img, .entry-content img, .post-content img, "
                ".video-player img, .player img, main img"):
            poster = _poster_url_of(img, main_url, page_url)
            if poster:
                break
    if not poster:
        for img in soup.select("img"):
            poster = _poster_url_of(img, main_url, page_url)
            if poster:
                break
    if provider_name == "JavHana":
        poster = _javhana_poster(poster)
    if provider_name == "PornHD8K" and poster:
        poster = re.sub(r"https?://(?:[^/]*\.)?pornhd8k\.net",
                        main_url.rstrip("/"), poster)

    plot = _meta_content(soup, "meta[property='og:description']") or \
        _meta_content(soup, "meta[name='description']")
    if not plot:
        for p in soup.select(
                ".entry-content p, .post-content p, article p, "
                ".description p, .video-description p, main p"):
            text = _text(p)
            if len(text) >= 40:
                plot = text
                break
    return {"title": title, "poster": poster or "", "plot": plot}


def probe_detail_and_player(provider, cards, fetcher=None):
    fetcher = fetcher or fetch_page
    name = provider["name"]
    main_url = provider["main_url"]
    samples = [c["url"] for c in (cards or [])[:2] if c.get("url")]
    detail = {"status": "SKIPPED", "reason": "no sample video",
              "title": "", "poster": "", "plot": "", "sample_url": ""}
    player = {"status": "SKIPPED", "reason": "no sample video",
              "markers": [], "trusted_embeds": [], "generic_embeds": [],
              "direct_media": False}
    if not samples:
        return detail, player

    result = fetcher(samples[0], referer=main_url.rstrip("/") + "/",
                     provider_name=name)
    sample_url = samples[0]
    if len(samples) > 1:
        lowered = (result.text or "").lower()
        if any(phrase in lowered
               for phrase in audit_embeds.DELETED_PHRASES):
            sample_url = samples[1]
            result = fetcher(sample_url, referer=main_url.rstrip("/") + "/",
                             provider_name=name)

    detail["sample_url"] = sample_url
    detail["http_status"] = result.status
    problem = _problem_status(result)
    if problem:
        detail["status"] = problem
        detail["reason"] = "detail page %s" % problem.lower()
        player["status"] = problem
        player["reason"] = "detail page %s" % problem.lower()
        return detail, player

    parsed = parse_detail(name, result.text, result.final_url or sample_url,
                          main_url)
    detail.update(parsed)
    if not parsed["title"] or \
            parsed["title"].lower() == name.lower() or not parsed["poster"]:
        detail["status"] = "DEGRADED"
        reasons = []
        if not parsed["title"] or parsed["title"].lower() == name.lower():
            reasons.append("detail title missing")
        if not parsed["poster"]:
            reasons.append("detail poster missing")
        detail["reason"] = "; ".join(reasons)
    else:
        detail["status"] = "OK"
        detail["reason"] = ""

    trusted, generic, markers = audit_embeds.extract_embeds(
        name, result.text, result.final_url or sample_url)
    direct = bool(DIRECT_MEDIA_RE.search(result.text or ""))
    player.update({
        "markers": markers,
        "trusted_embeds": trusted,
        "generic_embeds": generic,
        "direct_media": direct,
    })
    if markers or trusted or generic or direct:
        player["status"] = "OK"
        player["reason"] = ""
    else:
        player["status"] = "BROKEN"
        player["reason"] = "no player markers or embeds found"
    return detail, player


# -------------------------------------------------------------- aggregate

def _status_of(probe):
    if isinstance(probe, dict):
        return probe.get("status", "SKIPPED")
    return probe or "SKIPPED"


def aggregate_provider_status(home, pagination, search, detail, player):
    home_s = _status_of(home)
    if home_s in ("BLOCKED", "DEAD", "SPA_SHELL"):
        return home_s
    if home_s == "BROKEN" or _status_of(player) == "BROKEN":
        return "BROKEN"
    if "DEGRADED" in (home_s, _status_of(pagination), _status_of(search),
                      _status_of(detail)):
        return "DEGRADED"
    if home_s == "DRIFT":
        return "DRIFT"
    return "OK"


def check_provider(provider, baseline=None, fetcher=None):
    fetcher = fetcher or fetch_page
    result = {
        "folder": provider["folder"],
        "label": provider.get("label", ""),
        "name": provider["name"],
        "main_url": provider.get("main_url"),
        "base_url": provider.get("base_url"),
        "status": "BROKEN",
        "sample_url": "",
        "probes": {},
    }
    if not provider.get("main_url"):
        result["probes"] = {
            key: {"status": "SKIPPED", "reason": "config unreadable"}
            for key in ("home", "pagination", "search", "detail", "player")
        }
        result["probes"]["home"] = {
            "status": "BROKEN", "reason": "provider config unreadable",
            "card_count": 0, "selector_mode": "none",
            "title_coverage": 0.0, "poster_coverage": 0.0,
            "poster_probe_broken": False, "cards": [],
        }
        return result

    home = probe_home(provider, baseline=baseline, fetcher=fetcher)
    cards = home.pop("cards", [])
    result["sample_cards"] = cards[:5]
    if cards:
        result["sample_url"] = cards[0]["url"]

    if home["status"] in ("BLOCKED", "DEAD", "SPA_SHELL"):
        skipped = {"status": "SKIPPED",
                   "reason": "home %s" % home["status"].lower()}
        pagination = dict(skipped)
        search = dict(skipped)
        detail = dict(skipped)
        player = dict(skipped)
    else:
        pagination = probe_pagination(
            provider, [c["url"] for c in cards], fetcher=fetcher)
        search = probe_search(provider, cards, fetcher=fetcher)
        detail, player = probe_detail_and_player(
            provider, cards, fetcher=fetcher)
        if detail.get("sample_url"):
            result["sample_url"] = detail["sample_url"]

    result["probes"] = {
        "home": home, "pagination": pagination, "search": search,
        "detail": detail, "player": player,
    }
    result["status"] = aggregate_provider_status(
        home, pagination, search, detail, player)
    return result


# ------------------------------------------------------------------- state

def state_key(folder):
    return "p_" + hashlib.sha256(
        folder.lower().encode("utf-8")).hexdigest()[:10]


def load_state(path):
    try:
        with open(path, encoding="utf-8") as handle:
            state = json.load(handle)
        if isinstance(state, dict) and isinstance(
                state.get("providers"), dict):
            state.setdefault("version", 1)
            return state
    except (OSError, ValueError):
        pass
    return {"version": 1, "providers": {}}


def save_state(path, state):
    with open(path, "w", encoding="utf-8") as handle:
        json.dump(state, handle, indent=2, sort_keys=True)
        handle.write("\n")


def _failed_probes(result):
    failed = []
    for probe_name, probe in (result.get("probes") or {}).items():
        if probe.get("status") in FAILING_STATUSES:
            failed.append({
                "name": probe_name,
                "status": probe.get("status"),
                "reason": probe.get("reason", ""),
            })
    return failed


def update_state(state, results, force_alert=False, now=None):
    """Terapkan state machine hysteresis; kembalikan event alert/recovery.

    BLOCKED netral: tidak menaikkan consecutive_failures, tidak mengubah
    last_alerted_status, tidak mengirim alert.
    """
    now = now or datetime.now(timezone.utc).isoformat()
    providers = state.setdefault("providers", {})
    state["version"] = 1
    state["updated_at"] = now
    events = []

    for result in results:
        key = state_key(result["folder"])
        entry = providers.get(key) or {
            "status": "OK",
            "last_alerted_status": "OK",
            "consecutive_failures": 0,
            "baseline": None,
            "last_checked_at": None,
        }
        providers[key] = entry
        status = result["status"]
        entry["status"] = status
        entry["last_checked_at"] = now

        if status == "BLOCKED":
            continue

        if status in FAILING_STATUSES:
            entry["consecutive_failures"] = \
                int(entry.get("consecutive_failures") or 0) + 1
            if (entry["consecutive_failures"] >= 2 or force_alert) and \
                    status != entry.get("last_alerted_status"):
                events.append({
                    "type": "alert",
                    "provider": result["name"],
                    "folder": result["folder"],
                    "from_status": entry.get("last_alerted_status", "OK"),
                    "to_status": status,
                    "consecutive_failures": entry["consecutive_failures"],
                    "failed_probes": _failed_probes(result),
                    "sample_url": result.get("sample_url", ""),
                })
                entry["last_alerted_status"] = status
        elif status == "OK":
            entry["consecutive_failures"] = 0
            home = (result.get("probes") or {}).get("home") or {}
            if home.get("selector_mode") == "primary" or \
                    not entry.get("baseline"):
                entry["baseline"] = {
                    "card_count": home.get("card_count", 0),
                    "selector_mode": home.get("selector_mode", "none"),
                    "poster_coverage": home.get("poster_coverage", 0.0),
                    "title_coverage": home.get("title_coverage", 0.0),
                }
            if entry.get("last_alerted_status") in FAILING_STATUSES:
                events.append({
                    "type": "recovery",
                    "provider": result["name"],
                    "folder": result["folder"],
                    "from_status": entry["last_alerted_status"],
                    "to_status": "OK",
                    "consecutive_failures": 0,
                    "failed_probes": [],
                    "sample_url": result.get("sample_url", ""),
                })
                entry["last_alerted_status"] = "OK"
    return events


# ----------------------------------------------------------------- summary

def build_summary_md(results):
    """Tabel Markdown tersamar untuk $GITHUB_STEP_SUMMARY/stdout."""
    names = [r["name"] for r in results] + [r["folder"] for r in results]
    lines = [
        "## Layout Monitor",
        "",
        "| Provider | Overall | Home | Page 2 | Search | Detail | Player |",
        "|---|---|---|---|---|---|---|",
    ]
    for result in results:
        probes = result.get("probes") or {}
        row = [
            result.get("label") or "Provider ??",
            result.get("status", "?"),
            _status_of(probes.get("home")),
            _status_of(probes.get("pagination")),
            _status_of(probes.get("search")),
            _status_of(probes.get("detail")),
            _status_of(probes.get("player")),
        ]
        lines.append("| %s |" % " | ".join(
            audit_embeds.mask(cell, names) for cell in row))
    counts = {}
    for result in results:
        counts[result["status"]] = counts.get(result["status"], 0) + 1
    lines.append("")
    lines.append("Total: %d provider (%s)" % (
        len(results),
        ", ".join("%s %d" % (status, counts[status])
                  for status in sorted(counts))))
    return audit_embeds.mask("\n".join(lines) + "\n", names)


# --------------------------------------------------------------------- CLI

def main(argv=None):
    parser = argparse.ArgumentParser(
        description="Monitor perubahan layout situs sumber provider.")
    parser.add_argument("--provider", default="",
                        help="folder provider (kosong = semua aktif)")
    parser.add_argument("--output-json", required=True)
    parser.add_argument("--summary-md", required=True)
    parser.add_argument("--state-file", default="layout-state.json")
    parser.add_argument("--update-state", action="store_true")
    parser.add_argument("--force-alert", action="store_true")
    parser.add_argument("--notify", action="store_true")
    args = parser.parse_args(argv)

    providers = audit_embeds.discover_providers()
    if args.provider:
        wanted = args.provider.strip().lower()
        providers = [p for p in providers
                     if p["folder"].lower() == wanted
                     or p["name"].lower() == wanted]
        if not providers:
            print("Provider tidak ditemukan: %s"
                  % audit_embeds.mask(args.provider))
            return 2

    state = load_state(args.state_file)
    baselines = {}
    for provider in providers:
        entry = state["providers"].get(state_key(provider["folder"])) or {}
        baselines[provider["folder"]] = entry.get("baseline")

    def run(provider):
        return check_provider(provider,
                              baseline=baselines.get(provider["folder"]))

    if len(providers) > 1:
        with concurrent.futures.ThreadPoolExecutor(max_workers=5) as pool:
            results = list(pool.map(run, providers))
    else:
        results = [run(p) for p in providers]

    events = update_state(state, results, force_alert=args.force_alert)
    if args.update_state:
        save_state(args.state_file, state)

    counts = {}
    for result in results:
        counts[result["status"]] = counts.get(result["status"], 0) + 1

    report = {
        "generated_at": datetime.now(timezone.utc).isoformat(),
        "summary": counts,
        "providers": results,
        "events": events,
    }
    with open(args.output_json, "w", encoding="utf-8") as handle:
        json.dump(report, handle, indent=2, ensure_ascii=False)
        handle.write("\n")

    summary = build_summary_md(results)
    with open(args.summary_md, "w", encoding="utf-8") as handle:
        handle.write(summary)
    print(summary, end="")

    if args.notify:
        outcome = notify.send_telegram_alerts(
            events, counts,
            os.environ.get("TELEGRAM_BOT_TOKEN", ""),
            os.environ.get("TELEGRAM_CHAT_ID", ""),
            run_url=os.environ.get("GITHUB_RUN_URL", ""))
        names = [p["name"] for p in providers]
        if outcome["skipped"]:
            print("Notifikasi: dilewati (tidak ada event / secret kosong).")
        else:
            print("Notifikasi: %d pesan terkirim, %d error."
                  % (outcome["sent"], len(outcome["errors"])))
            for error in outcome["errors"]:
                print(audit_embeds.mask(error, names))
    return 0


if __name__ == "__main__":
    sys.exit(main())
