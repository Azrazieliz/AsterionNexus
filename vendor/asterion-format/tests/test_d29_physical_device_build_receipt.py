"""Source regressions for the installed-APK preflight parser (no device required)."""
import hashlib
import importlib.util
import json
from pathlib import Path
import tempfile
import unittest
import warnings
import zipfile


_MODULE = Path(__file__).resolve().parents[1] / "native/qa/physical_device.py"
_SPEC = importlib.util.spec_from_file_location("d29_physical_device", _MODULE)
preflight = importlib.util.module_from_spec(_SPEC)
_SPEC.loader.exec_module(preflight)
_PACKAGER = importlib.util.spec_from_file_location("d29_packager", _MODULE.parents[1] / "android/package_qairt.py")
packager = importlib.util.module_from_spec(_PACKAGER)
_PACKAGER.loader.exec_module(packager)

_COMMIT = "4" * 40
_TREE = "5" * 40
_ARM64 = b"\x7fELF\x02\x01\x01" + bytes(9) + b"\x03\0\xb7\0" + b"bounded ARM64 payload"
_LIBS = {"libasterion_store.so", "libasterion_accel.so", "libQnnHtp.so", "libQnnHtpPrepare.so",
         "libQnnSystem.so", "libQnnHtpV81Stub.so", "libQnnHtpV81CalculatorStub.so"}
_DSP = {"libQnnHtpV81Skel.so", "libQnnHtpV81.so", "libQnnSystem.so"}


def row(name, payload):
    return {"name": name, "bytes": len(payload), "sha256": hashlib.sha256(payload).hexdigest()}


def manifest():
    return json.dumps({"schema": "asterion.qairt-dsp-assets/1", "architecture": "hexagon-v81",
                       "sdk": "2.50.40.260831", "archiveSha256": preflight.QAIRT_SHA256,
                       "files": [row(name, name.encode()) for name in sorted(_DSP)]}).encode()


def embedded():
    return {"schema": "asterion.phone-native-build/1", "profile": "phone",
            "qualificationFixtures": False, "sdkLicenseLocalPackagingAcknowledged": True,
            "sourceCheckpoint": {"commit": _COMMIT, "gitTree": _TREE, "scope": preflight.BUILD_SCOPE},
            "libraryReceipts": [{"abi": "arm64-v8a", **row(name, _ARM64)} for name in sorted(_LIBS)],
            "qairtDspManifestSha256": hashlib.sha256(manifest()).hexdigest()}


class PhysicalDeviceBuildReceiptTest(unittest.TestCase):
    def inspect(self, value, library=_ARM64, duplicate=False, corrupt=None, pin=None):
        with tempfile.TemporaryDirectory() as directory:
            apk = Path(directory) / "base.apk"
            with zipfile.ZipFile(apk, "w", compression=zipfile.ZIP_DEFLATED) as archive:
                archive.writestr(preflight.BUILD_ASSET, json.dumps(value))
                members = {"lib/arm64-v8a/" + name: _ARM64 for name in _LIBS}
                members[preflight.ARM64_LIBRARY] = library
                members.update({preflight.DSP_ROOT + name: name.encode() for name in _DSP})
                members[preflight.DSP_ROOT + "manifest.json"] = manifest()
                if corrupt:
                    members[corrupt] = members[corrupt][:-1] + b"!"
                for name, payload in members.items():
                    archive.writestr(name, payload)
                if duplicate:
                    with warnings.catch_warnings():
                        warnings.simplefilter("ignore", UserWarning)
                        archive.writestr(preflight.ARM64_LIBRARY, library)
            with apk.open("rb") as source:
                preflight._bounded_d29_directory(source, apk.stat().st_size)
                with zipfile.ZipFile(source) as archive:
                    expected = pin or hashlib.sha256(json.dumps(value).encode()).hexdigest()
                    return preflight._visible_d29_native_build(archive, "arm64-v8a", _COMMIT, expected)

    def test_exact_ordinary_receipt_and_visible_elf(self):
        value = embedded()
        self.assertEqual(self.inspect(value), {
            "embeddedBuildReceiptSha256": hashlib.sha256(json.dumps(value).encode()).hexdigest(),
            "sourceGitTree": _TREE,
            "nativeLibrarySha256": hashlib.sha256(_ARM64).hexdigest(),
            "nativeLibraryBytes": len(_ARM64), "nativeClosureVerified": True, "qualificationFixtures": False,
        })

    def test_declared_only_wrong_source_wrong_lib_and_duplicate_entry_are_not_proof(self):
        value = embedded()
        value.pop("sourceCheckpoint")
        with self.assertRaisesRegex(RuntimeError, "exact protected source"):
            self.inspect(value)
        value = embedded()
        value["sourceCheckpoint"]["commit"] = "6" * 40
        with self.assertRaisesRegex(RuntimeError, "exact protected source"):
            self.inspect(value)
        with self.assertRaisesRegex(RuntimeError, "differs from its embedded"):
            self.inspect(embedded(), _ARM64[:-1] + b"!")
        with self.assertRaisesRegex(RuntimeError, "ambiguous"):
            self.inspect(embedded(), duplicate=True)

    def test_exact_production_dependencies_and_independent_receipt_pin(self):
        for path in ("lib/arm64-v8a/libasterion_accel.so", "lib/arm64-v8a/libQnnSystem.so",
                     preflight.DSP_ROOT + "manifest.json", preflight.DSP_ROOT + "libQnnSystem.so"):
            with self.subTest(path=path), self.assertRaises(RuntimeError):
                self.inspect(embedded(), corrupt=path)
        with self.assertRaisesRegex(RuntimeError, "independent pin"):
            self.inspect(embedded(), pin="0" * 64)
        value = embedded()
        value["libraryReceipts"] = [row for row in value["libraryReceipts"] if row["name"] != "libasterion_accel.so"]
        with self.assertRaisesRegex(RuntimeError, "Missing ARM64"):
            self.inspect(value)
        for flag in (True, None, 0):
            with self.subTest(flag=flag), self.assertRaisesRegex(RuntimeError, "production"):
                self.inspect(dict(embedded(), qualificationFixtures=flag))

    def test_fixture_exports_must_match_the_actual_build_mode(self):
        for name, (ordinary, fixtures) in packager.RUNTIME_EXPORTS.items():
            def exported(symbol):
                return " 1: 0000000000010000 32 FUNC GLOBAL DEFAULT 12 " + symbol + "\n"
            normal = exported(ordinary)
            probes = "".join(map(exported, sorted(fixtures)))
            packager.verify_fixture_exports(name, normal, False)
            packager.verify_fixture_exports(name, normal + probes, True)
            for symbols, flag in ((normal + probes, False), (normal, True), (probes, True)):
                with self.subTest(name=name, flag=flag), self.assertRaises(SystemExit):
                    packager.verify_fixture_exports(name, symbols, flag)
