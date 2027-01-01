#!/usr/bin/env python3
"""Verify/sign a built exact-source update with the retained owner identity.

This path never provisions a key, installs an app, migrates account data or
publishes a public release. The authenticated Control transfer is performed
only when explicitly requested, after the signed-payload readback succeeds.
"""
from __future__ import annotations

import argparse
import json
import os
from pathlib import Path
import re
import subprocess
import sys

BRANCH = "dot/nexus-e03-autonomous-20261224"
PACKAGE = "com.asterion.nexus"


def require(condition, message):
    if not condition:
        raise RuntimeError(message)


def git(root, *args):
    return subprocess.check_output(["git", "-C", str(root), *args], text=True, timeout=180).strip()


def main():
    require(__debug__ and os.name == "nt", "Use the existing owner Windows build host with assertions enabled")
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--expected-sha", required=True)
    parser.add_argument("--installed-version", type=int, required=True)
    parser.add_argument("--installed-cert", required=True)
    parser.add_argument("--transfer", action="store_true", help="Send exact signed candidate through existing Control")
    args = parser.parse_args()
    root = Path(__file__).resolve().parents[1]
    sha = args.expected_sha
    require(re.fullmatch(r"[a-f0-9]{40}", sha) is not None, "Exact authorized commit required")
    require(re.fullmatch(r"[a-f0-9]{64}", args.installed_cert) is not None, "Actual current installed signer digest required")
    require(root.drive.upper() == "D:", "Isolated owner D: build root required")
    require(git(root, "rev-parse", "HEAD") == sha and not git(root, "status", "--porcelain", "--untracked-files=no"),
            "Build must be the exact clean checked-out source")
    require(git(root, "remote", "get-url", "origin").lower().endswith("azrazieliz/asterionnexus.git"), "Unexpected source repository")
    def current_head():
        require(git(root, "ls-remote", "origin", "refs/heads/" + BRANCH).split()[0] == sha,
                "Development head changed; do not deliver this stale update")
    current_head()
    os.environ["NEXUS_DELIVERY_BRANCH"] = BRANCH
    os.environ["NEXUS_DELIVERY_SHA"] = sha
    import deliver_verified_nexus_owner_windows as delivery
    import verify_nexus_signed_update as verifier
    os.environ["JAVA_HOME"] = str(delivery.TOOLS / "jbr")
    owner = delivery.OWNER
    require(all((owner / part).is_file() for part in ("nexus-release.p12", "nexus-signing-password.dpapi", "nexus-signing-cert.sha256")),
            "Retained owner signing identity unavailable; no new signer is permitted")
    retained = verifier.certificate((owner / "nexus-signing-cert.sha256").read_text(encoding="ascii").strip())
    require(retained == args.installed_cert, "Retained signer does not match the observed installed Nexus APK")
    unsigned = root / "app/build/outputs/apk/release/app-release-unsigned.apk"
    subprocess.run([sys.executable, str(root / "scripts/verify_nexus_apk_models.py"), sha], cwd=root, check=True, timeout=1800)
    receipt_path = root / "nexus-release-receipt.json"
    receipt = json.loads(receipt_path.read_text(encoding="utf-8"))
    handoff = receipt["native_runtime_handoff"]
    tree = git(root, "rev-parse", "HEAD:vendor/asterion-format")
    require(handoff["sourceRevision"] == tree and handoff["sourceGitTree"] == tree,
            "Native handoff differs from the committed Files tree")
    tools = delivery.TOOLS / "android-sdk" / "build-tools"
    build_tools = next((tools / v for v in ("36.1.0", "36.0.0") if (tools / v / "apksigner.bat").is_file()), None)
    require(build_tools is not None, "Existing Android release build tools unavailable")
    pkg = verifier.run_tool(build_tools, "aapt", "dump", "badging", unsigned).splitlines()[0]
    match = verifier.PACKAGE_LINE.fullmatch(pkg)
    require(match is not None and match[1] == PACKAGE and int(match[2]) > args.installed_version,
            "No strictly newer Nexus package in the verified unsigned build")
    delivery.ROOT.mkdir(parents=True, exist_ok=True)
    print("NEXUS_UNSIGNED_VERIFIED=" + receipt["sha256"], flush=True)
    current_head()
    signed = delivery.sign(unsigned, expected_cert=retained)
    verified = verifier.verify(argparse.Namespace(unsigned=unsigned, unsigned_receipt=receipt_path,
        signed=signed, build_tools=build_tools, nexus=sha, files=tree, files_tree=tree, version=int(match[2]),
        version_name=match[3], installed_version=args.installed_version, installed_cert=args.installed_cert, retained_cert=retained))
    (delivery.ROOT / "verified-signed-update.json").write_text(json.dumps(verified, indent=2), encoding="utf-8")
    print("NEXUS_SIGNED_UPDATE=" + json.dumps(verified, sort_keys=True), flush=True)
    if args.transfer:
        current_head()
        require(not (delivery.ROOT / "verified-phone-transfer.json").exists(), "Phone transfer receipt already exists; inspect it first")
        transferred = delivery.transfer(signed)
        require(transferred["sha256"] == verified["sha256"] and transferred["bytes"] == verified["bytes"], "Transfer receipt differs from signed candidate")
        (delivery.ROOT / "verified-phone-transfer.json").write_text(json.dumps(transferred, indent=2), encoding="utf-8")
        print("NEXUS_PHONE_TRANSFER=" + json.dumps(transferred, sort_keys=True), flush=True)


if __name__ == "__main__":
    main()
