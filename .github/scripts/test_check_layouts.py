#!/usr/bin/env python3
"""Unit test check_layouts.py dengan fixture HTML offline (tanpa jaringan)."""
import hashlib
import json
import os
import sys
import unittest

sys.path.insert(0, os.path.dirname(os.path.abspath(__file__)))

import audit_embeds
import check_layouts as cl

MAIN = "https://example.com"


def provider(name="Contoh", folder=None, main_url=MAIN, base_url=None):
    return {
        "folder": folder or name,
        "label": "Provider 01",
        "name": name,
        "main_url": main_url,
        "base_url": base_url or (main_url + "/latest"),
        "error": None,
    }


def generic_cards_html(count=4, poster=True, title=True, start=1):
    items = []
    for i in range(start, start + count):
        img = ('<img src="https://cdn.example.com/p%d.jpg" alt="ABC-%03d Title">'
               % (i, i)) if poster else '<img src="/placeholder.jpg">'
        heading = "<h2>ABC-%03d Title</h2>" % i if title else ""
        items.append(
            '<div class="post"><a href="/video/abc-%03d">%s</a>%s</div>'
            % (i, img, heading))
    return "<html><body>%s</body></html>" % "".join(items)


def fake_fetcher(mapping):
    """mapping: substring URL -> FetchResult; default 404."""
    calls = []

    def fetch(url, referer=None, provider_name=None, head_only=False):
        calls.append(url)
        for needle, result in mapping.items():
            if needle in url:
                if callable(result):
                    return result(url)
                return result
        return audit_embeds.FetchResult(404, "not found", url)

    fetch.calls = calls
    return fetch


def ok(html, url=MAIN + "/latest"):
    return audit_embeds.FetchResult(200, html, url, None, "text/html")


DETAIL_OK = """<html><head>
<meta property="og:title" content="ABC-001 Title">
<meta property="og:image" content="https://cdn.example.com/p1.jpg">
<meta property="og:description" content="Deskripsi yang cukup panjang untuk plot.">
</head><body><h1>ABC-001 Title</h1>
<iframe src="https://embed.example.com/e/xyz"></iframe>
</body></html>"""


