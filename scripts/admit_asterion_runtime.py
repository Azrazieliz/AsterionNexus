#!/usr/bin/env python3
"""Verify a private owner-host AAR handoff; no compiler or vendor SDK bypass.

The generating host must run the pinned upstream build with its explicit
local QAIRT license acknowledgement. This script validates the resulting
artifact identity, not an independent evaluator signature or competence.
"""
import hashlib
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
REV = re.compile(r"[0-9a-f]{40}")
QNN = {"libQnnHtp.so", "libQnnHtpPrepare.so", "libQnnSystem.so",
       "libQnnHtpV81Stub.so", "libQnnHtpV81CalculatorStub.so"}
DSP = {"libQnnHtpV81Skel.so", "libQnnHtpV81.so", "libQnnSystem.so"}
RUNTIME = {"libasterion_store.so", "libasterion_accel.so"}
QAIRT_SHA = "e821833cff67b0c55a413c920658cf9132a92e06309b6c26900149fd1a8809da"
MAX_META = 1024 * 1024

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

def read_meta(path):
    require(path.is_file() and path.stat().st_size <= MAX_META, "Missing or oversized handoff metadata: " + path.name)
    return json.loads(path.read_bytes())

def git(repo, *args):
    return subprocess.check_output(["git", "-C", str(repo), *args], stderr=subprocess.STDOUT).strip()

def pin(repo):
    value = git(repo, "rev-parse", "HEAD:vendor/asterion-format").decode("ascii")
    require(REV.fullmatch(value), "Expected exact native gitlink")
    return value

def source_lock(repo, revision, initialize=False):
    native = repo / "vendor/asterion-format"
    # Never reset or overwrite an existing developer checkout.
    exists = (native / ".git").exists()
    if exists:
        require(not git(native, "status", "--porcelain", "--untracked-files=normal"), "Native dependency has local changes")
    if not exists or git(native, "rev-parse", "HEAD").decode("ascii") != revision:
        require(initialize, "Native build source differs from the exact pinned revision")
        subprocess.run(["git", "-C", str(repo), "submodule", "update", "--init", "--checkout",
                        "vendor/asterion-format"], check=True)
    require(git(native, "rev-parse", "HEAD").decode("ascii") == revision, "Native dependency checkout differs from gitlink")
    require(not git(native, "status", "--porcelain", "--untracked-files=normal"), "Native dependency is not clean")
    # The receipt binds repository bytes, not Windows checkout line endings.
    raw_lock = subprocess.check_output(["git", "-C", str(native), "cat-file", "blob",
                                        revision + ":native/Cargo.lock"])
    return hashlib.sha256(raw_lock).hexdigest()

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

def member_json(z, name):
    info = z.getinfo(name)
    require(info.file_size <= MAX_META, "Oversized embedded receipt")
    return json.loads(z.read(info))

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
        require(z.getinfo("classes.jar").file_size > 0 and z.getinfo("AndroidManifest.xml").file_size > 0,
                "AAR classes or manifest absent")
        require(member_json(z, "assets/asterion/native-build-receipt.json") == receipt,
                "Embedded upstream receipt differs from local handoff")
        libraries = receipt.get("libraryReceipts")
        require(isinstance(libraries, list) and len(libraries) <= 64, "Invalid native ELF inventory")
        seen = set()
        for row in libraries:
            abi, name = row["abi"], row["name"]
            require(abi in expected_abis and re.fullmatch(r"lib[A-Za-z0-9_.+-]+\.so", name),
                    "Unexpected native ABI or library")
            path = "jni/" + abi + "/" + name
            require(path not in seen, "Duplicate ELF receipt")
            verify_member(z, path, row["bytes"], row["sha256"])
            seen.add(path)
        actual = {name for name in names if name.startswith("jni/") and name.endswith(".so")}
        required = {"jni/" + abi + "/" + lib for abi in expected_abis for lib in RUNTIME}
        required |= {"jni/arm64-v8a/" + lib for lib in QNN}
        require(actual == seen and required <= seen, "Incomplete native runtime or unexpected ABI")
        dsp_root = "assets/asterion/qairt/v81/"
        dsp = member_json(z, dsp_root + "manifest.json")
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
            "profile": profile, "cargoLockSha256": lock, "androidJavaPlatformSha256": jar,
            "aarSha256": digest, "receiptSha256": sha(directory / FILES[1]),
            "qualificationFixtures": os.environ.get("ASTERION_PHONE_QUALIFICATION_FIXTURES", "0") == "1"}

def record(repo, directory, profile):
    require(profile in {"phone", "ndk"}, "Unknown native build profile")
    info = validate(repo, directory, profile)
    (directory / FILES[3]).write_text(json.dumps(info, sort_keys=True, indent=2) + "\n", encoding="utf-8")

def admit(repo, source, output):
    require(source.resolve() != output.resolve(), "Private input and generated Gradle output must differ")
    require(os.environ.get("ASTERION_QAIRT_LOCAL_LICENSE_ACK") == "1",
            "Local QAIRT packaging acknowledgement required on the packaging host")
    recorded = read_meta(source / FILES[3])
    actual = validate(repo, source, "phone", initialize=True)
    require(not recorded.get("qualificationFixtures") and recorded == actual,
            "Runtime handoff differs from the exact production phone build")
    output.mkdir(parents=True, exist_ok=True)
    with tempfile.TemporaryDirectory(prefix="native-admission-", dir=output) as temp:
        staged = Path(temp)
        for name in FILES:
            shutil.copyfile(source / name, staged / name)
        # Recheck copied bytes before committing generated Gradle inputs.
        require(validate(repo, staged, "phone") == actual and read_meta(staged / FILES[3]) == recorded,
                "Native handoff changed during copy")
        for name in FILES:
            os.replace(staged / name, output / name)
    print("NEXUS_NATIVE_RUNTIME_ADMITTED=" + json.dumps(actual, sort_keys=True), flush=True)

if __name__ == "__main__":
    try:
        mode, root, source, arg = sys.argv[1:]
        repo, directory = Path(root).resolve(), Path(source).resolve()
        if mode == "record":
            record(repo, directory, arg)
        elif mode == "admit":
            admit(repo, directory, Path(arg).resolve())
        else:
            raise ValueError("Unknown runtime handoff operation")
    except (ValueError, OSError, KeyError, zipfile.BadZipFile, subprocess.CalledProcessError) as error:
        raise SystemExit("Native runtime handoff rejected: " + str(error))
