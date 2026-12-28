#!/usr/bin/env python3
"""Audit kesehatan embed seluruh provider aktif (Phase 3).

Mode default report-only: menulis laporan lengkap ke --output-json
(artifact, tidak disamarkan) dan ringkasan tersamar ke --summary-md
(untuk $GITHUB_STEP_SUMMARY) serta stdout. File embed-watchlist.json
hanya diubah bila --update-watchlist diberikan, dan itu pun hanya
field unknown_hosts; version, hosts, dan field lain tidak disentuh.

Daftar provider ditemukan otomatis dari folder yang berisi
build.gradle.kts (kecuali common/ dan daftar disabled di
settings.gradle.kts), jadi provider baru/terhapus tidak perlu
mengedit script ini.
"""

import argparse
import base64
import concurrent.futures
import json
import os
import re
import socket
import sys
import threading
import time
from datetime import datetime, timezone
from urllib.parse import urljoin, urlparse

import requests
from bs4 import BeautifulSoup

ROOT = os.path.abspath(os.path.join(os.path.dirname(__file__), "..", ".."))
STATUSES = ["OK", "UNSUPPORTED", "DELETED", "BLOCKED", "PARSER_BROKEN"]
ERAS = [("baru", [1]), ("tengah", [15, 10, 5]), ("lama", [50, 30, 20, 10])]
MAX_VIDEOS_PER_ERA = 2
MAX_EMBED_PROBES = 3
TIMEOUT = 10

DESKTOP_UA = (
    "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 "
    "(KHTML, like Gecko) Chrome/131.0.0.0 Safari/537.36"
)
# Sama seperti GenericProvider.kt: UA desktop kena challenge di dua
# provider ini, UA Android lolos bersih.
ANDROID_UA = (
    "Mozilla/5.0 (Linux; Android 14; Pixel 8) AppleWebKit/537.36 "
    "(KHTML, like Gecko) Chrome/131.0 Mobile Safari/537.36"
)
ANDROID_UA_PROVIDERS = {"JavHana", "LtxJav"}

# Host bawaan extractor CloudStream3 (jaring pengaman false positive).
# Token tanpa titik dicocokkan sebagai bagian label pertama hostname
# agar keluarga mirror (mis. doodstream, d000d, ds2play) ikut tertangkap.
BUILTIN_SUPPORTED = [
    "dood", "d000d", "d0000d", "ds2play", "playmogo.com", "streamtape",
    "voe", "filemoon", "vidhide", "mixdrop", "upstream",
    # Keluarga StreamWish di extractor bawaan aplikasi (StreamWishExtractor.kt),
    # termasuk mirror yang namanya tidak mengandung "streamwish".
    "wish", "hgcloud", "hglink", "streamhg", "kswplayer", "swhoi",
    "multimovies.cloud", "uqloads", "streamhls", "neko-stream", "swdyu",
    "vtube", "lulustream", "filelions", "sendvid", "mp4upload", "uqload",
    "vidoza", "streamsb", "youtube.com", "youtu.be", "vimeo.com",
    "dailymotion.com",
    # Player sendiri JavHey (domain berputar, isinya m3u8 langsung).
    "subindo",  # rotasi player sendiri JavHey (*subindo.*)
]

AD_DOMAINS = [
    "pornfhd.com", "google", "googletagmanager", "doubleclick",
    "cloudflare", "facebook", "histats", "statcounter", "exoclick",
    "trafficjunky", "popads", "adsterra",
    # Iklan/widget yang terbukti muncul sebagai iframe di halaman video
    # pada run pertama dan bukan host embed (false positive).
    "magsrv.com", "mayzaent.com", "myavlive.com", "mavrtracktor.com",
    "pine-harbor.shop", "labadena.com", "jwpcdn.com", "trakteer.id",
]
AD_PATHS = ["/smartpop/", "/api/spots/", "/widgets/", "/iframe.php"]
ASSET_EXTENSIONS = (".js", ".css", ".png", ".jpg", ".jpeg", ".gif",
                    ".webp", ".svg", ".ico", ".woff", ".woff2")

DELETED_PHRASES = [
    "file was deleted", "no longer available", "video not found",
    "has been removed", "file expired", "been deleted",
    "this video is unavailable", "file not found", "video deleted",
]
CF_PHRASES = ["just a moment", "cf-chl-", "attention required"]

