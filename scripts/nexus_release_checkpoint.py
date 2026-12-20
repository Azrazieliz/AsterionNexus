#!/usr/bin/env python3
"""Resume exact Nexus ARM64 package and delivery proofs inside the existing local Windows release.

This tool does not sign, provision, install or start/reenqueue a transfer. The
existing retained owner signer and Asterion Control are separate authorized
steps. A later invocation can verify that signed output and observe its
already-existing exact native transfer ID without repeating either operation.
"""
from __future__ import annotations

import argparse
import contextlib
from dataclasses import dataclass
import os
from pathlib import Path
import re
import subprocess
import sys
import time
import uuid
import zipfile

import admit_asterion_runtime as admission
import run_nexus_native_stage as native
import verify_nexus_apk_models as verifier

SCHEMA = "nexus.local-owner-release-stage/1"
ROOT = Path(__file__).resolve().parents[1]
PACKAGE = "com.asterion.nexus"
GRADLE_TASKS = (":app:testDebugUnitTest", ":app:assembleRelease")


@dataclass(frozen=True)
class ReleaseIdentity:
    nexus: str
    files: str
    files_tree: str
    profile: str

    def wire(self):
        if not all(re.fullmatch(r"[a-f0-9]{40}", x) for x in (self.nexus, self.files, self.files_tree)):
            raise ValueError("Exact Nexus source, Files commit and Files tree are required")
        if self.profile != "ndk-arm64":
            raise ValueError("This release path accepts only the production desktop ARM64 profile")
        return {"nexus": self.nexus, "files": self.files, "filesTree": self.files_tree,
                "profile": self.profile}


def artifact(path):
    if path.resolve(strict=True) != path or not path.is_file() or path.is_symlink() or path.stat().st_size <= 0:
        raise ValueError("Missing or noncanonical release artifact")
    before = path.stat()
    digest = admission.sha(path)
    after = path.stat()
    if (before.st_size, before.st_mtime_ns, before.st_ino) != (after.st_size, after.st_mtime_ns, after.st_ino):
        raise ValueError("Release artifact changed while hashing")
    return {"sha256":digest,"bytes":after.st_size}


def matches(receipt, stage, basis, observer):
    if (not isinstance(receipt, dict) or receipt.get("schema") != SCHEMA or
        receipt.get("stage") != stage or receipt.get("status") != "complete" or
        receipt.get("input") != basis or not isinstance(receipt.get("outputs"), dict)):
        return False
    try:
        # Trust neither marker existence nor mtime. The same content and
        # production checks must pass before any completed stage can be skipped.
        return observer() == receipt["outputs"]
    except (ValueError, OSError, KeyError, zipfile.BadZipFile):
        return False


@contextlib.contextmanager
def stage(log, name, basis):
    row = {"schema": SCHEMA, "stage": name, "status": "running", "input": basis}
    attempt = log.parent/"attempts"/(log.stem+"-"+uuid.uuid4().hex+".json")
    native.atomic(attempt, row)
    start = time.monotonic()
    try:
        outputs = {}
        yield outputs
    except BaseException:
        row["status"] = "failed"
        raise
    else:
        row.update(status="complete", outputs=outputs)
    finally:
        row["elapsedSeconds"] = round(time.monotonic() - start, 3)
        native.atomic(attempt, row)
        # Never destroy the previous complete witness on an interrupted retry.
        if row["status"]=="complete":
            native.atomic(log, row)


def verify_source(repo, identity):
    basis = identity.wire()
    if admission.git(repo, "rev-parse", "HEAD").decode("ascii") != identity.nexus:
        raise ValueError("Nexus checkout does not match the authorized source revision")
    if admission.git(repo, "status", "--porcelain", "--untracked-files=normal"):
        raise ValueError("Nexus checkout is not clean; do not overwrite existing work")
    bound = admission.pin(repo)
    if bound != identity.files or admission.FILES_TREE != identity.files_tree:
        raise ValueError("Files gitlink / reviewed admission pair differs")
    admission.source_lock(repo, bound)
    return basis


