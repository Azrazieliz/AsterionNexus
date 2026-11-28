#!/usr/bin/env python3
"""One-time owner-key reconciliation, preserving the existing PKCS12 identity.

For the known 2026-11-27 legacy state: a valid nexus-release.p12 and plaintext
password exist but no DPAPI/password fingerprint receipts. Never create or rotate
a key, print a password, or touch another application. Fail closed on mismatch.
"""
import msvcrt
import os
from pathlib import Path
import runpy
import subprocess

SHA = "df25bf8f15c1a269e87fb3e862896d688318aa53"
SOURCE = Path("D:/AsterionNexusBuild/release-df25bf8")
assert os.name == "nt"
assert subprocess.check_output(
    ["git", "-C", str(SOURCE), "rev-parse", "HEAD"], text=True
).strip() == SHA, "Signing source revision changed"
os.environ["NEXUS_DELIVERY_SHA"] = SHA
delivery = runpy.run_path(str(SOURCE / "scripts/deliver_verified_nexus_owner_windows.py"))
owner = delivery["OWNER"]
keytool = delivery["TOOLS"] / "jbr/bin/keytool.exe"
assert keytool.is_file()
owner.mkdir(parents=True, exist_ok=True)
lock_path = owner / "nexus-signing-identity.lock"
with lock_path.open("a+b") as lock:
    lock.seek(0, os.SEEK_END)
    if lock.tell() == 0:
        lock.write(b"0")
        lock.flush()
    lock.seek(0)
    msvcrt.locking(lock.fileno(), msvcrt.LK_LOCK, 1)
    try:
        key = owner / "nexus-release.p12"
        legacy = owner / "nexus-signing-password.txt"
        protected = owner / "nexus-signing-password.dpapi"
        pin = owner / "nexus-signing-cert.sha256"
        assert key.is_file() and not key.is_symlink(), "Existing PKCS12 key missing"
        assert legacy.is_file() and not legacy.is_symlink(), "Legacy signing credential missing"
        assert not protected.exists() and not pin.exists(), "Mixed signing state; stop for reconciliation"
        raw = legacy.read_bytes()
        password = raw.rstrip(b"\r\n")
        assert 12 <= len(password) <= 256, "Legacy password shape invalid"
        assert b"\x00" not in password and b"\n" not in password and b"\r" not in password
        env = os.environ.copy()
        env["NEXUS_OWNER_STORE_PASS"] = password.decode("utf-8")
        digest = delivery["certificate_digest_from_keytool"](keytool, key, env)
        ciphertext = delivery["user_dpapi"](password)
        assert delivery["user_dpapi"](ciphertext, decrypt=True) == password, "DPAPI roundtrip failed"
        part_enc = owner / "nexus-signing-password.dpapi.migration-part"
        part_pin = owner / "nexus-signing-cert.sha256.migration-part"
        assert not part_enc.exists() and not part_pin.exists(), "Stale partial migration; stop"
        with part_enc.open("xb") as f:
            f.write(ciphertext)
            f.flush()
            os.fsync(f.fileno())
        with part_pin.open("xb") as f:
            f.write((digest + "\n").encode("ascii"))
            f.flush()
            os.fsync(f.fileno())
        part_enc.replace(protected)
        part_pin.replace(pin)
        assert delivery["user_dpapi"](protected.read_bytes(), decrypt=True) == password
        assert pin.read_text(encoding="ascii").strip() == digest
        assert delivery["certificate_digest_from_keytool"](keytool, key, env) == digest
        legacy.unlink()
        assert not legacy.exists()
        print("NEXUS_EXISTING_CERTIFICATE_PRESERVED=" + digest, flush=True)
        print("NEXUS_SIGNING_PASSWORD_PROTECTED_WITH_USER_DPAPI", flush=True)
    finally:
        lock.seek(0)
        msvcrt.locking(lock.fileno(), msvcrt.LK_UNLCK, 1)
# Original release script must accept the reconciled files without any change.
env = os.environ.copy()
key, certificate = delivery["ensure_owner_signing_identity"](env)
assert key.is_file() and certificate == digest
print("NEXUS_SIGNING_RECONCILIATION_VERIFIED", flush=True)
