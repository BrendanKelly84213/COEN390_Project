"""Automatic hardware device identity and QR pairing payload for Raspberry Pi.

Derives a stable ``device_id`` without requiring manual configuration:
1. ``FIREBASE_DEVICE_ID`` environment override (useful on dev laptops).
2. Raspberry Pi CPU serial from ``/sys/firmware/devicetree/base/serial-number``.
3. Fallback ``Serial`` entry from ``/proc/cpuinfo``.
4. Persisted UUID stored on disk (for non-Pi Linux/macOS dev machines).

From ``device_id``, derives a deterministic 8-character human-readable
``claim_code`` (``XXXX-XXXX``, unambiguous Crockford-style alphabet) and a JSON
``qr_payload`` suitable for printing on the Pi enclosure and scanning in the
Android app.
"""

from __future__ import annotations

import hashlib
import json
import logging
import os
import re
import socket
import uuid
from dataclasses import dataclass
from pathlib import Path

log = logging.getLogger("device")

_DT_SERIAL_PATH = Path("/sys/firmware/devicetree/base/serial-number")
_CPUINFO_PATH = Path("/proc/cpuinfo")
_DEFAULT_ID_FILE = Path.home() / ".local" / "share" / "terrarium-backend" / "device_id"
_CLAIM_ALPHABET = "23456789ABCDEFGHJKLMNPQRSTUVWXYZ"
_SAFE_ID_RE = re.compile(r"[^a-zA-Z0-9_-]+")


def _sanitize_device_id(raw: str) -> str:
    cleaned = raw.replace("\x00", "").strip()
    cleaned = _SAFE_ID_RE.sub("", cleaned)
    return cleaned.lower()


def _read_devicetree_serial(path: Path = _DT_SERIAL_PATH) -> str | None:
    try:
        raw = path.read_text(encoding="utf-8", errors="ignore")
    except OSError:
        return None
    serial = _sanitize_device_id(raw)
    if serial and serial.strip("0"):
        return serial
    return None


def _read_cpuinfo_serial(path: Path = _CPUINFO_PATH) -> str | None:
    try:
        content = path.read_text(encoding="utf-8", errors="ignore")
    except OSError:
        return None
    for line in content.splitlines():
        if line.lower().startswith("serial"):
            parts = line.split(":", 1)
            if len(parts) == 2:
                serial = _sanitize_device_id(parts[1])
                if serial and serial.strip("0"):
                    return serial
    return None


def _load_or_create_persisted_id(path: Path) -> str:
    try:
        if path.is_file():
            existing = _sanitize_device_id(path.read_text(encoding="utf-8"))
            if existing:
                return existing
    except OSError:
        pass

    generated = f"dev-{uuid.uuid4().hex[:12]}"
    try:
        path.parent.mkdir(parents=True, exist_ok=True)
        path.write_text(generated + "\n", encoding="utf-8")
    except OSError:
        log.warning("Could not persist generated device_id to %s", path)
    return generated


def resolve_device_id(
    *,
    dt_serial_path: Path = _DT_SERIAL_PATH,
    cpuinfo_path: Path = _CPUINFO_PATH,
    id_file: Path | None = None,
) -> str:
    """Return a stable device_id for this Raspberry Pi (or dev machine)."""
    env_override = _sanitize_device_id(os.getenv("FIREBASE_DEVICE_ID") or "")
    if env_override:
        return env_override

    serial = _read_devicetree_serial(dt_serial_path)
    if serial:
        return serial

    serial = _read_cpuinfo_serial(cpuinfo_path)
    if serial:
        return serial

    env_id_file = (os.getenv("DEVICE_ID_FILE") or "").strip()
    target_file = id_file or (Path(env_id_file) if env_id_file else _DEFAULT_ID_FILE)
    return _load_or_create_persisted_id(target_file)


def derive_claim_code(device_id: str) -> str:
    """Derive a deterministic, human-friendly XXXX-XXXX pairing code."""
    override = (os.getenv("FIREBASE_CLAIM_CODE") or "").strip().upper()
    if override:
        return override

    digest = hashlib.sha256(f"terrarium-pi:{device_id}".encode("utf-8")).digest()
    chars = [_CLAIM_ALPHABET[byte % len(_CLAIM_ALPHABET)] for byte in digest[:8]]
    return f"{''.join(chars[:4])}-{''.join(chars[4:])}"


def build_qr_payload(device_id: str, claim_code: str) -> str:
    """Build compact JSON payload encoded inside the Pi's pairing QR code."""
    return json.dumps(
        {
            "device_id": device_id,
            "claim_code": claim_code,
        },
        separators=(",", ":"),
        sort_keys=True,
    )


@dataclass(frozen=True)
class DeviceIdentity:
    """Resolved identity and pairing metadata for this Raspberry Pi."""

    device_id: str
    claim_code: str
    hostname: str

    @property
    def qr_payload(self) -> str:
        return build_qr_payload(self.device_id, self.claim_code)

    @classmethod
    def resolve(
        cls,
        *,
        dt_serial_path: Path = _DT_SERIAL_PATH,
        cpuinfo_path: Path = _CPUINFO_PATH,
        id_file: Path | None = None,
    ) -> "DeviceIdentity":
        device_id = resolve_device_id(
            dt_serial_path=dt_serial_path,
            cpuinfo_path=cpuinfo_path,
            id_file=id_file,
        )
        claim_code = derive_claim_code(device_id)
        try:
            hostname = socket.gethostname()
        except OSError:
            hostname = ""
        return cls(
            device_id=device_id,
            claim_code=claim_code,
            hostname=hostname,
        )
