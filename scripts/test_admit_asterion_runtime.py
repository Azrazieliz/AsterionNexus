#!/usr/bin/env python3
"""Synthetic byte-level tests; no licensed SDK bytes or native execution."""
import hashlib
import io
from unittest import mock
import json
import re
from pathlib import Path
import struct
import tempfile
import unittest
import zipfile
import admit_asterion_runtime as a
import verify_nexus_apk_models as apk_guard


def initial_class(resolver=False, *, paired=None, verified=None, creator=None, laboratory=None, extended=None):
    """Java 8 fixture for method-table admission. No real implementation."""
    if paired is None:
        paired = a.paired_lowering_required()
    if verified is None:
        verified = paired and a.paired_verification_required()
    constants = []

    def u(n):
        return struct.pack(">H", n)

    def entry(tag, payload):
        constants.append(bytes([tag]) + payload)
        return len(constants)

    def utf(name):
        return entry(1, u(len(name)) + name)

    cls = entry(7, u(utf(b"org/asterion/runtime/" + (b"InitialResolverBinding" if resolver else b"InitialAcquisition"))))
    sup = entry(7, u(utf(b"java/lang/Object")))
    code = utf(b"Code")
    methods = {
        b"expandArchitecture": b"([B[B)[B",
        b"verifyPortableJournal": b"([B[B[B[BLjava/security/PublicKey;[B)[[B",
        b"advance": b"([B[B[B[BLjava/security/PublicKey;)[B",
        b"advanceStored": b"([B[B[B[BLjava/security/PublicKey;Ljava/io/File;J)[B",
        b"advanceRefinedStored": b"([B[B[B[BLjava/security/PublicKey;Ljava/io/File;J[B[B[B[BLjava/io/File;)[B",
        b"advanceRecoveredStored": b"([B[B[B[BLjava/security/PublicKey;Ljava/io/File;J[B[B)[B",
        b"verifyStored": b"([B[B[B[BLjava/security/PublicKey;Ljava/io/File;J)V",
        b"continueStored": b"([B[B[B[BLjava/security/PublicKey;Ljava/io/File;J[B)[B",
        b"inspectFirstStored": b"([B[B[B[BLjava/security/PublicKey;Ljava/io/File;J)[B",
        b"lowerFirstStored": b"([B[B[B[BLjava/security/PublicKey;Ljava/io/File;JLjava/lang/String;JJLjava/lang/String;Ljava/io/OutputStream;)[B",
        b"verifyFirstStored": b"([B[B[B[BLjava/security/PublicKey;Ljava/io/File;J[B[B[B[BLjava/security/PublicKey;[B[BLjava/security/PublicKey;)[B",

        b"expand0": b"([B[B)[B",
        b"advance0": b"([B[B[B)[B",
        b"stored0": b"([B[B[B[BJZ)[B",
        b"refined0": b"([B[B[B[BJ[B[B[B)[B",
        b"recovered0": b"([B[B[B[BJ[B)[B",
        b"sequence0": b"([B[B[B[BJ[B)[B",
        b"genesis0": b"([B[B[B[BJ[BJJ[BLjava/io/OutputStream;[[B)[B",
        b"checked": b"([B[BILjava/security/PublicKey;)[B",
    }
    if not resolver and (a.laboratory_required() if laboratory is None else laboratory):
        methods[b"evaluateLaboratory"] = b"([B[B[B[BLjava/security/PublicKey;Ljava/io/File;J[B[B)[B"
        methods[b"laboratoryEvaluate0"] = b"([B[B[B[BJ[B)[B"
    if not resolver and (a.extended_initial_required() if extended is None else extended):
        voice = b"[B[B[B[BLjava/io/File;J[B[B[B[BLjava/io/File;JLjava/security/PublicKey;"
        recovery = b"Ljava/io/File;JLjava/lang/String;Ljava/lang/String;Ljava/lang/String;Ljava/lang/String;"
        methods.update({
            b"initialDirectCreatorSchema": b"()Ljava/lang/String;",
            b"textFoundationCompatible": b"([B[B)Z",
            b"advanceTextFoundationStored": b"([B[B[B[BLjava/security/PublicKey;Ljava/io/File;J[B[B[B[BLjava/io/File;)[B",
            b"observeRawRecognitionApertures": b"([B[B[B[BLjava/security/PublicKey;Ljava/io/File;J[B[B)[B",
            b"inspectVoiceSuccessorStored": b"(" + voice + b")[B",
            b"lowerVoiceSuccessorStored": b"(" + voice + b"Ljava/lang/String;JJLjava/io/OutputStream;)[B",
            b"verifyVoiceSuccessorStored": b"(" + voice + b"Ljava/lang/String;J[B)[B",
            b"recoverVoiceSuccessorStored": b"(" + voice + recovery + b")[B",
            b"recoverVoiceSuccessorPortable": b"(" + voice + b"Ljava/security/PublicKey;" + recovery + b")[B",
            b"textFoundationCompatible0": b"([B[B)Z",
            b"voiceSuccessor0": b"([B[B[BJ[B[B[BJ[B[BJJLjava/io/OutputStream;[B)[B",
            b"voiceSuccessorRecovery0": b"([B[B[BJ[B[B[BJ[B[BJ[B[B[B[B[BZ)[B",
        })
    if not resolver and (creator if creator is not None else a.creator_required()):
        methods[b"initialImageProjectionSchema"] = b"()Ljava/lang/String;"
    if resolver:
        methods = {b"inspectPairedStored": b"([B[B[B[BLjava/security/PublicKey;Ljava/io/File;J[B[B[B[BLjava/security/PublicKey;Ljava/io/File;J[B[BLjava/security/PublicKey;)[B"}
        if paired:
            methods[b"lowerPairedStored"] = (
                b"([B[B[B[BLjava/security/PublicKey;Ljava/io/File;J"
                b"[B[B[B[BLjava/security/PublicKey;Ljava/io/File;J"
                b"[B[BLjava/security/PublicKey;Ljava/io/OutputStream;)[B")
            methods[b"lower0"] = b"([B[B[BJ[B[B[BJ[B[B[BLjava/io/OutputStream;)[B"
        if verified:
            methods[b"verifyPairedStored"] = (
                b"([B[B[B[BLjava/security/PublicKey;Ljava/io/File;J"
                b"[B[B[B[BLjava/security/PublicKey;Ljava/io/File;J"
                b"[B[BLjava/security/PublicKey;[B[B[B[B)[B")
            methods[b"verify0"] = b"([B[B[BJ[B[B[BJ[B[B[B[B[B)[B"
        if creator if creator is not None else a.creator_required():
            args = (b"([B[B[B[BLjava/security/PublicKey;Ljava/io/File;J"
                    b"[B[B[B[BLjava/security/PublicKey;Ljava/io/File;J"
                    b"[B[BLjava/security/PublicKey;[B[B[BLjava/security/PublicKey;")
            methods[b"lowerOperationalCreatorStored"] = (
                b"([B[B[B[BLjava/security/PublicKey;Ljava/io/File;J"
                b"[B[B[B[BLjava/security/PublicKey;Ljava/io/File;J"
                b"[B[BLjava/security/PublicKey;Ljava/io/OutputStream;)[B")
            methods[b"lowerCreatorStored"] = args + b"Ljava/io/OutputStream;)[B"
            methods[b"verifyCreatorStored"] = args + b"[B[B[B[B)[B"
            methods[b"creator0"] = b"([B[B[BJ[B[B[BJ[B[B[BLjava/io/OutputStream;[B[B[[B)[B"
    rows = []
    for name, desc in methods.items():
        native = name.endswith(b"0")
        flags = 0x10a if native else 0x09
        if name == b"checked":
            flags = 0x08 if paired else 0x0a
        row = struct.pack(">HHHH", flags, utf(name), utf(desc), 0 if native else 1)
        if not native:
            instr = b"\xb1" if desc.endswith(b"V") else (b"\x03\xac" if desc.endswith(b"Z") else b"\x01\xb0")
            raw = struct.pack(">HHI", 1, 24, len(instr)) + instr + bytes(4)
            row += struct.pack(">HI", code, len(raw)) + raw
        rows.append(row)
    return (bytes.fromhex("cafebabe00000034") + u(len(constants) + 1) + b"".join(constants)
            + struct.pack(">HHHHHH", 0x31, cls, sup, 0, 0, len(rows)) + b"".join(rows) + u(0))


