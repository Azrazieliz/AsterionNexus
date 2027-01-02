#!/usr/bin/env python3
"""Verify a private owner-host AAR handoff; no compiler or vendor SDK bypass.

The generating host must run the pinned upstream build with its explicit
local QAIRT license acknowledgement. This script validates the resulting
artifact identity, not an independent evaluator signature or competence.
"""
import contextlib
import hashlib
import io
import json
import os
from pathlib import Path
import re
import shutil
import stat
import struct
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
# The original immutable commit remains historical provenance. A checked-out
# monorepo derives its runtime identity from the committed Files subtree, not
# a separately synchronized repo SHA or an unrelated Nexus application commit.
FILES_COMMIT = "879e395ecad4913d763a0c180c735c4b5676b1a1"
FILES_TREE = "be60d6ca24a17cbcc79d7309b2c24e3198eddda7"
LOCK_SHA = "280b0bb21feed6441b97d1e7eccf16bc96c9e47ca6127313ec7539fa78ac73b7"
MANIFEST_SHA = "fe23393a1eac639d85c70881be1647dc3adb15c16ad653cbbd9af3cee5c16a86"
SOURCE_PATH = "vendor/asterion-format"
_SOURCE_REPO = Path(__file__).resolve().parents[1]
def _committed_source(*args):
    return subprocess.check_output(["git", "-C", str(_SOURCE_REPO), *args], stderr=subprocess.DEVNULL)
try:
    _source_kind = _committed_source("cat-file", "-t", "HEAD:" + SOURCE_PATH).strip()
except (OSError, subprocess.CalledProcessError):
    _source_kind = b""
if _source_kind == b"tree":
    FILES_TREE = _committed_source("rev-parse", "HEAD:" + SOURCE_PATH).decode("ascii").strip()
    FILES_COMMIT = FILES_TREE  # Compatibility field; the receipt declares its Git tree kind.
    LOCK_SHA = hashlib.sha256(_committed_source("cat-file", "blob", "HEAD:" + SOURCE_PATH + "/native/Cargo.lock")).hexdigest()
    MANIFEST_SHA = hashlib.sha256(_committed_source("cat-file", "blob", "HEAD:" + SOURCE_PATH + "/native/android/AndroidManifest.xml")).hexdigest()
RECEIPT_ASSET = "assets/asterion/native-build-receipt.json"
CHECKPOINT = {"commit": FILES_COMMIT, "gitTree": FILES_TREE,
              "scope": "exact working tree checked before build and before AAR assembly"}
if FILES_COMMIT == FILES_TREE:
    CHECKPOINT["identityKind"] = "git-tree"
BRIDGE_CLASSES = {"DocumentPackage", "NativePackage", "PackageView", "NexusCorpusClient",
                  "NexusLibraryOriginal", "NexusLibraryPort", "NexusResearch", "NexusAcquisition",
                  "NexusAssetProvider", "NexusAssetJobService", "CollectionJobService",
                  "InitialAcquisition", "InitialResolverBinding", "PackageView$ProductionObserver", "PackageView$VisualKnowledge"}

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
    if FILES_COMMIT == FILES_TREE:
        require(value == FILES_TREE and git(repo, "ls-tree", "HEAD", "--", SOURCE_PATH) ==
                ("040000 tree " + value + "\t" + SOURCE_PATH).encode("ascii"),
                "Nexus must contain the exact committed Files source tree")
        require(not git(repo, "status", "--porcelain=v1", "--untracked-files=all", "--", SOURCE_PATH),
                "Files source has staged, unstaged or unexpected untracked changes; preserve local work")
        require(os.environ.get("ASTERION_EXPECTED_SOURCE_REVISION") in (None, "", value),
                "Explicit Files tree differs from Nexus")
        return value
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
    native = repo / SOURCE_PATH
    if FILES_COMMIT == FILES_TREE:
        require(revision == pin(repo) == FILES_TREE and not (native / ".git").exists() and
                git(native, "rev-parse", "--show-prefix") == (SOURCE_PATH + "/").encode("ascii"),
                "Files must be tracked directly in the clean Nexus checkout")
        require(sha(native / "native/Cargo.lock") == LOCK_SHA and
                sha(native / "native/android/AndroidManifest.xml") == MANIFEST_SHA,
                "Files checkout bytes differ from the committed source")
        return LOCK_SHA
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

