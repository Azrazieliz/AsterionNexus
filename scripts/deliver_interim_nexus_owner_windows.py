#!/usr/bin/env python3
"""Owner-requested provisional device test update, never a final WP09 release.

Requires exact source, passed source CI, actual native production APK, original
owner certificate and verified authenticated transfer. No fresh signing identity,
automatic installation, source-pin advancement, or fallback APK.
"""
import json
import os
from pathlib import Path
import re
import subprocess
import time
import deliver_verified_nexus_owner_windows as delivery
import verify_nexus_apk_models as verifier

GATES = ("Nexus source-only compilation and regression",
         "Nexus specification validation", "Nexus one-app UI contract")
BRANCH = delivery.BRANCH
APPROVED_RUNTIME = {
    "work/nexus-production-correction-20261206": "ebb84bf9d9830455f5f4ec3054606c775cc53f84",
    delivery.INTERIM_INTEGRATION_BRANCH: "1b1bc80aaef70f090361bf777487633ce5cd329c",
    delivery.PHYSICAL_CORRECTION_BRANCH: "1b1bc80aaef70f090361bf777487633ce5cd329c",
}
CERT = "2469e78c998067cbf4346edc8acb771e3f7f993097fc569897f187899e70938a"

CORRECTION_BASE = "139d8cb7db5253b842aeb51496229842db77936d"
CORRECTION_AAR = "2dc43cda0a12d1bac6c9822c4ea08a6f9272683a56b5f5dc6b30244251544281"
CORRECTION_RECEIPT = "1ede5421b78ed2cf25e2de01c8e8ad10f3dbab4c6aa0c5b5dfe97873b803f6a4"
CORRECTION_TREE = "957ac73d06690d3ccc4216603e45945fb3dd8559"
GATE_PATHS = dict(zip(GATES, (".github/workflows/nexus-source-verification.yml",
                              ".github/workflows/spec-validation.yml",
                              ".github/workflows/nexus-unified-contract.yml")))

def git(root, *args):
    return subprocess.check_output(["git", "-C", str(root), *args],
                                   text=True, timeout=90).strip()

def correction_source(root, head):
    # Require the known corrected ancestry, not just a branch name that could
    # be moved onto the pre-repair history. Missing history fails closed.
    assert git(root, "merge-base", CORRECTION_BASE, head) == CORRECTION_BASE, (
        "Correction must include the instrumented 139d8cb7 baseline")

def correction_handoff(handoff):
    assert handoff["profile"] == "ndk" and handoff["qualificationFixtures"] is False
    assert handoff["sourceRevision"] == APPROVED_RUNTIME[delivery.PHYSICAL_CORRECTION_BRANCH]
    assert handoff["sourceGitTree"] == CORRECTION_TREE
    assert handoff["aarSha256"] == CORRECTION_AAR and handoff["receiptSha256"] == CORRECTION_RECEIPT, (
        "Correction requires the independently verified production AAR and receipt")

def correction_identity(badging, resources, head):
    # The unsigned receipt alone cannot establish which GITHUB_SHA the app
    # will actually report. Check the compiled Android resource and version.
    package = badging.splitlines()[0]
    assert re.match(r"^package: name='com[.]asterion[.]nexus' versionCode='10008' versionName='0[.]1[.]7'(?: |$)", package), (
        "Not the approved 0.1.7 in-place correction")
    rows = resources.splitlines()
    hits = [i for i, line in enumerate(rows)
            if re.match(r"^\s*resource 0x[0-9a-fA-F]+ (?:com[.]asterion[.]nexus:)?string/nexus_source_revision(?:\s|$)", line)]
    assert len(hits) == 1, "Missing or ambiguous source revision resource"
    values = []
    for line in rows[hits[0]+1:]:
        if line.lstrip().startswith(("resource ", "type ", "Package ")):
            break
        if line.strip():
            values.append(line.strip())
    assert values == ['() "' + head + '"'], "APK source revision does not match the authorized commit"

def check_compiled_correction(path, head):
    base = delivery.TOOLS / "android-sdk" / "build-tools"
    tools = next((base / version for version in ("36.1.0", "36.0.0")
                  if (base / version / "apksigner.bat").is_file()), None)
    assert tools is not None
    def dump(tool, what):
        return subprocess.check_output([str(tools / tool), "dump", what, str(path)],
                                       timeout=180, encoding="utf-8", errors="replace")
    correction_identity(dump("aapt.exe", "badging"), dump("aapt2.exe", "resources"), head)

def source_runs(auth, head):
    remote = delivery.api("/branches/" + BRANCH.replace("/", "%2F"), auth)
    assert remote["commit"]["sha"] == head, "Interim source superseded"
    runs = delivery.api("/actions/runs?head_sha=" + head + "&per_page=100", auth)["workflow_runs"]
    selected = {}
    for run in sorted(runs, key=lambda x:x["id"], reverse=True):
        name = run["name"]
        if name not in GATES or run["head_sha"] != head or name in selected:
            continue
        if BRANCH == delivery.PHYSICAL_CORRECTION_BRANCH and (
            run.get("event") != "push" or run.get("head_branch") != BRANCH or
            run.get("path") != GATE_PATHS[name] or
            (run.get("head_repository") or {}).get("full_name") != delivery.REPO):
            continue
        selected[name] = run
    return selected