EXPORTS = ("expand0", "advance0", "stored0", "refined0", "recovered0", "sequence0", "genesis0")


def current_exports():
    return (EXPORTS + (("laboratoryEvaluate0",) if a.laboratory_required() else ()) +
            (("textFoundationCompatible0", "voiceSuccessor0", "voiceSuccessorRecovery0")
             if a.extended_initial_required() else ()))


def tiny_store(machine=183, *, exports=None, info=0x12, other=0, section=1, load=5,
               resolver_exports=None):
    """ELF dynamic metadata only. Contains no executable instructions."""
    data = bytearray(4096)
    struct.pack_into("<16sHHIQQQIHHHHHH", data, 0, b"\x7fELF\x02\x01\x01",
                     3, machine, 1, 0, 64, 3000, 0, 64, 56, 2, 64, 4, 0)
    struct.pack_into("<IIQQQQQQ", data, 64, 1, load, 0, 0, 0, len(data), len(data), 4096)
    struct.pack_into("<IIQQQQQQ", data, 120, 2, 4, 320, 320, 320, 80, 80, 8)
    strings = bytearray(b"\0")
    if exports is None:
        exports = current_exports()
    if resolver_exports is None:
        resolver_exports = tuple(name.decode() for name in a.resolver_contract()[1])
    symbols = ["InitialAcquisition_" + name for name in exports]
    symbols.extend("InitialResolverBinding_" + name for name in resolver_exports)
    for i, method in enumerate(symbols):
        struct.pack_into("<IBBHQQ", data, 512 + 24*(i + 1), len(strings), info, other, section, 256 + 4*i, 4)
        strings.extend(b"Java_org_asterion_runtime_" + method.encode() + b"\x00")
    data[1024:1024+len(strings)] = strings
    for i, (tag, value) in enumerate([(5, 1024), (6, 512), (10, len(strings)), (11, 24), (0, 0)]):
        struct.pack_into("<QQ", data, 320 + 16*i, tag, value)
    sections = [(1, 6, 256, 64, 0, 0), (11, 2, 512, 24*(len(symbols) + 1), 3, 24),
                (3, 2, 1024, len(strings), 0, 0)]
    for i, (typ, flags, off, length, link, stride) in enumerate(sections, 1):
        struct.pack_into("<IIQQQQIIQQ", data, 3000 + 64*i, 0, typ, flags, off, off, length, link, 1, 8, stride)
    return bytes(data)


