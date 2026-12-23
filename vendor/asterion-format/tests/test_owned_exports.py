"""Future independent conventional decoder and exact-locality checks."""
import io
import json
import tempfile
import unittest
import wave
import zipfile
from fractions import Fraction
from hashlib import sha256
from pathlib import Path
import numpy as np
from PIL import Image
from asterion.owned import exports
from asterion.owned.contracts import OwnedFault
from asterion.owned.evaluation import protected_pixels


class IndependentOutputContracts(unittest.TestCase):
    def test_rgba_png_preserves_exact_source_pixels(self):
        pixels = np.array([[[28, 44, 72, 255], [3, 5, 7, 0]]], dtype=np.uint8)
        with Image.open(io.BytesIO(exports.png_bytes(pixels))) as decoded:
            np.testing.assert_array_equal(np.asarray(decoded), pixels)

    def test_apng_schedule_omits_duplicate_endpoint(self):
        frames = [np.full((2, 2, 4), [i, 0, 0, 255], dtype=np.uint8) for i in range(120)]
        with tempfile.TemporaryDirectory() as directory:
            path = Path(directory) / "cycle.png"
            exports.apng(path, frames, [Fraction(1, 20)] * 120)
            with Image.open(path) as decoded:
                self.assertEqual(decoded.n_frames, 120)
                duration = 0
                for i in range(decoded.n_frames):
                    decoded.seek(i)
                    duration += decoded.info["duration"]
                self.assertEqual(duration, 6000)

    def test_audio_stem_and_frame_archive_are_independently_readable(self):
        with tempfile.TemporaryDirectory() as directory:
            audio = np.zeros((480, 2), dtype=np.float32)
            path = Path(directory) / "audio.wav"
            exports.audio(path, audio, 48000)
            with wave.open(str(path), "rb") as decoded:
                self.assertEqual((decoded.getnframes(), decoded.getnchannels(), decoded.getframerate()), (480, 2, 48000))
            frames = [
                np.array([[[3, 5, 7, 0], [8, 13, 21, 255]]], dtype=np.uint8),
                np.array([[[34, 55, 89, 128], [144, 233, 1, 255]]], dtype=np.uint8),
            ]
            archive = Path(directory) / "frames.zip"
            retained = exports.ugoira(archive, frames, [Fraction(17, 1000), Fraction(83, 1000)])
            raw = archive.read_bytes()
            self.assertEqual(retained["sha256"], sha256(raw).hexdigest())
            self.assertEqual(retained["bytes"], len(raw))
            self.assertEqual(retained["independent_validation"], "pending")
            with zipfile.ZipFile(io.BytesIO(raw)) as decoded:
                # The Python and native writers use one canonical timing
                # member. No legacy alias can provide a second clock.
                self.assertEqual(decoded.namelist(), ["00000000.png", "00000001.png", "animation.json"])
                manifest = decoded.read("animation.json")
                self.assertEqual(manifest, b'{"frames":[{"delay":17,"file":"00000000.png"},'
                                           b'{"delay":83,"file":"00000001.png"}],"mime_type":"image/png"}')
                timing = json.loads(manifest)["frames"]
                self.assertEqual(retained["frames"], timing)
                for original, item in zip(frames, timing, strict=True):
                    with Image.open(io.BytesIO(decoded.read(item["file"]))) as actual:
                        self.assertEqual(actual.format, "PNG")
                        np.testing.assert_array_equal(np.asarray(actual), original)

    def test_ugoira_exact_clock_cannot_publish_a_partial_or_rounded_archive(self):
        frame = np.zeros((1, 1, 4), dtype=np.uint8)
        with tempfile.TemporaryDirectory() as directory:
            archive = Path(directory) / "frames.zip"
            for delay in (Fraction(1, 60), Fraction(0), Fraction(-1, 1000)):
                with self.subTest(delay=delay):
                    # Reject even if the invalid clock comes after valid bytes.
                    with self.assertRaises(OwnedFault) as caught:
                        exports.ugoira(archive, [frame, frame], [Fraction(1, 100), delay])
                    self.assertEqual(caught.exception.code, "unsupported_timing")
                    self.assertEqual(list(Path(directory).iterdir()), [])

    def test_outside_edit_mask_is_an_exact_constraint(self):
        before = np.zeros((4, 4, 4), dtype=np.uint8)
        after = before.copy()
        after[0, 0] = 1
        mask = np.zeros((4, 4), dtype=bool)
        mask[0, 0] = True
        self.assertEqual(protected_pixels(before, after, mask)["verdict"], "true")
        after[3, 3] = 2
        self.assertEqual(protected_pixels(before, after, mask)["verdict"], "false")