def production_inputs(root, gradle, sources):
    # All modeled production inputs are read back, including private reused
    # assets. No model or toolchain installation, donor overwrite or download.
    named = {k: artifact(v.resolve(strict=True)) for k, v in sorted(sources.items())}
    for name, (title, pin) in verifier.NEXUS_GRAPHS.items():
        admission.require(named.get(name, {}).get("sha256") == pin,
                          f"Source {title} graph differs from the approved Nexus operators; "
                          "restore the exact pinned bytes in the isolated checkout")
    return native.digest_mapping({"modelInputs": named,
        "gradle": artifact(gradle), "gradleLib": native.content_id(gradle.parent.parent / "lib"),
        "tasks": list(GRADLE_TASKS),
        "localProperties": admission.sha(root/"local.properties") if (root/"local.properties").is_file() else None})


def capture_unsigned(path, sdk, sources, build_tools, head):
    before = artifact(path)
    digests = verifier.verify_apk(path, sources, sdk)
    identity = compiled_identity(path, build_tools, head)
    if artifact(path) != before:
        raise ValueError("Unsigned APK changed during production verification")
    return {"unsigned": before, "componentSha256": digests, "compiledIdentity":identity}


def compiled_identity(path, build_tools, head, installed_version=None):
    if installed_version is not None and (type(installed_version) is not int or installed_version < 1):
        raise ValueError("Observed installed Nexus version code required")
    def cli(*args):
        return subprocess.check_output([str(x) for x in args], text=True, timeout=180)
    badge = cli(build_tools/"aapt.exe", "dump", "badging", path)
    hit = re.search(r"^package: name='com[.]asterion[.]nexus' versionCode='([0-9]+)' versionName='([^'\r\n]+)'(?:[ \t]|$)",badge,re.M)
    if hit is None or int(hit[1]) < 1:
        raise ValueError("APK is not the production Nexus package")
    if installed_version is not None and int(hit[1]) <= installed_version:
        raise ValueError("APK is not a newer in-place production Nexus update")
    resources = cli(build_tools/"aapt2.exe", "dump", "resources", path).splitlines()
    markers = [i for i,line in enumerate(resources) if re.match(
        r"^\s*resource 0x[a-fA-F0-9]+ (?:com[.]asterion[.]nexus:)?string/nexus_source_revision(?:\s|$)", line)]
    if len(markers) != 1:
        raise ValueError("Missing or ambiguous compiled Nexus source revision")
    values = []
    for line in resources[markers[0]+1:]:
        item = line.strip()
        if item.startswith(("resource ", "type ", "Package ")): break
        if item: values.append(item)
    if values != ['() "'+head+'"']:
        raise ValueError("APK compiled Nexus source revision differs")
    return {"package":PACKAGE,"versionCode":int(hit[1]),"versionName":hit[2]}


def same_payload(unsigned, signed):
    # v2/v3 use an APK Signing Block, not ZIP entries. Permit conventional
    # v1 signature entries only; all executable, manifest, native and other
    # asset bytes must still be identical to the already verified unsigned APK.
    v1 = re.compile(r"META-INF/(?:MANIFEST[.]MF|[A-Za-z0-9_-]+[.](?:SF|RSA|DSA|EC))")
    with zipfile.ZipFile(unsigned) as left, zipfile.ZipFile(signed) as right:
        names = [set(x.namelist()) for x in (left,right)]
        if len(names[0])!=len(left.infolist()) or len(names[1])!=len(right.infolist()):
            return False
        normal = lambda entries: {n for n in entries if not n.endswith("/") and v1.fullmatch(n) is None}
        names = [normal(n) for n in names]
        return names[0]==names[1] and all(left.getinfo(n).file_size == right.getinfo(n).file_size
            and verifier.entry_hash(left,n)==verifier.entry_hash(right,n) for n in names[0])


def verify_signed(unsigned, signed, build_tools, source, cert, installed_version):
    if not admission.HEX.fullmatch(cert) or type(installed_version) is not int or installed_version < 1:
        raise ValueError("Exact observed installed owner certificate required")
    retained = Path(os.environ["LOCALAPPDATA"])/"AsterionNexus/signing/nexus-signing-cert.sha256"
    # No key or password is opened. Existing retained public proof and
    # separately observed installed signer must match; never create a signer.
    if retained.read_text(encoding="ascii").strip().lower() != cert:
        raise ValueError("Observed installed signer differs from the retained Nexus identity")
    signed_proof = artifact(signed)
    output = subprocess.check_output([str(build_tools/"apksigner.bat"), "verify", "--verbose",
                                      "--print-certs", str(signed)], text=True, timeout=240)
    certs = re.findall(r"^Signer #[0-9]+ certificate SHA-256 digest:\s*([0-9a-fA-F:]+)\s*$",output,re.M)
    schemes = ("Verified using v2 scheme (APK Signature Scheme v2): true",
               "Verified using v3 scheme (APK Signature Scheme v3): true")
    if [x.lower().replace(":","") for x in certs] != [cert] or not any(x in output for x in schemes):
        raise ValueError("Signed APK did not verify with the one retained production signer")
    update = compiled_identity(unsigned, build_tools, source, installed_version)
    if (compiled_identity(signed, build_tools, source, installed_version) != update
        or not same_payload(unsigned,signed) or artifact(signed)!=signed_proof):
        raise ValueError("Signed APK payload or identity is not equal to the verified unsigned package")
    return {**signed_proof, **update, "certificateSha256":cert, "installed":False}


