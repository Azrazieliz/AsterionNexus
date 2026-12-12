#!/usr/bin/env python3
"""Owner-requested provisional device test update, never a final WP09 release.

Requires exact source, passed source CI, actual native production APK, original
owner certificate and verified authenticated transfer. No fresh signing identity,
automatic installation, source-pin advancement, or fallback APK.
"""
import json
import os
from pathlib import Path
import subprocess
import time
import zipfile
import nexus_executable_bundle as bundle
import deliver_verified_nexus_owner_windows as delivery
import verify_nexus_apk_models as verifier

GATES = ("Nexus source-only compilation and regression",
         "Nexus specification validation", "Nexus one-app UI contract")
BRANCH = delivery.BRANCH
APPROVED_RUNTIME = {
    "work/nexus-production-correction-20261206": "ebb84bf9d9830455f5f4ec3054606c775cc53f84",
    delivery.INTERIM_INTEGRATION_BRANCH: "1b1bc80aaef70f090361bf777487633ce5cd329c",
}
CERT = "2469e78c998067cbf4346edc8acb771e3f7f993097fc569897f187899e70938a"

def git(root, *args):
    return subprocess.check_output(["git", "-C", str(root), *args],
                                   text=True, timeout=90).strip()

def main():
    assert os.name == "nt" and BRANCH in APPROVED_RUNTIME
    runtime = APPROVED_RUNTIME[BRANCH]
    root = Path(__file__).resolve().parents[1]
    head = delivery.HEAD
    assert git(root, "rev-parse", "HEAD") == head
    assert not git(root, "diff", "--name-only", "HEAD")
    assert git(root, "rev-parse", "HEAD:vendor/asterion-format") == runtime
    assert git(root / "vendor/asterion-format", "rev-parse", "HEAD") == runtime
    astra = git(root, "rev-parse", "HEAD:vendor/astra")
    assert git(root / "vendor/astra", "rev-parse", "HEAD") == astra
    for submodule in ("vendor/asterion-format", "vendor/astra"):
        assert not git(root / submodule, "diff", "--name-only", "HEAD")
    unsigned = root / "app/build/outputs/apk/release/app-release-unsigned.apk"
    receipt = json.loads((root / "nexus-release-receipt.json").read_text())
    assert receipt["commit"] == head and receipt["sha256"] == delivery.sha(unsigned)
    assert receipt["bytes"] == unsigned.stat().st_size
    assert receipt["signing"] == "unsigned_private_owner_signing_required"
    assert receipt["native_runtime_handoff"]["sourceRevision"] == runtime
    assert receipt["native_runtime_handoff"]["qualificationFixtures"] is False
    components = verifier.verify_apk(unsigned, verifier.source_assets())
    assert receipt["component_sha256"] == components
    approved = bundle.receipt(components)
    bundle.require(receipt.get("executable_bundle", {"bundled": False}) == approved,
                   "Executable approval differs from unsigned receipt")
    auth = delivery.auth()
    deadline = time.monotonic() + 1800
    state = None
    while time.monotonic() < deadline:
        remote = delivery.api("/branches/" + BRANCH.replace("/", "%2F"), auth)
        assert remote["commit"]["sha"] == head, "Interim source superseded"
        runs = delivery.api("/actions/runs?head_sha=" + head + "&per_page=100", auth)["workflow_runs"]
        selected = {}
        for run in sorted(runs, key=lambda x:x["id"], reverse=True):
            if run["name"] in GATES and run["head_sha"] == head and run["name"] not in selected:
                selected[run["name"]] = run
        current = [(name, selected[name]["id"], selected[name]["status"], selected[name]["conclusion"])
                   if name in selected else (name, None, "pending", None) for name in GATES]
        if current != state:
            print("INTERIM_SOURCE_GATES=" + json.dumps(current), flush=True)
            state = current
        assert not any(run["status"] == "completed" and run["conclusion"] != "success"
                       for run in selected.values()), "Exact source CI failed"
        if len(selected) == len(GATES) and all(run["conclusion"] == "success" for run in selected.values()):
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
    signed = delivery.sign(unsigned)
    # Reopen the signed bytes before any transfer. A public release pin is
    # not a grant to run, sign or train the files embedded in the update.
    with zipfile.ZipFile(signed) as apk:
        bundle.require(bundle.receipt(bundle.verify(apk)) == approved,
                       "Signed Executable assets differ from validated inputs")
    # Transfer is owner-authorized for manual testing. No uninstall/install action.
    result = delivery.transfer(signed)
    result.update({"executable_bundle": approved, "interimTest": True, "finalWP09": False, "runtime": runtime,
                   "physicalAcceptance": False, "ownerAccepted": False, "sourceGates": state})
    assert result["cert_sha256"].lower() == CERT
    (delivery.ROOT / "interim-verified-phone-transfer.json").write_text(json.dumps(result, indent=2))
    print("NEXUS_INTERIM_PHONE_TRANSFER_VERIFIED=" + json.dumps(result), flush=True)

if __name__ == "__main__":
    main()
