"""Future conventional-output regressions, written but not executed here.

Native and reference encoders feed an independently implemented Pillow reader.
Fixtures are constructed only within an explicitly authorized test invocation;
no populated animation or operational model is included in this source phase.
"""
from copy import deepcopy
from fractions import Fraction
from hashlib import sha256
import io
import struct
import unittest
import uuid

from asterion.knowledge_providers import Assembly, C, I, R, Program, ordinary_contract
from asterion.owned.animation_exports import selected_export
from asterion.owned.contracts import Budget
from asterion.owned.gif_export import encode as reference_gif
from test_knowledge_portable import PortableKnowledgeTests, native_fixture_budget


EXACT = {"schema": "asterion.gif-export/1", "palette": "exact", "maximumColors": 256,
    "maximumSquaredColorError": 0, "alpha": {"mode": "binary"}, "timing": {"mode": "exact"}}


def observe_gif_blocks(data):
    """Independent block observer; it does not call either product parser."""
    if data[:6] != b"GIF89a":
        raise AssertionError("Missing conventional GIF89a header")
    width, height, packed, background, _ = struct.unpack_from("<HHBBB", data, 6)
    at = 13
    global_size = 3 * (1 << ((packed & 7) + 1)) if packed & 128 else 0
    palette = data[at:at + global_size]
    at += global_size
    clocks, controls, rectangles, repeats = [], [], [], None

    def blocks():
        nonlocal at
        result = bytearray()
        while True:
            length = data[at]
            at += 1
            if not length:
                return bytes(result)
            block = data[at:at + length]
            if len(block) != length:
                raise AssertionError("Truncated actual GIF sub-block")
            result.extend(block)
            at += length

    while at < len(data):
        kind = data[at]
        at += 1
        if kind == 0x3b:
            if at != len(data):
                raise AssertionError("Trailing non-container bytes")
            return {"width": width, "height": height, "palette": palette, "background": background,
                "durations": clocks, "controls": controls, "rectangles": rectangles, "repeats": repeats}
        if kind == 0x21:
            extension = data[at]
            at += 1
            if extension == 0xf9:
                if data[at] != 4 or data[at + 5] != 0:
                    raise AssertionError("Invalid graphic control block")
                flags, ticks, transparent = struct.unpack_from("<BHB", data, at + 1)
                clocks.append(Fraction(ticks, 100))
                controls.append({"disposal": (flags >> 2) & 7, "transparent": transparent if flags & 1 else None})
                at += 6
            elif extension == 0xff:
                size = data[at]
                at += 1
                identifier = data[at:at + size]
                at += size
                payload = blocks()
                if identifier == b"NETSCAPE2.0":
                    if len(payload) != 3 or payload[0] != 1:
                        raise AssertionError("Invalid loop record")
                    repeats = int.from_bytes(payload[1:], "little")
            else:
                blocks()
        elif kind == 0x2c:
            x, y, w, h, flags = struct.unpack_from("<HHHHB", data, at)
            at += 9
            if flags & 128:
                at += 3 * (1 << ((flags & 7) + 1))
            minimum = data[at]
            at += 1
            if not 2 <= minimum <= 8:
                raise AssertionError("Illegal actual GIF minimum code size")
            compressed = blocks()
            if not compressed:
                raise AssertionError("Missing actual compressed image")
            rectangles.append((x, y, w, h))
        else:
            raise AssertionError("Invalid GIF block")
    raise AssertionError("Missing actual GIF trailer")