class GenericHomeTest(unittest.TestCase):
    def test_healthy_primary(self):
        cards, mode = cl.parse_home_cards("Contoh", generic_cards_html(4), MAIN)
        self.assertEqual(mode, "primary")
        self.assertEqual(len(cards), 4)
        self.assertTrue(all(c["title"] for c in cards))
        self.assertTrue(all(c["poster"] for c in cards))

        fetch = fake_fetcher({"/latest": ok(generic_cards_html(4))})
        poster_fetch = fake_fetcher({
            "cdn.example.com": audit_embeds.FetchResult(
                200, "", "https://cdn.example.com/p1.jpg", None, "image/jpeg")})
        result = cl.probe_home(provider(), fetcher=fetch,
                               poster_fetcher=poster_fetch)
        self.assertEqual(result["status"], "OK")
        self.assertEqual(result["card_count"], 4)
        self.assertEqual(result["poster_coverage"], 1.0)
        self.assertEqual(result["title_coverage"], 1.0)

    def test_poster_coverage_degraded_and_placeholder_rejected(self):
        html = generic_cards_html(4, poster=False)
        cards, _ = cl.parse_home_cards("Contoh", html, MAIN)
        self.assertTrue(all(not c["poster"] for c in cards))
        fetch = fake_fetcher({"/latest": ok(html)})
        result = cl.probe_home(provider(), fetcher=fetch,
                               poster_fetcher=fake_fetcher({}))
        self.assertEqual(result["status"], "DEGRADED")
        self.assertEqual(result["poster_coverage"], 0.0)

    def test_logo_poster_rejected(self):
        html = ('<div class="post"><a href="/video/x1">'
                '<img class="site-logo" src="https://cdn.example.com/logo.png" '
                'alt="Judul X1"></a><h2>Judul X1</h2></div>') * 3
        cards, _ = cl.parse_home_cards("Contoh", html, MAIN)
        self.assertTrue(all(not c["poster"] for c in cards))

    def test_fallback_drift(self):
        # Primary hanya 1 item (< 3) sehingga jatuh ke fallback a[href] img.
        html = ('<div class="post"><a href="/video/abc-001">'
                '<img src="https://cdn.example.com/p1.jpg" alt="ABC-001">'
                '</a><h2>ABC-001</h2></div>'
                '<div class="grid">'
                '<a href="/video/abc-002"><img src="https://cdn.example.com/p2.jpg" alt="ABC-002"></a>'
                '<a href="/video/abc-003"><img src="https://cdn.example.com/p3.jpg" alt="ABC-003"></a>'
                '<a href="/video/abc-004"><img src="https://cdn.example.com/p4.jpg" alt="ABC-004"></a>'
                '</div>')
        cards, mode = cl.parse_home_cards("Contoh", html, MAIN)
        self.assertEqual(mode, "fallback")
        self.assertGreaterEqual(len(cards), 3)
        fetch = fake_fetcher({"/latest": ok(html)})
        poster_fetch = fake_fetcher({
            "cdn.example.com": audit_embeds.FetchResult(
                200, "", "x", None, "image/jpeg")})
        result = cl.probe_home(provider(), fetcher=fetch,
                               poster_fetcher=poster_fetch)
        self.assertEqual(result["status"], "DRIFT")

    def test_zero_cards_broken(self):
        html = "<html><body><p>" + ("teks panjang " * 40) + "</p></body></html>"
        fetch = fake_fetcher({"/latest": ok(html)})
        result = cl.probe_home(provider(), fetcher=fetch,
                               poster_fetcher=fake_fetcher({}))
        self.assertEqual(result["status"], "BROKEN")
        self.assertEqual(result["card_count"], 0)

    def test_spa_shell(self):
        html = ('<html><body><div id="__next"></div>'
                '<script id="__NEXT_DATA__" type="application/json">'
                '{"props":{}}</script></body></html>')
        self.assertTrue(cl.is_spa_shell(html, card_count=0))
        self.assertFalse(cl.is_spa_shell(html, card_count=5))
        fetch = fake_fetcher({"/latest": ok(html)})
        result = cl.probe_home(provider(), fetcher=fetch,
                               poster_fetcher=fake_fetcher({}))
        self.assertEqual(result["status"], "SPA_SHELL")

    def test_card_count_drop_vs_baseline_is_drift(self):
        fetch = fake_fetcher({"/latest": ok(generic_cards_html(4))})
        poster_fetch = fake_fetcher({
            "cdn.example.com": audit_embeds.FetchResult(
                200, "", "x", None, "image/jpeg")})
        baseline = {"card_count": 24, "selector_mode": "primary",
                    "poster_coverage": 1.0, "title_coverage": 1.0}
        result = cl.probe_home(provider(), baseline=baseline, fetcher=fetch,
                               poster_fetcher=poster_fetch)
        self.assertEqual(result["status"], "DRIFT")

    def test_poster_probe_broken_only_on_definitive_failure(self):
        urls = ["https://cdn.example.com/a.jpg",
                "https://cdn.example.com/b.jpg"]
        gone = fake_fetcher({
            "cdn.example.com": audit_embeds.FetchResult(404, "", "x")})
        self.assertTrue(cl.probe_poster_urls(
            urls, MAIN, "Contoh", fetcher=gone))
        forbidden = fake_fetcher({
            "cdn.example.com": audit_embeds.FetchResult(403, "", "x")})
        self.assertFalse(cl.probe_poster_urls(
            urls, MAIN, "Contoh", fetcher=forbidden))
        html_type = fake_fetcher({
            "cdn.example.com": audit_embeds.FetchResult(
                200, "", "x", None, "text/html; charset=utf-8")})
        self.assertTrue(cl.probe_poster_urls(
            urls, MAIN, "Contoh", fetcher=html_type))
        timeout = fake_fetcher({
            "cdn.example.com": audit_embeds.FetchResult(
                None, "", "x", "timeout: slow")})
        self.assertFalse(cl.probe_poster_urls(
            urls, MAIN, "Contoh", fetcher=timeout))