# Penyamaran ringkasan, selaras /tmp/mask.sed di build.yml.
SENSITIVE_RE = re.compile(
    r"(porn[a-z]*|jav[a-z]*|nsfw|uncensored|decensored|censored|anal|"
    r"fc2|madou|ltx|dewasa|adult|xxx)",
    re.IGNORECASE,
)

_thread_local = threading.local()


def session():
    if not hasattr(_thread_local, "session"):
        s = requests.Session()
        s.headers.update({
            "User-Agent": DESKTOP_UA,
            "Accept-Language": "en-US,en;q=0.9",
            "Accept": "text/html,application/xhtml+xml,*/*;q=0.8",
        })
        _thread_local.session = s
    return _thread_local.session


def normalize_host(host):
    host = (host or "").strip().lower()
    host = host.split(":")[0]
    if host.startswith("www."):
        host = host[4:]
    return host


def host_of(url):
    try:
        return normalize_host(urlparse(url).hostname or "")
    except ValueError:
        return ""


def mask(text, provider_names=()):
    out = str(text)
    for name in provider_names:
        out = re.sub(re.escape(name), "provider", out, flags=re.IGNORECASE)
    return SENSITIVE_RE.sub("media", out)


# ---------------------------------------------------------------- discovery

def disabled_providers():
    path = os.path.join(ROOT, "settings.gradle.kts")
    try:
        text = open(path, encoding="utf-8", errors="replace").read()
    except OSError:
        return set()
    m = re.search(r"val\s+disabled\s*=\s*listOf(?:<[^>]*>)?\s*\((.*?)\)",
                  text, re.DOTALL)
    if not m:
        return set()
    return set(re.findall(r'"([^"]+)"', m.group(1)))


def string_literals(text):
    """Semua literal string Kotlin beserta posisi awalnya."""
    out = []
    for m in re.finditer(r'"((?:[^"\\]|\\.)*)"', text):
        out.append((m.start(), m.group(1).replace('\\"', '"')))
    return out


def matching_paren(text, open_index):
    depth = 0
    in_string = False
    i = open_index
    while i < len(text):
        ch = text[i]
        if in_string:
            if ch == "\\":
                i += 1
            elif ch == '"':
                in_string = False
        elif ch == '"':
            in_string = True
        elif ch == "(":
            depth += 1
        elif ch == ")":
            depth -= 1
            if depth == 0:
                return i
        i += 1
    return len(text) - 1


def parse_generic(text):
    """GenericProvider("Nama", "https://...", "en", listOf(...), "/home")"""
    m = re.search(r"GenericProvider\s*\(", text)
    if not m:
        return None
    start = m.end() - 1
    end = matching_paren(text, start)
    body = text[start:end + 1]
    literals = string_literals(body)
    if len(literals) < 2:
        return None
    name, main_url = literals[0][1], literals[1][1]
    home_path = ""
    list_match = re.search(r"listOf\s*\(", body)
    if list_match:
        list_end = matching_paren(body, list_match.end() - 1)
        after = [v for pos, v in literals if pos > list_end]
        if after:
            home_path = after[0]
    return name, main_url, main_url + home_path


def parse_custom(text):
    name_m = re.search(r'override\s+var\s+name\s*=\s*"([^"]+)"', text)
    url_m = re.search(r'override\s+var\s+mainUrl\s*=\s*"([^"]+)"', text)
    if not name_m or not url_m:
        return None
    name, main_url = name_m.group(1), url_m.group(1)
    base_url = main_url
    page_m = re.search(r"mainPageOf\s*\(", text)
    if page_m:
        start = page_m.end() - 1
        body = text[start:matching_paren(text, start) + 1]
        literals = string_literals(body)
        if literals:
            first = literals[0][1].replace("$mainUrl", main_url)
            first = re.sub(r"\$\{[^}]+\}", main_url, first)
            base_url = urljoin(main_url + "/", first)
    return name, main_url, base_url


