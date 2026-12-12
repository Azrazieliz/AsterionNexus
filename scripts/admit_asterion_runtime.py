#!/usr/bin/env python3
"""Verify a private owner-host AAR handoff; no compiler or vendor SDK bypass.

The generating host must run the pinned upstream build with its explicit
local QAIRT license acknowledgement. This script validates the resulting
artifact identity, not an independent evaluator signature or competence.
"""
import hashlib
import io
import json
import os
from pathlib import Path
import re
import shutil
import stat
import subprocess
import sys
import tempfile
import zipfile

FILES = ("asterion-runtime.aar", "native-build-receipt.json",
         "asterion-runtime.aar.sha256", "nexus-runtime-source.json")
HEX = re.compile(r"[0-9a-f]{64}")
QNN = {"libQnnHtp.so", "libQnnHtpPrepare.so", "libQnnSystem.so",
       "libQnnHtpV81Stub.so", "libQnnHtpV81CalculatorStub.so"}
DSP = {"libQnnHtpV81Skel.so", "libQnnHtpV81.so", "libQnnSystem.so"}
RUNTIME = {"libasterion_store.so", "libasterion_accel.so"}
QAIRT_SHA = "e821833cff67b0c55a413c920658cf9132a92e06309b6c26900149fd1a8809da"
MAX_META = 1024 * 1024
# Owner-selected final Files source, not a branch tip, build or acceptance result.
FILES_COMMIT = "5d55f9d6ea209f86c79f02e1fb850a63b0b9e57f"
FILES_TREE = "2f927d18352254cc930af9dec2729ab6fcb3e7e1"
LOCK_SHA = "280b0bb21feed6441b97d1e7eccf16bc96c9e47ca6127313ec7539fa78ac73b7"
MANIFEST_SHA = "fe23393a1eac639d85c70881be1647dc3adb15c16ad653cbbd9af3cee5c16a86"
RECEIPT_ASSET = "assets/asterion/native-build-receipt.json"
CHECKPOINT = {"commit": FILES_COMMIT, "gitTree": FILES_TREE,
              "scope": "exact working tree checked before build and before AAR assembly"}
BRIDGE_CLASSES = {"DocumentPackage", "NativePackage", "PackageView", "NexusCorpusClient",
                  "NexusLibraryOriginal", "NexusLibraryPort", "NexusResearch", "NexusAcquisition",
                  "NexusAssetProvider", "NexusAssetJobService", "CollectionJobService",
                  "InitialAcquisition"}

def require(condition, reason):
    if not condition:
        raise ValueError(reason)

def sha_stream(stream):
    h = hashlib.sha256()
    for block in iter(lambda: stream.read(1024 * 1024), b""):
        h.update(block)
    return h.hexdigest()

def sha(path):
    with path.open("rb") as stream:
        return sha_stream(stream)

def unique_fields(pairs):
    result = {}
    for key, value in pairs:
        require(key not in result, "Duplicate handoff metadata key")
        result[key] = value
    return result

def parse_meta(data):
    value = json.loads(data, object_pairs_hook=unique_fields)
    require(type(value) is dict, "Expected a runtime metadata object")
    return value

def read_meta(path):
    require(path.is_file() and path.stat().st_size <= MAX_META, "Missing or oversized handoff metadata: " + path.name)
    return parse_meta(path.read_bytes())

def git(repo, *args):
    return subprocess.check_output(["git", "-C", str(repo), *args], stderr=subprocess.STDOUT).strip()

def pin(repo):
    value = git(repo, "rev-parse", "HEAD:vendor/asterion-format").decode("ascii")
    require(value == FILES_COMMIT and git(repo, "ls-tree", "HEAD", "--", "vendor/asterion-format") ==
            ("160000 commit " + value + "\tvendor/asterion-format").encode("ascii"),
            "Nexus must commit the exact final Files gitlink")
    require(git(repo, "ls-files", "--stage", "--", "vendor/asterion-format") ==
            ("160000 " + value + " 0\tvendor/asterion-format").encode("ascii"),
            "Staged Files gitlink differs from the committed source; preserve local work")
    require(os.environ.get("ASTERION_EXPECTED_SOURCE_REVISION") in (None, "", value),
            "Explicit Files revision differs from Nexus")
    return value