class CustomParserTest(unittest.TestCase):
    def test_missav_thumbnail(self):
        html = "".join(
            '<div class="thumbnail"><a class="text-secondary" '
            'href="/en/abc-%03d">ABC-%03d Title</a>'
            '<img data-src="https://cdn.example.com/p%d.jpg" '
            'src="/placeholder.jpg" alt="ABC-%03d"></div>' % (i, i, i, i)
            for i in range(1, 5))
        for name in ("MissAV", "NJav"):
            cards, mode = cl.parse_home_cards(name, html, MAIN)
            self.assertEqual(mode, "primary")
            self.assertEqual(len(cards), 4)
            self.assertIn("ABC-001", cards[0]["title"])
            self.assertEqual(cards[0]["poster"],
                             "https://cdn.example.com/p1.jpg")

    def test_supjav_primary_and_skip_category(self):
        html = (
            '<div class="post"><a href="/category/foo">'
            '<img src="https://cdn.example.com/c.jpg" alt="Kategori"></a></div>'
            + "".join(
                '<div class="post"><a href="/abc-%03d" title="ABC-%03d">'
                '<img data-original="https://cdn.example.com/p%d.jpg" '
                'alt="ABC-%03d Title"></a></div>' % (i, i, i, i)
                for i in range(1, 5)))
        cards, mode = cl.parse_home_cards("SupJav", html, MAIN)
        self.assertEqual(mode, "primary")
        self.assertEqual(len(cards), 4)
        self.assertTrue(all("/category/" not in c["url"] for c in cards))

    def test_supjav_fallback(self):
        html = "".join(
            '<a href="/abc-%03d"><img src="https://cdn.example.com/p%d.jpg" '
            'alt="ABC-%03d"></a>' % (i, i, i) for i in range(1, 4))
        cards, mode = cl.parse_home_cards("SupJav", html, MAIN)
        self.assertEqual(mode, "fallback")
        self.assertEqual(len(cards), 3)


class PaginationTest(unittest.TestCase):
    def setUp(self):
        self.p1 = [MAIN + "/video/abc-%03d" % i for i in range(1, 5)]

    def test_healthy(self):
        fetch = fake_fetcher({
            "/page/2": ok(generic_cards_html(4, start=11),
                          MAIN + "/latest/page/2")})
        result = cl.probe_pagination(provider(), self.p1, fetcher=fetch)
        self.assertEqual(result["status"], "OK")

    def test_empty_page2_degraded(self):
        fetch = fake_fetcher({"/page/2": ok("<html><body>kosong</body></html>")})
        result = cl.probe_pagination(provider(), self.p1, fetcher=fetch)
        self.assertEqual(result["status"], "DEGRADED")
        self.assertEqual(result["reason"], "page 2 empty")

    def test_overlap_degraded(self):
        fetch = fake_fetcher({"/page/2": ok(generic_cards_html(4))})
        result = cl.probe_pagination(provider(), self.p1, fetcher=fetch)
        self.assertEqual(result["status"], "DEGRADED")
        self.assertEqual(result["reason"], "page 2 overlaps page 1")


