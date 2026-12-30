#!/usr/bin/env python3
"""Compare APK model and taxonomy bytes to validated build inputs; no placeholders."""
import hashlib
import json
import pathlib
import sys
import zipfile
import admit_asterion_runtime as runtime
import prepare_nexus_ovest as ovest

SDK_OUTPUT = pathlib.Path(__file__).resolve().parents[1] / "app/build/asterion-sdk"

ROOT = pathlib.Path(__file__).resolve().parents[1]
FUSION = ROOT / "fusion/src/main/assets"
APP = ROOT / "app/src/main/assets"
RETIRED_VISUAL_ASSETS = {"assets/bundled_wd_vit_v3.zip", "assets/bundled_anime_person_v11_n.onnx"}
TRANSLATION_FILES = ("manifest.json", "encoder.onnx", "decoder.onnx", "source.spm", "target.spm", "vocab.json", "config.json")
TAXONOMY = "nexus_reference_knowledge/owner_taxonomy_20261128"
# Frozen symbolic operators only, checked again by each intake at point
# of use. No evidence, optimizer data or trained first edition may ship here.
WRITING_GRAPH = "assets/asterion/writing-graphs-v1.json"
WRITING_SHA = "120e63bf467416d753f183e6a82e13186396c00f5b4bf358a3bbaa372275cf1d"
SOUND_GRAPH = "assets/asterion/sound-graphs-v1.json"
SOUND_SHA = "ca21b783a8073d94d17256f3f1a7a7eea6720eb0cb02a6003391a6251df1f46c"
IMAGE_GRAPH = "assets/asterion/image-graphs-v1.json"
IMAGE_SHA = "a3e7364a4a1f7c109a01e2c87c0c237f18500ac8f2ce9a73d6092a0bef054667"
RADIOMETRIC_GRAPH = "assets/asterion/radiometric-graphs-v1.json"
RADIOMETRIC_SHA = "6f1744f5e108b375f0040cd7cb73f40a557c74d0c6499bfd16d5230195aedd0a"
GEOMETRY_GRAPH = "assets/asterion/geometry-graphs-v1.json"
GEOMETRY_SHA = "259889a99abf5bfe87221a18ea8534d2172d07717cfef6d942d661d3203b6eda"
ANIMATION_GRAPH = "assets/asterion/animation-graphs-v1.json"
ANIMATION_SHA = "bc86f8019f246a3c2daf622035621b2be0b028718ee415843303e0aac1192295"
RECOGNITION_GRAPH = "assets/asterion/recognition-graphs-v1.json"
RECOGNITION_SHA = "fa93624061a58e29ed275ae53c6e625b30ebd54e3a12031348e92ca11caed3f6"
VOICE_GRAPH = "assets/asterion/voice-graphs-v1.json"
VOICE_SHA = "ee9274bb5dd644d5eb874c305a17cce7a96b5e338f607c44376190bd9be22c66"
VOICE_LIBRARY_GRAPH = "assets/asterion/voice-graphs-library48k-v2.json"
VOICE_LIBRARY_SHA = "c7514afc8a12100cad82e70733c916f3a1eb6582ae174f8172cc6202211ba9fa"
CREATOR_GRAPH = "assets/asterion/creator-graphs-v1.json"
CREATOR_SHA = "517aa099d78380aaa24d63c65fb755a0704d37dc810104224fca23514d832409"
CREATOR_HISTORICAL_WIDE_GRAPH = "assets/asterion/creator-graphs-v2.json"
CREATOR_HISTORICAL_WIDE_SHA = "40f3bd1404daa20df8d9bb7d042db74860ae99b23c88449152cc6455a417b34e"
CREATOR_SEMANTIC_GRAPH = "assets/asterion/creator-graphs-v3.json"
CREATOR_SEMANTIC_SHA = "72abb632fe6ae0ae2956ab834234b562faf12c46aa8ff05c253735285771989c"
CREATOR_DETAIL_GRAPH = "assets/asterion/creator-graphs-v4.json"
CREATOR_DETAIL_SHA = "b9666fad68a34d793017d934b3810b4a8a019bf01dddd03abfb8644d40258624"
NEXUS_GRAPHS = {
    CREATOR_GRAPH: ("Creator legacy", CREATOR_SHA),
    CREATOR_HISTORICAL_WIDE_GRAPH: ("Creator historical wide", CREATOR_HISTORICAL_WIDE_SHA),
    CREATOR_SEMANTIC_GRAPH: ("Creator semantic", CREATOR_SEMANTIC_SHA),
    CREATOR_DETAIL_GRAPH: ("Creator native detail", CREATOR_DETAIL_SHA),
    "assets/asterion/creator-graphs-v5.json": ("Creator large native v5", "5359adef7ddc179b9f1bf33575beac212cd8e9510936e434e47884d27d5530f7"),
    "assets/asterion/creator-graphs-v6.json": ("Creator large native v6", "a6be8c914fd3ae895eb42258900892aaf27e1ac6266bf436872db7473bacb069"),
    "assets/asterion/creator-graphs-v7.json": ("Creator large native v7", "614086e3b17c167240a0bbce5be19bf5dfb7ceb24fcd68cd094a14b665099988"),
    VOICE_GRAPH: ("Voice", VOICE_SHA),
    VOICE_LIBRARY_GRAPH: ("Voice Library 48 kHz", VOICE_LIBRARY_SHA),
    WRITING_GRAPH: ("Writing", WRITING_SHA),
    "assets/asterion/writing-graphs-v2.json": ("Writing writing-graphs v2", "e6374f32227b318366337dda78f0c7968b64704bb0e186344ad0402741d08eb7"),
    "assets/asterion/writing-graphs-v3.json": ("Writing writing-graphs v3", "f20e476a5f086484d82b969d0ed3ceeb2c29e4334833745e3706fcba53e8d512"),
    "assets/asterion/writing-graphs-v4.json": ("Writing writing-graphs v4", "80d2c480fc2090320a3a57bbe1c7cc378974d1c3c16aeff906358a91a4b6d9dd"),
    "assets/asterion/writing-library-graphs-v1.json": ("Writing writing-library-graphs v1", "5df3ab991b71232b100f201f50dd6e6594ee1101bf0fd82c15c2726526b84f0f"),
    "assets/asterion/writing-library-graphs-v2.json": ("Writing writing-library-graphs v2", "ca2478546f87f5512d4cff35bc32ee1355ea1cc4d93ab253ca050b7af3462760"),
    "assets/asterion/writing-library-graphs-v3.json": ("Writing writing-library-graphs v3", "e0fc51aade578f1d287a7cf04700bdbf2450aac1c1be4bc8be47ce8c09b63c0c"),
    "assets/asterion/writing-library-graphs-v4.json": ("Writing writing-library-graphs v4", "2179845b2ace4c0d20b6f4fde5cbc9ea26ae6a8c278df94164eeacb71f09e51f"),
    SOUND_GRAPH: ("Sound", SOUND_SHA),
    IMAGE_GRAPH: ("Image", IMAGE_SHA),
    RADIOMETRIC_GRAPH: ("Radiometric", RADIOMETRIC_SHA),
    GEOMETRY_GRAPH: ("Geometry", GEOMETRY_SHA),
    ANIMATION_GRAPH: ("Animation", ANIMATION_SHA),
    RECOGNITION_GRAPH: ("Recognition legacy", RECOGNITION_SHA),
    "assets/asterion/recognition-graphs-v2.json": ("Wider 2D recognition", "bd84af8ade9bfcc3baf6bf62e6c7ab6940af54928794d890866c352d4279b568"),
    "assets/asterion/recognition-library-graphs-v1.json": ("Recognition visual encoder", "4c2cea31b07b8d4f67f2ab98e1b503b1f72e4e487dc2e7076e16fb4eedd639b6"),
    "assets/asterion/recognition-graphs-wide-v1.json": ("Recognition serving wide", "686072da693054a6878944decaf92f5b9745adb43c742d1a3a9d97ef0e7b0db8"),
    "assets/asterion/recognition-library-graphs-wide-v1.json": ("Recognition visual encoder wide", "aeae50cf382e6e3dd911ab59a996d80556057614919453ee1361848c572e16c7"),
    "assets/asterion/recognition-graphs-deep-v1.json": ("Recognition serving deep", "1e42366f933c6eb67fbe6a0c4461c3a303929ab2e73cbd35c90a72c92418026c"),
    "assets/asterion/recognition-library-graphs-deep-v1.json": ("Recognition visual encoder deep", "a4ef4368d7400f855350bef15cb7b31fe0cb44b45baab987afa5da0f2a2576a1"),
    "assets/asterion/recognition-graphs-massive-v1.json": ("Recognition serving massive", "0a310881a4d344ed343f32b43d1a25a9600bba633976f32fca61211791f04aca"),
    "assets/asterion/recognition-library-graphs-massive-v1.json": ("Recognition visual encoder massive", "f81ea8ce04bc3925a25e89f702dfeeaae91cc4ad709d7ee520263d2449d48ac9"),
}


