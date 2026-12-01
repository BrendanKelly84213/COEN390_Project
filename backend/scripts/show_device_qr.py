"""Display or export this Raspberry Pi's pairing QR code and claim code.

Usage::

    cd backend
    source .venv/bin/activate

    # Print device_id, claim_code, JSON payload, and terminal QR code
    python -m scripts.show_device_qr

    # Save a printable QR sticker image (SVG or PNG)
    python -m scripts.show_device_qr --out device_qr.png
"""

from __future__ import annotations

import argparse
import shutil
import subprocess
from pathlib import Path

from app.device import DeviceIdentity


def _render_terminal_qr(payload: str) -> bool:
    try:
        import segno

        segno.make(payload).terminal(compact=True)
        return True
    except ImportError:
        pass

    try:
        import qrcode

        qr = qrcode.QRCode(border=1)
        qr.add_data(payload)
        qr.make(fit=True)
        qr.print_ascii(invert=True)
        return True
    except ImportError:
        pass

    qrencode = shutil.which("qrencode")
    if qrencode:
        result = subprocess.run(
            [qrencode, "-t", "ANSIUTF8", payload],
            check=False,
        )
        return result.returncode == 0

    return False


def _save_qr_image(payload: str, out_path: Path) -> bool:
    suffix = out_path.suffix.lower()

    try:
        import segno

        segno.make(payload).save(str(out_path), scale=8)
        return True
    except ImportError:
        pass

    try:
        import qrcode

        img = qrcode.make(payload)
        img.save(str(out_path))
        return True
    except ImportError:
        pass

    qrencode = shutil.which("qrencode")
    if qrencode and suffix in {".png", ".svg"}:
        fmt = "SVG" if suffix == ".svg" else "PNG"
        result = subprocess.run(
            [qrencode, "-t", fmt, "-s", "8", "-o", str(out_path), payload],
            check=False,
        )
        return result.returncode == 0

    return False


def main() -> int:
    parser = argparse.ArgumentParser(
        description="Show or export this Raspberry Pi's QR pairing code."
    )
    parser.add_argument(
        "--out",
        type=Path,
        default=None,
        help="optional output image path (e.g. device_qr.png or device_qr.svg)",
    )
    args = parser.parse_args()

    identity = DeviceIdentity.resolve()
    print(f"Device ID:   {identity.device_id}")
    print(f"Claim Code:  {identity.claim_code}")
    print(f"Hostname:    {identity.hostname}")
    print(f"QR Payload:  {identity.qr_payload}")
    print()

    if args.out is not None:
        if _save_qr_image(identity.qr_payload, args.out):
            print(f"Saved QR code image to {args.out}")
        else:
            print(
                "Could not save QR image: install `pip install segno` or "
                "`sudo apt install -y qrencode`."
            )
            return 1
        return 0

    if not _render_terminal_qr(identity.qr_payload):
        print(
            "(Install `sudo apt install -y qrencode` or `pip install segno` "
            "to render the QR code directly in your terminal.)"
        )
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
