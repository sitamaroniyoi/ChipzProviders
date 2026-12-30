#!/usr/bin/env python3
"""Unit test notify.py (offline, tanpa jaringan)."""
import os
import sys
import unittest

sys.path.insert(0, os.path.dirname(os.path.abspath(__file__)))

import notify


def make_event(**overrides):
    event = {
        "type": "alert",
        "provider": "ContohProvider",
        "from_status": "OK",
        "to_status": "BROKEN",
        "consecutive_failures": 2,
        "failed_probes": [
            {"name": "home", "status": "BROKEN", "reason": "no cards found"},
            {"name": "player", "status": "BROKEN",
             "reason": "no player markers or embeds found"},
        ],
        "sample_url": "https://example.com/video/abc-123",
    }
    event.update(overrides)
    return event


class FakeResponse:
    def __init__(self, status_code=200, text="{}"):
        self.status_code = status_code
        self.text = text


class FormatMessagesTest(unittest.TestCase):
    def test_empty_events_returns_empty_list(self):
        self.assertEqual(notify.format_telegram_messages([], {"OK": 19}), [])

    def test_alert_format_contains_details(self):
        messages = notify.format_telegram_messages(
            [make_event()], {"OK": 18, "BROKEN": 1},
            run_url="https://github.com/x/y/actions/runs/42")
        self.assertEqual(len(messages), 1)
        text = messages[0]
        self.assertIn("ALERT", text)
        self.assertIn("ContohProvider", text)
        self.assertIn("OK", text)
        self.assertIn("BROKEN", text)
        self.assertIn("home", text)
        self.assertIn("no cards found", text)
        self.assertIn("https://example.com/video/abc-123", text)
        self.assertIn("https://github.com/x/y/actions/runs/42", text)

    def test_recovery_format(self):
        event = make_event(type="recovery", from_status="BROKEN",
                           to_status="OK", consecutive_failures=0,
                           failed_probes=[])
        text = notify.format_telegram_messages([event], {"OK": 19})[0]
        self.assertIn("RECOVERY", text)
        self.assertIn("ContohProvider", text)

    def test_html_escaping(self):
        event = make_event(
            provider="A<B>&C",
            failed_probes=[{"name": "home", "status": "BROKEN",
                            "reason": "<script>alert(1)</script> & co"}],
            sample_url="https://example.com/?a=1&b=<2>")
        text = notify.format_telegram_messages([event], {"BROKEN": 1})[0]
        self.assertNotIn("<script>", text)
        self.assertIn("&lt;script&gt;", text)
        self.assertIn("A&lt;B&gt;&amp;C", text)
        self.assertIn("a=1&amp;b=&lt;2&gt;", text)

    def test_chunking_large_payload(self):
        events = [
            make_event(provider="Provider%02d" % i,
                       failed_probes=[
                           {"name": "home", "status": "BROKEN",
                            "reason": "x" * 300}])
            for i in range(30)
        ]
        messages = notify.format_telegram_messages(events, {"BROKEN": 30})
        self.assertGreater(len(messages), 1)
        for message in messages:
            self.assertLessEqual(len(message), 4096)

    def test_chunking_single_huge_event(self):
        event = make_event(failed_probes=[
            {"name": "home", "status": "BROKEN", "reason": "y" * 9000}])
        messages = notify.format_telegram_messages([event], {"BROKEN": 1})
        self.assertGreater(len(messages), 1)
        for message in messages:
            self.assertLessEqual(len(message), 4096)


class SendAlertsTest(unittest.TestCase):
    def test_skip_when_token_empty(self):
        result = notify.send_telegram_alerts(
            [make_event()], {"BROKEN": 1}, "", "12345")
        self.assertEqual(result, {"sent": 0, "skipped": True, "errors": []})

    def test_skip_when_chat_id_blank(self):
        result = notify.send_telegram_alerts(
            [make_event()], {"BROKEN": 1}, "token-rahasia", "   ")
        self.assertEqual(result, {"sent": 0, "skipped": True, "errors": []})

    def test_skip_when_no_events(self):
        calls = []

        def fake_post(url, json=None, timeout=None):
            calls.append((url, json))
            return FakeResponse()

        result = notify.send_telegram_alerts(
            [], {"OK": 19}, "token-rahasia", "12345", http_post=fake_post)
        self.assertEqual(result["sent"], 0)
        self.assertEqual(calls, [])

    def test_send_message_payload(self):
        calls = []

        def fake_post(url, json=None, timeout=None):
            calls.append((url, json))
            return FakeResponse(200)

        result = notify.send_telegram_alerts(
            [make_event()], {"BROKEN": 1}, "token-rahasia", "12345",
            http_post=fake_post)
        self.assertEqual(result["sent"], 1)
        self.assertFalse(result["skipped"])
        self.assertEqual(result["errors"], [])
        url, payload = calls[0]
        self.assertEqual(
            url, "https://api.telegram.org/bottoken-rahasia/sendMessage")
        self.assertEqual(payload["chat_id"], "12345")
        self.assertEqual(payload["parse_mode"], "HTML")
        self.assertTrue(payload["disable_web_page_preview"])
        self.assertIn("ContohProvider", payload["text"])

    def test_http_error_redacts_token(self):
        def fake_post(url, json=None, timeout=None):
            return FakeResponse(
                401, "Unauthorized for bottoken-rahasia/sendMessage")

        result = notify.send_telegram_alerts(
            [make_event()], {"BROKEN": 1}, "token-rahasia", "12345",
            http_post=fake_post)
        self.assertEqual(result["sent"], 0)
        self.assertEqual(len(result["errors"]), 1)
        self.assertNotIn("token-rahasia", result["errors"][0])
        self.assertIn("***", result["errors"][0])

    def test_network_error_redacts_token_and_does_not_crash(self):
        def fake_post(url, json=None, timeout=None):
            raise RuntimeError(
                "connection failed https://api.telegram.org/"
                "bottoken-rahasia/sendMessage")

        result = notify.send_telegram_alerts(
            [make_event()], {"BROKEN": 1}, "token-rahasia", "12345",
            http_post=fake_post)
        self.assertEqual(result["sent"], 0)
        self.assertEqual(len(result["errors"]), 1)
        self.assertNotIn("token-rahasia", result["errors"][0])


if __name__ == "__main__":
    unittest.main()