def file_hash(path):
    with path.open("rb") as stream:
        return hashlib.file_digest(stream, "sha256").hexdigest()

def entry_hash(apk, name):
    with apk.open(name) as stream:
        return hashlib.file_digest(stream, "sha256").hexdigest()

def source_assets(fusion=FUSION, app=APP):
    entries = {f"assets/{name}": fusion / name for name in (
        "bundled_ppocrv5_cjk.zip", "bundled_ppocrv5_korean.zip",
        "nexus_reference_knowledge/series_1623_entries.json")}
    manifest_path = fusion / TAXONOMY / "manifest.json"
    manifest = json.loads(manifest_path.read_text(encoding="utf-8"))
    assert manifest["taxonomy_entries"] == 1278 and manifest["series_entries"] == 1621
    assert manifest["character_knowledge_complete"] is False
    assert len(manifest["files"]) == 16
    entries[f"assets/{TAXONOMY}/manifest.json"] = manifest_path
    for name, metadata in manifest["files"].items():
        assert pathlib.PurePosixPath(name).name == name
        source = fusion / TAXONOMY / name
        assert file_hash(source) == metadata["sha256"], name
        entries[f"assets/{TAXONOMY}/{name}"] = source
    for language in ("ja", "ko", "zh"):
        for name in TRANSLATION_FILES:
            relative = f"translation-models/{language}/{name}"
            entries[f"assets/{relative}"] = app / relative
    ovest_root = app / "ovest-models/whisper-small-int8"
    ovest_manifest = json.loads((ovest_root / "manifest.json").read_text(encoding="utf-8"))
    assert ovest_manifest["revision"] == ovest.REV
    for name, (_, size, sha) in ovest.FILES.items():
        assert ovest.matches(ovest_root / name, size, sha), name
        entries[f"assets/ovest-models/whisper-small-int8/{name}"] = ovest_root / name
    for name in ("manifest.json", "LICENSE-OVEST-Whisper.txt"):
        entries[f"assets/ovest-models/whisper-small-int8/{name}"] = ovest_root / name
    for name in ("transnetv2.onnx", "transnetv2.json", "LICENSE-TransNetV2.txt"):
        entries[f"assets/video-models/{name}"] = app / "video-models" / name
    wheel = "yt_dlp-2026.10.26-py3-none-any.whl"
    entries[f"assets/{wheel}"] = app / wheel
    for name in NEXUS_GRAPHS:
        entries[name] = app / name.removeprefix("assets/")
    return entries