def source_lock(repo, revision, initialize=False):
    native = repo / "vendor/asterion-format"
    # Never reset or overwrite an existing developer checkout.
    exists = (native / ".git").exists()
    if exists:
        require(not git(native, "status", "--porcelain", "--untracked-files=normal"), "Native dependency has local changes")
    if not exists or git(native, "rev-parse", "HEAD").decode("ascii") != revision:
        require(initialize, "Native build source differs from the exact pinned revision")
        subprocess.run(["git", "-C", str(repo), "-c", "core.autocrlf=false", "submodule", "update", "--init", "--checkout",
                        "vendor/asterion-format"], check=True)
    require((native / ".git").exists() and not git(native, "rev-parse", "--show-prefix")
            and git(native, "rev-parse", "HEAD").decode("ascii") == revision == FILES_COMMIT
            and git(native, "rev-parse", "HEAD^{tree}").decode("ascii") == FILES_TREE,
            "Native dependency checkout differs from the exact final commit and tree")
    require(not git(native, "status", "--porcelain", "--untracked-files=normal"), "Native dependency is not clean")
    # The receipt binds repository bytes, not Windows checkout line endings.
    raw_lock = subprocess.check_output(["git", "-C", str(native), "cat-file", "blob",
                                        revision + ":native/Cargo.lock"])
    require(hashlib.sha256(raw_lock).hexdigest() == LOCK_SHA, "Unexpected final Files Cargo lock")
    return LOCK_SHA

def platform(repo):
    root = os.environ.get("ANDROID_HOME") or os.environ.get("ANDROID_SDK_ROOT")
    if not root:
        props = repo / "local.properties"
        if props.is_file():
            for line in props.read_text(encoding="utf-8").splitlines():
                if line.startswith("sdk.dir="):
                    # Standard Java properties escaping on Windows.
                    root = line[8:].replace("\\:", ":").replace("\\\\", "\\")
                    break
    require(root, "Set ANDROID_HOME to the actual local Android SDK")
    jar = Path(root) / "platforms/android-36/android.jar"
    require(jar.is_file(), "Local Android API 36 platform missing")
    return sha(jar)

def member_bytes(z, name, maximum=MAX_META):
    info = z.getinfo(name)
    require(0 < info.file_size <= maximum, "Missing or oversized embedded member: " + name)
    return z.read(info)

def verify_bridge(z):
    manifest = member_bytes(z, "AndroidManifest.xml")
    require(hashlib.sha256(manifest).hexdigest() == MANIFEST_SHA, "AAR Android manifest differs from Files")
    with zipfile.ZipFile(io.BytesIO(member_bytes(z, "classes.jar", 32 << 20))) as classes:
        names = classes.namelist()
        require(len(set(names)) == len(names), "Duplicate native runtime class")
        for name in BRIDGE_CLASSES:
            path = "org/asterion/runtime/" + name + ".class"
            require(path in names and 8 < classes.getinfo(path).file_size <= 8 << 20,
                    "Missing or invalid Asterion Java bridge: " + name)
            with classes.open(path) as f:
                require(f.read(8) == bytes.fromhex("cafebabe00000034"), "Expected upstream Java 8 binding: " + name)

def verify_member(z, name, size, digest):
    require(type(size) is int and size > 0 and isinstance(digest, str) and HEX.fullmatch(digest),
            "Malformed native component receipt")
    info = z.getinfo(name)
    require(info.file_size == size, "Native component extent differs: " + name)
    with z.open(info) as f:
        require(sha_stream(f) == digest, "Native component SHA differs: " + name)