def discover_providers():
    disabled = disabled_providers()
    providers = []
    for folder in sorted(os.listdir(ROOT)):
        path = os.path.join(ROOT, folder)
        if not os.path.isdir(path) or folder == "common":
            continue
        if folder in disabled:
            continue
        if not os.path.exists(os.path.join(path, "build.gradle.kts")):
            continue
        config = None
        error = None
        kt_files = []
        for dirpath, _dirs, files in os.walk(
                os.path.join(path, "src", "main", "kotlin")):
            for f in sorted(files):
                if f.endswith(".kt"):
                    kt_files.append(os.path.join(dirpath, f))
        for kt in kt_files:
            try:
                text = open(kt, encoding="utf-8", errors="replace").read()
            except OSError as exc:
                error = str(exc)
                continue
            config = parse_generic(text) or parse_custom(text)
            if config:
                break
        entry = {
            "folder": folder,
            "label": "Provider %02d" % (len(providers) + 1),
            "name": config[0] if config else folder,
            "main_url": config[1] if config else None,
            "base_url": config[2] if config else None,
            "error": None if config else (error or "konfigurasi tidak terbaca"),
        }
        providers.append(entry)
    return providers


def load_watchlist():
    path = os.path.join(ROOT, "embed-watchlist.json")
    try:
        with open(path, encoding="utf-8") as f:
            return json.load(f)
    except (OSError, ValueError):
        return {}


def supported_hosts(watchlist):
    hosts = set()
    for key in ("hosts", "abaikan", "ditangani_generik"):
        section = watchlist.get(key)
        if isinstance(section, dict):
            hosts.update(normalize_host(h) for h in section)
    sources = [
        os.path.join(ROOT, "common", "src", "main", "kotlin",
                     "com", "chipzstream", "Extractors.kt"),
    ]
    supjav = os.path.join(ROOT, "SupJav", "src", "main", "kotlin")
    for dirpath, _dirs, files in os.walk(supjav):
        sources.extend(os.path.join(dirpath, f) for f in files
                       if f.endswith(".kt"))
    for path in sources:
        try:
            text = open(path, encoding="utf-8", errors="replace").read()
        except OSError:
            continue
        for url in re.findall(r'override\s+var\s+mainUrl\s*=\s*"([^"]+)"',
                              text):
            hosts.add(host_of(url))
    hosts.discard("")
    return hosts


def is_supported(host, supported):
    if not host:
        return False
    if host in supported:
        return True
    if any(host.endswith("." + s) for s in supported if s):
        return True
    first_label = host.split(".")[0]
    for token in BUILTIN_SUPPORTED:
        if "." in token:
            if host == token or host.endswith("." + token):
                return True
        elif token in first_label:
            return True
    return False


# ------------------------------------------------------------------- fetch

class FetchResult:
    def __init__(self, status=None, text="", final_url="", error=None,
                 content_type=""):
        self.status = status
        self.text = text
        self.final_url = final_url
        self.error = error
        self.content_type = content_type


def fetch(url, referer=None, provider_name=None):
    headers = {}
    if referer:
        headers["Referer"] = referer
    if provider_name in ANDROID_UA_PROVIDERS:
        headers["User-Agent"] = ANDROID_UA
    try:
        resp = session().get(url, headers=headers, timeout=TIMEOUT,
                             stream=True, allow_redirects=True)
        try:
            body = resp.raw.read(512 * 1024, decode_content=True) or b""
        except Exception:
            body = b""
        text = body.decode(resp.encoding or "utf-8", errors="replace")
        return FetchResult(resp.status_code, text, resp.url, None,
                           resp.headers.get("Content-Type", ""))
    except requests.exceptions.ConnectionError as exc:
        # NXDOMAIN dicatat DELETED; error transport lain BLOCKED.
        cause = exc
        dns = False
        while cause is not None:
            if isinstance(cause, socket.gaierror):
                dns = True
                break
            cause = cause.__cause__ or cause.__context__
        return FetchResult(None, "", url,
                           "dns" if dns else "connection: %s" % exc)
    except requests.exceptions.Timeout as exc:
        return FetchResult(None, "", url, "timeout: %s" % exc)
    except requests.RequestException as exc:
        return FetchResult(None, "", url, "request: %s" % exc)


def page_problem(result):
    """Status tegas untuk halaman yang gagal, atau None bila normal."""
    if result.error == "dns":
        return "DELETED"
    if result.error:
        return "BLOCKED"
    if result.status in (404, 410):
        return "DELETED"
    if result.status in (403, 429, 503):
        return "BLOCKED"
    lowered = result.text.lower()
    if any(p in lowered for p in CF_PHRASES):
        return "BLOCKED"
    return None