# The host reflects public methods and JNI resolves the exact short native
# names. Neither a Java class filename nor a string somewhere in an ELF is
# evidence of a usable binding. Inspect metadata only; never load the AAR.
INITIAL_CLASS = b"org/asterion/runtime/InitialAcquisition"
INITIAL_KEY = b"[B[B[B[BLjava/security/PublicKey;"
INITIAL_DIR = INITIAL_KEY + b"Ljava/io/File;J"
INITIAL_PUBLIC = {
    b"expandArchitecture": b"([B[B)[B",
    b"verifyPortableJournal": b"(" + INITIAL_KEY + b"[B)[[B",
    b"advance": b"(" + INITIAL_KEY + b")[B",
    b"advanceStored": b"(" + INITIAL_DIR + b")[B",
    b"advanceRefinedStored": b"(" + INITIAL_DIR + b"[B[B[B[BLjava/io/File;)[B",
    b"advanceRecoveredStored": b"(" + INITIAL_DIR + b"[B[B)[B",
    b"verifyStored": b"(" + INITIAL_DIR + b")V",
    b"continueStored": b"(" + INITIAL_DIR + b"[B)[B",
    b"inspectFirstStored": b"(" + INITIAL_DIR + b")[B",
    b"lowerFirstStored": b"(" + INITIAL_DIR + b"Ljava/lang/String;JJLjava/lang/String;Ljava/io/OutputStream;)[B",
    b"verifyFirstStored": b"(" + INITIAL_DIR + b"[B[B[B[BLjava/security/PublicKey;[B[BLjava/security/PublicKey;)[B",
}
INITIAL_NATIVE = {
    b"expand0": b"([B[B)[B",
    b"advance0": b"([B[B[B)[B",
    b"stored0": b"([B[B[B[BJZ)[B",
    b"refined0": b"([B[B[B[BJ[B[B[B)[B",
    b"recovered0": b"([B[B[B[BJ[B)[B",
    b"sequence0": b"([B[B[B[BJ[B)[B",
    b"genesis0": b"([B[B[B[BJ[BJJ[BLjava/io/OutputStream;[[B)[B",
}
INITIAL_JNI = b"Java_" + INITIAL_CLASS.replace(b"/", b"_") + b"_"
RESOLVER_CLASS = b"org/asterion/runtime/InitialResolverBinding"
RESOLVER_JNI = b"Java_" + RESOLVER_CLASS.replace(b"/", b"_") + b"_"
PAIR_INPUTS = b"(" + INITIAL_DIR + INITIAL_DIR + b"[B[BLjava/security/PublicKey;"
RESOLVER_PUBLIC = {b"inspectPairedStored": PAIR_INPUTS + b")[B"}
RESOLVER_LOWER = {b"lowerPairedStored": PAIR_INPUTS + b"Ljava/io/OutputStream;)[B"}
RESOLVER_NATIVE = {b"lower0": b"([B[B[BJ[B[B[BJ[B[B[BLjava/io/OutputStream;)[B"}
RESOLVER_VERIFY = {b"verifyPairedStored": PAIR_INPUTS + b"[B[B[B[B)[B"}
RESOLVER_VERIFY_NATIVE = {b"verify0": b"([B[B[BJ[B[B[BJ[B[B[B[B[B)[B"}

# The verified pin includes exact cloud-original binding and signed task dispatch.
# Creator Java/JNI, projection and mapped export checks remain mandatory.
CREATOR_PAIR = ("879e395ecad4913d763a0c180c735c4b5676b1a1", "be60d6ca24a17cbcc79d7309b2c24e3198eddda7")
CREATOR_INPUTS = PAIR_INPUTS + b"[B[B[BLjava/security/PublicKey;"
RESOLVER_CREATOR = {
    b"lowerOperationalCreatorStored": PAIR_INPUTS + b"Ljava/io/OutputStream;)[B",
    b"lowerCreatorStored": CREATOR_INPUTS + b"Ljava/io/OutputStream;)[B",
    b"verifyCreatorStored": CREATOR_INPUTS + b"[B[B[B[B)[B",
}
RESOLVER_CREATOR_NATIVE = {
    b"creator0": b"([B[B[BJ[B[B[BJ[B[B[BLjava/io/OutputStream;[B[B[[B)[B",
}