def verify_aar(directory, receipt, profile):
    aar = directory / FILES[0]
    expected_abis = {"arm64-v8a"} if profile == "phone" else {"arm64-v8a", "x86_64"}
    require(profile in ("phone", "ndk") and receipt.get("sourceCheckpoint") == CHECKPOINT,
            "Missing or different final Files source checkpoint")
    require(receipt.get("qualificationFixtures") is False,
            "Production Nexus requires an upstream fixture-free linked runtime")
    require(receipt.get("schema") == "asterion.phone-native-build/1" and receipt.get("profile") == profile
            and receipt.get("sdkLicenseLocalPackagingAcknowledged") is True
            and type(receipt.get("nativeApi")) is int and 26 <= receipt["nativeApi"] <= 37,
            "Unrecognized native build or missing local packaging acknowledgement")
    with zipfile.ZipFile(aar) as z:
        names = set()
        for row in z.infolist():
            require(row.filename not in names and not row.filename.startswith(("/", "\\"))
                    and "\\" not in row.filename and ".." not in row.filename.split("/")
                    and not stat.S_ISLNK(row.external_attr >> 16), "Unsafe or duplicate AAR member")
            names.add(row.filename)
        verify_bridge(z)
        embedded = member_bytes(z, RECEIPT_ASSET, 256 << 10)
        # D29 uses the exact receipt bytes, not equality after JSON coercion.
        require(hashlib.sha256(embedded).hexdigest() == sha(directory / FILES[1])
                and parse_meta(embedded) == receipt, "Embedded upstream receipt differs from local handoff")
        libraries = receipt.get("libraryReceipts")
        require(isinstance(libraries, list) and len(libraries) <= 64, "Invalid native ELF inventory")
        seen = set()
        for row in libraries:
            abi, name = row["abi"], row["name"]
            allowed = RUNTIME | (QNN | {"libc++_shared.so"} if abi == "arm64-v8a" else set())
            require(abi in expected_abis and name in allowed, "Unexpected native ABI or library")
            path = "jni/" + abi + "/" + name
            require(path not in seen, "Duplicate ELF receipt")
            with z.open(path) as f:
                header = f.read(20)
            machine = 183 if abi == "arm64-v8a" else 62
            require(header[:7] == b"\x7fELF\x02\x01\x01" and header[16:20] == bytes((3, 0, machine, 0)),
                    "Expected a linked shared ELF for " + abi + ": " + name)
            verify_member(z, path, row["bytes"], row["sha256"])
            seen.add(path)
        actual = {name for name in names if name.startswith("jni/") and name.endswith(".so")}
        required = {"jni/" + abi + "/" + lib for abi in expected_abis for lib in RUNTIME}
        required |= {"jni/arm64-v8a/" + lib for lib in QNN}
        require(actual == seen and required <= seen, "Incomplete native runtime or unexpected ABI")
        dsp_root = "assets/asterion/qairt/v81/"
        manifest = member_bytes(z, dsp_root + "manifest.json", 64 << 10)
        require(hashlib.sha256(manifest).hexdigest() == receipt.get("qairtDspManifestSha256"),
                "V81 manifest differs from its upstream receipt")
        dsp = parse_meta(manifest)
        require(dsp.get("schema") == "asterion.qairt-dsp-assets/1" and dsp.get("architecture") == "hexagon-v81"
                and dsp.get("sdk") == "2.50.40.260831", "Unexpected DSP manifest")
        if profile == "phone":
            require(dsp.get("archiveSha256") == QAIRT_SHA, "Phone QAIRT archive identity differs")
        found = set()
        for row in dsp.get("files", []):
            name = row["name"]
            require(name in DSP and name not in found, "Unexpected DSP asset")
            verify_member(z, dsp_root + name, row["bytes"], row["sha256"])
            found.add(name)
        require(found == DSP and {x for x in names if x.startswith(dsp_root) and not x.endswith("/")}
                == {dsp_root + n for n in DSP | {"manifest.json"}}, "Incomplete DSP asset population")
    return sha(aar)

def validate(repo, directory, profile, initialize=False):
    revision = pin(repo)
    lock = source_lock(repo, revision, initialize)
    jar = platform(repo)
    receipt = read_meta(directory / FILES[1])
    require(receipt.get("cargoLockSha256") == lock and receipt.get("androidJavaPlatformSha256") == jar,
            "Native Cargo lock or Android Java platform differs from the build")
    digest = verify_aar(directory, receipt, profile)
    checksum = (directory / FILES[2]).read_text(encoding="ascii").split()
    require(bool(checksum) and checksum[0] == digest, "AAR checksum differs")
    return {"schema": "nexus.native-runtime-handoff/1", "sourceRevision": revision,
            "sourceGitTree": FILES_TREE, "profile": profile,
            "cargoLockSha256": lock, "androidJavaPlatformSha256": jar,
            "aarSha256": digest, "receiptSha256": sha(directory / FILES[1]),
            "qualificationFixtures": receipt["qualificationFixtures"]}