def transfer_evidence(native_status, transfer_id, signed):
    if (not re.fullmatch(r"[a-f0-9]{32}",transfer_id) or not isinstance(native_status,dict)
        or native_status.get("id") != transfer_id or native_status.get("state") != "completed"):
        raise ValueError("Existing native transfer has no matching completed result; do not replay it")
    payload = native_status.get("result")
    if not isinstance(payload,dict) or payload.get("verified") is not True:
        raise ValueError("Existing transfer lacks the authenticated phone-side verification")
    location, uri = payload.get("location"), payload.get("android_uri")
    if (payload.get("sha256") != signed["sha256"] or type(payload.get("size")) is not int
        or payload["size"] != signed["bytes"] or not isinstance(uri,str) or not uri.startswith("content://")
        or not isinstance(location,str) or not location.startswith("Downloads/Asterion Control/")):
        raise ValueError("Transfer receipt does not identify this exact signed APK")
    return {"id":transfer_id,"sha256":signed["sha256"],"bytes":signed["bytes"],
            "phoneVerified":True,"installed":False}


def read_transfer(transfer_id):
    # Only observe the already submitted, exact native transfer on the
    # established local Control executable. An ambiguous start requires
    # inspection of the original job, never this tool starting another.
    controller = Path("D:/AsterionControlRelease")
    if not (controller/"asterion_remote/native_transfer.py").is_file():
        raise ValueError("Existing Asterion Control worker source unavailable")
    sys.path.insert(0,str(controller))
    from asterion_remote.native_transfer import transfer_status
    return transfer_status(transfer_id)


def no_ambient_prepared_runtime():
    for key in ("ASTERION_PREPARED_RUNTIME_DIR","ASTERION_PREPARED_RUNTIME_PROFILE",
                "ASTERION_PREPARED_RUNTIME_AAR_SHA256","ASTERION_PREPARED_RUNTIME_RECEIPT_SHA256"):
        if os.environ.get(key):
            raise ValueError("Clear unused explicit prepared runtime input before this isolated release")