def creator_required():
    return FILES_COMMIT == FILES_TREE or (CREATOR_PAIR is not None and (FILES_COMMIT, FILES_TREE) == CREATOR_PAIR)


# Keep this historical pair fixed when advancing FILES_COMMIT / FILES_TREE.
# Only this exact inspection-only Genesis source predates the separate
# operator-signed private E05 lowering. Neither an AAR claim nor a missing
# method selects an older ABI. This comparison never admits an extra pin.
INSPECTION_ONLY_PAIR = ("fc9c48111ad2250a236328895324066dec75eabe",
                        "02af4b9c6e5cfb15279409c94daf755737b7ce07")
# This historical private Sound runtime can lower but cannot attest an
# independently signed paired lineage by native replay.
LOWERING_ONLY_PAIR = ("cbcf3d475343b51b66a98a69fbadc7737a369359",
                      "ac0faddcc0a7a14f4ad97bbd455b51ab32d56bb2")


def paired_lowering_required():
    return (FILES_COMMIT, FILES_TREE) != INSPECTION_ONLY_PAIR


def paired_verification_required():
    return (FILES_COMMIT, FILES_TREE) not in (INSPECTION_ONLY_PAIR, LOWERING_ONLY_PAIR)


def resolver_contract():
    public = RESOLVER_PUBLIC.copy()
    native = {}
    if paired_lowering_required():
        public.update(RESOLVER_LOWER)
        native.update(RESOLVER_NATIVE)
    if paired_verification_required():
        public.update(RESOLVER_VERIFY)
        native.update(RESOLVER_VERIFY_NATIVE)
    if creator_required():
        require(paired_verification_required(), "Creator requires the paired verifier")
        public.update(RESOLVER_CREATOR)
        native.update(RESOLVER_CREATOR_NATIVE)
    return public, native


LABORATORY_PUBLIC = {b"evaluateLaboratory": b"(" + INITIAL_DIR + b"[B[B)[B"}
LABORATORY_NATIVE = {b"laboratoryEvaluate0": b"([B[B[B[BJ[B)[B"}

def laboratory_required():
    # The current vendored source includes the signed independent evaluator.
    # Historical external pairs remain valid only for their pinned old ABI.
    return FILES_COMMIT == FILES_TREE

# Current monorepo source has additional explicit shared-text and composite
# Voice acquisition/recovery entry points. Verified against the compiled
# Java 8 method table and matching #[no_mangle] Rust JNI definitions in
# committed Files tree dcbf8f592e133cf4548ec0891bbbd1f60742c463.
# Do not learn contracts from an incoming JAR or permit unknown natives.
VOICE_PAIR = b"[B[B[B[BLjava/io/File;J[B[B[B[BLjava/io/File;JLjava/security/PublicKey;"
VOICE_TARGET = b"Ljava/io/File;J" + b"Ljava/lang/String;" * 4
EXTENDED_INITIAL_PUBLIC = {
    b"initialDirectCreatorSchema": b"()Ljava/lang/String;",
    b"textFoundationCompatible": b"([B[B)Z",
    b"advanceTextFoundationStored": b"(" + INITIAL_DIR + b"[B[B[B[BLjava/io/File;)[B",
    b"observeRawRecognitionApertures": b"(" + INITIAL_DIR + b"[B[B)[B",
    b"inspectVoiceSuccessorStored": b"(" + VOICE_PAIR + b")[B",
    b"lowerVoiceSuccessorStored": b"(" + VOICE_PAIR + b"Ljava/lang/String;JJLjava/io/OutputStream;)[B",
    b"verifyVoiceSuccessorStored": b"(" + VOICE_PAIR + b"Ljava/lang/String;J[B)[B",
    b"recoverVoiceSuccessorStored": b"(" + VOICE_PAIR + VOICE_TARGET + b")[B",
    b"recoverVoiceSuccessorPortable": b"(" + VOICE_PAIR + b"Ljava/security/PublicKey;" + VOICE_TARGET + b")[B",
}
EXTENDED_INITIAL_NATIVE = {
    b"textFoundationCompatible0": b"([B[B)Z",
    b"voiceSuccessor0": b"([B[B[BJ[B[B[BJ[B[BJJLjava/io/OutputStream;[B)[B",
    b"voiceSuccessorRecovery0": b"([B[B[BJ[B[B[BJ[B[BJ[B[B[B[B[BZ)[B",
}