class SearchTest(unittest.TestCase):
    def test_pick_query_prefers_code(self):
        cards = [{"title": "Something ABC-123 Sub Indo"},
                 {"title": "Other title"}]
        self.assertEqual(cl.pick_search_query(cards), "ABC-123")

    def test_pick_query_skips_stopwords(self):
        cards = [{"title": "The full video watch online Melody"}]
        self.assertEqual(cl.pick_search_query(cards), "Melody")

    def test_pick_query_fallback(self):
        self.assertEqual(cl.pick_search_query([]), "sub")
        self.assertEqual(
            cl.pick_search_query([{"title": "the and for"}]), "sub")

    def test_search_url_mapping(self):
        cases = {
            "MissAV": MAIN + "/en/search/ABC-123?page=1",
            "NJav": MAIN + "/en/search/ABC-123?page=1",
            "FreePornVideos": MAIN + "/search/?q=ABC-123",
            "FullPorner": MAIN + "/search?q=ABC-123",
            "Javtiful": MAIN + "/search?q=ABC-123",
            "LtxJav": MAIN + "/search?q=ABC-123",
            "JavHana": MAIN + "/id/search?q=ABC-123",
            "JavHey": MAIN + "/search?s=ABC-123",
            "JavMost": MAIN + "/search/ABC-123/",
            "PornHD8K": MAIN + "/search/ABC-123",
            "SupJav": MAIN + "/?s=ABC-123",
            "JavGG": MAIN + "/?s=ABC-123",
        }
        for name, expected in cases.items():
            self.assertEqual(
                cl.search_url_for(name, MAIN, "ABC-123"), expected, name)

    def test_search_sidebar_removed(self):
        html = ("<html><body><aside>" + generic_cards_html(3, start=21) +
                "</aside><main><p>hasil</p></main></body></html>")
        cards = cl.parse_search_results("Contoh", html, MAIN)
        self.assertEqual(cards, [])

    def test_search_empty_marker(self):
        html = ("<html><body><main><p>Nothing found</p>" +
                generic_cards_html(3) + "</main></body></html>")
        self.assertEqual(cl.parse_search_results("Contoh", html, MAIN), [])

    def test_search_probe_degraded_when_empty(self):
        cards = [{"title": "ABC-123 Title", "url": MAIN + "/video/abc-123",
                  "poster": ""}]
        fetch = fake_fetcher({
            "?s=": ok("<html><body><main>Tidak ditemukan</main></body></html>")})
        result = cl.probe_search(provider(), cards, fetcher=fetch)
        self.assertEqual(result["status"], "DEGRADED")
        self.assertEqual(result["query"], "ABC-123")

    def test_search_probe_ok(self):
        cards = [{"title": "ABC-123 Title", "url": MAIN + "/video/abc-123",
                  "poster": ""}]
        fetch = fake_fetcher({
            "?s=": ok("<html><body><main>" + generic_cards_html(3) +
                      "</main></body></html>")})
        result = cl.probe_search(provider(), cards, fetcher=fetch)
        self.assertEqual(result["status"], "OK")
        self.assertGreaterEqual(result["result_count"], 3)


class DetailPlayerTest(unittest.TestCase):
    def setUp(self):
        self.cards = [
            {"title": "ABC-001", "url": MAIN + "/video/abc-001", "poster": "x"},
            {"title": "ABC-002", "url": MAIN + "/video/abc-002", "poster": "x"},
        ]

    def test_healthy_detail_and_player(self):
        fetch = fake_fetcher({"/video/": ok(DETAIL_OK)})
        detail, player = cl.probe_detail_and_player(
            provider(), self.cards, fetcher=fetch)
        self.assertEqual(detail["status"], "OK")
        self.assertEqual(detail["title"], "ABC-001 Title")
        self.assertTrue(detail["poster"])
        self.assertTrue(detail["plot"])
        self.assertEqual(player["status"], "OK")

    def test_detail_poster_empty_degraded(self):
        html = ("<html><head><title>ABC-001 | Situs</title></head>"
                "<body><h1>ABC-001 Title</h1>"
                '<iframe src="https://embed.example.com/e/x"></iframe>'
                "</body></html>")
        fetch = fake_fetcher({"/video/": ok(html)})
        detail, player = cl.probe_detail_and_player(
            provider(), self.cards, fetcher=fetch)
        self.assertEqual(detail["status"], "DEGRADED")
        self.assertEqual(player["status"], "OK")

    def test_player_broken_without_markers(self):
        html = DETAIL_OK.replace(
            '<iframe src="https://embed.example.com/e/xyz"></iframe>', "")
        fetch = fake_fetcher({"/video/": ok(html)})
        detail, player = cl.probe_detail_and_player(
            provider(), self.cards, fetcher=fetch)
        self.assertEqual(detail["status"], "OK")
        self.assertEqual(player["status"], "BROKEN")

    def test_player_direct_media_ok(self):
        html = DETAIL_OK.replace(
            '<iframe src="https://embed.example.com/e/xyz"></iframe>',
            '<script>var src="https://cdn.example.com/v/stream.m3u8";</script>')
        fetch = fake_fetcher({"/video/": ok(html)})
        _, player = cl.probe_detail_and_player(
            provider(), self.cards, fetcher=fetch)
        self.assertEqual(player["status"], "OK")

    def test_deleted_first_video_retries_second(self):
        def fetch(url, referer=None, provider_name=None, head_only=False):
            if "abc-001" in url:
                return ok("<html><body>Video not found</body></html>", url)
            return ok(DETAIL_OK, url)

        detail, player = cl.probe_detail_and_player(
            provider(), self.cards, fetcher=fetch)
        self.assertEqual(detail["status"], "OK")
        self.assertIn("abc-002", detail["sample_url"])


