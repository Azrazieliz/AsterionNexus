"""Future independent conventional-output and retention boundary tests.

These tests build mathematical byte fixtures only when the separately
authorized test phase executes them. They are not acquired product files,
trained weights, operational demonstrations or competence acceptance evidence.
"""
import io
import json
import math
import struct
import tempfile
import unittest
import zipfile
import zlib
from hashlib import sha256
from pathlib import Path

from asterion.owned.contracts import Budget, OwnedFault
from asterion.owned.conformance import (Artifact, ActualArtifacts, png_schedule,
    decode_images, decode_png16, decode_expanded_rgba16, decode_ugoira, protected_pixels, safe_archive, decode_document)
from asterion.owned.independent_glb import IndependentGLB


def budget():
    return Budget(max_bytes=32 << 20, max_work=10_000_000, max_outputs=4 << 20)


def png_chunk(kind, data):
    return struct.pack(">I", len(data)) + kind + data + struct.pack(">I", zlib.crc32(kind + data) & 0xFFFFFFFF)


def png(pixel):
    return (b"\x89PNG\r\n\x1a\n" + png_chunk(b"IHDR", struct.pack(">IIBBBBB", 1, 1, 8, 6, 0, 0, 0))
            + png_chunk(b"IDAT", zlib.compress(b"\0" + bytes(pixel))) + png_chunk(b"IEND", b""))


class GLBBytes:
    def __init__(self):
        self.raw = bytearray()
        self.doc = {"asset": {"version": "2.0"}, "bufferViews": [], "accessors": []}

    def accessor(self, rows, *, component=5126, kind="VEC3"):
        while len(self.raw) % 4:
            self.raw.append(0)
        formats = {5121: "B", 5123: "H", 5125: "I", 5126: "f"}
        start = len(self.raw)
        for row in rows:
            self.raw.extend(struct.pack("<" + formats[component] * len(row), *row))
        view = len(self.doc["bufferViews"])
        self.doc["bufferViews"].append({"buffer": 0, "byteOffset": start, "byteLength": len(self.raw) - start})
        index = len(self.doc["accessors"])
        self.doc["accessors"].append({"bufferView": view, "componentType": component, "count": len(rows), "type": kind})
        return index

    def bytes(self):
        document = {**self.doc, "buffers": [{"byteLength": len(self.raw)}]}
        text = json.dumps(document, separators=(",", ":")).encode()
        text += b" " * (-len(text) % 4)
        raw = bytes(self.raw) + b"\0" * (-len(self.raw) % 4)
        return (b"glTF" + struct.pack("<II", 2, 12 + 8 + len(text) + 8 + len(raw))
                + struct.pack("<II", len(text), 0x4E4F534A) + text
                + struct.pack("<II", len(raw), 0x004E4942) + raw)