def extended_initial_required():
    # The current checked monorepo must supply the complete modern ABI.
    # Older immutable external pin fixtures keep their original contracts;
    # neither an artifact claim nor an omitted export selects this path.
    return FILES_COMMIT == FILES_TREE


def initial_contract():
    public, native = INITIAL_PUBLIC.copy(), INITIAL_NATIVE.copy()
    if laboratory_required():
        public.update(LABORATORY_PUBLIC)
        native.update(LABORATORY_NATIVE)
    if extended_initial_required():
        public.update(EXTENDED_INITIAL_PUBLIC)
        native.update(EXTENDED_INITIAL_NATIVE)
    return public, native


def verify_initial_class(data, owner_name=INITIAL_CLASS, public=None, native=None):
    """Read the Java 8 method table, not references or string constants."""
    if public is None and native is None:
        public, native = initial_contract()
    source = io.BytesIO(data)

    def take(n):
        require(n <= len(data) - source.tell(), "Truncated InitialAcquisition class")
        return source.read(n)

    def u2():
        return int.from_bytes(take(2), "big")

    def attributes():
        for _ in range(u2()):
            take(2)
            take(int.from_bytes(take(4), "big"))

    require(take(8) == bytes.fromhex("cafebabe00000034"), "Expected Java 8 InitialAcquisition")
    strings, classes = {}, {}
    widths = {3: 4, 4: 4, 5: 8, 6: 8, 8: 2, 9: 4, 10: 4, 11: 4, 12: 4, 15: 3, 16: 2, 18: 4}
    count = u2()
    i = 1
    while i < count:
        tag = take(1)[0]
        if tag == 1:
            strings[i] = take(u2())
        elif tag == 7:
            classes[i] = u2()
        else:
            require(tag in widths, "Unknown Java 8 constant type")
            take(widths[tag])
            i += int(tag in (5, 6))
        i += 1
    flags, owner = u2(), u2()
    require(i == count and flags & 0x601 == 1 and strings.get(classes.get(owner)) == owner_name,
            "Unexpected InitialAcquisition class identity")
    take(2)  # super_class
    take(2 * u2())
    for _ in range(u2()):  # field_info
        take(6)
        attributes()
    expected = {name: (0x0009, desc) for name, desc in public.items()}  # public static
    expected.update({name: (0x010a, desc) for name, desc in native.items()})  # private static native
    if owner_name == INITIAL_CLASS and paired_lowering_required():
        # lowerPairedStored authenticates via this package-private helper.
        # Pairing it with the older *private* checked() would fail at linkage.
        expected[b"checked"] = (0x0008, b"([B[BILjava/security/PublicKey;)[B")
    projection_marker = b"initialImageProjectionSchema"
    if owner_name == INITIAL_CLASS and creator_required():
        # This exact foreground source pair includes the live visual path.
        expected[projection_marker] = (0x0009, b"()Ljava/lang/String;")
    methods = {}
    for _ in range(u2()):
        flags, name, descriptor = u2(), strings.get(u2()), strings.get(u2())
        if (name in expected or name in LABORATORY_PUBLIC or name in EXTENDED_INITIAL_PUBLIC or flags & 0x100 or (owner_name == INITIAL_CLASS and name == projection_marker) or
                (owner_name == RESOLVER_CLASS and (name in RESOLVER_LOWER or name in RESOLVER_VERIFY
                                                    or name in RESOLVER_CREATOR))):
            require(name not in methods, "Ambiguous InitialAcquisition method")
            methods[name] = (flags, descriptor)
        attributes()
    attributes()
    require(source.tell() == len(data) and methods == expected,
            "InitialAcquisition / InitialResolverBinding method descriptors differ")


