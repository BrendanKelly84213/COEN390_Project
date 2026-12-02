"""Publish ephemeral Cloudflare Quick Tunnel livestream URLs to Cloud Firestore.

Designed to run on the DigitalOcean droplet forwarding the Raspberry Pi's
MediaMTX stream through ``cloudflared tunnel --url ...``. Whenever the tunnel
restarts and receives a new ``https://<random>.trycloudflare.com`` hostname,
this script automatically updates ``settings/livestream`` (and optionally
specific ``terrariums/{id}`` docs) in Firestore so the Android app reconnects
automatically without rebuilding.

Requires only ``firebase-admin`` (no FastAPI/I2C dependencies).

Usage::

    # 1. Recommended on the DigitalOcean droplet (wrap cloudflared directly):
    python3 publish_cloudflare_url.py \
        --credentials /etc/coen390/monitor-dev-service-account.json \
        --path /cam/ \
        --run-cloudflared http://localhost:8888

    # 2. Pipe from cloudflared:
    cloudflared tunnel --url http://localhost:8888 2>&1 | \
        python3 publish_cloudflare_url.py \
            --credentials /etc/coen390/monitor-dev-service-account.json \
            --path /cam/

    # 3. One-shot manual update:
    python3 publish_cloudflare_url.py \
        --credentials /etc/coen390/monitor-dev-service-account.json \
        --url https://compared-meetup-contractors-demographic.trycloudflare.com/cam/
"""

from __future__ import annotations

import argparse
import os
import re
import signal
import subprocess
import sys
from typing import Any, Iterable

TRYCLOUDFLARE_RE = re.compile(
    r"https://[a-z0-9](?:[a-z0-9-]*[a-z0-9])?\.trycloudflare\.com",
    re.IGNORECASE,
)


def extract_tunnel_url(line: str) -> str | None:
    """Return the first ``https://*.trycloudflare.com`` URL in a log line."""
    match = TRYCLOUDFLARE_RE.search(line)
    return match.group(0).rstrip("/") if match else None


def normalize_stream_path(path: str) -> str:
    cleaned = (path or "").strip()
    if not cleaned:
        return "/"
    if not cleaned.startswith("/"):
        cleaned = "/" + cleaned
    if not cleaned.endswith("/") and ".m3u8" not in cleaned.lower():
        cleaned += "/"
    return cleaned


def build_stream_urls(base_or_full_url: str, path: str = "/cam/") -> tuple[str, str, str]:
    """Return ``(stream_url, hls_url, base_url)`` from a tunnel or full URL."""
    raw = base_or_full_url.strip()
    tunnel_match = TRYCLOUDFLARE_RE.search(raw)
    if tunnel_match and raw.rstrip("/") == tunnel_match.group(0).rstrip("/"):
        base_url = tunnel_match.group(0).rstrip("/")
        norm_path = normalize_stream_path(path)
        stream_url = f"{base_url}{norm_path}"
    else:
        stream_url = raw
        base_url = tunnel_match.group(0).rstrip("/") if tunnel_match else raw.rstrip("/")

    if ".m3u8" in stream_url.lower():
        hls_url = stream_url
    else:
        hls_url = f"{stream_url.rstrip('/')}/index.m3u8"
    return stream_url, hls_url, base_url


def publish_stream_url(
    client: Any,
    server_timestamp: Any,
    stream_url: str,
    *,
    path: str = "/cam/",
    document_path: str = "settings/livestream",
    terrarium_ids: Iterable[str] = (),
) -> str:
    """Write the active stream URL to Firestore and return the normalized URL."""
    final_url, hls_url, base_url = build_stream_urls(stream_url, path)
    parts = [p for p in document_path.split("/") if p]
    if len(parts) != 2:
        raise ValueError("--document must be a collection/document path")

    batch = client.batch()
    doc_ref = client.collection(parts[0]).document(parts[1])
    batch.set(
        doc_ref,
        {
            "url": final_url,
            "hls_url": hls_url,
            "base_url": base_url,
            "path": normalize_stream_path(path),
            "updated_at": server_timestamp,
        },
        merge=True,
    )

    for raw_tid in terrarium_ids:
        tid = raw_tid.strip()
        if not tid:
            continue
        terrarium_ref = client.collection("terrariums").document(tid)
        batch.set(
            terrarium_ref,
            {
                "livestream_url": final_url,
                "livestream_updated_at": server_timestamp,
            },
            merge=True,
        )

    batch.commit()
    return final_url