class NativeHandoffTests(unittest.TestCase):
    def setUp(self):
        self.manifest = b"<manifest/>"
        substitute = mock.patch.object(a, "MANIFEST_SHA", hashlib.sha256(self.manifest).hexdigest())
        substitute.start()
        self.addCleanup(substitute.stop)

    def select_test_pin(self, commit="c"*40, tree="e"*40):
        # Substitute the test harness's compiled-in source identity, never a
        # flag on the artifact or a caller-controlled downgrade parameter.
        return mock.patch.multiple(a, FILES_COMMIT=commit, FILES_TREE=tree,
                                   CHECKPOINT={**a.CHECKPOINT, "commit": commit, "gitTree": tree})

    def make(self, root, omit=None, tamper=None, extra=None, *, change=None,
             omit_class=None, abi=183, manifest=None, receipt_suffix=b"", initial=None,
             store=None, x86_store=None, resolver=None, jar_extra=None, deflate=False):
        data = b"\x7fELF\x02\x01\x01" + bytes(9) + bytes((3, 0, abi, 0)) + b"synthetic"
        sha = hashlib.sha256(data).hexdigest()
        members = {"jni/arm64-v8a/" + n: data for n in a.QNN | a.RUNTIME}
        members["jni/arm64-v8a/libasterion_store.so"] = tiny_store(abi) if store is None else store
        if x86_store is not None:
            members["jni/x86_64/libasterion_store.so"] = x86_store
            members["jni/x86_64/libasterion_accel.so"] = data[:18] + bytes((62, 0)) + data[20:]
        libs = [{"abi": n.split("/")[1], "name": n.split("/")[2], "bytes": len(payload),
                 "sha256": hashlib.sha256(payload).hexdigest()} for n, payload in sorted(members.items())]
        receipt = {"schema": "asterion.phone-native-build/1", "nativeApi": 26,
                   "profile": "phone" if x86_store is None else "ndk",
                   "cargoLockSha256": a.LOCK_SHA, "androidJavaPlatformSha256": "a"*64, "driverSourceDigest": "b"*64,
                   "apkSigningIdentity": "host-owned; not changed by this AAR build",
                   "qualification": "artifact identity and ELF closure only; no runtime competence established",
                   "sdkLicenseLocalPackagingAcknowledged": True, "libraryReceipts": libs,
                   "sourceCheckpoint": dict(a.CHECKPOINT), "qualificationFixtures": False}
        dsp = {"schema": "asterion.qairt-dsp-assets/1", "architecture": "hexagon-v81",
               "sdk": "2.50.40.260831", "archiveSha256": a.QAIRT_SHA,
               "files": [{"name": n, "bytes": len(data), "sha256": sha} for n in sorted(a.DSP)]}
        encoded = json.dumps(dsp).encode()
        receipt["qairtDspManifestSha256"] = hashlib.sha256(encoded).hexdigest()
        if change:
            change(receipt)
        raw = json.dumps(receipt).encode()
        (root / a.FILES[1]).write_bytes(raw)
        jar = io.BytesIO()
        with zipfile.ZipFile(jar, "w") as classes:
            classes.writestr("META-INF/", b"")
            classes.writestr("META-INF/MANIFEST.MF", b"Manifest-Version: 1.0\r\n\r\n")
            classes.writestr("org/asterion/runtime/", b"")
            if jar_extra:
                classes.writestr(jar_extra, b"unbound")
            for name in a.BRIDGE_CLASSES - {omit_class}:
                payload = bytes.fromhex("cafebabe00000034") + b"synthetic"
                if name == "InitialAcquisition":
                    payload = initial_class() if initial is None else initial
                if name == "InitialResolverBinding":
                    payload = initial_class(resolver=True) if resolver is None else resolver
                classes.writestr("org/asterion/runtime/" + name + ".class", payload)
        compression = zipfile.ZIP_DEFLATED if deflate else zipfile.ZIP_STORED
        with zipfile.ZipFile(root / a.FILES[0], "w", compression=compression) as z:
            z.writestr("META-INF/", b"")
            z.writestr("META-INF/MANIFEST.MF", b"Manifest-Version: 1.0\r\n\r\n")
            z.writestr("assets/asterion/", b"")
            z.writestr("classes.jar", jar.getvalue())
            z.writestr("AndroidManifest.xml", self.manifest if manifest is None else manifest)
            z.writestr(a.RECEIPT_ASSET, raw + receipt_suffix)
            z.writestr("assets/asterion/qairt/v81/manifest.json", encoded)
            members.update({"assets/asterion/qairt/v81/" + n: data for n in a.DSP})
            for name, payload in members.items():
                if name != omit:
                    z.writestr(name, b"tampered!" if name == tamper else payload)
            if extra:
                z.writestr(extra, data)
        return receipt

    def test_laboratory_requires_exact_public_descriptor_and_native_export(self):
        if not a.laboratory_required():
            self.skipTest("historical external source")
        with tempfile.TemporaryDirectory() as d:
            root = Path(d)
            for bad in (initial_class(laboratory=False),
                        initial_class().replace(b"evaluateLaboratory", b"evaluateLaboratorX")):
                with self.assertRaisesRegex(ValueError, "method descriptors"):
                    a.verify_aar(root, self.make(root, initial=bad), "phone")
            with self.assertRaisesRegex(ValueError, "JNI"):
                a.verify_aar(root, self.make(root, store=tiny_store(exports=EXPORTS)), "phone")

    def test_current_foundation_voice_and_raw_observation_methods_are_exact(self):
        if not a.extended_initial_required():
            self.skipTest("historical external source")
        good=initial_class()
        a.verify_initial_class(good)
        with self.assertRaisesRegex(ValueError, "method descriptors"):
            a.verify_initial_class(initial_class(extended=False))
        for name in tuple(a.EXTENDED_INITIAL_PUBLIC)+tuple(a.EXTENDED_INITIAL_NATIVE):
            with self.subTest(name=name), self.assertRaisesRegex(ValueError, "method descriptors"):
                a.verify_initial_class(good.replace(name, name[:-1]+b"X"))
        for native in ("textFoundationCompatible0", "voiceSuccessor0", "voiceSuccessorRecovery0"):
            with self.subTest(native=native), tempfile.TemporaryDirectory() as d:
                root=Path(d)
                with self.assertRaisesRegex(ValueError, "JNI"):
                    a.verify_aar(root,self.make(root,store=tiny_store(exports=tuple(n for n in current_exports() if n!=native))),"phone")

    def test_exact_recorded_components(self):
        with tempfile.TemporaryDirectory() as d:
            root = Path(d)
            receipt = self.make(root)
            self.assertEqual(a.verify_aar(root, receipt, "phone"), a.sha(root / a.FILES[0]))

    def test_deflated_store_streams_once_then_inspects_verified_copy(self):
        counts = []
        original = zipfile.ZipExtFile.read

        def watch(stream, amount=-1):
            if stream.name.endswith("/libasterion_store.so"):
                self.assertTrue(0 < amount <= 1 << 20)
                block = original(stream, amount)
                counts.append(len(block))
                return block
            return original(stream, amount)

        with tempfile.TemporaryDirectory() as d:
            root = Path(d)
            image = tiny_store() + bytes((3 << 20) + 77)
            receipt = self.make(root, store=image, deflate=True)
            with mock.patch.object(zipfile.ZipExtFile, "read", watch), mock.patch.object(
                    zipfile.ZipExtFile, "seek", side_effect=AssertionError("deflated seek")):
                a.verify_aar(root, receipt, "phone")
            self.assertEqual(sum(counts), len(image))
            self.assertEqual(max(counts), 1 << 20)
            def rehash(receipt):
                for row in receipt["libraryReceipts"]:
                    if row["name"] == "libasterion_store.so":
                        row["sha256"] = hashlib.sha256(image[:-1] + b"!").hexdigest()

            receipt = self.make(root, store=image, deflate=True, change=rehash)
            with mock.patch.object(a, "verify_initial_exports") as inspect, self.assertRaisesRegex(ValueError, "SHA"):
                a.verify_aar(root, receipt, "phone")
            inspect.assert_not_called()

    def test_closed_aar_and_java_jar_reject_nonruntime_contents(self):
        for path in ("assets/asterion/private/selected-original.txt", *apk_guard.NEXUS_GRAPHS,
                     "assets/initial/E07.asterion", "jni/arm64-v8a/stage.bin", "libs/unused.jar",
                     "assets/./hidden", "assets//hidden", "assets/hidden/"):
            with self.subTest(path=path), tempfile.TemporaryDirectory() as d:
                root = Path(d)
                receipt = self.make(root, extra=path)
                with self.assertRaises(ValueError):
                    a.verify_aar(root, receipt, "phone")
        for path in ("org/asterion/runtime/evidence.txt", "assets/retained-source.bin",
                     "org/another/Misplaced.class", "org/asterion/runtime/../Other.class"):
            with self.subTest(jar=path), tempfile.TemporaryDirectory() as d:
                root = Path(d)
                receipt = self.make(root, jar_extra=path)
                with self.assertRaisesRegex(ValueError, "classes.jar"):
                    a.verify_aar(root, receipt, "phone")
        with tempfile.TemporaryDirectory() as d:
            root = Path(d)
            receipt = self.make(root, jar_extra="org/asterion/runtime/Evidence.class")
            with self.assertRaisesRegex(ValueError, "runtime class"):
                a.verify_aar(root, receipt, "phone")

    def test_only_exact_nexus_graphs_and_admitted_aar_assets_can_ship(self):
        graphs = apk_guard.NEXUS_GRAPHS
        self.assertIn(apk_guard.WRITING_GRAPH, graphs)
        self.assertIn(apk_guard.SOUND_GRAPH, graphs)
        self.assertIn(apk_guard.VOICE_GRAPH, graphs)
        self.assertIn(apk_guard.CREATOR_GRAPH, graphs)
        self.assertIn(apk_guard.IMAGE_GRAPH, graphs)
        self.assertIn(apk_guard.RADIOMETRIC_GRAPH, graphs)
        self.assertIn(apk_guard.GEOMETRY_GRAPH, graphs)
        self.assertIn(apk_guard.ANIMATION_GRAPH, graphs)
        self.assertIn(apk_guard.RECOGNITION_GRAPH, graphs)
        self.assertEqual(len({pin for _, pin in graphs.values()}), len(graphs))
        sources = {name: apk_guard.APP / name.removeprefix("assets/") for name in apk_guard.ALL_NEXUS_GRAPH_PINS}
        for name, (title, pin) in graphs.items():
            directory=apk_guard.ROOT / "app/src/main/java/com/asterion/nexus"
            # Display labels changed as the retained architecture bank grew.
            # Verify the actual authoritative source binding, not a filename
            # mechanically manufactured from the human-readable graph title.
            if title.startswith("Writing"):
                intake=(directory/"NexusWritingGraphProfiles.kt").read_text(encoding="utf-8")
                asset=name.removeprefix("assets/asterion/")
                match=re.fullmatch(r"writing(-library)?-graphs-(v[0-9]+)\.json",asset)
                self.assertIsNotNone(match)
                library,version=match.groups()
                pairs=re.findall(r'"(v[0-9]+)",[0-9,]+,\s*"([a-f0-9]{64})",\d+,\s*"([a-f0-9]{64})"',intake)
                self.assertEqual([pin],[raw if library else full for v,full,raw in pairs if v==version])
                self.assertIn('"asterion/writing-graphs-$version.json"',intake)
                self.assertIn('"asterion/writing-library-graphs-$version.json"',intake)
            elif title.startswith("Recognition") and title!="Recognition legacy" or title=="Wider 2D recognition":
                intake=(directory/"NexusE08CapacityTiers.kt").read_text(encoding="utf-8")
                pairs=re.findall(r'Tier\("[^"]+","([^"]+)","([^"]+)","([a-f0-9]{64})","([a-f0-9]{64})"',intake)
                asset=name.removeprefix("assets/asterion/")
                self.assertEqual([pin],[digest for full,raw,full_sha,raw_sha in pairs
                    for candidate,digest in ((full,full_sha),(raw,raw_sha)) if candidate==asset])
            else:
                location = {
                    "Voice Library 48 kHz": "NexusVoiceIntake.kt",
                    "Recognition legacy": "NexusRecognitionIntake.kt",
                }.get(title,"NexusCreatorIntake.kt" if title.startswith("Creator") else f"Nexus{title}Intake.kt")
                intake=(directory/location).read_text(encoding="utf-8")
                self.assertIn('"' + pin + '"', intake)
                self.assertIn('"' + name.removeprefix("assets/") + '"', intake)
            self.assertEqual(a.sha(sources[name]), pin)
        upstream = {a.RECEIPT_ASSET: (1, "0"*64)}

        def run(*, missing=None, changed=None, extra=None, aar=None, unbound=None):
            raw = io.BytesIO()
            with zipfile.ZipFile(raw, "w") as z:
                z.writestr(a.RECEIPT_ASSET, b"1")
                for name, source in sources.items():
                    if name != missing:
                        data = source.read_bytes()
                        z.writestr(name, data[:-1] + b"!" if name == changed else data)
                z.writestr("assets/unrelated-feature.txt", b"left to its own gate")
                if extra:
                    z.writestr(extra, b"unbound")
            # This focused fixture is exactly the symbolic graphs + Files
            # receipt. Actual public-course manifest/shard admission and the
            # complete combined inventory have their own release tests.
            with mock.patch.object(apk_guard, "public_course_assets", return_value={}), zipfile.ZipFile(raw) as z:
                apk_guard.verify_asterion_assets(z, {k: v for k, v in sources.items() if k != unbound},
                                                {**upstream, aar: (1, "0"*64)} if aar else upstream)

        run()
        for name in graphs:
            for case in ("missing", "changed", "aar", "unbound"):
                with self.subTest(case=case, name=name), self.assertRaises(ValueError):
                    run(**{case: name})
        for extra in ("assets/asterion/E07.asterion", "assets/asterion/training/source.txt",
                      "assets/asterion/unapproved-graphs.json"):
            with self.subTest(extra=extra), self.assertRaises(ValueError):
                run(extra=extra)

    def test_java_binding_rejects_wrong_owner_signature_or_old_class(self):
        cls = initial_class()
        variants = [
            cls.replace(b"InitialAcquisition", b"InitialAcquisitioX"),
            cls.replace(b"sequence0", b"sequenXe0"),
            cls.replace(b"continueStored", b"continueStoreX"),
            cls.replace(b"expandArchitecture", b"expandArchitecturX"),
            cls.replace(b"verifyPortableJournal", b"verifyPortableJournaX"),
            cls.replace(b"advanceRefinedStored", b"advanceRefinedStoreX"),
            cls.replace(b"advanceRecoveredStored", b"advanceRecoveredStoreX"),
            cls.replace(b"([B[B[B[BJ[B)[B", b"([B[B[B[BJ[I)[B"),
            cls.replace(b"Ljava/io/File;J", b"Ljava/io/File;I"),
            cls.replace(b"\x01\x0a", b"\x00\x0a"),
            cls[:-1],
        ]
        for i, bad in enumerate(variants):
            with self.subTest(case=i), tempfile.TemporaryDirectory() as d:
                self.assertNotEqual(bad, cls)
                receipt = self.make(Path(d), initial=bad)
                with self.assertRaisesRegex(ValueError, "InitialAcquisition"):
                    a.verify_aar(Path(d), receipt, "phone")

    def test_rehashed_store_must_export_every_real_function(self):
        for name in current_exports():
            # A matching stray byte string and a fresh SHA cannot replace a definition.
            data = tiny_store(exports=[x for x in current_exports() if x != name])
            data += b"Java_org_asterion_runtime_InitialAcquisition_" + name.encode() + b"\0"
            with self.subTest(name=name), tempfile.TemporaryDirectory() as d:
                receipt = self.make(Path(d), store=data)
                with self.assertRaisesRegex(ValueError, "Missing linked InitialAcquisition"):
                    a.verify_aar(Path(d), receipt, "phone")

    def test_unmapped_undefined_hidden_and_malformed_exports(self):
        detached = bytearray(tiny_store())
        struct.pack_into("<Q", detached, 344, 768)  # DT_SYMTAB no longer points at .dynsym
        for i, bad in enumerate((tiny_store(info=0x11), tiny_store(info=2), tiny_store(other=2),
                                 tiny_store(section=0), tiny_store(load=4), tiny_store(exports=current_exports()+("stored0",)),
                                 tiny_store(exports=current_exports()+("other",)), detached, tiny_store()[:3050])):
            with self.subTest(case=i), self.assertRaises(ValueError):
                a.verify_initial_exports(io.BytesIO(bad), len(bad), 183)

    def test_every_ndk_abi_requires_the_current_binding(self):
        with tempfile.TemporaryDirectory() as d:
            root = Path(d)
            receipt = self.make(root, x86_store=tiny_store(62))
            self.assertEqual(a.verify_aar(root, receipt, "ndk"), a.sha(root / a.FILES[0]))
            for args in ({"x86_store": tiny_store(62, exports=EXPORTS[:2])},
                         {"x86_store": tiny_store(62), "store": tiny_store(exports=EXPORTS[:2])}):
                receipt = self.make(root, **args)
                with self.assertRaisesRegex(ValueError, "Missing linked InitialAcquisition"):
                    a.verify_aar(root, receipt, "ndk")

    def test_genesis_resolver_requires_the_exact_paired_public_method(self):
        cls = initial_class(resolver=True)
        for invalid in (cls.replace(b"inspectPairedStored", b"inspectPairedStoreX"),
                        cls.replace(b"Ljava/io/File;J", b"Ljava/io/File;I"),
                        initial_class()):
            with self.subTest(case=invalid[:8]), tempfile.TemporaryDirectory() as d:
                receipt = self.make(Path(d), resolver=invalid)
                with self.assertRaisesRegex(ValueError, "InitialAcquisition"):
                    a.verify_aar(Path(d), receipt, "phone")

    def test_exact_inspection_only_pin_is_not_a_downgrade_for_other_sources(self):
        old_commit, old_tree = a.INSPECTION_ONLY_PAIR
        old = dict(initial=initial_class(paired=False, creator=False, laboratory=False, extended=False), resolver=initial_class(True, paired=False, creator=False),
                   store=tiny_store(exports=EXPORTS, resolver_exports=()))
        with tempfile.TemporaryDirectory() as d:
            root = Path(d)
            with self.select_test_pin(old_commit, old_tree):
                receipt = self.make(root, **old)
                self.assertEqual(a.verify_aar(root, receipt, "phone"), a.sha(root / a.FILES[0]))
                for extra in (dict(resolver=initial_class(True, paired=True)),
                              dict(store=tiny_store(resolver_exports=("lower0",)))):
                    with self.assertRaises(ValueError):
                        a.verify_aar(root, self.make(root, **(old | extra)), "phone")
            for commit, tree in ((old_commit, "e"*40), ("c"*40, old_tree), ("c"*40, "e"*40)):
                with self.select_test_pin(commit, tree), self.subTest(commit=commit, tree=tree):
                    with self.assertRaisesRegex(ValueError, "source checkpoint"):
                        a.verify_aar(root, receipt, "phone")
                    with self.assertRaisesRegex(ValueError, "method descriptors"):
                        a.verify_aar(root, self.make(root, **old), "phone")

    def test_private_e05_pair_requires_both_java_signatures_and_callable_checked(self):
        with self.select_test_pin(*a.LOWERING_ONLY_PAIR), tempfile.TemporaryDirectory() as d:
            root = Path(d)
            cls = initial_class(True, paired=True)
            for invalid in (initial_class(True, paired=False),
                            cls.replace(b"lowerPairedStored", b"lowerPairedStoreX"),
                            cls.replace(b"lower0", b"loweX0"),
                            cls.replace(b"[B[B[BJ", b"[B[B[BI"),
                            cls.replace(b"PublicKey;Ljava/io/OutputStream;", b"PublicKey;Ljava/io/OutputStreax;"),
                            cls.replace(b"inspectPairedStored", b"inspectPairedStoreX"),
                            cls.replace(b"\x01\x0a", b"\x01\x09")):
                self.assertNotEqual(cls, invalid)
                with self.subTest(resolver=hashlib.sha256(invalid).hexdigest()), self.assertRaises(ValueError):
                    a.verify_aar(root, self.make(root, resolver=invalid), "phone")
            with self.assertRaisesRegex(ValueError, "method descriptors"):
                a.verify_aar(root, self.make(root, initial=initial_class(paired=False)), "phone")

    def test_private_e05_pair_requires_a_distinct_mapped_lower0_on_each_abi(self):
        with self.select_test_pin(*a.LOWERING_ONLY_PAIR), tempfile.TemporaryDirectory() as d:
            root = Path(d)
            for machine in (183, 62):
                good = tiny_store(machine, resolver_exports=("lower0",))
                kwargs = {"store": good} if machine == 183 else {"x86_store": good}
                profile = "phone" if machine == 183 else "ndk"
                receipt = self.make(root, **kwargs)
                self.assertEqual(a.verify_aar(root, receipt, profile), a.sha(root / a.FILES[0]))
                bad = [tiny_store(machine, resolver_exports=()) +
                       b"Java_org_asterion_runtime_InitialResolverBinding_lower0\0",
                       tiny_store(machine, resolver_exports=("lower0", "lower0")),
                       tiny_store(machine, resolver_exports=("lower0__wrong",)),
                       tiny_store(machine, exports=EXPORTS + ("lower0",), resolver_exports=())]
                # Mutate only the first resolver symbol, not acquisition.
                for offset, fmt, value in ((4, "B", 2), (5, "B", 2), (6, "H", 0), (8, "Q", 1024)):
                    broken = bytearray(good)
                    struct.pack_into("<" + fmt, broken, 512 + (len(EXPORTS) + 1) * 24 + offset, value)
                    bad.append(bytes(broken))
                for i, raw in enumerate(bad):
                    with self.subTest(machine=machine, case=i), self.assertRaisesRegex(ValueError, "JNI"):
                        variants = {"store": raw} if machine == 183 else {"x86_store": raw}
                        a.verify_aar(root, self.make(root, **variants), profile)

    def test_verifier_requires_exact_public_descriptor_and_distinct_mapped_native_export(self):
        with self.select_test_pin(), tempfile.TemporaryDirectory() as d:
            root = Path(d)
            cls = initial_class(True)
            receipt = self.make(root)
            self.assertEqual(a.verify_aar(root, receipt, "phone"), a.sha(root / a.FILES[0]))
            for args in (
                {"resolver": initial_class(True, verified=False)},
                {"resolver": cls.replace(b"verifyPairedStored", b"verifyPairedStoreX")},
                {"resolver": cls.replace(b"verify0", b"verifX0")},
                {"store": tiny_store(resolver_exports=("lower0",))},
                {"store": tiny_store(resolver_exports=("verify0", "verify0"))},
                {"x86_store": tiny_store(62, resolver_exports=("lower0",))},
            ):
                with self.subTest(case=tuple(args)), self.assertRaises(ValueError):
                    a.verify_aar(root, self.make(root, **args), "ndk" if "x86_store" in args else "phone")
        # A new verifier may not be spliced into the previously qualified
        # lower-only Java or ELF surface even though the old functions remain.
        with self.select_test_pin(*a.LOWERING_ONLY_PAIR), tempfile.TemporaryDirectory() as d:
            root = Path(d)
            for args in ({"resolver": initial_class(True, verified=True)},
                         {"store": tiny_store(resolver_exports=("lower0", "verify0"))}):
                with self.assertRaises(ValueError):
                    a.verify_aar(root, self.make(root, **args), "phone")

    def test_creator_is_bound_to_both_pins_and_requires_exact_java_and_mapped_native(self):
        new = ("1"*40, "2"*40)
        with mock.patch.object(a, "CREATOR_PAIR", new), tempfile.TemporaryDirectory() as d:
            root = Path(d)
            for pins in ((new[0], "3"*40), ("4"*40, new[1])):
                with self.select_test_pin(*pins):
                    self.assertFalse(a.creator_required())
                    with self.assertRaises(ValueError):
                        a.verify_aar(root, self.make(root, resolver=initial_class(True, creator=True)), "phone")
                    with self.assertRaises(ValueError):
                        a.verify_aar(root, self.make(root, store=tiny_store(
                            resolver_exports=("lower0", "verify0", "creator0"))), "phone")
            with self.select_test_pin(*new):
                self.assertTrue(a.creator_required())
                cls = initial_class(True)
                self.assertEqual(a.verify_aar(root, self.make(root, x86_store=tiny_store(62)), "ndk"),
                                 a.sha(root / a.FILES[0]))
                old = ("lower0", "verify0")
                for args in ({"resolver": initial_class(True, creator=False)},
                             {"resolver": cls.replace(b"lowerOperationalCreatorStored", b"lowerOperationalCreatorStoreX")},
                             {"resolver": cls.replace(b"lowerCreatorStored", b"lowerCreatorStoreX")},
                             {"resolver": cls.replace(b"verifyCreatorStored", b"verifyCreatorStoreX")},
                             {"resolver": cls.replace(b"[B[B[[B)[B", b"[B[B[[J)[B")},
                             {"store": tiny_store(resolver_exports=old)},
                             {"x86_store": tiny_store(62, resolver_exports=old)},
                             {"store": tiny_store(resolver_exports=old+("creator0", "creator0"))}):
                    with self.subTest(case=tuple(args)), self.assertRaises(ValueError):
                        a.verify_aar(root, self.make(root, **args), "ndk" if "x86_store" in args else "phone")

    def test_exact_record_reopens_and_old_retained_pins_fail(self):
        # Only the local checkout/SDK are substituted. Run the entire record
        # and prepared-NDK path, including every byte and ABI check, twice.
        with tempfile.TemporaryDirectory() as d, mock.patch.object(
                a, "pin", return_value=a.FILES_COMMIT), mock.patch.object(
                a, "source_lock", return_value=a.LOCK_SHA), mock.patch.object(
                a, "platform", return_value="a"*64):
            root = Path(d)
            self.make(root, x86_store=tiny_store(62))
            digest = a.sha(root / a.FILES[0])
            (root / a.FILES[2]).write_text(digest + "\n")
            a.record(root, root, "ndk")
            pins = {"ASTERION_ANDROID_HOST": "ndk",
                    "ASTERION_PREPARED_RUNTIME_AAR_SHA256": digest,
                    "ASTERION_PREPARED_RUNTIME_RECEIPT_SHA256": a.sha(root / a.FILES[1])}
            with mock.patch.dict(a.os.environ, pins, clear=True):
                record = a.verify_prepared_record(root, root, "ndk")
                self.assertEqual((record["sourceRevision"], record["sourceGitTree"]),
                                 (a.FILES_COMMIT, a.FILES_TREE))
                for key in ("ASTERION_PREPARED_RUNTIME_AAR_SHA256", "ASTERION_PREPARED_RUNTIME_RECEIPT_SHA256"):
                    with mock.patch.dict(a.os.environ, {key: "0"*64}), self.assertRaisesRegex(ValueError, "pins"):
                        a.verify_prepared_record(root, root, "ndk")
                for key in ("sourceRevision", "sourceGitTree"):
                    (root / a.FILES[3]).write_text(json.dumps({**record, key: "0"*40}))
                    with self.assertRaisesRegex(ValueError, "handoff differs"):
                        a.verify_prepared_record(root, root, "ndk")

    def test_missing_modified_or_additional_components(self):
        for args in ({"omit": "jni/arm64-v8a/libasterion_store.so"},
                     {"tamper": "assets/asterion/qairt/v81/libQnnHtpV81.so"},
                     {"extra": "jni/x86_64/libasterion_store.so"},
                     {"extra": "../bad.so"}):
            with tempfile.TemporaryDirectory() as d:
                root = Path(d)
                receipt = self.make(root, **args)
                with self.assertRaises((ValueError, KeyError)):
                    a.verify_aar(root, receipt, "phone")

    def test_source_tree_and_linked_mode_cannot_be_relabelled(self):
        changes = [
            lambda v: v.pop("sourceCheckpoint"),
            lambda v: v["sourceCheckpoint"].update(commit="1b1bc80aaef70f090361bf777487633ce5cd329c"),
            lambda v: v.pop("driverSourceDigest"),
            lambda v: v.update(androidJavaPlatformSha256="unknown"),
            lambda v: v.update(cargoLockSha256="0"*64),
            lambda v: v.update(apkSigningIdentity="different"),
            lambda v: v.update(qualification="passed"),
            lambda v: v["sourceCheckpoint"].update(commit="0"*40),
            lambda v: v["sourceCheckpoint"].update(gitTree="1"*40),
            lambda v: v["sourceCheckpoint"].update(scope="unchecked"),
            lambda v: v.pop("qualificationFixtures"),
            lambda v: v.update(qualificationFixtures=True),
            lambda v: v.update(qualificationFixtures=0),
            lambda v: v.update(qairtDspManifestSha256="2"*64),
        ]
        for change in changes:
            with self.subTest(change=change), tempfile.TemporaryDirectory() as d:
                root = Path(d)
                receipt = self.make(root, change=change)
                with self.assertRaises(ValueError):
                    a.verify_aar(root, receipt, "phone")

    def test_exact_source_abi_bridge_and_raw_receipt(self):
        for kwargs in ({"manifest": b"different"}, {"omit_class": "NexusAcquisition"},
                       {"abi": 62}, {"receipt_suffix": b"\n"}):
            with self.subTest(**kwargs), tempfile.TemporaryDirectory() as d:
                root = Path(d)
                receipt = self.make(root, **kwargs)
                with self.assertRaises(ValueError):
                    a.verify_aar(root, receipt, "phone")
        with self.assertRaises(ValueError):
            a.parse_meta(b'{"qualificationFixtures":true,"qualificationFixtures":false}')

    def test_source_admission_rejects_dirty_or_different_vendored_tree(self):
        pin = a.FILES_TREE.encode()
        exact = b"040000 tree " + pin + b"\tvendor/asterion-format"
        with mock.patch.multiple(a, FILES_COMMIT=a.FILES_TREE, FILES_TREE=a.FILES_TREE):
            with mock.patch.dict(a.os.environ, {"ASTERION_EXPECTED_SOURCE_REVISION": a.FILES_TREE}):
                with mock.patch.object(a, "git", side_effect=[pin, exact, b""]):
                    self.assertEqual(a.pin(Path(".")), a.FILES_TREE)
                for rows in ([b"0"*40], [pin, b"160000 commit " + pin],
                             [pin, exact, b" M vendor/asterion-format/native/src/lib.rs"]):
                    with mock.patch.object(a, "git", side_effect=rows), self.assertRaises(ValueError):
                        a.pin(Path("."))

    def test_historical_source_admission_rejects_non_gitlink_and_local_repin(self):
        old = "879e395ecad4913d763a0c180c735c4b5676b1a1"
        tree = "be60d6ca24a17cbcc79d7309b2c24e3198eddda7"
        with mock.patch.multiple(a, FILES_COMMIT=old, FILES_TREE=tree):
            self._check_historical_gitlink()

    def _check_historical_gitlink(self):
        pin = a.FILES_COMMIT.encode()
        exact = b"160000 commit " + pin + b"\tvendor/asterion-format"
        staged = b"160000 " + pin + b" 0\tvendor/asterion-format"
        with mock.patch.dict(a.os.environ, {"ASTERION_EXPECTED_SOURCE_REVISION": a.FILES_COMMIT}):
            with mock.patch.object(a, "git", side_effect=[pin, exact, staged]):
                self.assertEqual(a.pin(Path(".")), a.FILES_COMMIT)
            for rows in ([b"0"*40], [pin, b"040000 tree " + pin], [pin, exact, b"staged change"]):
                with mock.patch.object(a, "git", side_effect=rows), self.assertRaises(ValueError):
                    a.pin(Path("."))

    def test_ndk_prepared_admission_requires_independent_pins(self):
        with tempfile.TemporaryDirectory() as d:
            root = Path(d)
            (root / a.FILES[0]).write_bytes(b"synthetic AAR")
            (root / a.FILES[1]).write_bytes(b"synthetic receipt")
            record = {"aarSha256": a.sha(root / a.FILES[0]), "receiptSha256": a.sha(root / a.FILES[1])}
            pins = {"ASTERION_ANDROID_HOST": "ndk",
                    "ASTERION_PREPARED_RUNTIME_AAR_SHA256": record["aarSha256"],
                    "ASTERION_PREPARED_RUNTIME_RECEIPT_SHA256": record["receiptSha256"]}
            with mock.patch.dict(a.os.environ, pins, clear=True), mock.patch.object(
                    a, "verify_record", return_value=record) as verify:
                self.assertEqual(a.verify_prepared_record(root, root, "ndk", initialize=True), record)
                verify.assert_called_once_with(root, root, "ndk", initialize=True)
                for key in pins:
                    with mock.patch.dict(a.os.environ, {key: ""}), self.assertRaises(ValueError):
                        a.verify_prepared_record(root, root, "ndk")
                (root / a.FILES[1]).write_bytes(b"changed receipt")
                with self.assertRaises(ValueError):
                    a.verify_prepared_record(root, root, "ndk")
            with mock.patch.object(a, "verify_record", return_value=record) as verify:
                self.assertEqual(a.verify_prepared_record(root, root, "phone"), record)
                verify.assert_called_once_with(root, root, "phone", initialize=False)

    def test_receipt_must_be_same_as_packaged(self):
        with tempfile.TemporaryDirectory() as d:
            root = Path(d)
            receipt = self.make(root)
            receipt["nativeApi"] = 35
            with self.assertRaises(ValueError):
                a.verify_aar(root, receipt, "phone")

if __name__ == "__main__":
    unittest.main()