def verify_asterion_assets(apk, sources, expected_runtime):
    """Keep the shipped Nexus topologies separate from Files and private studies."""
    namespace = "assets/asterion/"
    actual = {name for name in apk.namelist() if name.startswith(namespace) and not name.endswith("/")}
    upstream = {name for name in expected_runtime if name.startswith(namespace)}
    graphs = set(NEXUS_GRAPHS)
    runtime.require(graphs.isdisjoint(upstream) and actual == upstream | graphs,
                    "APK Asterion asset inventory differs from the admitted runtime and Nexus source")
    for name, (title, pin) in NEXUS_GRAPHS.items():
        source = sources.get(name)
        runtime.require(source is not None and source.is_file() and not source.is_symlink()
                        and source.stat().st_size == apk.getinfo(name).file_size
                        and file_hash(source) == pin == entry_hash(apk, name),
                        f"APK {title} graph differs from the approved Nexus operators")


def verified_runtime(sdk=SDK_OUTPUT):
    profile = runtime.read_meta(sdk / runtime.FILES[3])["profile"]
    handoff = runtime.verify_record(ROOT, sdk, profile)
    receipt = runtime.read_meta(sdk / runtime.FILES[1])
    expected = {}
    with zipfile.ZipFile(sdk / runtime.FILES[0]) as aar:
        for record in receipt["libraryReceipts"]:
            member = "jni/" + record["abi"] + "/" + record["name"]
            expected[member.replace("jni/", "lib/", 1)] = (record["bytes"], record["sha256"])
        for member in aar.namelist():
            if member.startswith("assets/asterion/") and not member.endswith("/"):
                expected[member] = (aar.getinfo(member).file_size, entry_hash(aar, member))
    runtime.require(expected[runtime.RECEIPT_ASSET][1] == handoff["receiptSha256"]
                    and runtime.sha(sdk / runtime.FILES[0]) == handoff["aarSha256"]
                    and runtime.sha(sdk / runtime.FILES[1]) == handoff["receiptSha256"],
                    "Runtime or production receipt changed during APK verification")
    return profile, handoff, expected