class IndependentOutputBytes(unittest.TestCase):
    def test_archive_central_extent_is_admitted_before_member_materialization(self):
        stream = io.BytesIO()
        with zipfile.ZipFile(stream, "w") as archive:
            for index in range(12):
                archive.writestr(str(index), b"content")
        grant = budget()
        with self.assertRaises(OwnedFault):
            safe_archive(stream.getvalue(), grant, maximum_members=2, maximum_expanded=1 << 20)
        self.assertEqual(grant.reservations, 0)
        raw = bytearray(stream.getvalue())
        struct.pack_into("<I", raw, len(raw) - 6, 0)
        with self.assertRaises(OwnedFault):
            safe_archive(raw, grant, maximum_members=12, maximum_expanded=1 << 20)
        self.assertEqual(grant.reservations, 0)

    def test_independent_docx_preserves_actual_tabs_breaks_and_unicode(self):
        def docx(xml):
            output = io.BytesIO()
            with zipfile.ZipFile(output, "w") as archive:
                archive.writestr("[Content_Types].xml", b"<Types/>")
                archive.writestr("_rels/.rels", b"<Relationships/>")
                archive.writestr("word/document.xml", xml)
            return output.getvalue()
        mime = "application/vnd.openxmlformats-officedocument.wordprocessingml.document"
        xml = '<w:document xmlns:w="http://schemas.openxmlformats.org/wordprocessingml/2006/main"><w:body><w:p><w:r><w:t>é</w:t><w:tab/><w:t>e\u0301</w:t><w:br/><w:t>fin</w:t></w:r></w:p><w:p><w:r><w:t>next</w:t></w:r></w:p></w:body></w:document>'
        grant = budget()
        self.assertEqual(decode_document(docx(xml.encode()), mime, grant, maximum_decoded_bytes=4096)["text"], "é\te\u0301\nfin\nnext")
        self.assertEqual(grant.reservations, 0)
        unsafe = '<?xml version="1.0" encoding="UTF-16"?><!DOCTYPE w:document [<!ENTITY x "expanded">]>' + xml.replace("é", "&x;")
        with self.assertRaises(OwnedFault):
            decode_document(docx(unsafe.encode("utf-16")), mime, grant, maximum_decoded_bytes=4096)
        self.assertEqual(grant.reservations, 0)

    def test_exact_apng_clock_and_actual_pixels(self):
        def control(sequence):
            return png_chunk(b"fcTL", struct.pack(">IIIIIHHBB", sequence, 1, 1, 0, 0, 1001, 30000, 0, 0))
        raw = (b"\x89PNG\r\n\x1a\n" + png_chunk(b"IHDR", struct.pack(">IIBBBBB", 1, 1, 8, 6, 0, 0, 0))
               + png_chunk(b"acTL", struct.pack(">II", 2, 0)) + control(0)
               + png_chunk(b"IDAT", zlib.compress(b"\0\xff\0\0\xff")) + control(1)
               + png_chunk(b"fdAT", struct.pack(">I", 2) + zlib.compress(b"\0\0\0\xff\xff"))
               + png_chunk(b"IEND", b""))
        grant = budget()
        schedule = png_schedule(raw, grant)
        self.assertEqual([frame["duration"] for frame in schedule["frames"]], [[1001, 30000], [1001, 30000]])
        with decode_images(raw, grant, maximum_frames=2, maximum_pixels=2) as frames:
            self.assertEqual([frame["rgba"] for frame in frames], [bytes((255, 0, 0, 255)), bytes((0, 0, 255, 255))])
            self.assertGreater(grant.reservations, 0)
        self.assertEqual(grant.reservations, 0)

    def test_corrupt_png_bytes_do_not_count_as_decoded_evidence(self):
        raw = bytearray(png((1, 2, 3, 255)))
        raw[29] ^= 1
        with self.assertRaises(OwnedFault):
            png_schedule(raw, budget())

    def test_protected_pixel_is_checked_on_independently_decoded_output(self):
        grant = budget()
        with decode_images(png((10, 20, 30, 255)), grant, maximum_frames=1, maximum_pixels=1) as before:
            with decode_images(png((10, 20, 31, 255)), grant, maximum_frames=1, maximum_pixels=1) as after:
                self.assertEqual(protected_pixels(before[0], after[0], b"\0", grant)["verdict"], "false")
                self.assertEqual(protected_pixels(before[0], after[0], b"\1", grant)["verdict"], "unknown")
        self.assertEqual(grant.reservations, 0)

    def test_independent_png16_preserves_low_bits_and_transparent_rgb(self):
        def rgba16(pixel, intent=0):
            return (b"\x89PNG\r\n\x1a\n" + png_chunk(b"IHDR", struct.pack(">IIBBBBB", 1, 1, 16, 6, 0, 0, 0))
                    + png_chunk(b"sRGB", bytes([intent])) + png_chunk(b"IDAT", zlib.compress(b"\0" + struct.pack(">4H", *pixel)))
                    + png_chunk(b"IEND", b""))
        grant = budget()
        original = (32768, 65534, 42, 0)
        with decode_png16(rgba16(original), grant, maximum_frames=1, maximum_pixels=1) as before:
            self.assertEqual(before[0]["rgba"].reshape(-1).tolist(), list(original))
            self.assertEqual(before[0]["bitDepth"], 16)
            self.assertEqual(before[0]["colorAuthority"], {"kind": "srgb", "intent": 0})
            with decode_png16(rgba16((32769, 65534, 42, 0)), grant, maximum_frames=1, maximum_pixels=1) as after:
                self.assertEqual(protected_pixels(before[0], after[0], b"\0", grant)["verdict"], "false")
                self.assertEqual(protected_pixels(before[0], after[0], b"\1", grant)["verdict"], "unknown")
            with decode_png16(rgba16(original, intent=1), grant, maximum_frames=1, maximum_pixels=1) as after:
                self.assertEqual(protected_pixels(before[0], after[0], b"\0", grant)["verdict"], "false")
        self.assertEqual(grant.reservations, 0)
        with self.assertRaises(OwnedFault):
            decode_png16(png((1, 2, 3, 0)), grant, maximum_frames=1, maximum_pixels=1)
        self.assertEqual(grant.reservations, 0)

    def test_independent_color_authority_conflict_and_uncalibrated_exif(self):
        def still(extra):
            return (b"\x89PNG\r\n\x1a\n" + png_chunk(b"IHDR", struct.pack(">IIBBBBB", 1, 1, 8, 6, 0, 0, 0))
                    + extra + png_chunk(b"IDAT", zlib.compress(b"\0\x01\x02\x03\xff")) + png_chunk(b"IEND", b""))
        # IFD0 links to ExifIFD containing ColorSpace 65535 (uncalibrated).
        exif = (b"II" + struct.pack("<HIH", 42, 8, 1)
                + struct.pack("<HHII", 34665, 4, 1, 26) + struct.pack("<I", 0)
                + struct.pack("<H", 1) + struct.pack("<HHIHHI", 40961, 3, 1, 65535, 0, 0))
        color = png_chunk(b"gAMA", struct.pack(">I", 50000)) + png_chunk(
            b"cHRM", struct.pack(">8I", 31270, 32900, 68000, 32000, 26500, 69000, 15000, 6000))
        grant = budget()
        with decode_images(still(color + png_chunk(b"eXIf", exif)), grant, maximum_frames=1, maximum_pixels=1) as before:
            with decode_images(still(color), grant, maximum_frames=1, maximum_pixels=1) as after:
                self.assertEqual(protected_pixels(before[0], after[0], b"\0", grant)["verdict"], "true")
        with self.assertRaises(OwnedFault):
            decode_images(still(png_chunk(b"sRGB", b"\0") + color), grant, maximum_frames=1, maximum_pixels=1)
        with self.assertRaises(OwnedFault):
            decode_images(still(png_chunk(b"eXIf", exif)), grant, maximum_frames=1, maximum_pixels=1)
        self.assertEqual(grant.reservations, 0)

    def test_independent_expanded_domain_checks_mixed_precision_and_orientation(self):
        def still(depth, width, height, rows, extra=b""):
            return (b"\x89PNG\r\n\x1a\n" + png_chunk(b"IHDR", struct.pack(">IIBBBBB", width, height, depth, 6, 0, 0, 0))
                    + extra + png_chunk(b"IDAT", zlib.compress(rows)) + png_chunk(b"IEND", b""))
        exif = (b"II" + struct.pack("<HIH", 42, 8, 1)
                + struct.pack("<HHIHHI", 274, 3, 1, 6, 0, 0))
        color = png_chunk(b"gAMA", struct.pack(">I", 50000)) + png_chunk(
            b"cHRM", struct.pack(">8I", 31270, 32900, 68000, 32000, 26500, 69000, 15000, 6000))
        source_codes = (10, 20, 30, 0, 100, 120, 140, 255)
        source = still(8, 2, 1, b"\0" + bytes(source_codes), color + png_chunk(b"eXIf", exif))
        wide_codes = [v * 257 for v in source_codes]
        output = still(16, 1, 2, b"\0" + struct.pack(">4H", *wide_codes[:4])
                       + b"\0" + struct.pack(">4H", *wide_codes[4:]), color)
        grant = budget()
        with decode_expanded_rgba16(source, grant, maximum_frames=1, maximum_pixels=2) as before:
            self.assertEqual((before[0]["width"], before[0]["height"]), (1, 2))
            self.assertEqual(before[0]["decodedSourceBitDepth"], 8)
            self.assertEqual(before[0]["rgba"].reshape(-1).tolist(), wide_codes)
            with decode_expanded_rgba16(output, grant, maximum_frames=1, maximum_pixels=2) as after:
                self.assertEqual(after[0]["decodedSourceBitDepth"], 16)
                self.assertEqual(protected_pixels(before[0], after[0], b"\0\0", grant)["verdict"], "true")
        self.assertEqual(grant.reservations, 0)

    def test_repeated_ugoira_frame_identity_is_not_silently_retimed(self):
        stream = io.BytesIO()
        with zipfile.ZipFile(stream, "w") as archive:
            archive.writestr("f.png", png((1, 2, 3, 255)))
            archive.writestr("animation.json", json.dumps({"frames": [{"file": "f.png", "delay": 40}, {"file": "f.png", "delay": 50}]}))
        grant = budget()
        with self.assertRaises(OwnedFault):
            decode_ugoira(stream.getvalue(), grant, maximum_frames=3, maximum_pixels=3)
        self.assertEqual(grant.reservations, 0)

    def test_actual_artifact_requires_host_root_and_its_recorded_hash(self):
        with tempfile.TemporaryDirectory() as root, tempfile.TemporaryDirectory() as outside:
            path = Path(root) / "actual.bin"
            path.write_bytes(b"actual evidence")
            descriptor = Artifact("a", "application/octet-stream", "0" * 64, path.stat().st_size, "owner", "revision", path=str(path))
            grant = budget()
            with self.assertRaises(OwnedFault):
                with ActualArtifacts(roots=[root]).read(descriptor, grant):
                    self.fail("A wrong digest must not yield actual bytes")
            descriptor = Artifact("a", "application/octet-stream", sha256(path.read_bytes()).hexdigest(), path.stat().st_size, "owner", "revision", path=str(path))
            with self.assertRaises(OwnedFault):
                with ActualArtifacts(roots=[outside]).read(descriptor, grant):
                    self.fail("An artifact path cannot grant its own root")
            self.assertEqual(grant.reservations, 0)