def verify_initial_exports(source, size, machine):
    """Check linked ELF64 loader tables for this ABI, including stripped builds.

    Only bounded headers, dynamic symbols and names need to be resident.
    This is a linkage gate, not evidence that any operation ran on Android.
    """
    def read_at(offset, length, limit):
        require(0 < length <= limit and 0 <= offset <= size - length, "Invalid runtime ELF extent")
        source.seek(offset)
        data = source.read(length)
        require(len(data) == length, "Truncated runtime ELF")
        return data

    def unique(rows, index, tag):
        rows = [r for r in rows if r[index] == tag]
        require(len(rows) == 1, "Missing or ambiguous runtime ELF table")
        return rows[0]

    header = struct.unpack("<16sHHIQQQIHHHHHH", read_at(0, 64, 64))
    require(header[0][:7] == b"\x7fELF\x02\x01\x01" and header[1:4] == (3, machine, 1)
            and header[8:10] == (64, 56) and header[11] == 64, "Invalid runtime ELF64 header")
    programs = list(struct.iter_unpack("<IIQQQQQQ", read_at(header[5], 56 * header[10], 56 * 1024)))

    def mapped(address, offset, length, executable=False):
        return any(p[0] == 1 and (not executable or p[1] & 1)
                   and 0 <= offset - p[2] == address - p[3] <= p[5] - length
                   and p[2] + p[5] <= size and p[5] <= p[6] for p in programs)

    dynamic = unique(programs, 0, 2)  # PT_DYNAMIC
    require(dynamic[5] % 16 == 0 and mapped(dynamic[3], dynamic[2], dynamic[5]),
            "Invalid runtime ELF dynamic segment")
    tags = {}
    for tag, value in struct.iter_unpack("<QQ", read_at(dynamic[2], dynamic[5], 1 << 20)):
        if tag == 0:
            break
        if tag in (5, 6, 10, 11):
            require(tag not in tags, "Ambiguous runtime ELF dynamic tag")
            tags[tag] = value
    else:
        raise ValueError("Unterminated runtime ELF dynamic segment")
    sections = list(struct.iter_unpack("<IIQQQQIIQQ", read_at(header[6], 64 * header[12], 1 << 20)))
    symbols = unique(sections, 1, 11)  # SHT_DYNSYM
    require(0 < symbols[6] < len(sections) and symbols[9] == 24 and symbols[5] % 24 == 0,
            "Malformed runtime ELF dynamic symbols")
    names = sections[symbols[6]]
    require(names[1] == 3 and tags == {5: names[3], 6: symbols[3], 10: names[5], 11: 24}
            and all(s[2] & 2 and mapped(s[3], s[4], s[5]) for s in (symbols, names)),
            "Runtime ELF symbols are not the loader's mapped tables")
    table = read_at(symbols[4], symbols[5], 16 << 20)
    strings = read_at(names[4], names[5], 16 << 20)
    expected = {INITIAL_JNI + name for name in initial_contract()[1]}
    expected.update(RESOLVER_JNI + name for name in resolver_contract()[1])
    found = set()
    for start, info, other, index, address, length in struct.iter_unpack("<IBBHQQ", table):
        if not strings.startswith((INITIAL_JNI, RESOLVER_JNI), start):
            continue
        end = strings.find(b"\0", start, start + 256)
        require(end >= 0 and info == 0x12 and other & 3 == 0 and 0 < index < len(sections),
                "InitialAcquisition requires defined global, visible JNI functions")
        name = strings[start:end]
        section = sections[index]
        require(name in expected and name not in found and length > 0
                and section[1] == 1 and section[2] & 6 == 6
                and 0 <= address - section[3] <= section[5] - length
                and mapped(address, section[4] + address - section[3], length, executable=True),
                "Ambiguous or non-executable InitialAcquisition JNI export")
        found.add(name)
    require(found == expected, "Missing linked InitialAcquisition / InitialResolverBinding JNI exports")


