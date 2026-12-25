#!/usr/bin/env python3
"""Transfer a RustiCal sign-in to the Life Timeline app over authorized USB."""

import argparse
import json
from pathlib import Path
import subprocess
import tempfile


PHONE_DIR = "/sdcard/Android/data/io.github.lifetimeline/files"


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--server", required=True, help="RustiCal HTTPS origin")
    parser.add_argument("--username", required=True)
    parser.add_argument("--token-file", required=True, type=Path, help="File containing the RustiCal app token")
    parser.add_argument("--serial", help="ADB serial, if more than one device is connected")
    args = parser.parse_args()
    adb = ["adb", "-s", args.serial] if args.serial else ["adb", "-d"]
    key = subprocess.check_output(adb + ["exec-out", "cat", f"{PHONE_DIR}/calendar-usb-key.der"], timeout=10)
    if not key or not key.startswith(b"\x30"):
        raise SystemExit("Open Calendar, choose Sign in, then choose Use USB setup on the phone first.")

    token = args.token_file.read_text().strip()
    if not token:
        raise SystemExit("The app token file is empty.")
    account = json.dumps({
        "server": args.server,
        "username": args.username,
        "token": token,
    }).encode("utf-8")
    if len(account) > 318:
        raise SystemExit("This account is too large for USB setup. Sign in from the phone instead.")

    with tempfile.TemporaryDirectory(prefix="life-timeline-calendar-usb-") as directory:
        public_key = Path(directory) / "key.der"
        ciphertext = Path(directory) / "account.bin"
        public_key.write_bytes(key)
        subprocess.run(["openssl", "pkeyutl", "-encrypt", "-pubin", "-inkey", str(public_key),
                        "-keyform", "DER", "-pkeyopt", "rsa_padding_mode:oaep", "-pkeyopt", "rsa_oaep_md:sha256",
                        "-pkeyopt", "rsa_mgf1_md:sha1", "-out", str(ciphertext)],
                       input=account, check=True, timeout=10)
        pending = f"{PHONE_DIR}/.calendar-usb-account.bin"
        try:
            subprocess.run(adb + ["push", str(ciphertext), pending], check=True, timeout=15, stdout=subprocess.DEVNULL)
            subprocess.run(adb + ["shell", "mv", pending, f"{PHONE_DIR}/calendar-usb-account.bin"],
                           check=True, timeout=10)
        finally:
            subprocess.run(adb + ["shell", "rm", "-f", pending], check=False, timeout=10,
                           stdout=subprocess.DEVNULL, stderr=subprocess.DEVNULL)
    print("Encrypted RustiCal sign-in transferred to Life Timeline.")


if __name__ == "__main__":
    main()
