#!/usr/bin/env python3
"""Formatter & pengirim alert Telegram untuk layout monitor.

Pesan Telegram bersifat privat (chat pemilik repo), jadi nama provider
asli dan sample URL boleh tampil. Token bot wajib di-redact dari semua
pesan error. Kegagalan kirim tidak pernah melempar exception agar
workflow tidak ikut gagal.
"""

import html

TELEGRAM_API = "https://api.telegram.org"
MAX_MESSAGE_LEN = 4096


def _escape(value):
    return html.escape(str(value), quote=True)


def _failed_probe_lines(event):
    lines = []
    for probe in event.get("failed_probes") or []:
        if isinstance(probe, dict):
            name = probe.get("name", "?")
            status = probe.get("status", "")
            reason = probe.get("reason", "")
            text = "- %s: %s" % (name, status)
            if reason:
                text += " (%s)" % reason
        else:
            text = "- %s" % (probe,)
        lines.append(_escape(text))
    return lines


def _event_block(event):
    kind = str(event.get("type", "alert")).lower()
    heading = "RECOVERY" if kind == "recovery" else "ALERT"
    icon = "\U0001f7e2" if kind == "recovery" else "\U0001f534"
    lines = [
        "%s <b>%s</b> %s" % (icon, heading, _escape(event.get("provider", "?"))),
        "Status: %s \u2192 %s" % (
            _escape(event.get("from_status", "?")),
            _escape(event.get("to_status", "?"))),
    ]
    failures = event.get("consecutive_failures")
    if failures:
        lines.append("Gagal berturut-turut: %s" % _escape(failures))
    lines.extend(_failed_probe_lines(event))
    sample_url = event.get("sample_url")
    if sample_url:
        lines.append("Sampel: %s" % _escape(sample_url))
    return "\n".join(lines)


def _header(summary_counts, run_url):
    counts = summary_counts or {}
    parts = ["%s: %s" % (_escape(status), _escape(count))
             for status, count in sorted(counts.items()) if count]
    lines = ["<b>Layout Monitor</b>"]
    if parts:
        lines.append("Ringkasan: " + ", ".join(parts))
    if run_url:
        lines.append('Run: <a href="%s">%s</a>'
                     % (_escape(run_url), _escape(run_url)))
    return "\n".join(lines)


def _split_block(block, limit=MAX_MESSAGE_LEN):
    """Pecah satu blok yang melebihi limit, utamakan batas baris."""
    chunks = []
    current = ""
    for line in block.split("\n"):
        while len(line) > limit:
            if current:
                chunks.append(current)
                current = ""
            chunks.append(line[:limit])
            line = line[limit:]
        candidate = line if not current else current + "\n" + line
        if len(candidate) > limit:
            chunks.append(current)
            current = line
        else:
            current = candidate
    if current:
        chunks.append(current)
    return chunks


def format_telegram_messages(events, summary_counts, run_url=""):
    """Bangun daftar pesan HTML Telegram, masing-masing <= 4096 char.

    Event kosong menghasilkan list kosong agar tidak ada spam saat
    semua provider aman / tidak ada transisi status.
    """
    if not events:
        return []
    blocks = [_header(summary_counts, run_url)]
    blocks.extend(_event_block(event) for event in events)

    messages = []
    current = ""
    for block in blocks:
        for piece in _split_block(block):
            candidate = piece if not current else current + "\n\n" + piece
            if len(candidate) > MAX_MESSAGE_LEN:
                messages.append(current)
                current = piece
            else:
                current = candidate
    if current:
        messages.append(current)
    return messages


def _redact(text, bot_token):
    out = str(text)
    if bot_token:
        out = out.replace(bot_token, "***")
    return out


def send_telegram_alerts(events, summary_counts, bot_token, chat_id,
                         run_url="", http_post=None):
    """Kirim alert ke Telegram; tidak pernah raise.

    Return {"sent": int, "skipped": bool, "errors": [str]} dengan token
    yang selalu ter-redact dari pesan error.
    """
    bot_token = (bot_token or "").strip()
    chat_id = str(chat_id or "").strip()
    if not bot_token or not chat_id:
        return {"sent": 0, "skipped": True, "errors": []}
    messages = format_telegram_messages(events, summary_counts, run_url)
    if not messages:
        return {"sent": 0, "skipped": True, "errors": []}

    if http_post is None:
        import requests
        http_post = requests.post

    url = "%s/bot%s/sendMessage" % (TELEGRAM_API, bot_token)
    sent = 0
    errors = []
    for message in messages:
        payload = {
            "chat_id": chat_id,
            "text": message,
            "parse_mode": "HTML",
            "disable_web_page_preview": True,
        }
        try:
            response = http_post(url, json=payload, timeout=15)
        except Exception as exc:  # jaringan/DNS/timeout: jangan crash
            errors.append(_redact("telegram request failed: %s" % exc,
                                  bot_token))
            continue
        status = getattr(response, "status_code", None)
        if status is not None and status >= 400:
            body = getattr(response, "text", "") or ""
            errors.append(_redact(
                "telegram HTTP %s: %s" % (status, body[:300]), bot_token))
            continue
        sent += 1
    return {"sent": sent, "skipped": False, "errors": errors}
