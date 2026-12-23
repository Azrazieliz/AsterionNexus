"""Read-only preflight for an authorized, already installed owner build.

No install/uninstall, signer rotation, private file access, corpus transfer or
automatic upload. The operator must explicitly select an authorized device.
The result is a preflight receipt, NOT a completed physical acceptance claim.
"""
import argparse
import hashlib
import json
import re
import struct
import subprocess
import tempfile
import zipfile
from pathlib import Path
from datetime import datetime, timezone

# D29 bounds apply to this exact installed base APK, not to an arbitrary corpus.
BUILD_ASSET = "assets/asterion/native-build-receipt.json"
ARM64_LIBRARY = "lib/arm64-v8a/libasterion_store.so"
# Independent of package_qairt: omitting a producer-side dependency must not
# silently narrow the installed-APK acceptance requirement.
ARM64_REQUIRED = {"libasterion_store.so", "libasterion_accel.so", "libQnnHtp.so", "libQnnHtpPrepare.so",
                  "libQnnSystem.so", "libQnnHtpV81Stub.so", "libQnnHtpV81CalculatorStub.so"}
DSP_ROOT = "assets/asterion/qairt/v81/"
DSP_REQUIRED = {"libQnnHtpV81Skel.so", "libQnnHtpV81.so", "libQnnSystem.so"}
QAIRT_SHA256 = "e821833cff67b0c55a413c920658cf9132a92e06309b6c26900149fd1a8809da"
MAX_DSP_BYTES = 512 << 20
MAX_BUILD_RECEIPT_BYTES = 256 << 10
MAX_NATIVE_LIBRARY_BYTES = 256 << 20
MAX_D29_APK_BYTES = 2 << 30
MAX_ZIP_DIRECTORY_BYTES = 16 << 20
MAX_ZIP_ENTRIES = 20_000
BUILD_SCOPE = "exact working tree checked before build and before AAR assembly"

def _unique_json(pairs):
    value = {}
    for key, entry in pairs:
        if key in value:
            raise RuntimeError("Duplicate key in embedded native build receipt")
        value[key] = entry
    return value

def _exact_zip_entry(archive, name, maximum):
    entries = [info for info in archive.infolist() if info.filename == name]
    if len(entries) != 1 or not 1 <= entries[0].file_size <= maximum:
        raise RuntimeError("Embedded native build entry absent, ambiguous or too large: " + name)
    entry = entries[0]
    if entry.flag_bits & 1 or entry.compress_type not in (zipfile.ZIP_STORED, zipfile.ZIP_DEFLATED):
        raise RuntimeError("Unsupported compression for embedded native build entry: " + name)
    return entry

def _bounded_d29_directory(source, extent):
    # Android APKs use a single ZIP32 end-of-central-directory record.
    # Limit directory allocation before ZipFile parses the entry roster.
    tail_size = min(extent, 65535 + 22)
    source.seek(extent - tail_size)
    tail = source.read(tail_size)
    end = tail.rfind(b"PK\x05\x06")
    if end < 0 or len(tail) - end < 22:
        raise RuntimeError("D29 installed APK has no bounded ZIP directory")
    disk, start_disk, disk_count, count, size, offset, comment = struct.unpack_from("<4H2IH", tail, end + 4)
    if (disk or start_disk or disk_count != count or not 1 <= count <= MAX_ZIP_ENTRIES
            or not 1 <= size <= MAX_ZIP_DIRECTORY_BYTES or offset + size != extent - tail_size + end
            or end + 22 + comment != len(tail)):
        raise RuntimeError("D29 installed APK directory exceeds its supported single archive envelope")
    source.seek(0)

def _pinned_json(archive, name, maximum, expected_sha256):
    entry = _exact_zip_entry(archive, name, maximum)
    with archive.open(entry) as stream:
        raw = stream.read(entry.file_size + 1)
    if len(raw) != entry.file_size or hashlib.sha256(raw).hexdigest() != expected_sha256:
        raise RuntimeError("Installed runtime metadata differs from its independent pin: " + name)
    value = json.loads(raw, object_pairs_hook=_unique_json)
    if not isinstance(value, dict):
        raise RuntimeError("Invalid installed runtime metadata: " + name)
    return value

