#!/usr/bin/env python3
"""Verify an exact private Nexus update without signing, transferring or installing it."""
import argparse
import json
import os
from pathlib import Path
import re
import subprocess
import zipfile

import admit_asterion_runtime as runtime
from verify_nexus_apk_models import entry_hash, file_hash


PACKAGE = "com.asterion.nexus"
SOURCE = re.compile(r"[0-9a-f]{40}")
CERT = re.compile(r"[0-9a-f]{64}")
PACKAGE_LINE = re.compile(
    r"package: name='([^']+)' versionCode='([0-9]+)' versionName='([^']+)'(?:\s.*)?"
)
REVISION_ROW = re.compile(
    r"\s*resource 0x[0-9a-fA-F]+ (?:com[.]asterion[.]nexus:)?string/nexus_source_revision(?:\s.*)?"
)
SIGNER_LINE = re.compile(r"Signer #([0-9]+) certificate SHA-256 digest: ([0-9a-fA-F:]+)")


def certificate(value):
    normalized = value.replace(":", "").lower()
    runtime.require(bool(CERT.fullmatch(normalized)), "An exact signer certificate SHA-256 is required")
    return normalized


def inspect_identity(badging, resources, signatures, nexus, version, name, installed, expected_cert):
    packages = [line for line in badging.splitlines() if line.startswith("package:")]
    match = PACKAGE_LINE.fullmatch(packages[0]) if len(packages) == 1 else None
    runtime.require(match is not None, "Missing or ambiguous compiled package identity")
    package, code, label = match.groups()
    runtime.require(package == PACKAGE and int(code) == version and label == name and version > installed,
                    "APK is not the exact newer Nexus version authorized for this installation")
    runtime.require(not re.search(r"\s(?:split|splitName)=", packages[0])
                    and not any(line.strip().startswith(("split:", "uses-split:")) for line in badging.splitlines()),
                    "The update must be a standalone APK, not a split")
    rows = resources.splitlines()
    locations = [i for i, line in enumerate(rows) if REVISION_ROW.fullmatch(line)]
    runtime.require(len(locations) == 1, "Missing or ambiguous compiled Nexus source revision")
    values = []
    for line in rows[locations[0]+1:]:
        if line.lstrip().startswith(("resource ", "type ", "Package ")):
            break
        if line.strip():
            values.append(line.strip())
    runtime.require(values == [f'() "{nexus}"'], "Compiled Nexus source revision does not match the candidate")
    lines = signatures.splitlines()
    signer_rows = [line for line in lines if re.match(r"Signer #[0-9]+ certificate SHA-256 digest:", line)]
    signer = SIGNER_LINE.fullmatch(signer_rows[0]) if len(signer_rows) == 1 else None
    runtime.require(signer and signer[1] == "1" and certificate(signer[2]) == expected_cert,
                    "APK signer does not match the single retained installed signer")
    runtime.require(any(line in lines for line in (
        "Verified using v2 scheme (APK Signature Scheme v2): true",
        "Verified using v3 scheme (APK Signature Scheme v3): true",
    )), "APK lacks a verified v2 or v3 signature")


def zip_payload(apk):
    all_names = [info.filename for info in apk.infolist()]
    runtime.require(len(all_names) == len(set(all_names)), "Duplicate entry in APK ZIP")
    return {info.filename: info for info in apk.infolist() if not info.is_dir()}


def compare_signed_payload(unsigned, signed, runtime_receipt):
    # APK signing/alignment may add the signing block and one v1 signer.
    # Neither may rewrite Dex, resources, native files, or any build asset.
    with zipfile.ZipFile(unsigned) as before, zipfile.ZipFile(signed) as after:
        original, candidate = zip_payload(before), zip_payload(after)
        runtime.require({"AndroidManifest.xml", "classes.dex", "resources.arsc", runtime.RECEIPT_ASSET} <= original.keys()
                        and original.keys() <= candidate.keys(), "Signed APK is missing unsigned payload entries")
        runtime.require(entry_hash(before, runtime.RECEIPT_ASSET) == runtime_receipt,
                        "Unsigned APK does not contain the admitted native receipt")
        extra = set(candidate) - set(original)
        if extra:
            signature_files = extra - {"META-INF/MANIFEST.MF"}
            groups = [re.fullmatch(r"META-INF/([A-Z0-9_-]{1,8})[.](SF|RSA|DSA|EC)", item)
                      for item in signature_files]
            runtime.require("META-INF/MANIFEST.MF" in extra and len(groups) == 2 and all(groups)
                            and len({m[1] for m in groups}) == 1 and sum(m[2] == "SF" for m in groups) == 1,
                            "Signing added unexpected files to the APK")
        for item, info in original.items():
            runtime.require(info.file_size == candidate[item].file_size
                            and entry_hash(before, item) == entry_hash(after, item),
                            "Signing changed a verified unsigned APK entry: " + item)