def payload_members(z, label):
    """Files uses jar cf: optional JDK manifest and empty directories only."""
    seen, entries = set(), set()
    for row in z.infolist():
        name = row.filename
        require(name == row.orig_filename and name not in seen and "\\" not in name
                and not set(name.removesuffix("/").split("/")) & {"", ".", ".."}
                and not stat.S_ISLNK(row.external_attr >> 16),
                "Unsafe or duplicate " + label + " member")
        seen.add(name)
        if row.is_dir():
            require(row.file_size == 0, "Nonempty " + label + " directory")
        elif name == "META-INF/MANIFEST.MF":
            require(0 < row.file_size <= 64 << 10, "Invalid JDK manifest extent")
        else:
            entries.add(name)
    return entries


def verify_bridge(z):
    manifest = member_bytes(z, "AndroidManifest.xml")
    require(hashlib.sha256(manifest).hexdigest() == MANIFEST_SHA, "AAR Android manifest differs from Files")
    verify_bridge_classes(io.BytesIO(member_bytes(z, "classes.jar", 32 << 20)))


def verify_bridge_classes(jar):
    """Check the same method table on the source-only JAR and packaged AAR."""
    with zipfile.ZipFile(jar) as classes:
        names = payload_members(classes, "classes.jar")
        require(all(re.fullmatch(r"org/asterion/runtime/[A-Za-z_$][A-Za-z0-9_$]*\.class", name)
                    for name in names), "Unexpected classes.jar payload")
        require({"org/asterion/runtime/" + name + ".class" for name in BRIDGE_CLASSES} <= names,
                "Missing Asterion Java bridge")
        for path in names:
            require(8 < classes.getinfo(path).file_size <= 8 << 20, "Invalid runtime class: " + path)
            with classes.open(path) as f:
                require(f.read(8) == bytes.fromhex("cafebabe00000034"), "Expected upstream Java 8 binding: " + path)

        verify_initial_class(member_bytes(classes, INITIAL_CLASS.decode("ascii") + ".class", 256 << 10))
        public, native = resolver_contract()
        verify_initial_class(member_bytes(classes, RESOLVER_CLASS.decode("ascii") + ".class", 256 << 10),
                             owner_name=RESOLVER_CLASS,
                             public=public, native=native)



def verify_member(z, name, size, digest, machine=None):
    require(type(size) is int and size > 0 and isinstance(digest, str) and HEX.fullmatch(digest),
            "Malformed native component receipt")
    info = z.getinfo(name)
    require(info.file_size == size, "Native component extent differs: " + name)
    # jar cf deflates the linked store. Seeking to the section table and
    # backwards through a ZipExtFile repeatedly re-inflates the library.
    # Read exactly once, in fixed blocks, and inspect that same hashed image
    # via an anonymous temporary file. No vendor library or asset is spooled.
    store = machine is not None and name.endswith("/libasterion_store.so")
    with z.open(info) as f, (tempfile.TemporaryFile() if store else contextlib.nullcontext()) as image:
        h = hashlib.sha256()
        count = 0
        for block in iter(lambda: f.read(1 << 20), b""):
            if count == 0 and machine is not None:
                require(block[:7] == b"\x7fELF\x02\x01\x01" and block[16:20] == bytes((3, 0, machine, 0)),
                        "Expected a linked shared ELF: " + name)
            count += len(block)
            require(count <= size, "Native component exceeds receipt: " + name)
            h.update(block)
            if image is not None:
                require(image.write(block) == len(block), "Incomplete runtime inspection copy")
        require(count == size and h.hexdigest() == digest, "Native component SHA differs: " + name)
        if image is not None:
            verify_initial_exports(image, size, machine)