# ------------------------------------------------------------------ listing

def paged_url(provider_name, base_url, page):
    if page <= 1:
        return base_url
    if provider_name in ("LtxJav", "Javtiful", "MissAV", "NJav"):
        sep = "&" if "?" in base_url else "?"
        return "%s%spage=%d" % (base_url, sep, page)
    if provider_name in ("JavHey", "JavHana"):
        return "%s?page=%d" % (base_url, page)
    if provider_name == "FreePornVideos":
        return "%s/%d/" % (base_url.rstrip("/"), page)
    if provider_name == "PornHD8K":
        return "%s/page-%d" % (base_url.rstrip("/"), page)
    if "?" in base_url:
        return "%s&paged=%d" % (base_url, page)
    return "%s/page/%d" % (base_url.rstrip("/"), page)


SKIP_SEGMENTS = {
    "category", "categories", "tag", "tags", "genre", "genres", "page",
    "login", "register", "signup", "search", "author", "actor", "studio",
    "channel", "channels", "playlist", "feed", "wp-admin", "wp-login.php",
    "privacy", "terms", "dmca", "contact", "about", "faq", "upload",
    "favorites", "history", "settings", "profile", "logout",
}
SKIP_EXTENSIONS = (".jpg", ".jpeg", ".png", ".gif", ".webp", ".css",
                   ".js", ".ico", ".svg", ".xml", ".json")


def extract_video_urls(html, listing_url, main_url):
    soup = BeautifulSoup(html, "html.parser")
    main_host = host_of(main_url)
    scored = []
    seen = set()
    for index, anchor in enumerate(soup.find_all("a", href=True)):
        url = urljoin(listing_url, anchor["href"].strip())
        parsed = urlparse(url)
        if parsed.scheme not in ("http", "https"):
            continue
        if normalize_host(parsed.hostname or "") != main_host:
            continue
        path = parsed.path.rstrip("/")
        if not path or path.lower().endswith(SKIP_EXTENSIONS):
            continue
        segments = [s.lower() for s in path.split("/") if s]
        if not segments or any(s in SKIP_SEGMENTS for s in segments):
            continue
        if re.search(r"(^|[?&])(s|q|filter)=", parsed.query):
            continue
        clean = "%s://%s%s" % (parsed.scheme, parsed.netloc, parsed.path)
        if clean in seen:
            continue
        seen.add(clean)
        score = 0
        if anchor.find("img"):
            score += 3
        if anchor.get("title"):
            score += 1
        if len(segments[-1]) >= 8:
            score += 1
        if len(anchor.get_text(" ", strip=True)) >= 12:
            score += 1
        scored.append((-score, index, clean))
    scored.sort()
    return [url for _score, _index, url in scored if -_score >= 2]


# ------------------------------------------------------------------- embeds

def b64_decode_padded(value):
    value = value.strip()
    value += "=" * ((4 - len(value) % 4) % 4)
    return base64.b64decode(value, validate=False)


