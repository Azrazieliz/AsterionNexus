#!/usr/bin/env python3
"""Exact release inventory checks on current-source bytes; no APK/linker claims."""
import gzip
import hashlib
import io
from pathlib import Path
import unittest
import zipfile

import admit_asterion_runtime as runtime
import verify_nexus_apk_models as release


class ReleaseInventoryTest(unittest.TestCase):
    def package(self, entries, *, omit=None, changed=None, extra=None):
        raw = io.BytesIO()
        with zipfile.ZipFile(raw, "w") as archive:
            for name, path in entries.items():
                if name != omit:
                    payload = path.read_bytes() if isinstance(path, Path) else path
                    archive.writestr(name, payload[:-1] + bytes([payload[-1] ^ 1]) if name == changed else payload)
            if extra:
                archive.writestr(extra, b"unapproved")
        return zipfile.ZipFile(raw)

    def test_graph_inventory_is_complete_and_preserves_consumer_digests(self):
        assets = {"assets/" + p.relative_to(release.APP).as_posix(): p
                  for p in (release.APP / "asterion").rglob("*") if p.is_file()}
        public = release.public_course_assets()
        self.assertEqual(set(assets), set(release.ALL_NEXUS_GRAPH_PINS) | set(public))
        self.assertEqual({name: assets[name] for name in public}, public)
        kotlin = "\n".join(p.read_text(encoding="utf-8") for p in
                           (release.ROOT / "app/src/main/java/com/asterion/nexus").glob("*.kt"))
        for name, (packed, canonical) in release.NEXUS_CONTINUATION_GRAPHS.items():
            with self.subTest(name=name):
                self.assertEqual(release.file_hash(assets[name]), packed)
                data = assets[name].read_bytes()
                if name.endswith(".gz"):
                    data = gzip.decompress(data)
                self.assertEqual(hashlib.sha256(data).hexdigest(), canonical)
                if name.endswith("creator-construction-pairs-v1.json"):
                    # The exact authored exercise roster is consumed through its
                    # schema and source/held-out pairing, not a Kotlin hash constant.
                    from json import loads
                    self.assertIn(name.removeprefix("assets/"), kotlin)
                    self.assertEqual(loads(data)["schema"], "nexus.creator-construction-pair-exercises/1")
                else:
                    self.assertIn(canonical, kotlin)
        upstream = {runtime.RECEIPT_ASSET: (1, "0" * 64)}
        package = {**assets, runtime.RECEIPT_ASSET: b"1"}
        with self.package(package) as apk:
            release.verify_asterion_assets(apk, assets, upstream)
        for name in ("assets/asterion/creator-construction-pairs-v1.json",
                     "assets/asterion/writing-graphs-v7.json",
                     "assets/asterion/voice-graphs-studio48k-v11.json.gz",
                     "assets/asterion/recognition-graphs-frontier-v1.json"):
            for mutation in ("omit", "changed"):
                with self.subTest(name=name, mutation=mutation), self.package(package, **{mutation: name}) as apk:
                    with self.assertRaises(ValueError):
                        release.verify_asterion_assets(apk, assets, upstream)
        with self.package(package, extra="assets/asterion/unapproved.json") as apk, self.assertRaises(ValueError):
            release.verify_asterion_assets(apk, assets, upstream)

    def test_public_original_transport_is_exact_and_incomplete_packages_fail(self):
        public = release.public_course_assets()
        self.assertTrue(public)
        # Exercise the actual unified asset gate with a disposable ZIP, not
        # an Android build. Missing, changed and extra independently authored
        # public originals cannot pass even when all other source graphs exist.
        from unittest import mock
        upstream = {runtime.RECEIPT_ASSET: (1, "0" * 64)}
        package = {**public, runtime.RECEIPT_ASSET: b"1"}
        with mock.patch.object(release, "ALL_NEXUS_GRAPH_PINS", {}):
            with self.package(package) as archive:
                release.verify_asterion_assets(archive, public, upstream)
            for directory in release.PUBLIC_COURSE_MANIFESTS:
                prefix = "assets/asterion/" + directory + "/"
                manifest = prefix + "manifest.json"
                part = next(name for name in public if name.startswith(prefix) and name != manifest)
                for mutation, name in (("omit", part), ("changed", part), ("changed", manifest), ("extra", prefix+"private.bin")):
                    with self.subTest(directory=directory, mutation=mutation), self.package(package, **{mutation:name}) as archive:
                        with self.assertRaises(ValueError):
                            release.verify_asterion_assets(archive, public, upstream)
            for name in release.PUBLIC_WRITING_COURSES:
                member = "assets/asterion/" + name
                with self.package(package, changed=member) as archive, self.assertRaises(ValueError):
                    release.verify_asterion_assets(archive, public, upstream)

    def test_neutral_public_source_checkout_detects_corruption_and_private_extras(self):
        import shutil
        import tempfile
        public = release.public_course_assets()
        with tempfile.TemporaryDirectory() as folder:
            app = Path(folder)
            for name, source in public.items():
                destination = app / name.removeprefix("assets/")
                destination.parent.mkdir(parents=True, exist_ok=True)
                shutil.copyfile(source, destination)
            self.assertEqual(set(release.public_course_assets(app)), set(public))
            target = app / next(name for name in public if name.startswith("assets/asterion/neutral-visual/") and not name.endswith("manifest.json")).removeprefix("assets/")
            original = target.read_bytes()
            target.write_bytes(original[:-1] + bytes([original[-1] ^ 1]))
            with self.assertRaises(ValueError):
                release.public_course_assets(app)
            target.unlink()
            with self.assertRaises(ValueError):
                release.public_course_assets(app)
            target.write_bytes(original)
            extra = target.parent / "private-original.png"
            extra.write_bytes(b"not a pinned source")
            with self.assertRaises(ValueError):
                release.public_course_assets(app)
            extra.unlink()
            self.assertEqual(set(release.public_course_assets(app)), set(public))

    def test_all_nine_owner_packages_are_exact_and_missing_or_changed_apk_members_fail(self):
        assets = release.methodology_assets()
        self.assertEqual(len(release.METHODOLOGY_NAMESPACES), 9)
        self.assertIn(release.METHODOLOGY_ROOT + "manifest.json", assets)
        self.assertEqual({name.rsplit(".", 2)[0] for name in assets if name.endswith(".0000")},
                         {release.METHODOLOGY_ROOT + name + ".json" for name in release.METHODOLOGY_NAMESPACES})
        # The source-qualification script has already tested bundle compilation;
        # exercise the actual APK-level byte comparison against this exact source.
        with self.package(assets) as apk:
            release.verify_methodology_assets(apk, assets)
        chunk = release.METHODOLOGY_ROOT + "mutation.json.gz.0000"
        for mutation, name in (("omit", chunk), ("changed", chunk),
                               ("changed", release.METHODOLOGY_ROOT + "manifest.json"),
                               ("extra", release.METHODOLOGY_ROOT + "private.png")):
            with self.subTest(mutation=mutation, name=name), self.package(assets, **{mutation: name}) as apk:
                with self.assertRaises(ValueError):
                    release.verify_methodology_assets(apk, assets)

    def test_native_abi_profiles_preserve_real_arm64_and_dual_requirements(self):
        ARM = "lib/arm64-v8a/libasterion_store.so"
        X64 = "lib/x86_64/libasterion_store.so"
        for profile in ("phone", "ndk-arm64", "ndk"):
            members = {ARM: b"host-fixture"}
            if profile == "ndk":
                members[X64] = b"host-fixture"
            with self.subTest(profile=profile), self.package(members) as apk:
                release.verify_native_abi_inventory(apk, profile)
        for profile in ("phone", "ndk-arm64"):
            with self.package({ARM: b"arm", X64: b"x64"}) as apk, self.assertRaises(ValueError):
                release.verify_native_abi_inventory(apk, profile)
        with self.package({ARM: b"arm"}) as apk, self.assertRaises(ValueError):
            release.verify_native_abi_inventory(apk, "ndk")
        with self.package({"lib/arm64-v8a/libunrelated.so": b"arm"}) as apk, self.assertRaises(ValueError):
            release.verify_native_abi_inventory(apk, "ndk-arm64")


if __name__ == "__main__":
    unittest.main()
