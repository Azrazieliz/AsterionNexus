"""Independent digital-media checks for the disposable E03 and E04 paired smokes."""
from pathlib import Path
import json
import struct
import sys
from tempfile import TemporaryDirectory
from unittest import TestCase
from unittest.mock import patch
import zlib

import numpy as np

with patch.object(sys, 'path', [str(Path(__file__).resolve().parents[1] / 'native' / 'qa'), *sys.path]):
    from initial_animation_genesis_smoke import apng, digital, inspect_apng, materialize, read_study
    from initial_geometry_genesis_smoke import fixture, inspect_projections, inspect_surface_flow, inspect_texture


def chunk(tag, data):
    return struct.pack('>I', len(data)) + tag + data + struct.pack('>I', zlib.crc32(tag + data))


def replace_chunk(raw, tag, change):
    """Keep the chunk CRC valid: these tests must notice the data itself."""
    at = 8
    while at < len(raw):
        size = int.from_bytes(raw[at:at+4], 'big')
        end = at + size + 12
        if raw[at+4:at+8] == tag:
            return raw[:at] + chunk(tag, change(raw[at+8:end-4])) + raw[end:]
        at = end
    raise ValueError(tag)


class DigitalReadback(TestCase):
    def setUp(self):
        self.samples = np.arange(3 * 2 * 4 * 4, dtype='u1').reshape(3, 2, 4, 4)
        self.rates = [60, 24, 30]
        self.raw = apng(self.samples, self.rates)

    def test_exact_glb_material_texture(self):
        tex = dict(shape=[4, 4, 4], values=list(range(64)))
        pixels = b''.join(b'\0' + bytes(range(i, i + 16)) for i in range(0, 64, 16))
        png = (b'\x89PNG\r\n\x1a\n' + chunk(b'IHDR', struct.pack('>IIBBBBB', 4, 4, 8, 6, 0, 0, 0))
               + chunk(b'sRGB', b'\0') + chunk(b'IDAT', zlib.compress(pixels)) + chunk(b'IEND', b''))
        inspect_texture(png, tex)
        for label, raw in (
            ('wrong profile', replace_chunk(png, b'sRGB', lambda b: b'\x01')),
            ('different bit depth', replace_chunk(png, b'IHDR', lambda b: b[:8] + b'\x10' + b[9:])),
            ('different texels', replace_chunk(png, b'IDAT', lambda b: zlib.compress(pixels[::-1]))),
            ('second stream', replace_chunk(png, b'IDAT', lambda b: b + zlib.compress(b'other'))),
            ('truncated payload', replace_chunk(png, b'IDAT', lambda b: b[:-1])),
            ('missing trailer', png[:-12]),
            ('trailing data', png + png[-12:]),
        ):
            with self.subTest(label=label), self.assertRaises(AssertionError):
                inspect_texture(raw, tex)

    def test_exact_timestamp_and_frame_order(self):
        inspect_apng(self.raw, self.samples, self.rates)
        for label, raw in (
            ('different clock', apng(self.samples, [30, 24, 60])),
            ('different pixels', apng(self.samples[::-1], self.rates)),
            ('dropped second frame', apng(self.samples[::2], [60, 30])),
            ('changed sequence', replace_chunk(self.raw, b'fdAT', lambda b: bytes(4) + b[4:])),
            ('repetition changed', replace_chunk(self.raw, b'acTL', lambda b: b[:4] + bytes(4))),
        ):
            with self.subTest(label=label), self.assertRaises(AssertionError):
                inspect_apng(raw, self.samples, self.rates)

    def test_asset_is_derived_from_actual_geometry_and_texture_heads(self):
        state = dict(
            asset=dict(vertices=np.arange(9).reshape(3, 3), normals=[[0, 0, 1]] * 3, uv=[[1, 0]] * 3,
                       weights=[[.75, .25]] * 3,
                       inverse_bind_matrices=[[*np.eye(4)[:3], [-x, 0, 0, 1]] for x in (2, 3)],
                       material=dict(base_color=[0, .5, .25, 1], metallic=1, roughness=0,
                                     texture_rgba=dict(shape=[4] * 3, values=[0, 128, 191, 255] * 16))),
            geometry=dict(coordinates=dict(values=list(range(9))), normals=dict(values=[0, 0, 1] * 3),
                          uv=dict(values=[1, 0] * 3), skin_weights=dict(values=[.75, .25] * 3),
                          joint=dict(values=[2] + [0] * 15 + [3] + [0] * 15),
                          material=dict(values=[-1, .5, .25, 1, 2, 0])),
            decoded=dict(shape=[1, 4, 4, 4], values=[-1] * 16 + [0] * 16 + [.5] * 16 + [1] * 16))
        inspect_projections(state)
        for role, tensor in dict(state['geometry'], decoded=state['decoded']).items():
            saved = tensor['values'][0]
            tensor['values'][0] = 4
            with self.subTest(role=role), self.assertRaises(AssertionError):
                inspect_projections(state)
            tensor['values'][0] = saved

    def test_texture_flow_is_derived_from_the_retained_octets(self):
        study = fixture(with_mesh=True)
        observed = {stage['entry']: row for stage, row in zip(
            study['proposal']['acquisition']['stages'], study['samples'], strict=True)}
        inspect_surface_flow(observed)
        ports = observed['surface-flow']['fields']
        state = np.asarray(ports['state']['values'])
        velocity = np.asarray(ports['target_velocity']['values'])
        time, = ports['time']['values']
        # A source component of -0.4 was actually written as 76 / 127.5 - 1.
        # Restore the old, plausible-looking pre-export endpoint and reject it.
        wrong = state + (1. - time) * velocity
        wrong[4] = -.4
        ports['state']['values'] = (wrong - (1. - time) * velocity).astype('<f4').tolist()
        with self.assertRaises(AssertionError):
            inspect_surface_flow(observed)

    def test_no_hidden_or_incomplete_payload(self):
        for label, raw in (
            ('second stream', replace_chunk(self.raw, b'IDAT', lambda b: b + zlib.compress(b'other'))),
            ('hidden data after IEND', self.raw + self.raw[-12:]),
            ('IEND body', replace_chunk(self.raw, b'IEND', lambda b: b'other')),
            ('undeclared extra byte', self.raw + b'!'),
            ('missing trailer', self.raw[:-1]),
        ):
            with self.subTest(label=label), self.assertRaises(AssertionError):
                inspect_apng(raw, self.samples, self.rates)

    def test_digest_consistent_but_wrong_observations(self):
        proposal, originals, samples = digital()
        roles = {stage['entry']: row['fields'] for stage, row in zip(
            proposal['acquisition']['stages'], samples, strict=True)}

        def verify():
            with TemporaryDirectory() as t:
                # Recompute the page digest for every mutation. A hash-only
                # check will pass, but replay against the original must not.
                spans = materialize(Path(t), 'E04', proposal, originals, samples)
                return read_study(json.loads((spans.parent / 'request.json').read_bytes()), spans)

        self.assertEqual(roles, verify())
        for role, name in [('temporal-codec', 'media'), ('temporal-flow', 'state'),
                           ('native-conditioning', 'target_velocity'), ('spatial-motion', 'tokens'),
                           ('spatial-construction', 'targets'), ('artwork-correspondence', 'media'),
                           ('edit-localization', 'editable_valid'), ('native-conditioning', 'brief_tokens'),
                           ('spatial-motion', 'labels')]:
            values = roles[role][name]['values']
            first = values[0]
            values[0] += 1
            with self.subTest(role=role, name=name), self.assertRaises(AssertionError):
                verify()
            values[0] = first
