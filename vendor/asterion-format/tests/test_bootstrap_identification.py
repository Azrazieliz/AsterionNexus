"""E08 Identification engineering controls. No real people, labels or grants."""
from copy import deepcopy
from hashlib import sha256
import struct
import unittest
import zlib

from asterion.owned.bootstrap_identification import identification_proposal, identification_sample, verify_identification_proposal
from asterion.owned.contracts import Architecture, OwnedFault, digest


def picture():
    def chunk(name, data):
        return struct.pack('>I', len(data)) + name + data + struct.pack('>I', zlib.crc32(name + data))
    pixels = [[(210, 50, 30) if x < 4 and y < 4 else
               (10, 50, 215) if x >= 4 and y >= 2 else (126, 126, 126)
               for x in range(8)] for y in range(6)]
    raw = b''.join(b'\x00' + b''.join(bytes(t) for t in row) for row in pixels)
    return (b'\x89PNG\r\n\x1a\n' + chunk(b'IHDR', struct.pack('>IIBBBBB', 8, 6, 8, 2, 0, 0, 0)) +
            chunk(b'IDAT', zlib.compress(raw)) + chunk(b'IEND', b'')), pixels


def selected(levels=(4,)):
    raw, pixels = picture()
    spec = Architecture('E08', width=4, depth=1, heads=1, latent_channels=2,
                        context_width=4, codec_widths=levels, vocabulary=264, window=4,
                        memory_slots=2, instances=2, landmarks=2, region_classes=3, input_channels=3)
    profile = dict(id='neutral', extent=[6, 8], token_capacity=6, context_capacity=8,
                   construction=dict(nodes=2, label_tokens=4))
    assets = {'tokenizer': {'merges': []},
              'initialRecognition': {sha256(raw).hexdigest(): 'png'}}
    options = dict(approval_binding=digest('engineering-test-only'), steps=16, seed=7,
                   checkpoint_every=4, learning_rate=.001)
    return spec, profile, assets, options, pixels


class RecognitionTest(unittest.TestCase):
    def setUp(self):
        self.spec, self.profile, self.assets, self.options, _ = selected()
        self.proposal = identification_proposal(self.spec, self.profile, self.assets, **self.options)
        self.binding = self.options['approval_binding']

    def test_exact_five_native_heads_and_four_roles(self):
        for levels in [(4,), (4, 8)]:
            spec, profile, assets, options, _ = selected(levels)
            proposal = identification_proposal(spec, profile, assets, **options)
            heads = verify_identification_proposal(proposal, approval_binding=self.binding)
            self.assertEqual({k.split('/')[-1] for k in heads},
                {'context', 'native-construction', 'perception', 'evidence-context', 'native-evidence'})
            programs = proposal['architecture']['programs']
            self.assertEqual(set(programs), {'perception', 'native-observation', 'native-conditioning',
                                             'observation-correction'})
            self.assertTrue(all('image' in g['inputs'] for g in programs.values()))
            self.assertIn('prior_tokens', programs['observation-correction']['inputs'])
            self.assertIn('condition_tokens', programs['native-conditioning']['inputs'])
            self.assertEqual({t['owned_name'] for g in heads.values() for t in g['parameters'].values()},
                             set(proposal['architecture']['source']['parameterNames'].values()))

    def test_detached_or_alias_supervision(self):
        for role, name, field in [(0, 'knownness', 'validity'), (0, 'positions', 'target'),
                                  (0, 'depth_variance', 'validity'), (3, 'logits', 'target')]:
            changed = deepcopy(self.proposal)
            loss = next(t for t in changed['acquisition']['stages'][role]['objectives'] if t['output'] == name)
            loss[field] = 'brief_tokens'
            with self.assertRaises(OwnedFault):
                verify_identification_proposal(changed, approval_binding=self.binding)
        for i, port in [(2, 'condition_tokens'), (3, 'prior_tokens')]:
            changed = deepcopy(self.proposal)
            changed['acquisition']['stages'][i]['inputs'][port] = 'brief_tokens'
            with self.assertRaises(OwnedFault):
                verify_identification_proposal(changed, approval_binding=self.binding)

    def test_original_is_private_and_never_part_of_operative_assets(self):
        raw, _ = picture()
        self.assertNotIn(raw.hex(), str(self.proposal))
        stage = self.proposal['acquisition']['stages'][3]
        fields = {k: {} for k in stage['inputs'] if k != 'image'}
        fields['targets'] = {}
        def page(data, f=fields):
            return identification_sample(self.proposal, 'observation-correction', data, f,
                                         approval_binding=self.binding)
        self.assertEqual(page(raw)['recognition'], raw.hex())
        with self.assertRaises(OwnedFault):
            page(raw + b'x')
        with self.assertRaises(OwnedFault):
            page(raw, dict(fields, image={}))
        del fields['prior_tokens']
        with self.assertRaises(OwnedFault):
            page(raw)

    def test_unbound_original_and_wrong_profile_rejected(self):
        original = next(iter(self.assets['initialRecognition'].values()))
        for row in [{}, {'a'*63: original}, {sha256(b'not an image').hexdigest():
                                              {'codec': 'png', 'hex': b'not an image'.hex()}}]:
            with self.assertRaises(OwnedFault):
                identification_proposal(self.spec, self.profile,
                                        dict(self.assets, initialRecognition=row), **self.options)
        with self.assertRaises(OwnedFault):
            verify_identification_proposal(self.proposal, approval_binding=digest('wrong'))
        with self.assertRaises(OwnedFault):
            identification_proposal(self.spec, dict(self.profile, extent=[6, 1 << 20]), self.assets, **self.options)


if __name__ == '__main__':
    unittest.main()