def main(argv=None):
    cli = argparse.ArgumentParser(description=__doc__)
    for k in ("head","files","files-tree","work","gradle","build-tools"):
        cli.add_argument("--"+k, required=True, type=Path if k in ("work","gradle","build-tools") else str)
    cli.add_argument("--signed-apk",type=Path)
    cli.add_argument("--signer-sha256")
    cli.add_argument("--installed-version",type=int)
    cli.add_argument("--transfer-id")
    args = cli.parse_args(argv)
    if os.name!="nt" or not all(p.is_absolute() for p in (args.work,args.gradle,args.build_tools)):
        raise ValueError("Use absolute paths on the authorized local Windows release host")
    if args.signed_apk and (not args.signed_apk.is_absolute() or not args.signer_sha256 or not args.installed_version):
        raise ValueError("Existing signed APK needs its exact observed installed signer and version")
    if args.transfer_id and (not args.signed_apk or not re.fullmatch(r"[a-f0-9]{32}",args.transfer_id)):
        raise ValueError("Exact existing transfer ID and exact signed APK required together")
    no_ambient_prepared_runtime()
    ident = ReleaseIdentity(args.head,args.files,args.files_tree,"ndk-arm64")
    basis = ident.wire()
    work, gradle, build_tools = args.work.resolve(), args.gradle.resolve(),args.build_tools.resolve()
    if work.is_relative_to(ROOT) or ROOT.is_relative_to(work) or not gradle.is_file() or gradle.name.lower()!="gradle.bat":
        raise ValueError("Use independent release state and the installed Gradle distribution")
    expected = os.environ.get("ASTERION_ANDROID_HOST")
    if expected not in (None,"",ident.profile):
        raise ValueError("This exact owner release uses ndk-arm64")
    os.environ["ASTERION_ANDROID_HOST"] = ident.profile
    # Stable per owner host; independent of output/work choice and distinct
    # from the native lock acquired inside native.main.
    host_lock = Path(os.environ["LOCALAPPDATA"])/"Asterion/NexusRelease/owner-release.lock"
    ledger = work / ("release-"+native.digest_mapping(basis))
    with native.exclusive(host_lock):
        with stage(ledger/"source.json","source-preflight",basis) as outputs:
            verify_source(ROOT,ident)
            sources=verifier.source_assets()
            package_inputs=production_inputs(ROOT,gradle,sources)
            outputs["packageInputs"]=package_inputs
        sdk = ledger/"native"
        with stage(ledger/"native.json","native-admission",basis) as outputs:
            native.main(ROOT,sdk)  # Existing native fingerprint, lock, reuse and full admission.
            handoff = admission.verify_record(ROOT,sdk,ident.profile)
            outputs.update(handoff)
        package_basis={"source":basis, "nativeAarSha256":handoff["aarSha256"],
                       "nativeReceiptSha256":handoff["receiptSha256"], "packageInputs":package_inputs}
        unsigned = ROOT/"app/build/outputs/apk/release/app-release-unsigned.apk"
        check = lambda: capture_unsigned(unsigned,sdk,sources,build_tools,ident.nexus)
        saved = ledger/"unsigned.json"
        record = admission.read_meta(saved) if saved.is_file() else None
        if matches(record,"unsigned-apk",package_basis,check):
            print("NEXUS_VERIFIED_UNSIGNED_REUSED",flush=True)
            package = record["outputs"]
        else:
            with stage(saved,"unsigned-apk",package_basis) as package:
                env = dict(os.environ,GITHUB_SHA=ident.nexus,ASTERION_PREPARED_RUNTIME_DIR=str(sdk),
                           ASTERION_PREPARED_RUNTIME_PROFILE=ident.profile,
                           ASTERION_PREPARED_RUNTIME_AAR_SHA256=handoff["aarSha256"],
                           ASTERION_PREPARED_RUNTIME_RECEIPT_SHA256=handoff["receiptSha256"])
                subprocess.run([str(gradle),"--offline","--no-daemon","--max-workers=2",*GRADLE_TASKS],
                               cwd=ROOT,env=env,check=True)
                verify_source(ROOT,ident)
                if production_inputs(ROOT,gradle,sources)!=package_inputs:
                    raise ValueError("Application input assets or Gradle changed during the release build")
                package.update(check())
        if args.signed_apk:
            signed = args.signed_apk.resolve(strict=True)
            signer_basis = {"packageInputs": package_basis,"unsigned":package["unsigned"],
                            "expectedCert":args.signer_sha256,"observedInstalledVersion":args.installed_version}
            # Always reverify with apksigner and compare the actual payload;
            # never infer signer or installed version from any journal.
            with stage(ledger/"signed.json","signed-apk",signer_basis) as proof:
                proof.update(verify_signed(unsigned,signed,build_tools,ident.nexus,
                                           args.signer_sha256,args.installed_version))
                if artifact(unsigned) != package["unsigned"]:
                    raise ValueError("Unsigned artifact changed after package verification")
            if args.transfer_id:
                with stage(ledger/"transfer.json","verified-device-transfer",
                           {"signed":proof,"existingTransferId":args.transfer_id}) as outputs:
                    expected={"sha256":proof["sha256"],"bytes":proof["bytes"]}
                    if artifact(signed)!=expected:
                        raise ValueError("Signed APK changed before transfer verification")
                    outputs.update(transfer_evidence(read_transfer(args.transfer_id),args.transfer_id,proof))
                    if artifact(signed)!=expected:
                        raise ValueError("Signed APK changed during transfer verification")
        print("NEXUS_RELEASE_CHECKPOINT="+str(ledger),flush=True)


if __name__=="__main__":
    try:
        main()
    except (ValueError, RuntimeError, OSError, KeyError, zipfile.BadZipFile, subprocess.CalledProcessError) as error:
        sys.exit("Nexus release stopped: "+str(error))