def special_embeds_and_markers(provider_name, html, soup):
    embeds = []
    markers = []

    if provider_name == "SubindoJav":
        el = soup.select_one("[data-server-urls]")
        if el:
            key = "KmzWa8awaallakclnu"
            for encoded in re.findall(r'"([A-Za-z0-9+/=]+)"',
                                      el.get("data-server-urls", "")):
                try:
                    raw = b64_decode_padded(encoded[::-1])
                    url = "".join(
                        chr(b ^ ord(key[i % len(key)]))
                        for i, b in enumerate(raw))
                except Exception:
                    continue
                if url.startswith("http"):
                    embeds.append(url)

    if provider_name == "JavHey":
        el = soup.select_one("input#links")
        if el and el.get("value"):
            try:
                decoded = b64_decode_padded(el["value"]).decode(
                    "utf-8", errors="replace")
                embeds.extend(u.strip() for u in decoded.split(",,,")
                              if u.strip().startswith("http"))
            except Exception:
                pass

    if provider_name == "JavHana":
        if soup.select(".servers button[data-id][data-kind]"):
            markers.append("player_buttons_found")

    if provider_name == "Javtiful":
        el = soup.select_one("script#watch-config")
        if el:
            try:
                config = json.loads(el.get_text())
                ticket = (config.get("playback") or {}).get("ticket")
                if config.get("videoId") and ticket:
                    markers.append("watch_config_found")
            except (ValueError, AttributeError):
                if "videoId" in html and "ticket" in html:
                    markers.append("watch_config_found")

    if provider_name == "JavGuru":
        found = False
        for encoded in re.findall(r'"iframe_url"\s*:\s*"([^"]+)"', html):
            try:
                decoded = b64_decode_padded(encoded).decode(
                    "utf-8", errors="replace").strip()
            except Exception:
                continue
            if decoded.startswith("http"):
                embeds.append(decoded)
                found = True
        if "/searcho/" in html:
            found = True
        if found:
            markers.append("gateway_found")

    if provider_name == "JavGG":
        if re.search(r'data-api\s*=\s*["\']/api/play/', html):
            markers.append("data_api_found")

    if provider_name == "PornHD8K":
        if re.search(r"loadEpisode\(\d+,\s*['\"]?[A-Za-z0-9]+['\"]?\)", html):
            markers.append("load_episode_found")

    if provider_name == "LtxJav":
        if "const play" in html:
            markers.append("const_play_found")

    if provider_name == "JavMost":
        if "select_part" in html and "YWRzMQo" in html:
            markers.append("select_part_found")

    if provider_name == "FullPorner":
        if re.search(r"/player/[A-Za-z0-9]+/", html):
            markers.append("player_path_found")

    if provider_name in ("MissAV", "NJav"):
        if "eval(function(p,a,c,k,e,d)" in html:
            markers.append("packer_found")
        if re.search(r"https?://[^\s\"'\\]+\.m3u8", html):
            markers.append("direct_m3u8_found")

    if provider_name == "SupJav":
        if soup.select("[data-link]"):
            markers.append("data_link_found")

    return embeds, markers


def clean_embeds(urls):
    cleaned = []
    seen = set()
    for url in urls:
        url = url.replace("\\/", "/").replace("&quot;", "").strip()
        parsed = urlparse(url)
        if parsed.scheme not in ("http", "https"):
            continue
        host = normalize_host(parsed.hostname or "")
        if not host or any(ad in host for ad in AD_DOMAINS):
            continue
        if any(p in parsed.path for p in AD_PATHS):
            continue
        if parsed.path.lower().endswith(ASSET_EXTENSIONS):
            continue
        if url in seen:
            continue
        seen.add(url)
        cleaned.append(url)
    return cleaned


def extract_embeds(provider_name, html, page_url):
    """Kembalikan (embed terpercaya, embed generik, marker).

    Embed terpercaya berasal dari dekoder khusus provider (daftar
    server terenkripsi, gateway). Embed generik berasal dari iframe
    dan regex URL; di halaman yang player khususnya sudah terdeteksi
    lewat marker, embed generik hampir selalu iklan/widget, jadi
    pemanggil boleh mengabaikannya.
    """
    soup = BeautifulSoup(html, "html.parser")
    trusted, markers = special_embeds_and_markers(provider_name, html, soup)
    generic = []
    for tag in soup.find_all(["iframe", "embed"]):
        for attr in ("src", "data-src", "data-iframe"):
            if tag.get(attr):
                generic.append(urljoin(page_url, tag[attr].strip()))
    for source in soup.select("video source[src], video[src]"):
        generic.append(urljoin(page_url, source["src"].strip()))
    for el in soup.select("[data-iframe]"):
        generic.append(urljoin(page_url, el["data-iframe"].strip()))
    # URL embed di JSON script sering ter-escape (https:\/\/host\/e\/id).
    unescaped = html.replace("\\/", "/").replace("&quot;", '"')
    for match in re.finditer(
            r"https?://[A-Za-z0-9.-]+/(?:e|embed|v|d)/[A-Za-z0-9_-]+",
            unescaped):
        generic.append(match.group(0))
    return clean_embeds(trusted), clean_embeds(generic), markers


GENERIC_PATTERNS = [
    ("packer", lambda h: "eval(function(p,a,c,k,e,d)" in h),
    ("dood_pass_md5", lambda h: "/pass_md5/" in h),
    ("streamtape_robotlink",
     lambda h: "robotlink" in h or "ideoolink" in h),
    ("f4stream_data_api",
     lambda h: bool(re.search(r'data-api\s*=\s*["\']/api/play/', h))),
    ("direct_media", lambda h: bool(re.search(
        r"(https?://[^\s\"'\\]+\.(?:m3u8|mp4)(?:\?[^\s\"'\\]*)?)", h))
     and "Top_Banner" not in h),
]


