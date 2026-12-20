#!/usr/bin/env python3
"""Stage-orchestration regressions. No licensed libraries or device operations."""
import os
from pathlib import Path
import tempfile
import unittest
from unittest import mock
import run_nexus_native_stage as stage


class Stage(unittest.TestCase):
    def test_digest_binds_name_and_actual_bytes_not_mtime(self):
        with tempfile.TemporaryDirectory() as temp:
            root = Path(temp)
            f = root / "javac"
            f.write_bytes(b"one")
            before = stage.content_id(root)
            stat = f.stat()
            f.write_bytes(b"two")
            os.utime(f, ns=(stat.st_atime_ns, stat.st_mtime_ns))
            self.assertNotEqual(before, stage.content_id(root))
            f.write_bytes(b"one")
            f.rename(root / "jar")
            self.assertNotEqual(before, stage.content_id(root))

    def test_native_fingerprint_excludes_app_and_tracks_tool_sdk_and_flags(self):
        with tempfile.TemporaryDirectory() as temp:
            top = Path(temp)
            repo, java, ndk, rust = [top / x for x in ("repo", "jdk", "ndk", "rust")]
            q = top / "qnn"
            def write(path, data=b"x"):
                path.parent.mkdir(parents=True, exist_ok=True)
                path.write_bytes(data)
            for x in ("build_asterion_runtime.sh", "admit_asterion_runtime.py", "run_nexus_native_stage.py"):
                write(repo / "scripts" / x)
            write(repo / "vendor/asterion-format/native/Cargo.lock", b"package = []\n")
            suffix = ".exe" if os.name == "nt" else ""
            for x in ("release", "lib/modules", "bin/java" + suffix, "bin/javac" + suffix, "bin/jar" + suffix):
                write(java / x)
            for x in ("source.properties", "toolchains/llvm/cc", "shader-tools/glslc"):
                write(ndk / x)
            for x in ("bin/rustc" + suffix, "bin/cargo" + suffix, "lib/libstd"):
                write(rust / x)
            for x in ("bash", "git"):
                write(top / (x + suffix))
            write(q / "include/QNN/QnnInterface.h")
            for sub, libraries in (("aarch64-android", stage.admission.QNN), ("hexagon-v81/unsigned", stage.admission.DSP)):
                for name in libraries:
                    write(q / "lib" / sub / name)
            bins = {x: str(java / "bin" / (x + suffix)) for x in ("java", "javac", "jar")}
            bins.update({x: str(rust / "bin" / (x + suffix)) for x in ("rustc", "cargo")})
            bins.update({x: str(top / (x + suffix)) for x in ("bash", "git")})
            env = {"ANDROID_HOME": str(top / "sdk"), "JAVA_HOME": str(java), "ANDROID_NDK_HOME": str(ndk),
                   "QNN_SDK_ROOT": str(q), "CARGO_HOME": str(top / "cargo")}
            with mock.patch.dict(os.environ, env, clear=True), mock.patch.object(stage.shutil, "which", side_effect=bins.get), \
                    mock.patch.object(stage.subprocess, "check_output", return_value=str(rust)) as run:
                key = lambda: stage.fingerprint(repo, "ndk-arm64", "a" * 64)
                baseline = key()
                write(repo / "app/build.gradle.kts", b"only-app")
                self.assertEqual(key(), baseline)
                write(ndk / "toolchains/llvm/cc", b"changed")
                self.assertNotEqual(key(), baseline)
                write(ndk / "toolchains/llvm/cc")
                with mock.patch.dict(os.environ, {"ASTERION_ANDROID_API": "34"}):
                    self.assertNotEqual(key(), baseline)
                with mock.patch.dict(os.environ, {"RUSTC_WRAPPER": "unsealed"}):
                    with self.assertRaises(stage.Uncacheable):
                        key()
                self.assertTrue(all(call.args[0][0] == "rustc" for call in run.call_args_list))

    def test_live_lock_excludes_a_second_launcher(self):
        with tempfile.TemporaryDirectory() as temp:
            path = Path(temp) / "build.lock"
            with stage.exclusive(path):
                with self.assertRaises(RuntimeError):
                    with stage.exclusive(path):
                        self.fail("duplicate launcher")
            with stage.exclusive(path):
                pass

    def test_only_exact_independent_record_allows_admission(self):
        with tempfile.TemporaryDirectory() as temp:
            root = Path(temp)
            for x in ("artifacts", "pins", "out"):
                (root / x).mkdir()
            objects, pins, out = (root / x for x in ("artifacts", "pins", "out"))
            key = "a" * 64
            for name in stage.admission.FILES:
                (out / name).write_bytes(name.encode())
            record = {"aarSha256": stage.admission.sha(out / stage.admission.FILES[0]),
                      "receiptSha256": stage.admission.sha(out / stage.admission.FILES[1])}
            self.assertFalse(stage.restore(root, out, objects, pins, key))
            stage.publish(out, objects, pins, key, record)
            with mock.patch.object(stage.admission, "admit") as admit:
                self.assertTrue(stage.restore(root, out, objects, pins, key))
                self.assertEqual(admit.call_args.args, (root, stage.object_dir(objects, key, record), out))
                self.assertFalse(stage.restore(root, out, objects, pins, "b" * 64))
            (stage.object_dir(objects, key, record) / stage.admission.FILES[0]).write_bytes(b"altered")
            with self.assertRaisesRegex(ValueError, "independent"):
                stage.restore(root, out, objects, pins, key)
            (pins / (key + ".json")).unlink()
            # A cached object's self-declared hashes never promote a hit.
            self.assertFalse(stage.restore(root, out, objects, pins, key))

if __name__ == "__main__":
    unittest.main()
