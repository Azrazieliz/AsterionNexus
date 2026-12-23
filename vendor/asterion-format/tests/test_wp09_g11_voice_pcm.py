"""Future G11 E06 exact conventional playback instruments; no acquired voice fixture."""
import io
import unittest

import soundfile

from asterion.owned.contracts import Budget, OwnedFault
from asterion.owned.g11_clean_voice import PCM_DOMAIN, independently_observe_waveform
from asterion.owned.g11_pcm import pcm24_digest


class G11VoicePcmTests(unittest.TestCase):
    def setUp(self):
        self.budget = Budget(8 << 20, 1_000_000, 8 << 20)
        self.samples = [0.0, 0.125, -0.5, 0.75]
        fingerprint = pcm24_digest(len(self.samples), 1, lambda i, _: self.samples[i], self.budget,
                                   native=True, domain=PCM_DOMAIN, fail=self.error)
        self.clock = {"sampleCount": len(self.samples), "sampleRate": 8000, "nativePcm24Digest": fingerprint}
        self.scope = {"maximumFrames": 16}

    @staticmethod
    def error(detail):
        raise AssertionError(detail)

    @staticmethod
    def encode(samples, format_, subtype="PCM_24"):
        raw = io.BytesIO()
        soundfile.write(raw, samples, 8000, format=format_, subtype=subtype)
        return raw.getvalue()

    def observe(self, raw, containers):
        return independently_observe_waveform(raw, self.clock, self.scope, self.budget,
                                              containers=containers)

    def test_exact_native_waveform_reopens_in_both_containers(self):
        wav = self.observe(self.encode(self.samples, "WAV"), {"WAV", "WAVEX"})
        flac = self.observe(self.encode(self.samples, "FLAC"), {"FLAC"})
        self.assertEqual(wav["pcm24Digest"], self.clock["nativePcm24Digest"])
        self.assertEqual(wav, flac)

    def test_live_wrong_signal_with_same_native_clock_and_peak_is_rejected(self):
        swapped = [0.0, -0.5, 0.125, 0.75]
        for container in ("WAV", "FLAC"):
            with self.subTest(container=container), self.assertRaises(OwnedFault):
                self.observe(self.encode(swapped, container), {container})

    def test_playable_but_wrong_format_and_precision_are_rejected(self):
        with self.assertRaises(OwnedFault):
            self.observe(self.encode(self.samples, "WAV"), {"FLAC"})
        with self.assertRaises(OwnedFault):
            self.observe(self.encode(self.samples, "WAV", "PCM_16"), {"WAV", "WAVEX"})