class NativeGifOutput(unittest.TestCase):
    _seed = PortableKnowledgeTests._seed
    _public = PortableKnowledgeTests._public
    setUp = PortableKnowledgeTests.setUp
    write_fixture = PortableKnowledgeTests.write_fixture

    def encoded(self, frames, durations, *, policy=None, selected="gif", limits=None):
        height, width, _ = frames[0].shape
        assembly = Assembly(self.assembly.item, Budget(512 << 20, 1_000_000_000, 512 << 20), self.namespace)
        assembly.identities = deepcopy(self.assembly.identities)
        entries = {}
        for name in ("apng", "gif", "ugoira", "mov"):
            operation = "authored-" + name
            program = {"schema": "asterion.codec/1", "format": name, "input": "media", "layout": "RGBA8", "plays": 0}
            if name == "gif":
                program["gifPolicy"] = deepcopy(policy or EXACT)
            outputs = ["bytes", "mime", "sha256", "format", *(["metadata"] if name == "gif" else [])]
            entries["export" if name == "apng" else "export_" + name] = assembly.program(operation, program,
                ordinary_contract("regression", name, ["media", "durations"], outputs), kernel="media.encode")
        expression = selected_export(self.namespace, entries, I(), I("/media"), I("/durations"))
        assembly.program("regression", Program(R(encoded=expression)), ordinary_contract("regression", "selected-output", ["media", "durations", "outputFormat"], ["encoded"]),
            dependencies=list(entries.values()))
        path, trust = self.write_fixture(assembly=assembly)
        request = {"method": "nativeInvoke", "operation": "regression", "inputs": {"outputFormat": selected,
            "media": {"width": width, "height": height, "frames": [{"nativeBytes": list(frame.tobytes())} for frame in frames]},
            "durations": [{"numerator": value.numerator, "denominator": value.denominator} for value in map(Fraction, durations)]},
            "budget": limits or {"work": 900_000_000, "read_bytes": 64 << 20, "memory_bytes": 512 << 20,
                "output_bytes": 64 << 20, "depth": 256, "branches": 1_000_000}}
        with self.library.open(path, trustedKeys=trust, compute=True, budget={**native_fixture_budget(),"depth":256}) as session:
            result = session.request(request)["result"]["encoded"]
        data = bytes(result["bytes"]["nativeBytes"])
        self.assertEqual(sha256(data).hexdigest(), result["sha256"])
        return data, result

    def test_exact_native_dictionary_widths_reset_and_independent_decode(self):
        import numpy as np
        from PIL import Image, ImageSequence
        state = 17
        colors = []
        for _ in range(128 * 128):
            state = (1664525 * state + 1013904223) & 0xffffffff
            value = (state >> 16) & 255
            colors.append((value, value, value, 255))
        first = np.asarray(colors, dtype=np.uint8).reshape(128, 128, 4)
        frames = [first, first[:, ::-1].copy()]
        durations = [Fraction(7, 100), Fraction(11, 100)]
        data, result = self.encoded(frames, durations)
        observed = observe_gif_blocks(data)
        self.assertEqual(observed["durations"], durations)
        self.assertEqual(observed["repeats"], 0)
        decoded = [frame.convert("RGBA").copy() for frame in ImageSequence.Iterator(Image.open(io.BytesIO(data)))]
        self.assertEqual([frame.tobytes() for frame in decoded], [frame.tobytes() for frame in frames])
        reference_budget = Budget(128 << 20, 100_000_000, 32 << 20)
        with reference_gif(frames, durations, policy=EXACT, budget=reference_budget) as (reference, metadata):
            self.assertEqual(reference, data)
            self.assertGreater(reference_budget.reservations, len(reference))
            self.assertFalse(metadata["timing"]["changed"])
        self.assertEqual(reference_budget.reservations, 0)
        self.assertFalse(result["metadata"]["paletteApproximation"])

    def test_transparency_clears_previous_frame_and_declares_partial_alpha(self):
        import numpy as np
        from PIL import Image, ImageSequence
        first = np.zeros((8, 8, 4), dtype=np.uint8)
        first[:, :4] = [255, 0, 0, 255]
        second = np.zeros_like(first)
        second[:, 4:] = [0, 0, 255, 127]
        frames = [first, second]
        policy = {**EXACT, "alpha": {"mode": "threshold", "threshold": 100}}
        data, result = self.encoded(frames, [Fraction(1, 10)] * 2, policy=policy)
        decoded = [frame.convert("RGBA").copy() for frame in ImageSequence.Iterator(Image.open(io.BytesIO(data)))]
        self.assertEqual(decoded[1].getpixel((1, 1))[3], 0)
        self.assertEqual(decoded[1].getpixel((6, 1)), (0, 0, 255, 255))
        self.assertEqual(result["metadata"]["frameChanges"][1]["alphaChangedPixels"], 32)
        self.assertEqual([row["disposal"] for row in observe_gif_blocks(data)["controls"]], [2, 2])
        with self.assertRaisesRegex(Exception, "(?i)alpha"):
            self.encoded(frames, [Fraction(1, 10)] * 2, policy=EXACT)

    def test_selected_apng_survives_inapplicable_gif_and_ugoira_clocks(self):
        import numpy as np
        from PIL import Image
        frames = [np.full((2, 2, 4), [index, 0, 0, 255], dtype=np.uint8) for index in range(24)]
        durations = [Fraction(1, 24)] * 24
        data, result = self.encoded(frames, durations, selected="apng")
        self.assertEqual(Image.open(io.BytesIO(data)).n_frames, 24)
        self.assertEqual(result["format"], "apng")
        with self.assertRaisesRegex(Exception, "(?i)clock|schedule|represent"):
            self.encoded(frames, durations, selected="gif")
        with self.assertRaisesRegex(Exception, "(?i)millisecond"):
            self.encoded(frames, durations, selected="ugoira")
        policy = {**EXACT, "timing": {"mode": "cumulative-round", "maximumBoundaryError": {"numerator": 1, "denominator": 200}}}
        data, result = self.encoded(frames, durations, policy=policy)
        observed = observe_gif_blocks(data)
        self.assertEqual(len(observed["durations"]), 24)
        self.assertEqual(sum(observed["durations"]), Fraction(1))
        self.assertTrue(result["metadata"]["timing"]["changed"])
        self.assertEqual(result["metadata"]["timing"]["inputDurations"], [{"numerator": 1, "denominator": 24}] * 24)

    def test_measured_palette_error_and_budget_are_enforced(self):
        import numpy as np
        from PIL import Image
        frame = np.array([[(x * 7 % 256, y * 13 % 256, (x * y * 11) % 256, 255) for x in range(32)] for y in range(32)], dtype=np.uint8)
        policy = {**EXACT, "palette": "median-cut", "maximumColors": 32, "maximumSquaredColorError": 3 * 255 * 255}
        data, result = self.encoded([frame], [Fraction(1, 10)], policy=policy)
        decoded = np.asarray(Image.open(io.BytesIO(data)).convert("RGBA"), dtype=np.int32)
        error = ((decoded[:, :, :3] - frame[:, :, :3].astype(np.int32)) ** 2).sum(axis=2)
        self.assertEqual(int(error.max()), result["metadata"]["frameChanges"][0]["maximumSquaredColorError"])
        self.assertTrue(result["metadata"]["paletteApproximation"])
        with self.assertRaisesRegex(Exception, "(?i)color|palette"):
            self.encoded([frame], [Fraction(1, 10)], policy={**policy, "maximumSquaredColorError": 0})
        with self.assertRaisesRegex(Exception, "(?i)resource|budget"):
            self.encoded([frame], [Fraction(1, 10)], policy=policy,
                limits={"work": 10, "read_bytes": 1 << 20, "memory_bytes": 32 << 20, "output_bytes": 1 << 20, "depth": 128, "branches": 1024})