def generic_pattern(html):
    for name, check in GENERIC_PATTERNS:
        try:
            if check(html):
                return name
        except Exception:
            continue
    return None


def classify_embed(embed_url, video_url, provider, supported):
    host = host_of(embed_url)
    result = fetch(embed_url, referer=video_url,
                   provider_name=provider["name"])
    entry = {
        "embed_url": embed_url,
        "host": host,
        "http_status": result.status,
        "final_url": result.final_url,
    }
    problem = page_problem(result)
    if problem:
        entry["status"] = problem
        if result.error:
            entry["error"] = result.error
        return entry
    lowered = result.text.lower()
    if any(p in lowered for p in DELETED_PHRASES):
        entry["status"] = "DELETED"
        return entry
    final_host = host_of(result.final_url)
    if ("video/" in result.content_type
            or "mpegurl" in result.content_type
            or result.final_url.split("?")[0].endswith((".m3u8", ".mp4"))):
        entry["status"] = "OK"
        entry["handled_by"] = "tryGenericEmbed"
        entry["pattern"] = "direct_media"
        return entry
    if host == host_of(provider["main_url"]) or final_host == host_of(
            provider["main_url"]):
        entry["status"] = "OK"
        entry["handled_by"] = "internal_player"
        return entry
    if is_supported(host, supported) or is_supported(final_host, supported):
        entry["status"] = "OK"
        return entry
    pattern = generic_pattern(result.text)
    if pattern:
        entry["status"] = "OK"
        entry["handled_by"] = "tryGenericEmbed"
        entry["pattern"] = pattern
        return entry
    entry["status"] = "UNSUPPORTED"
    return entry


# -------------------------------------------------------------------- audit

def audit_video(provider, era, video_url, supported):
    sample = {"era": era, "video_url": video_url, "embeds": [],
              "markers": []}
    result = fetch(video_url, referer=provider["main_url"] + "/",
                   provider_name=provider["name"])
    sample["http_status"] = result.status
    problem = page_problem(result)
    if problem:
        sample["status"] = problem
        if result.error:
            sample["error"] = result.error
        return sample
    lowered = result.text.lower()
    if any(p in lowered for p in DELETED_PHRASES):
        sample["status"] = "DELETED"
        return sample
    trusted, generic, markers = extract_embeds(
        provider["name"], result.text, result.final_url or video_url)
    sample["markers"] = markers
    if markers and not trusted:
        # Player khusus provider terdeteksi; iframe generik di halaman
        # yang sama hampir selalu iklan/widget, bukan host embed.
        sample["status"] = "OK"
        sample["handled_by"] = "provider_marker"
        sample["embeds_ignored"] = len(generic)
        return sample
    embeds = trusted if markers else trusted + generic
    if not embeds:
        sample["status"] = "PARSER_BROKEN"
        return sample
    # Prioritaskan host yang belum dikenal agar slot probe tidak habis
    # untuk host yang sudah pasti didukung; embed terpercaya didahulukan
    # daripada generik, dan host+path yang sama tidak diprobe dua kali.
    trusted_set = set(trusted)
    ordered = sorted(
        embeds,
        key=lambda u: (
            is_supported(host_of(u), supported)
            or host_of(u) == host_of(provider["main_url"]),
            u not in trusted_set,
        ))
    probed = []
    seen_host_path = set()
    for url in ordered:
        parsed = urlparse(url)
        key = (normalize_host(parsed.hostname or ""), parsed.path)
        if key in seen_host_path:
            continue
        seen_host_path.add(key)
        probed.append(url)
        if len(probed) >= MAX_EMBED_PROBES:
            break
    sample["embeds_unprobed"] = len(ordered) - len(probed)
    for embed_url in probed:
        try:
            sample["embeds"].append(
                classify_embed(embed_url, video_url, provider, supported))
        except Exception as exc:  # satu embed tidak menggagalkan run
            sample["embeds"].append({
                "embed_url": embed_url, "host": host_of(embed_url),
                "status": "BLOCKED", "error": "probe: %s" % exc,
            })
    return sample