def _init_firestore(credentials_path: str | None, project_id: str | None):
    import firebase_admin
    from firebase_admin import credentials, firestore

    cred_path = (
        credentials_path
        or os.getenv("FIREBASE_CREDENTIALS")
        or os.getenv("GOOGLE_APPLICATION_CREDENTIALS")
        or ""
    ).strip()
    proj = (project_id or os.getenv("FIREBASE_PROJECT_ID") or "").strip()

    if cred_path:
        cred = credentials.Certificate(cred_path)
    else:
        cred = None

    app_options = {"projectId": proj} if proj else None
    try:
        app = firebase_admin.get_app()
    except ValueError:
        app = firebase_admin.initialize_app(cred, app_options)

    return firestore.client(app=app), firestore.SERVER_TIMESTAMP


def _watch_lines(
    lines: Iterable[str],
    client: Any,
    server_timestamp: Any,
    *,
    path: str,
    document_path: str,
    terrarium_ids: list[str],
    echo: bool = True,
) -> int:
    last_published: str | None = None
    for line in lines:
        if echo:
            sys.stdout.write(line)
            sys.stdout.flush()
        tunnel_url = extract_tunnel_url(line)
        if not tunnel_url:
            continue
        final_url, _, _ = build_stream_urls(tunnel_url, path)
        if final_url == last_published:
            continue
        try:
            published = publish_stream_url(
                client,
                server_timestamp,
                tunnel_url,
                path=path,
                document_path=document_path,
                terrarium_ids=terrarium_ids,
            )
            last_published = published
            print(
                f"[publish_cloudflare_url] Updated Firestore {document_path} -> {published}",
                flush=True,
            )
        except Exception as exc:
            print(
                f"[publish_cloudflare_url] ERROR updating Firestore: {exc}",
                file=sys.stderr,
                flush=True,
            )
    return 0


def main() -> int:
    parser = argparse.ArgumentParser(
        description="Publish Cloudflare Quick Tunnel livestream URL to Firestore."
    )
    parser.add_argument(
        "--credentials",
        default=None,
        help="Path to Firebase service account JSON (or set FIREBASE_CREDENTIALS).",
    )
    parser.add_argument(
        "--project-id",
        default=None,
        help="Optional Firebase project ID override.",
    )
    parser.add_argument(
        "--document",
        default=os.getenv("FIREBASE_LIVESTREAM_DOCUMENT", "settings/livestream"),
        help="Firestore collection/document path (default: settings/livestream).",
    )
    parser.add_argument(
        "--path",
        default=os.getenv("LIVESTREAM_PATH", "/cam/"),
        help="MediaMTX stream path appended to tunnel host (default: /cam/).",
    )
    parser.add_argument(
        "--terrarium-id",
        action="append",
        default=[],
        help="Optional terrarium ID to also set livestream_url on (repeatable).",
    )
    parser.add_argument(
        "--url",
        default=None,
        help="Publish a specific URL immediately and exit.",
    )
    parser.add_argument(
        "--run-cloudflared",
        metavar="TARGET_URL",
        default=None,
        help="Run `cloudflared tunnel --url TARGET_URL` and auto-publish its URL.",
    )
    parser.add_argument(
        "--cloudflared-bin",
        default="cloudflared",
        help="Path to cloudflared binary (default: cloudflared).",
    )
    args = parser.parse_args()

    client, server_ts = _init_firestore(args.credentials, args.project_id)

    if args.url:
        published = publish_stream_url(
            client,
            server_ts,
            args.url,
            path=args.path,
            document_path=args.document,
            terrarium_ids=args.terrarium_id,
        )
        print(f"Published livestream URL to {args.document}: {published}")
        return 0

    if args.run_cloudflared:
        cmd = [args.cloudflared_bin, "tunnel", "--url", args.run_cloudflared]
        proc = subprocess.Popen(
            cmd,
            stdout=subprocess.PIPE,
            stderr=subprocess.STDOUT,
            text=True,
            bufsize=1,
        )

        def _handle_signal(signum: int, _frame: Any) -> None:
            if proc.poll() is None:
                proc.terminate()

        signal.signal(signal.SIGTERM, _handle_signal)
        signal.signal(signal.SIGINT, _handle_signal)

        assert proc.stdout is not None
        try:
            _watch_lines(
                proc.stdout,
                client,
                server_ts,
                path=args.path,
                document_path=args.document,
                terrarium_ids=args.terrarium_id,
                echo=True,
            )
        finally:
            if proc.poll() is None:
                proc.terminate()
            proc.wait(timeout=10)
        return proc.returncode

    return _watch_lines(
        sys.stdin,
        client,
        server_ts,
        path=args.path,
        document_path=args.document,
        terrarium_ids=args.terrarium_id,
        echo=True,
    )


if __name__ == "__main__":
    raise SystemExit(main())