class IndependentEditableGLB(unittest.TestCase):
    def test_all_skin_sets_survive_novel_independent_joint_edit(self):
        fixture = GLBBytes()
        position = fixture.accessor([(0, 0, 0)])
        first = fixture.accessor([(0, 1, 2, 3)], component=5123, kind="VEC4")
        more = fixture.accessor([(4, 0, 0, 0)], component=5123, kind="VEC4")
        weights = fixture.accessor([(0.1, 0.1, 0.1, 0.1)], kind="VEC4")
        extra = fixture.accessor([(0.6, 0, 0, 0)], kind="VEC4")
        fixture.doc.update({"meshes": [{"primitives": [{"mode": 0, "attributes": {"POSITION": position, "JOINTS_0": first,
            "WEIGHTS_0": weights, "JOINTS_1": more, "WEIGHTS_1": extra}}]}],
            "nodes": [{"mesh": 0, "skin": 0}, {}, {}, {}, {}, {"name":"observed-joint"}], "skins": [{"joints": [1, 2, 3, 4, 5]}],
            "scenes": [{"nodes": [0, 1, 2, 3, 4, 5]}], "scene": 0})
        grant = budget()
        with IndependentGLB(fixture.bytes(), grant, maximum_nodes=16, maximum_vertices=16, maximum_triangles=16) as imported:
            original = imported.pose()
            changed = imported.pose(overrides={5: {"translation": [10, 0, 0]}})
            self.assertEqual(original["primitives"][0]["bounds"], [[0, 0, 0], [0, 0, 0]])
            self.assertAlmostEqual(changed["primitives"][0]["bounds"][0][0], 6.0, places=5)
            self.assertEqual(changed["primitives"][0]["skinInfluenceSets"], 2)
            self.assertEqual(changed["independentEditNodes"],[{"node":5,"name":"observed-joint","active":True,
                "activeNameMatches":1,"properties":["translation"]}])
            self.assertFalse(imported.pose(overrides={5:{}})["independentEditApplied"])
            self.assertNotEqual(original["primitives"][0]["posedPositionSha256"], changed["primitives"][0]["posedPositionSha256"])
        self.assertEqual(grant.reservations, 0)

    def test_actual_animation_slerp_is_applied_before_observation(self):
        fixture = GLBBytes()
        position = fixture.accessor([(1, 0, 0)])
        time = fixture.accessor([(0,), (1,)], kind="SCALAR")
        rotation = fixture.accessor([(0, 0, 0, 1), (0, 0, 1, 0)], kind="VEC4")
        fixture.doc.update({"nodes": [{"mesh": 0}], "meshes": [{"primitives": [{"mode": 0, "attributes": {"POSITION": position}}]}],
            "scenes": [{"nodes": [0]}], "animations": [{"samplers": [{"input": time, "output": rotation}],
            "channels": [{"sampler": 0, "target": {"node": 0, "path": "rotation"}}]}]})
        with IndependentGLB(fixture.bytes(), budget(), maximum_nodes=8, maximum_vertices=8, maximum_triangles=8) as imported:
            observed = imported.pose(animation=0, time=0.5)["primitives"][0]["bounds"][0]
            self.assertAlmostEqual(observed[0], 0, places=6)
            self.assertAlmostEqual(observed[1], 1, places=6)

    def test_selected_scene_does_not_count_hidden_alternative_mesh(self):
        fixture = GLBBytes()
        position = fixture.accessor([(1, 2, 3)])
        fixture.doc.update({"nodes": [{"mesh": 0}, {"mesh": 0, "translation": [100, 0, 0]}],
            "meshes": [{"primitives": [{"mode": 0, "attributes": {"POSITION": position}}]}],
            "scenes": [{"nodes": [0]}, {"nodes": [1]}], "scene": 0})
        with IndependentGLB(fixture.bytes(), budget(), maximum_nodes=8, maximum_vertices=8, maximum_triangles=8) as imported:
            self.assertEqual(imported.pose()["vertices"], 1)
            self.assertEqual(imported.pose(scene=1)["primitives"][0]["bounds"][0], [101, 2, 3])


if __name__ == "__main__":
    unittest.main()
