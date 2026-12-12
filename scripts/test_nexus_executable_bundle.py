"""Private temporary wire tests only. No signing, native approval or APK production."""
import hashlib
import io
import json
from pathlib import Path
import tempfile
import unittest
import zipfile

import nexus_executable_bundle as bundle
import test_nexus_executable_pack as fixtures


class BundleTests(unittest.TestCase):
    def setUp(self):
        # Reuse the transport suite's synthetic, deliberately non-native corpus.
        f = fixtures.ExecutablePackTests()
        f.setUp()
        self.addCleanup(f.doCleanups)
        export = f.export()
        tmp = tempfile.TemporaryDirectory()
        self.addCleanup(tmp.cleanup)
        root = Path(tmp.name).resolve()
        folder = root / bundle.FOLDER
        folder.mkdir()
        self.pack = folder / Path(bundle.PACK).name
        self.grant = folder / Path(bundle.GRANT).name
        self.pack.write_bytes(f.output.read_bytes())
        observation = dict(task="wire-test-only", requestDigest="", truthDigest="", observedSeedDigest="",
                           instruments={})
        witness = {"schema": "nexus.pre-creator-observation/1", "creatorNamespace": f.rows[-1]["namespace"],
                   "seed": f.rows[5], "seedObservation": observation}
        frozen = dict(profile="K06", gate="G11", fixtures=["D23"], identity="wire-test-only",
                      requestDigest="", truthDigest="", workedEquations=[], instruments={})
        trust = {row["namespace"]: ["b" * 64] for row in f.rows[7:]}
        ceilings = dict.fromkeys(("work", "memory_bytes", "read_bytes", "output_bytes", "wall_nanos", "cpu_nanos"), 1048576)
        # Encoding shapes only. The native checker must reject this fixture.
        public = "3059301306072a8648ce3d020106082a8648ce3d03010703420004" + "01" * 64
        self.control = dict(schema="nexus.executable-pack-grant/1", packSha256=export["packSha256"],
                            manifestSha256=export["manifestSha256"],
                            opening=dict(trustedKeys=trust, resources=ceilings, maximumStoreBytes=1048576),
                            preCreator=dict(signed=json.dumps(witness), signatureDerHex="3006020101020101", checkerSpkiHex=public,
                                            frozen=frozen))
        self.env = {bundle.VARIABLES[0]: str(root), bundle.VARIABLES[1]: export["packSha256"]}
        self.write_control()

    def write_control(self):
        raw = json.dumps(self.control).encode()
        self.grant.write_bytes(raw)
        self.env[bundle.VARIABLES[2]] = hashlib.sha256(raw).hexdigest()

    def check(self, env, entries, compression=zipfile.ZIP_STORED):
        with io.BytesIO() as data:
            with zipfile.ZipFile(data, "w", compression) as archive:
                for name, value in entries.items():
                    archive.writestr(name, value)
            with zipfile.ZipFile(data) as archive:
                return bundle.receipt(bundle.verify(archive, env))

    def test_explicit_absence_is_not_a_bundle(self):
        self.assertEqual(self.check({}, {}), {"bundled": False})
        with self.assertRaises(ValueError):
            self.check({}, {bundle.PACK: self.pack.read_bytes()})
        with self.assertRaises(ValueError):
            bundle.receipt({bundle.GRANT: "x"})

    def test_complete_source_and_both_independent_pins_required(self):
        for key in bundle.VARIABLES:
            with self.assertRaises(ValueError):
                bundle.sources({k: v for k, v in self.env.items() if k != key})
        for key in bundle.VARIABLES[1:]:
            with self.assertRaises(ValueError):
                bundle.sources({**self.env, key: "a" * 64})
        (self.pack.parent / "unexpected.json").touch()
        with self.assertRaises(ValueError):
            bundle.sources(self.env)

    def test_exact_source_and_archive_pair_or_fail(self):
        entries = {bundle.PACK: self.pack.read_bytes(), bundle.GRANT: self.grant.read_bytes()}
        self.assertEqual(self.check(self.env, entries), {"bundled": True,
                         "packSha256": self.env[bundle.VARIABLES[1]], "grantSha256": self.env[bundle.VARIABLES[2]]})
        for key in entries:
            with self.assertRaises(ValueError):
                self.check(self.env, {key: entries[key]})
            with self.assertRaises(ValueError):
                self.check(self.env, {**entries, key: bytes(len(entries[key]))})
        with self.assertRaises(ValueError):
            self.check(self.env, entries, zipfile.ZIP_DEFLATED)
        with self.assertRaises(ValueError):
            self.check(self.env, {**entries, "assets/nexus-executables/extra.asterion": b""})

    def test_approved_transport_hash_cannot_replace_manifest_or_member_checks(self):
        data = bytearray(self.pack.read_bytes())
        data[-1] ^= 1
        self.pack.write_bytes(data)
        self.control["packSha256"] = self.env[bundle.VARIABLES[1]] = hashlib.sha256(data).hexdigest()
        self.write_control()
        with self.assertRaisesRegex(ValueError, "member"):
            bundle.sources(self.env)

    def test_private_or_unrelated_checker_material_and_invalid_limits_fail(self):
        self.control["preCreator"]["checkerSpkiHex"] = "00" * 32
        self.write_control()
        with self.assertRaisesRegex(ValueError, "P-256"):
            bundle.sources(self.env)
        self.control["opening"]["resources"]["work"] = True
        self.write_control()
        with self.assertRaisesRegex(ValueError, "resource"):
            bundle.sources(self.env)

    def test_release_only_build_and_signed_transfer_gates(self):
        gradle = (bundle.ROOT / "app/build.gradle.kts").read_text()
        self.assertIn('sourceSets.getByName("release").assets.srcDir(it)', gradle)
        self.assertIn('dependsOn(verifyExecutableBundle)', gradle)
        for key in bundle.VARIABLES[1:]:
            self.assertEqual(gradle.count(f'buildConfigField("String", "{key}"'), 2)
        signer = (bundle.ROOT / "scripts/deliver_interim_nexus_owner_windows.py").read_text()
        self.assertLess(signer.index("delivery.sign(unsigned)"), signer.index("bundle.verify(apk)"))
        self.assertLess(signer.index("bundle.verify(apk)"), signer.index("delivery.transfer(signed)"))

    def test_unrelated_motion_witness_and_extra_grant_fields_fail(self):
        witness = self.control["preCreator"]
        proof = json.loads(witness["signed"])
        proof["seed"]["profile"] = "K05"
        witness["signed"] = json.dumps(proof)
        self.write_control()
        with self.assertRaisesRegex(ValueError, "K06/E09"):
            bundle.sources(self.env)
        self.control["privateKey"] = "disallowed"
        self.write_control()
        with self.assertRaisesRegex(ValueError, "public receiver"):
            bundle.sources(self.env)


if __name__ == "__main__":
    unittest.main()