def verify_record(repo, directory, profile, initialize=False):
    recorded = read_meta(directory / FILES[3])
    actual = validate(repo, directory, profile, initialize=initialize)
    require(recorded.get("qualificationFixtures") is False and recorded == actual,
            "Runtime handoff differs from the exact production build")
    return actual

def record(repo, directory, profile):
    require(profile in {"phone", "ndk"}, "Unknown native build profile")
    info = validate(repo, directory, profile)
    (directory / FILES[3]).write_text(json.dumps(info, sort_keys=True, indent=2) + "\n", encoding="utf-8")

def verify_prepared_record(repo, source, profile, initialize=False):
    require(profile in {"phone", "ndk"}, "Unknown prepared native build profile")
    if profile == "ndk":
        require(os.environ.get("ASTERION_ANDROID_HOST") == "ndk",
                "NDK reuse requires the explicit NDK packaging host")
        aar_pin = os.environ.get("ASTERION_PREPARED_RUNTIME_AAR_SHA256", "")
        receipt_pin = os.environ.get("ASTERION_PREPARED_RUNTIME_RECEIPT_SHA256", "")
        require(HEX.fullmatch(aar_pin) and HEX.fullmatch(receipt_pin),
                "NDK reuse requires independently retained exact AAR and receipt pins")
        require(sha(source / FILES[0]) == aar_pin and sha(source / FILES[1]) == receipt_pin,
                "Prepared NDK runtime does not match the retained artifact pins")
    actual = verify_record(repo, source, profile, initialize=initialize)
    if profile == "ndk":
        require(actual["aarSha256"] == aar_pin and actual["receiptSha256"] == receipt_pin,
                "Validated NDK runtime differs from the independent pins")
    return actual

def admit(repo, source, output):
    require(source.resolve() != output.resolve(), "Private input and generated Gradle output must differ")
    require(os.environ.get("ASTERION_QAIRT_LOCAL_LICENSE_ACK") == "1",
            "Local QAIRT packaging acknowledgement required on the packaging host")
    profile = os.environ.get("ASTERION_PREPARED_RUNTIME_PROFILE", "phone") or "phone"
    actual = verify_prepared_record(repo, source, profile, initialize=True)
    output.mkdir(parents=True, exist_ok=True)
    with tempfile.TemporaryDirectory(prefix="native-admission-", dir=output) as temp:
        staged = Path(temp)
        for name in FILES:
            shutil.copyfile(source / name, staged / name)
        # Recheck copied bytes before committing generated Gradle inputs.
        require(verify_prepared_record(repo, staged, profile) == actual,
                "Native handoff changed during copy")
        for name in FILES:
            os.replace(staged / name, output / name)
    print("NEXUS_NATIVE_RUNTIME_ADMITTED=" + json.dumps(actual, sort_keys=True), flush=True)

if __name__ == "__main__":
    try:
        if len(sys.argv) == 3 and sys.argv[1] in ("check-source", "prepare-source"):
            repo = Path(sys.argv[2]).resolve()
            preparing = sys.argv[1] == "prepare-source"
            if preparing:
                require(os.environ.get("ASTERION_PHONE_QUALIFICATION_FIXTURES", "0") == "0",
                        "Fixture builds cannot be packaged through Nexus")
            source_lock(repo, pin(repo), initialize=preparing)
            sys.exit(0)
        mode, root, source, arg = sys.argv[1:]
        repo, directory = Path(root).resolve(), Path(source).resolve()
        if mode == "record":
            record(repo, directory, arg)
        elif mode == "verify":
            verify_record(repo, directory, arg)
        elif mode == "admit":
            admit(repo, directory, Path(arg).resolve())
        else:
            raise ValueError("Unknown runtime handoff operation")
    except (ValueError, OSError, KeyError, zipfile.BadZipFile, subprocess.CalledProcessError) as error:
        raise SystemExit("Native runtime handoff rejected: " + str(error))