def main():
    assert os.name == "nt" and BRANCH in APPROVED_RUNTIME
    runtime = APPROVED_RUNTIME[BRANCH]
    root = Path(__file__).resolve().parents[1]
    head = delivery.HEAD
    assert git(root, "rev-parse", "HEAD") == head
    assert not git(root, "diff", "--name-only", "HEAD")
    assert git(root, "rev-parse", "HEAD:vendor/asterion-format") == runtime
    if git(root, "cat-file", "-t", runtime) == "tree":
        assert git(root / "vendor/asterion-format", "rev-parse", "--show-prefix") == "vendor/asterion-format/"
        assert not git(root, "status", "--porcelain", "--untracked-files=all", "--", "vendor/asterion-format")
    else:
        assert git(root / "vendor/asterion-format", "rev-parse", "HEAD") == runtime
        assert not git(root / "vendor/asterion-format", "diff", "--name-only", "HEAD")
    astra = git(root, "rev-parse", "HEAD:vendor/astra")
    assert git(root / "vendor/astra", "rev-parse", "HEAD") == astra
    assert not git(root / "vendor/astra", "diff", "--name-only", "HEAD")
    correction = BRANCH == delivery.PHYSICAL_CORRECTION_BRANCH
    if correction:
        correction_source(root, head)
    unsigned = root / "app/build/outputs/apk/release/app-release-unsigned.apk"
    receipt = json.loads((root / "nexus-release-receipt.json").read_text())
    assert receipt["commit"] == head and receipt["sha256"] == delivery.sha(unsigned)
    assert receipt["bytes"] == unsigned.stat().st_size
    assert receipt["signing"] == "unsigned_private_owner_signing_required"
    assert receipt["native_runtime_handoff"]["sourceRevision"] == runtime
    assert receipt["native_runtime_handoff"]["qualificationFixtures"] is False
    assert receipt["component_sha256"] == verifier.verify_apk(unsigned, verifier.source_assets())
    if correction:
        handoff = verifier.runtime.read_meta(verifier.SDK_OUTPUT / verifier.runtime.FILES[3])
        correction_handoff(handoff)
        assert handoff == receipt["native_runtime_handoff"]
        check_compiled_correction(unsigned, head)
    auth = delivery.auth()
    deadline = time.monotonic() + 1800
    state = None
    while time.monotonic() < deadline:
        selected = source_runs(auth, head)
        current = [(name, selected[name]["id"], selected[name]["status"], selected[name]["conclusion"])
                   if name in selected else (name, None, "pending", None) for name in GATES]
        if current != state:
            print("INTERIM_SOURCE_GATES=" + json.dumps(current), flush=True)
            state = current
        assert not any(run["status"] == "completed" and run["conclusion"] != "success"
                       for run in selected.values()), "Exact source CI failed"
        if len(selected) == len(GATES) and all(run["status"] == "completed" and run["conclusion"] == "success" for run in selected.values()):
            break
        time.sleep(20)
    else:
        raise TimeoutError("Exact source CI not completed")
    # Existing identity only, matching the previous verified owner transfer.
    assert all((delivery.OWNER / p).is_file() for p in
               ("nexus-release.p12", "nexus-signing-password.dpapi", "nexus-signing-cert.sha256"))
    assert (delivery.OWNER / "nexus-signing-cert.sha256").read_text().strip().lower() == CERT
    delivery.ROOT.mkdir(parents=True, exist_ok=True)
    expected = delivery.ROOT / ("AsterionNexus-" + head[:12] + ".apk")
    assert not expected.exists(), "Existing signed artifact; inspect prior receipt instead"
    assert receipt["sha256"] == delivery.sha(unsigned), "Unsigned APK changed while awaiting gates"
    signed = delivery.sign(unsigned, expected_cert=CERT)
    if correction:
        signed_digest = delivery.sha(signed)
        check_compiled_correction(signed, head)
        assert receipt["component_sha256"] == verifier.verify_apk(signed, verifier.source_assets())
        # Signing a large APK takes time. Revalidate exact branch and gates
        # immediately before transfer; never forward a superseded candidate.
        latest = source_runs(auth, head)
        assert all(latest[name]["id"] == selected[name]["id"] and
                   latest[name]["run_attempt"] == selected[name]["run_attempt"] and
                   latest[name]["status"] == "completed" and
                   latest[name]["conclusion"] == "success" for name in GATES), "Source gates changed"
        assert delivery.sha(signed) == signed_digest, "Signed APK changed after verification"
    # Transfer is owner-authorized for manual testing. No uninstall/install action.
    result = delivery.transfer(signed)
    result.update({"interimTest": True, "finalWP09": False, "runtime": runtime,
                   "physicalAcceptance": False, "ownerAccepted": False, "sourceGates": state})
    if correction:
        assert result["sha256"] == signed_digest and result["installed"] is False
        result.update({"versionCode": 10008, "versionName": "0.1.7",
                       "native_runtime_handoff": handoff})
    assert result["cert_sha256"].lower() == CERT
    (delivery.ROOT / "interim-verified-phone-transfer.json").write_text(json.dumps(result, indent=2))
    print("NEXUS_INTERIM_PHONE_TRANSFER_VERIFIED=" + json.dumps(result), flush=True)

if __name__ == "__main__":
    main()