class BlockedTest(unittest.TestCase):
    def test_http_403_blocked(self):
        fetch = fake_fetcher({
            "/latest": audit_embeds.FetchResult(403, "Forbidden", MAIN)})
        result = cl.probe_home(provider(), fetcher=fetch,
                               poster_fetcher=fake_fetcher({}))
        self.assertEqual(result["status"], "BLOCKED")

    def test_cloudflare_challenge_blocked(self):
        fetch = fake_fetcher({
            "/latest": ok("<html><head><title>Just a moment...</title>"
                          "</head><body>cf-chl-</body></html>")})
        result = cl.probe_home(provider(), fetcher=fetch,
                               poster_fetcher=fake_fetcher({}))
        self.assertEqual(result["status"], "BLOCKED")

    def test_dns_is_dead(self):
        fetch = fake_fetcher({
            "/latest": audit_embeds.FetchResult(None, "", MAIN, "dns")})
        result = cl.probe_home(provider(), fetcher=fetch,
                               poster_fetcher=fake_fetcher({}))
        self.assertEqual(result["status"], "DEAD")

    def test_blocked_does_not_increment_failures(self):
        state = {"version": 1, "providers": {}}
        result = make_result("BLOCKED")
        events = cl.update_state(state, [result])
        entry = state["providers"][cl.state_key("Contoh")]
        self.assertEqual(entry["consecutive_failures"], 0)
        self.assertEqual(events, [])


def make_result(status, folder="Contoh", name="Contoh"):
    return {
        "folder": folder,
        "name": name,
        "label": "Provider 01",
        "status": status,
        "sample_url": MAIN + "/video/abc-001",
        "probes": {
            "home": {"status": status, "reason": "alasan",
                     "card_count": 4, "selector_mode": "primary",
                     "poster_coverage": 1.0, "title_coverage": 1.0},
            "pagination": {"status": "OK"},
            "search": {"status": "OK"},
            "detail": {"status": "OK"},
            "player": {"status": "OK"},
        },
    }


class HysteresisTest(unittest.TestCase):
    def test_two_failures_then_alert_no_duplicate(self):
        state = {"version": 1, "providers": {}}
        self.assertEqual(cl.update_state(state, [make_result("BROKEN")]), [])
        events = cl.update_state(state, [make_result("BROKEN")])
        self.assertEqual(len(events), 1)
        self.assertEqual(events[0]["type"], "alert")
        self.assertEqual(events[0]["to_status"], "BROKEN")
        self.assertEqual(events[0]["consecutive_failures"], 2)
        # Kegagalan ke-3 status sama: tidak ada alert duplikat.
        self.assertEqual(cl.update_state(state, [make_result("BROKEN")]), [])

    def test_escalation_alerts_again(self):
        state = {"version": 1, "providers": {}}
        cl.update_state(state, [make_result("DEGRADED")])
        events = cl.update_state(state, [make_result("DEGRADED")])
        self.assertEqual(len(events), 1)
        events = cl.update_state(state, [make_result("BROKEN")])
        self.assertEqual(len(events), 1)
        self.assertEqual(events[0]["from_status"], "DEGRADED")
        self.assertEqual(events[0]["to_status"], "BROKEN")

    def test_recovery_event(self):
        state = {"version": 1, "providers": {}}
        cl.update_state(state, [make_result("BROKEN")])
        cl.update_state(state, [make_result("BROKEN")])
        events = cl.update_state(state, [make_result("OK")])
        self.assertEqual(len(events), 1)
        self.assertEqual(events[0]["type"], "recovery")
        entry = state["providers"][cl.state_key("Contoh")]
        self.assertEqual(entry["consecutive_failures"], 0)
        self.assertEqual(entry["last_alerted_status"], "OK")
        self.assertEqual(entry["baseline"]["card_count"], 4)

    def test_force_alert_first_failure(self):
        state = {"version": 1, "providers": {}}
        events = cl.update_state(state, [make_result("BROKEN")],
                                 force_alert=True)
        self.assertEqual(len(events), 1)

    def test_blocked_between_failures_is_neutral(self):
        state = {"version": 1, "providers": {}}
        cl.update_state(state, [make_result("BROKEN")])
        self.assertEqual(cl.update_state(state, [make_result("BLOCKED")]), [])
        entry = state["providers"][cl.state_key("Contoh")]
        self.assertEqual(entry["consecutive_failures"], 1)
        events = cl.update_state(state, [make_result("BROKEN")])
        self.assertEqual(len(events), 1)