def _verify_member(archive, path, row, limit, arm64):
    entry = _exact_zip_entry(archive, path, limit)
    if (type(row.get("bytes")) is not int or row["bytes"] != entry.file_size
            or not isinstance(row.get("sha256"), str) or not re.fullmatch(r"[a-f0-9]{64}", row["sha256"])):
        raise RuntimeError("Embedded receipt does not identify the exact runtime member: " + path)
    digest = hashlib.sha256()
    remaining = entry.file_size
    with archive.open(entry) as stream:
        while remaining:
            chunk = stream.read(min(remaining, 1 << 20))
            if not chunk:
                raise RuntimeError("Incomplete installed runtime member: " + path)
            if arm64 and remaining == entry.file_size and (len(chunk) < 20
                    or chunk[:7] != b"\x7fELF\x02\x01\x01" or chunk[16:20] != b"\x03\0\xb7\0"):
                raise RuntimeError("Visible runtime member is not an ARM64 shared ELF: " + path)
            remaining -= len(chunk)
            digest.update(chunk)
        if stream.read(1):
            raise RuntimeError("Installed runtime member exceeds its signed extent: " + path)
    if digest.hexdigest() != row["sha256"]:
        raise RuntimeError("Installed runtime member differs from its embedded build receipt: " + path)
    return entry.file_size

def _visible_d29_native_build(archive, abi, expected_commit, expected_receipt):
    if abi != "arm64-v8a":
        raise RuntimeError("D29 Samsung build requires an actual ARM64 device runtime")
    value = _pinned_json(archive, BUILD_ASSET, MAX_BUILD_RECEIPT_BYTES, expected_receipt)
    source = value.get("sourceCheckpoint")
    if (not isinstance(source, dict) or set(source) != {"commit", "gitTree", "scope"}
            or value.get("schema") != "asterion.phone-native-build/1"
            or source["commit"] != expected_commit or source["scope"] != BUILD_SCOPE
            or not isinstance(source["gitTree"], str) or not re.fullmatch(r"[0-9a-f]{40}", source["gitTree"])):
        raise RuntimeError("Installed APK does not contain its exact protected source checkpoint")
    if (value.get("qualificationFixtures") is not False or value.get("profile") not in ("phone", "ndk")
            or value.get("sdkLicenseLocalPackagingAcknowledged") is not True):
        raise RuntimeError("D29 requires the production runtime, not a fixture or unqualified build")
    libraries = value.get("libraryReceipts")
    if not isinstance(libraries, list) or not 1 <= len(libraries) <= 64:
        raise RuntimeError("Unbounded or missing embedded native build library roster")
    rows = {}
    for row in libraries:
        if not isinstance(row, dict) or row.get("abi") not in ("arm64-v8a", "x86_64"):
            raise RuntimeError("Malformed runtime ABI receipt")
        if row["abi"] == abi:
            name = row.get("name")
            if not isinstance(name, str) or name in rows or name not in ARM64_REQUIRED | {"libc++_shared.so"}:
                raise RuntimeError("Unexpected or duplicate ARM64 dependency")
            rows[name] = row
    if not ARM64_REQUIRED <= rows.keys():
        raise RuntimeError("Missing ARM64 runtime dependency")
    total = 0
    for name, row in rows.items():
        path = "lib/" + abi + "/" + name
        limit = MAX_NATIVE_LIBRARY_BYTES if path == ARM64_LIBRARY else 512 << 20
        total += _verify_member(archive, path, row, min(limit, MAX_D29_APK_BYTES - total), True)
    manifest = _pinned_json(archive, DSP_ROOT + "manifest.json", 64 << 10, value.get("qairtDspManifestSha256"))
    files = manifest.get("files")
    if (manifest.get("schema") != "asterion.qairt-dsp-assets/1" or manifest.get("architecture") != "hexagon-v81"
            or manifest.get("sdk") != "2.50.40.260831"
            or (value["profile"] == "phone" and manifest.get("archiveSha256") != QAIRT_SHA256)
            or not isinstance(files, list) or len(files) != len(DSP_REQUIRED)):
        raise RuntimeError("Invalid installed V81 manifest or phone SDK identity")
    missing = DSP_REQUIRED.copy()
    dsp_bytes = 0
    for row in files:
        name = row.get("name") if isinstance(row, dict) else None
        if not isinstance(name, str) or name not in missing:
            raise RuntimeError("Unexpected or duplicate V81 asset")
        missing.remove(name)
        limit = min(MAX_DSP_BYTES - dsp_bytes, MAX_D29_APK_BYTES - total - dsp_bytes)
        dsp_bytes += _verify_member(archive, DSP_ROOT + name, row, limit, False)
    store = rows["libasterion_store.so"]
    return {"embeddedBuildReceiptSha256": expected_receipt,
            "sourceGitTree": source["gitTree"], "nativeLibrarySha256": store["sha256"],
            "nativeLibraryBytes": store["bytes"], "nativeClosureVerified": True, "qualificationFixtures": False}