def audit_provider(provider, supported):
    report = {
        "label": provider["label"],
        "status_counts": {s: 0 for s in STATUSES},
        "samples": [],
        "error": provider["error"],
    }
    if provider["error"] or not provider["base_url"]:
        return provider["folder"], report
    sampled_urls = set()
    first_listing = True
    for era, pages in ERAS:
        era_urls = []
        era_problem = None
        for page in pages:
            if len(era_urls) >= MAX_VIDEOS_PER_ERA:
                break
            if not first_listing:
                time.sleep(0.3)
            first_listing = False
            listing_url = paged_url(provider["name"],
                                    provider["base_url"], page)
            try:
                result = fetch(listing_url,
                               referer=provider["main_url"] + "/",
                               provider_name=provider["name"])
            except Exception as exc:
                era_problem = ("BLOCKED", listing_url, str(exc))
                continue
            problem = page_problem(result)
            if problem:
                era_problem = (problem, listing_url, result.error)
                continue
            urls = extract_video_urls(result.text,
                                      result.final_url or listing_url,
                                      provider["main_url"])
            fresh = [u for u in urls if u not in sampled_urls]
            if not fresh:
                era_problem = ("PARSER_BROKEN", listing_url, None)
                continue
            era_urls.extend(fresh[:MAX_VIDEOS_PER_ERA - len(era_urls)])
        if not era_urls:
            status, listing_url, error = era_problem or (
                "PARSER_BROKEN", provider["base_url"], None)
            sample = {"era": era, "video_url": None,
                      "listing_url": listing_url, "status": status,
                      "embeds": [], "markers": []}
            if error:
                sample["error"] = error
            report["samples"].append(sample)
            report["status_counts"][status] += 1
            continue
        for video_url in era_urls:
            sampled_urls.add(video_url)
            try:
                sample = audit_video(provider, era, video_url, supported)
            except Exception as exc:
                sample = {"era": era, "video_url": video_url,
                          "status": "BLOCKED", "error": str(exc),
                          "embeds": [], "markers": []}
            report["samples"].append(sample)
            if sample.get("embeds"):
                for embed in sample["embeds"]:
                    report["status_counts"][embed["status"]] += 1
            else:
                report["status_counts"][sample["status"]] += 1
    return provider["folder"], report


def aggregate(reports, providers_by_folder):
    unknown = {}
    generic = {}
    today = datetime.now(timezone.utc).strftime("%Y-%m-%d")
    for folder, report in reports.items():
        for sample in report["samples"]:
            for embed in sample.get("embeds", []):
                host = embed.get("host")
                if not host:
                    continue
                if embed["status"] == "UNSUPPORTED":
                    entry = unknown.setdefault(host, {
                        "providers": [], "eras": [],
                        "sample_video_url": sample.get("video_url"),
                        "sample_embed_url": embed.get("embed_url"),
                        "first_seen": today, "last_seen": today,
                        "count": 0,
                    })
                    if folder not in entry["providers"]:
                        entry["providers"].append(folder)
                    if sample["era"] not in entry["eras"]:
                        entry["eras"].append(sample["era"])
                    entry["count"] += 1
                if embed.get("handled_by") == "tryGenericEmbed":
                    entry = generic.setdefault(host, {
                        "providers": [], "count": 0,
                        "pattern": embed.get("pattern"),
                    })
                    if folder not in entry["providers"]:
                        entry["providers"].append(folder)
                    entry["count"] += 1
    for entry in unknown.values():
        entry["providers"].sort()
        entry["eras"].sort()
    return unknown, generic