def verify_apk(path, sources, sdk=SDK_OUTPUT):
    profile, handoff, expected_runtime = verified_runtime(sdk)
    native = {"lib/arm64-v8a/libnexus_sentencepiece.so", "lib/arm64-v8a/libfilament-jni.so",
              "lib/arm64-v8a/libonnxruntime.so", "lib/arm64-v8a/libonnxruntime4j_jni.so"}
    with zipfile.ZipFile(path) as apk:
        names = apk.namelist()
        runtime.require(len(names) == len(set(names)), "Duplicate APK ZIP entries")
        verify_asterion_assets(apk, sources, expected_runtime)
        runtime_members = {name for name in names if not name.endswith("/") and (
            name.startswith("assets/asterion/qairt/") or name == runtime.RECEIPT_ASSET
            or (name.startswith("lib/") and name.rsplit("/", 1)[-1] in runtime.RUNTIME | runtime.QNN))}
        runtime.require(set(expected_runtime) <= set(names) and runtime_members <= set(expected_runtime),
                        "APK runtime, ABI or V81 asset set differs from the admitted AAR")
        # The host constructor is separate from the immutable Files AAR.
        # Every admitted Files ABI must also carry its narrow JNI adapter.
        first_files = {entry.rsplit("/", 1)[0] + "/libnexus_first_files.so"
                       for entry in expected_runtime if entry.endswith("/libasterion_store.so")}
        runtime.require(first_files and first_files <= set(names), "Missing Nexus first-file construction adapter")
        assert not RETIRED_VISUAL_ASSETS.intersection(names), "Retired classifier assets in E08-only release"
        required = set(sources) | native | set(expected_runtime) | first_files
        assert required <= set(names), sorted(required - set(names))
        if profile == "phone":
            assert not any(n.startswith("lib/") and n.endswith(".so") and
                           not n.startswith("lib/arm64-v8a/") for n in names), "Unexpected ABI in phone APK"
        else:
            assert {"lib/arm64-v8a/libasterion_store.so", "lib/x86_64/libasterion_store.so"} <= set(names)
        digests = {}
        for name in sorted(required):
            info = apk.getinfo(name)
            assert info.file_size > 0, name
            digest = entry_hash(apk, name)
            if name in sources:
                source = sources[name]
                assert source.is_file() and source.stat().st_size == info.file_size, name
                assert file_hash(source) == digest, f"APK asset differs from validated build input: {name}"
            if name in expected_runtime:
                size, expected = expected_runtime[name]
                runtime.require(size == info.file_size and digest == expected, "APK changed pinned runtime bytes: " + name)
            digests[name] = digest
        assert digests['assets/video-models/transnetv2.onnx'] == '43d4e5c404c8ae06f8cb5a196c13bebf739381d432ddb6bd2d9d3a488e77b436'
        return digests

def main():
    path = ROOT / "app/build/outputs/apk/release/app-release-unsigned.apk"
    runtime.require(len(sys.argv) == 2 and sys.argv[1] == runtime.git(ROOT, "rev-parse", "HEAD").decode("ascii"),
                    "Release revision must be the exact checked-out Nexus commit")
    handoff = runtime.read_meta(SDK_OUTPUT / runtime.FILES[3])
    digests = verify_apk(path, source_assets())
    runtime.require(handoff.get("qualificationFixtures") is False
                    and handoff == runtime.read_meta(SDK_OUTPUT / runtime.FILES[3])
                    and digests[runtime.RECEIPT_ASSET] == handoff["receiptSha256"],
                    "APK receipt is not the retained native handoff")
    receipt = {"commit": sys.argv[1], "sha256": file_hash(path),
               "bytes": path.stat().st_size, "signing": "unsigned_private_owner_signing_required",
               "model_components": sorted(digests), "component_sha256": digests,
               "native_runtime_handoff": handoff}
    (ROOT / "nexus-release-receipt.json").write_text(json.dumps(receipt, indent=2))
    print("Verified actual APK assets and native runtime components:", len(digests))

if __name__ == "__main__":
    main()