def main():
    p=argparse.ArgumentParser(description=__doc__)
    p.add_argument("--serial",required=True)
    p.add_argument("--package",required=True)
    p.add_argument("--apk-sha256",required=True,help="SHA-256 of exact owner-signed installed base APK")
    p.add_argument("--runtime-pin",required=True,help="Expected immutable source commit from the owner build manifest")
    p.add_argument("--require-d29-build-receipt",action="store_true",
        help="Require the exact protected production runtime and all its installed ARM64 and V81 dependencies")
    p.add_argument("--runtime-receipt-sha256",
        help="For D29, receiptSha256 from the independently retained nexus.native-runtime-handoff/1 record")
    p.add_argument("--output",type=Path,required=True)
    p.add_argument("--authorized",action="store_true",help="Confirm this is the owner-authorized device")
    a=p.parse_args()
    if not a.authorized:p.error("explicit device authorization required")
    if len(a.apk_sha256)!=64 or any(c not in "0123456789abcdefABCDEF" for c in a.apk_sha256):p.error("invalid SHA-256")
    if len(a.runtime_pin)!=40 or any(c not in "0123456789abcdef" for c in a.runtime_pin):p.error("invalid git pin")
    if a.require_d29_build_receipt and not re.fullmatch(r"[0-9a-f]{64}", a.runtime_receipt_sha256 or ""):
        p.error("D29 requires the exact separately retained runtime receipt SHA-256")
    if a.runtime_receipt_sha256 is not None and not a.require_d29_build_receipt:
        p.error("a runtime receipt pin requires --require-d29-build-receipt")
    def adb(*args):return subprocess.check_output(["adb","-s",a.serial,*args],timeout=45).decode().strip()
    if adb("get-state")!="device":raise RuntimeError("Device unavailable or not authorized")
    def prop(name):return adb("shell","getprop",name)
    if a.serial.startswith("emulator-") or prop("ro.kernel.qemu")=="1" or prop("ro.boot.qemu")=="1" or prop("ro.hardware") in ("ranchu","goldfish"):
        raise RuntimeError("Emulator is not physical-device acceptance")
    paths=adb("shell","pm","path",a.package).splitlines()
    base=next((x.removeprefix("package:") for x in paths if x.endswith("/base.apk")),None)
    if not base:raise RuntimeError("Installed base APK not found")
    with tempfile.TemporaryDirectory() as d:
        local=Path(d)/"base.apk"
        adb("pull",base,str(local))
        abi=prop("ro.product.cpu.abi")
        model=prop("ro.product.model")
        build={}
        with local.open("rb") as installed:
            extent=local.stat().st_size
            if a.require_d29_build_receipt and not 1<=extent<=MAX_D29_APK_BYTES:
                raise RuntimeError("D29 installed APK exceeds its physical verification bound")
            digest=hashlib.file_digest(installed,"sha256").hexdigest()
            if digest!=a.apk_sha256.lower():
                raise RuntimeError("Installed APK does not match exact authorized artifact")
            if a.require_d29_build_receipt:
                if model!="SM-S948B":
                    raise RuntimeError("This D29 profile requires the exact physical SM-S948B")
                _bounded_d29_directory(installed,extent)
            with zipfile.ZipFile(installed) as archive:
                if a.require_d29_build_receipt:
                    build=_visible_d29_native_build(archive,abi,a.runtime_pin,a.runtime_receipt_sha256)
                elif f"lib/{abi}/libasterion_store.so" not in archive.namelist():
                    raise RuntimeError("Native runtime absent for primary device ABI; split-only packages need explicit qualification")
    hardware=prop("ro.serialno") or prop("ro.boot.serialno")
    available_hardware=bool(hardware and hardware.lower()!="unknown" and len(hardware)<=256)
    if a.require_d29_build_receipt and not available_hardware:
        raise RuntimeError("Physical device serial is unavailable; cannot bind independent device review")
    device_hash=(hashlib.sha256(b"ASTERION/D29/physical-serial-v1\0"+hardware.encode("utf-8")).hexdigest()
                 if available_hardware else None)
    receipt={"schema":"asterion.authorized-physical-preflight/1","physicalDeviceObserved":True,
        "deviceSerialSha256":device_hash,"status":"physical-preflight-passed","timestamp":datetime.now(timezone.utc).isoformat(),
        "embeddedBuildVerified":bool(build),**build,
        "package":a.package,"model":model,"android":prop("ro.build.version.release"),"abi":abi,
        "installedApkSha256":digest,"declaredRuntimePin":a.runtime_pin,
        "manualAcceptanceRequired":["Open actual synthetic publications in Nexus and Astra",
            "Exercise declared editor, computation, Save As, reopen and undo",
            "Verify component grant and refusal","Test large font, TalkBack and keyboard or switch access",
            "Verify current owner data, original source and signer remain preserved"],
        "note":("Installed production receipt, source checkpoint and ARM64/V81 dependencies were verified; no visual or functional acceptance."
                if build else "Runtime pin is declared only; this legacy installed APK preflight is not D29 installed-build proof.")}
    a.output.parent.mkdir(parents=True,exist_ok=True)
    with a.output.open("x",encoding="utf-8") as f:json.dump(receipt,f,indent=2)
    print(json.dumps(receipt,indent=2))
if __name__=="__main__":main()
