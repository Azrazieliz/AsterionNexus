#!/usr/bin/env python3
"""Host JNI smoke test for the production staging-directory adapter."""
import shutil
import subprocess
import sys
import tempfile
import unittest
from pathlib import Path

ROOT = Path(__file__).resolve().parents[1]
SOURCE = ROOT / "app/src/main"

HARNESS = r"""
package com.asterion.videoflow;
import java.nio.charset.StandardCharsets;
final class AsterionCwd {
    private native int cd(byte[] path);
    private static String cwd() throws Exception {
        Process pwd = new ProcessBuilder("/bin/pwd").start();
        String path = new String(pwd.getInputStream().readAllBytes(), StandardCharsets.UTF_8);
        if (pwd.waitFor() != 0) throw new AssertionError("pwd failed");
        return path.stripTrailing();
    }
    public static void main(String[] args) throws Exception {
        System.load(args[0]);
        AsterionCwd adapter = new AsterionCwd();
        String target = args[1];
        int result = adapter.cd(target.getBytes(StandardCharsets.UTF_8));
        if (result != 0 || !cwd().equals(target)) throw new AssertionError("Unicode path: " + result);
        if (adapter.cd((target + "\0missing").getBytes(StandardCharsets.UTF_8)) == 0
                || adapter.cd(new byte[0]) == 0 || adapter.cd(null) == 0 || !cwd().equals(target))
            throw new AssertionError("Invalid path changed the working directory");
    }
}
"""


@unittest.skipUnless(sys.platform == "linux" and shutil.which("cc") and shutil.which("javac"),
                     "Linux-host JNI smoke test requires gcc/clang and a JDK")
class DownloadStagingJni(unittest.TestCase):
    def test_exact_unicode_paths_and_no_nul_truncation(self):
        jdk = Path(shutil.which("javac")).resolve().parents[1]
        self.assertIn("encodeToByteArray(throwOnInvalidSequence=true)",
                      (SOURCE / "java/com/asterion/videoflow/AsterionCwd.kt").read_text())
        with tempfile.TemporaryDirectory() as work:
            root = Path(work).resolve()
            staging = root / "素材-🎬-é"
            staging.mkdir()
            library = root / "libasterioncwd.so"
            subprocess.run(["cc", "-Wall", "-Wextra", "-Werror", "-fPIC", "-shared",
                            "-I" + str(jdk / "include"), "-I" + str(jdk / "include/linux"),
                            str(SOURCE / "cpp/asterion_cwd.c"), "-o", str(library)], check=True)
            java = root / "AsterionCwd.java"
            java.write_text(HARNESS, encoding="utf-8")
            subprocess.run([str(jdk / "bin/javac"), "-d", work, str(java)], check=True)
            subprocess.run([str(jdk / "bin/java"), "-cp", work,
                            "com.asterion.videoflow.AsterionCwd", str(library), str(staging)],
                           check=True)


if __name__ == "__main__":
    unittest.main()