class AggregateTest(unittest.TestCase):
    def test_priority_order(self):
        agg = cl.aggregate_provider_status
        self.assertEqual(agg("BLOCKED", "OK", "OK", "OK", "OK"), "BLOCKED")
        self.assertEqual(agg("DEAD", "OK", "OK", "OK", "OK"), "DEAD")
        self.assertEqual(agg("SPA_SHELL", "OK", "OK", "OK", "OK"), "SPA_SHELL")
        self.assertEqual(agg("BROKEN", "OK", "OK", "OK", "OK"), "BROKEN")
        self.assertEqual(agg("OK", "OK", "OK", "OK", "BROKEN"), "BROKEN")
        self.assertEqual(agg("OK", "DEGRADED", "OK", "OK", "OK"), "DEGRADED")
        self.assertEqual(agg("OK", "OK", "DEGRADED", "OK", "OK"), "DEGRADED")
        self.assertEqual(agg("DRIFT", "OK", "OK", "OK", "OK"), "DRIFT")
        self.assertEqual(agg("OK", "OK", "OK", "OK", "OK"), "OK")

    def test_subprobe_blocked_does_not_drag_down(self):
        agg = cl.aggregate_provider_status
        self.assertEqual(agg("OK", "BLOCKED", "BLOCKED", "BLOCKED",
                             "BLOCKED"), "OK")


class MaskingTest(unittest.TestCase):
    def test_state_key_hash(self):
        expected = "p_" + hashlib.sha256(
            "contoh".encode("utf-8")).hexdigest()[:10]
        self.assertEqual(cl.state_key("Contoh"), expected)

    def test_state_and_summary_masked(self):
        sensitive = provider(name="JavContoh", folder="JavContoh")
        result = make_result("BROKEN", folder="JavContoh", name="JavContoh")
        result["label"] = sensitive["label"]
        state = {"version": 1, "providers": {}}
        cl.update_state(state, [result], force_alert=True)
        state_text = json.dumps(state)
        self.assertNotIn("JavContoh", state_text)
        self.assertNotIn("example.com", state_text)
        self.assertNotIn("jav", state_text.lower().replace(
            cl.state_key("JavContoh"), ""))

        summary = cl.build_summary_md([result])
        self.assertIn("Provider 01", summary)
        self.assertNotIn("JavContoh", summary)
        self.assertNotIn("example.com", summary)
        self.assertNotIn("http", summary.lower())


class ProviderKindTest(unittest.TestCase):
    def test_kinds(self):
        self.assertEqual(cl.provider_kind("MissAV"), "missav")
        self.assertEqual(cl.provider_kind("NJav"), "njav")
        self.assertEqual(cl.provider_kind("SupJav"), "supjav")
        self.assertEqual(cl.provider_kind("JavGG"), "generic")


if __name__ == "__main__":
    unittest.main()