def run_tool(build_tools, tool, *arguments):
    suffix = ".exe" if os.name == "nt" else ""
    if tool == "apksigner":
        # Use the SDK's Java entry point to keep owner paths out of cmd.exe.
        home = os.environ.get("JAVA_HOME")
        runtime.require(bool(home), "Set JAVA_HOME to the JDK used by the owner build")
        java = (Path(home) / "bin" / ("java" + suffix)).resolve(strict=True)
        jar = (build_tools / "lib" / "apksigner.jar").resolve(strict=True)
        command = [str(java), "-jar", str(jar)]
    else:
        command = [str((build_tools / (tool + suffix)).resolve(strict=True))]
    return subprocess.check_output(command + list(map(str, arguments)), timeout=240, encoding="utf-8",
                                   stderr=subprocess.DEVNULL)


def verify(args, tool=run_tool):
    nexus = args.nexus
    runtime.require(bool(SOURCE.fullmatch(nexus)) and bool(SOURCE.fullmatch(args.files))
                    and bool(SOURCE.fullmatch(args.files_tree)), "Exact Nexus and Files commit/tree pins required")
    runtime.require(0 < args.installed_version < args.version <= 2_100_000_000 and args.version_name,
                    "A strictly newer authorized version and the observed installed version are required")
    installed_cert = certificate(args.installed_cert)
    runtime.require(certificate(args.retained_cert) == installed_cert,
                    "Windows retained signer does not match the installed Nexus signer")
    unsigned, signed = args.unsigned.resolve(strict=True), args.signed.resolve(strict=True)
    runtime.require(not unsigned.samefile(signed), "Signed and verified unsigned inputs must be distinct")
    receipt = runtime.read_meta(args.unsigned_receipt)
    handoff = receipt["native_runtime_handoff"]
    runtime.require(receipt.get("commit") == nexus
                    and receipt.get("signing") == "unsigned_private_owner_signing_required"
                    and handoff.get("sourceRevision") == args.files and handoff.get("sourceGitTree") == args.files_tree
                    and handoff.get("qualificationFixtures") is False
                    and all(isinstance(handoff.get(key), str) and CERT.fullmatch(handoff[key])
                            for key in ("aarSha256", "receiptSha256"))
                    and receipt["component_sha256"].get(runtime.RECEIPT_ASSET) == handoff["receiptSha256"],
                    "Unsigned release receipt is not for the exact authorized production pair")
    unsigned_digest, signed_digest = file_hash(unsigned), file_hash(signed)
    size = signed.stat().st_size
    runtime.require(receipt.get("sha256") == unsigned_digest and receipt.get("bytes") == unsigned.stat().st_size,
                    "Unsigned APK does not match its verified release receipt")
    inspect_identity(tool(args.build_tools, "aapt", "dump", "badging", signed),
                     tool(args.build_tools, "aapt2", "dump", "resources", signed),
                     tool(args.build_tools, "apksigner", "verify", "--verbose", "--print-certs", signed),
                     nexus, args.version, args.version_name, args.installed_version, installed_cert)
    compare_signed_payload(unsigned, signed, handoff["receiptSha256"])
    runtime.require(unsigned_digest == file_hash(unsigned)
                    and signed_digest == file_hash(signed) and signed.stat().st_size == size,
                    "APK changed during verification")
    return {
        "status": "SIGNED_CANDIDATE_VERIFIED_NOT_TRANSFERRED",
        "package": PACKAGE, "versionCode": args.version, "versionName": args.version_name,
        "source": nexus, "files": args.files, "files_tree": args.files_tree,
        "sha256": signed_digest, "bytes": size, "cert_sha256": installed_cert,
        "native_aar_sha256": handoff["aarSha256"], "native_receipt_sha256": handoff["receiptSha256"],
        "installed": False, "phone_verified": False,
    }


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    for option in ("unsigned", "unsigned-receipt", "signed", "build-tools"):
        parser.add_argument("--" + option, type=Path, required=True)
    for option in ("nexus", "files", "files-tree", "version-name", "installed-cert", "retained-cert"):
        parser.add_argument("--" + option, required=True)
    for option in ("version", "installed-version"):
        parser.add_argument("--" + option, type=int, required=True)
    args = parser.parse_args()
    try:
        print(json.dumps(verify(args), sort_keys=True))
    except (ValueError, KeyError, TypeError, OSError, zipfile.BadZipFile, subprocess.SubprocessError) as error:
        raise SystemExit("Signed update rejected: " + str(error))


if __name__ == "__main__":
    main()
