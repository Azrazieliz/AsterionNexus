#!/usr/bin/env python3
"""Compile the production core JNI targets and inspect their host ELF segments."""
from pathlib import Path
import os
import shutil
import subprocess
import sys
import tempfile
import unittest


ROOT = Path(__file__).resolve().parents[1]
CMAKE = os.environ.get("NEXUS_CMAKE") or shutil.which("cmake")
JAVAC = shutil.which("javac")
READELF = shutil.which("readelf")
PAGE = 16 * 1024


@unittest.skipUnless(sys.platform == "linux" and CMAKE and JAVAC and READELF and shutil.which("cc"),
                     "requires a Linux host with CMake, CC, JDK and readelf")
class NexusJniPageAlignment(unittest.TestCase):
    def test_core_jni_load_segments(self):
        jni = Path(JAVAC).resolve().parents[1] / "include"
        with tempfile.TemporaryDirectory() as work:
            root = Path(work)
            source = root / "app/src/main/cpp"
            source.mkdir(parents=True)
            for name in ("CMakeLists.txt", "asterion_cwd.c", "nexus_first_files.c"):
                shutil.copyfile(ROOT / "app/src/main/cpp" / name, source / name)
            headers = root / "vendor/asterion-format/native/include"
            headers.mkdir(parents=True)
            shutil.copyfile(ROOT / "vendor/asterion-format/native/include/asterion.h", headers / "asterion.h")
            build = root / "build"
            subprocess.run([CMAKE, "-S", str(source), "-B", str(build),
                            f'-DCMAKE_C_FLAGS=-I"{jni}" -I"{jni / "linux"}"'],
                           check=True, stdout=subprocess.DEVNULL)
            subprocess.run([CMAKE, "--build", str(build), "--parallel", "1"],
                           check=True, stdout=subprocess.DEVNULL)
            for name in ("libasterioncwd.so", "libnexus_first_files.so"):
                with self.subTest(library=name):
                    lines = subprocess.check_output([READELF, "-W", "-l", str(build / name)], text=True)
                    segments = [fields for line in lines.splitlines()
                                if (fields := line.split()) and fields[0] == "LOAD"]
                    self.assertTrue(segments)
                    for segment in segments:
                        self.assertGreaterEqual(int(segment[-1], 16), PAGE)
                        self.assertEqual(int(segment[1], 16) % PAGE, int(segment[2], 16) % PAGE)


if __name__ == "__main__":
    unittest.main()