def build_summary(report, providers):
    names = [p["folder"] for p in providers]
    label_of = {p["folder"]: p["label"] for p in providers}
    lines = ["## Audit embed", "",
             "| Provider | OK | UNSUPPORTED | DELETED | BLOCKED | "
             "PARSER_BROKEN |",
             "|---|---:|---:|---:|---:|---:|"]
    totals = {s: 0 for s in STATUSES}
    for folder in sorted(report["providers"]):
        counts = report["providers"][folder]["status_counts"]
        for status in STATUSES:
            totals[status] += counts[status]
        lines.append("| %s | %d | %d | %d | %d | %d |" % (
            label_of[folder], counts["OK"], counts["UNSUPPORTED"],
            counts["DELETED"], counts["BLOCKED"],
            counts["PARSER_BROKEN"]))
    total = sum(totals.values())
    blocked_pct = (100.0 * totals["BLOCKED"] / total) if total else 0.0
    lines += ["",
              "Total sampel: %d. BLOCKED dari IP runner: %d (%.1f%%)."
              % (total, totals["BLOCKED"], blocked_pct),
              ""]
    unknown = report["unknown_hosts"]
    if unknown:
        lines += ["### Host belum didukung teratas", "",
                  "| Host | Jumlah | Provider |", "|---|---:|---|"]
        ranked = sorted(unknown.items(),
                        key=lambda kv: (-kv[1]["count"], kv[0]))[:20]
        for host, entry in ranked:
            labels = ", ".join(label_of[p] for p in entry["providers"])
            lines.append("| %s | %d | %s |" % (
                mask(host, names), entry["count"], labels))
    else:
        lines.append("Tidak ada host belum didukung pada run ini.")
    lines.append("")
    return "\n".join(lines)


def update_watchlist(watchlist, unknown):
    """Gabungkan unknown_hosts; field lain tidak diubah sama sekali.

    count disimpan sebagai jumlah kemunculan pada run terakhir yang
    mendeteksinya (bukan akumulasi), supaya tidak membengkak ganda
    setiap workflow dijalankan.
    """
    today = datetime.now(timezone.utc).strftime("%Y-%m-%d")
    merged = dict(watchlist.get("unknown_hosts") or {})
    for host, entry in unknown.items():
        old = merged.get(host) or {}
        merged[host] = {
            "providers": sorted(set(old.get("providers", []))
                                | set(entry["providers"])),
            "eras": sorted(set(old.get("eras", [])) | set(entry["eras"])),
            "sample_video_url": entry["sample_video_url"],
            "sample_embed_url": entry["sample_embed_url"],
            "first_seen": old.get("first_seen", today),
            "last_seen": today,
            "count": entry["count"],
        }
    watchlist["unknown_hosts"] = merged
    path = os.path.join(ROOT, "embed-watchlist.json")
    with open(path, "w", encoding="utf-8") as f:
        json.dump(watchlist, f, indent=2, ensure_ascii=False)
        f.write("\n")


def main(argv=None):
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--provider", default="",
                        help="nama folder provider (case-insensitive)")
    parser.add_argument("--output-json", required=True)
    parser.add_argument("--summary-md", required=True)
    parser.add_argument("--update-watchlist", action="store_true")
    args = parser.parse_args(argv)

    providers = discover_providers()
    if args.provider:
        wanted = args.provider.strip().lower()
        selected = [p for p in providers
                    if p["folder"].lower() == wanted]
        if not selected:
            print("Provider tidak ditemukan: %s" % mask(args.provider),
                  file=sys.stderr)
            return 2
    else:
        selected = providers

    watchlist = load_watchlist()
    supported = supported_hosts(watchlist)

    reports = {}
    with concurrent.futures.ThreadPoolExecutor(max_workers=6) as pool:
        futures = {pool.submit(audit_provider, p, supported): p
                   for p in selected}
        for future in concurrent.futures.as_completed(futures):
            provider = futures[future]
            try:
                folder, report = future.result()
            except Exception as exc:
                folder = provider["folder"]
                report = {
                    "label": provider["label"],
                    "status_counts": {s: 0 for s in STATUSES},
                    "samples": [], "error": str(exc),
                }
            reports[folder] = report

    ordered = {p["folder"]: reports[p["folder"]] for p in selected}
    unknown, generic = aggregate(ordered, {p["folder"]: p
                                           for p in providers})
    report = {
        "generated_at": datetime.now(timezone.utc).isoformat(),
        "provider_count": len(selected),
        "active_provider_count": len(providers),
        "providers": ordered,
        "unknown_hosts": unknown,
        "generic_handled_hosts": generic,
    }
    with open(args.output_json, "w", encoding="utf-8") as f:
        json.dump(report, f, indent=2, ensure_ascii=False)
        f.write("\n")

    summary = build_summary(report, providers)
    with open(args.summary_md, "w", encoding="utf-8") as f:
        f.write(summary)
    print(summary)

    if args.update_watchlist:
        update_watchlist(watchlist, unknown)
    return 0


if __name__ == "__main__":
    sys.exit(main())
