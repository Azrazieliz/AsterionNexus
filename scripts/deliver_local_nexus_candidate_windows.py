#!/usr/bin/env python3
"""Private owner device-qualification candidate, never final release promotion.

This tooling-only branch preserves the established signer implementation and
the production physical provider baseline gates. The owner explicitly requested
a new APK on their device. Require actual package/native/component verification,
not the source-only build variant. Do not install, migrate, alter data, qualify
providers, publish SDK components or claim final WP09 acceptance.
"""
from pathlib import Path
import hashlib
import json
import os
import re
import subprocess
import sys
import zipfile

BASE = Path("D:/AsterionNexusBuild")
BRANCH = "work/nexus-production-correction-20261206"
EXPECTED_CERT = "2469e78c998067cbf4346edc8acb771e3f7f993097fc569897f187899e70938a"
HEAD = "acff92a49f3c9c5ee541595a541970f3253143ec"
NATIVE = "3e868639d5bf29f0623ec58460193d01cd9d3e3d"

def git(root, *args):
    return subprocess.check_output(["git", "-C", str(root), *args], text=True, timeout=60).strip()

def digest(path):
    with path.open("rb") as stream:
        return hashlib.file_digest(stream, "sha256").hexdigest()

def main():
    if os.name != "nt":
        raise RuntimeError("Private owner Windows host only")
    output = BASE / "output" / ("delivery-" + HEAD[:12])
    source = output / "source"
    assert git(source, "rev-parse", "HEAD") == HEAD
    assert git(source, "rev-parse", "HEAD:vendor/asterion-format") == NATIVE
    assert git(source / "vendor/asterion-format", "rev-parse", "HEAD") == NATIVE
    assert not git(source, "diff", "--name-only", "HEAD")
    assert not git(source / "vendor/asterion-format", "status", "--porcelain")
    assert git(source, "rev-parse", "refs/remotes/origin/" + BRANCH) == HEAD, "Candidate source superseded"
    tools = BASE / "toolchain"
    os.environ["ANDROID_HOME"] = str(tools / "android-sdk")
    os.environ["ANDROID_SDK_ROOT"] = os.environ["ANDROID_HOME"]
    os.environ["JAVA_HOME"] = str(tools / "jbr")
    os.environ["NEXUS_DELIVERY_SHA"] = HEAD
    os.environ["NEXUS_DELIVERY_BRANCH"] = BRANCH
    os.environ["ASTERION_PHONE_QUALIFICATION_FIXTURES"] = "0"
    sys.path.insert(0, str(source / "scripts"))
    import verify_nexus_apk_models as verifier
    unsigned = source / "app/build/outputs/apk/release/app-release-unsigned.apk"
    receipt = json.loads((source / "nexus-release-receipt.json").read_text(encoding="utf-8"))
    assert receipt["commit"] == HEAD
    assert receipt["signing"] == "unsigned_private_owner_signing_required"
    assert receipt["bytes"] == unsigned.stat().st_size and receipt["sha256"] == digest(unsigned)
    assert receipt["native_runtime_handoff"]["sourceRevision"] == NATIVE
    assert receipt["native_runtime_handoff"]["qualificationFixtures"] is False
    expected_components = verifier.verify_apk(unsigned, verifier.source_assets())
    assert expected_components == receipt["component_sha256"]
    sys.path.remove(str(source / "scripts"))
    import deliver_verified_nexus_owner_windows as signer
    assert signer.HEAD == HEAD and signer.BRANCH == BRANCH
    assert signer.ROOT == output
    assert (signer.OWNER / "nexus-signing-cert.sha256").read_text(encoding="ascii").strip().lower() == EXPECTED_CERT
    # The canonical helper refuses new identity creation for this branch.
    assert (signer.OWNER / "nexus-release.p12").is_file()
    candidate = output / ("AsterionNexus-" + HEAD[:12] + ".apk")
    assert not candidate.exists(), "Existing signed candidate needs readback, not overwrite"
    aapt = tools / "android-sdk/build-tools/36.1.0/aapt.exe"
    assert aapt.is_file()
    badging = subprocess.check_output([str(aapt), "dump", "badging", str(unsigned)], text=True, timeout=180)
    assert "package: name='com.asterion.nexus'" in badging and "versionCode='10007'" in badging and "versionName='0.1.6'" in badging
    assert "application-debuggable" not in badging
    signed = signer.sign(unsigned)
    assert signed == candidate
    with zipfile.ZipFile(signed) as apk:
        for name, expected in expected_components.items():
            with apk.open(name) as stream:
                assert hashlib.file_digest(stream, "sha256").hexdigest() == expected, name
    result = {"source":HEAD, "native":NATIVE, "versionCode":10007, "versionName":"0.1.6",
              "sha256":digest(signed), "bytes":signed.stat().st_size, "cert_sha256":EXPECTED_CERT,
              "file":str(signed), "package":"com.asterion.nexus",
              "purpose":"private_owner_device_qualification", "package_verified":True,
              "physical_provider_acceptance":False, "final_wp09":False,
              "final_release":False, "installed":False, "phone_transfer_verified":False}
    (output / "owner-device-qualification-receipt.json").write_text(json.dumps(result, indent=2), encoding="utf-8")
    print("NEXUS_OWNER_QUALIFICATION_CANDIDATE_VERIFIED", json.dumps(result), flush=True)

if __name__ == "__main__":
    main()