def runtime_profile(profile):
    require(profile in {"phone", "ndk", "ndk-arm64"}, "Unknown native build profile")
    return ("ndk" if profile == "ndk-arm64" else profile,
            {"arm64-v8a", "x86_64"} if profile == "ndk" else {"arm64-v8a"})


def verify_aar(directory, receipt, profile):
    aar = directory / FILES[0]
    upstream_host, expected_abis = runtime_profile(profile)
    require(receipt.get("sourceCheckpoint") == CHECKPOINT,
            "Missing or different final Files source checkpoint")
    require(receipt.get("qualificationFixtures") is False,
            "Production Nexus requires an upstream fixture-free linked runtime")
    require(receipt.get("schema") == "asterion.phone-native-build/1" and receipt.get("profile") == upstream_host
            and receipt.get("sdkLicenseLocalPackagingAcknowledged") is True
            and type(receipt.get("nativeApi")) is int and 26 <= receipt["nativeApi"] <= 37,
            "Unrecognized native build or missing local packaging acknowledgement")
    require(receipt.get("cargoLockSha256") == LOCK_SHA
            and all(isinstance(receipt.get(k), str) and HEX.fullmatch(receipt[k])
                    for k in ("androidJavaPlatformSha256", "driverSourceDigest"))
            and receipt.get("apkSigningIdentity") == "host-owned; not changed by this AAR build"
            and receipt.get("qualification") == "artifact identity and ELF closure only; no runtime competence established",
            "Inconsistent Files build provenance")
    with zipfile.ZipFile(aar) as z:
        names = payload_members(z, "AAR")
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
            machine = 183 if abi == "arm64-v8a" else 62
            verify_member(z, path, row["bytes"], row["sha256"], machine)
            seen.add(path)
        required = {"jni/" + abi + "/" + lib for abi in expected_abis for lib in RUNTIME}
        required |= {"jni/arm64-v8a/" + lib for lib in QNN}
        require(required <= seen, "Incomplete native runtime or unexpected ABI")
        dsp_root = "assets/asterion/qairt/v81/"
        # Only the native receipt and the selected V81 payload travel as
        # Files assets. Nexus owns its symbolic graphs; studies, journals,
        # extra JARs and Knowledge records have no place in this library.
        assets = {dsp_root + n for n in DSP | {"manifest.json"}}
        require(names == seen | assets | {"AndroidManifest.xml", "classes.jar", RECEIPT_ASSET},
                "Unexpected or incomplete Files AAR payload")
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
        require(found == DSP, "Incomplete DSP asset population")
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
    runtime_profile(profile)
    info = validate(repo, directory, profile)
    (directory / FILES[3]).write_text(json.dumps(info, sort_keys=True, indent=2) + "\n", encoding="utf-8")

def verify_prepared_record(repo, source, profile, initialize=False):
    runtime_profile(profile)
    if profile in {"ndk", "ndk-arm64"}:
        require(os.environ.get("ASTERION_ANDROID_HOST") == "ndk",
                "NDK reuse requires the explicit NDK packaging host")
        aar_pin = os.environ.get("ASTERION_PREPARED_RUNTIME_AAR_SHA256", "")
        receipt_pin = os.environ.get("ASTERION_PREPARED_RUNTIME_RECEIPT_SHA256", "")
        require(HEX.fullmatch(aar_pin) and HEX.fullmatch(receipt_pin),
                "NDK reuse requires independently retained exact AAR and receipt pins")
        require(sha(source / FILES[0]) == aar_pin and sha(source / FILES[1]) == receipt_pin,
                "Prepared NDK runtime does not match the retained artifact pins")
    actual = verify_record(repo, source, profile, initialize=initialize)
    if profile in {"ndk", "ndk-arm64"}:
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
        if len(sys.argv) == 4 and sys.argv[1] == "check-compiled-bridge":
            repo = Path(sys.argv[2]).resolve()
            source_lock(repo, pin(repo))
            jar = Path(sys.argv[3])
            require(jar.is_file() and 0 < jar.stat().st_size <= 32 << 20,
                    "Missing or oversized compiled Java bridge")
            verify_bridge_classes(jar)
            sys.exit(0)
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
