"""E02 native first-acquisition parity, view isolation and grant limits."""
from copy import deepcopy
from dataclasses import replace
import json
from unittest import TestCase

from asterion.owned import portable
from asterion.owned.bootstrap_image import (
    image_proposal, verify_image_proposal, radiometric_template,
    radiometric_proposal, verify_radiometric_proposal,
)
from asterion.owned.contracts import Architecture, OwnedFault, canonical, digest
from asterion.owned.graph_contract import validate_graph
from asterion.owned.tokenization import ByteTokenizer


class RadiometricBootstrapTest(TestCase):
    @classmethod
    def setUpClass(cls):
        cls.spec = Architecture('E02', width=4, depth=1, heads=1, codec_widths=(4,), input_channels=4,
                                latent_channels=2, context_width=4, vocabulary=264, window=4, memory_slots=2)
        cls.profile = dict(id='light', extent=[4, 4], context_capacity=8, token_capacity=24,
                           construction=dict(nodes=2, label_tokens=4), steps=2, maximum_steps=4,
                           physical=dict(inverse=dict(maximumViews=3, tokenCapacity=32)))
        cls.assets = dict(tokenizer=dict(merges=[]), initialImages={digest('neutral'): 'png'})
        cls.args = dict(approval_binding=digest('engineering-radiometry-only'),
                        steps=16, seed=19, checkpoint_every=4, learning_rate=.001)
        cls.proposal = radiometric_proposal(cls.spec, cls.profile, cls.assets, **cls.args)
        cls.arch = cls.proposal['architecture']

    def test_six_roles_share_the_actual_ordinary_slots(self):
        heads = verify_radiometric_proposal(json.loads(canonical(self.proposal)),
                                            approval_binding=self.args['approval_binding'])
        self.assertEqual(len(heads), 10)
        ordinary = {slot: p for g in heads.values() for slot, p in g['parameters'].items()}
        self.assertEqual(len(ordinary), 221)
        self.assertEqual(set(ordinary), set(self.arch['parameters']))
        self.assertFalse(any('analytic_drawing' in slot for slot in ordinary))
        expected = ['codec', 'realistic-image-flow', 'native-conditioning',
                    'radiometric-construction', 'radiometric-inverse', 'edit-localization']
        roles = self.arch['source']['acquisitionComponents']
        self.assertEqual(expected, [r['component'] for r in roles])
        observed = set()
        for role, step in zip(roles, self.proposal['acquisition']['stages'], strict=True):
            self.assertEqual((step['entry'], step['corpus']), (role['component'], role['component']))
            graph = self.arch['programs'][step['entry']]
            deps = validate_graph(graph, **self.arch['limits'])['output_dependencies']
            self.assertEqual(set(deps), {obj['output'] for obj in step['objectives']})
            observed.update(*deps.values())
            if role['objective'] == 'sequence':
                self.assertTrue({'parameter/codec.encoder.0.weight', 'parameter/radiance_source_context.weight',
                                 'parameter/intent.tokens.weight',
                                 'parameter/' + role['sequence_root'] + '.logits.weight'} <= set(deps['logits']))
            elif step['entry'] == 'realistic-image-flow':
                self.assertEqual(set(graph['inputs']), {'brief_tokens', 'time', 'state'})
                self.assertIn('parameter/blocks.0.global_attention.v.weight', deps['velocity'])
            elif step['entry'] == 'native-conditioning':
                self.assertTrue({'parameter/source.weight', 'parameter/construction.edge.3.weight',
                                 'parameter/codec.decoder.2.weight'} <= set(deps['protected_endpoint']))
        self.assertEqual(observed, set(ordinary))

    def test_production_decoder_and_two_heun_fields_match_exactly(self):
        heads = verify_radiometric_proposal(self.proposal, approval_binding=self.args['approval_binding'])
        manifest = dict(architecture=self.spec.record(), parameters={
            p['owned_name']: dict(shape=p['shape'], dtype=p['dtype'])
            for graph in heads.values() for p in graph['parameters'].values()})
        for operation, root, capacity, context in (('physical-scene', 'radiance_scene', 24, 14),
                                                    ('inverse-hypotheses', 'radiance_inverse', 32, 22)):
            decoder = portable.lower_decoder(manifest, {}, {}, ByteTokenizer(), token_capacity=capacity,
                                              context_capacity=context, sequence_root=root)
            self.assertEqual(decoder['forward'], heads['owned/light/' + operation])
        for operation in ('flow', 'flow-source'):
            graph = heads['owned/light/' + operation]
            lower = portable.lower_flow(manifest, {k: v['shape'] for k, v in graph['inputs'].items()},
                                        steps=2, maximum_steps=4)
            self.assertEqual(lower['field'], graph)

    def test_odd_extent_masks_pixels_features_and_attention_independently(self):
        spec = replace(self.spec, input_channels=3, codec_widths=(4, 8))
        graph = radiometric_template(spec, {**self.profile, 'extent': [7, 9]})['architecture']['programs']['radiometric-inverse']
        self.assertEqual(graph['inputs']['reference_images']['shape'], [1, 3, 3, 7, 9])
        self.assertEqual(graph['inputs']['reference_valid']['shape'], [1, 3])
        nodes = {node['id']: node for node in graph['nodes']}

        def parent(node, i=0):
            return nodes[node['inputs'][i]]

        # Pixel gate before the very first codec convolution, including
        # padded right/bottom pixels, and a second gate after projection.
        first = next(n for n in nodes.values() if 'parameter/codec.encoder.0.weight' in n['inputs'])
        pixels = parent(parent(parent(first)))
        self.assertEqual((pixels['op'], pixels['inputs'][0]), ('mul', 'reference_images'))
        self.assertEqual(parent(pixels, 1)['inputs'], ['reference_valid'])
        features = next(n for n in nodes.values() if 'parameter/radiance_source_context.weight' in n['inputs'])
        gate = next(n for n in nodes.values() if n['op'] == 'mul' and n['inputs'][0] == features['id'])
        self.assertEqual(parent(gate, 1)['inputs'], ['reference_valid'])
        self.assertEqual(gate['shape'], [3, 6, 4])
        attention = next(n for n in nodes.values() if n['op'] == 'attention' and len(n['inputs']) == 4
                         and parent(n, 3)['shape'] == [1, 1, 1, 28])
        mask = parent(attention, 3)
        self.assertEqual(parent(mask, 1)['shape'], [1, 1, 1, 18])
        expanded = parent(parent(mask, 1))
        self.assertEqual(expanded['shape'], [1, 3, 6])
        self.assertEqual(parent(expanded)['inputs'], ['reference_valid'])

    def test_original_projection_selected_only_by_bounded_catalog_in_both_profiles(self):
        for profile, propose, verify in (('E01', image_proposal, verify_image_proposal),
                                         ('E02', radiometric_proposal, verify_radiometric_proposal)):
            spec = replace(self.spec, profile=profile)
            p = propose(spec, self.profile, self.assets, **self.args)
            source = p['architecture']['source']
            self.assertEqual(source['imageProfile']['originalProjection'], 'asterion.initial-image-originals/1')
            self.assertEqual(source['ownedAssets']['initialImages'], self.assets['initialImages'])
            verify(p, approval_binding=self.args['approval_binding'])
            for bad in ({}, {'0' * 64: 'png'}, {'A' * 64: 'jpeg'}, {'9' * 64: 'gif'},
                        {digest(i): 'webp' for i in range(17)}):
                with self.subTest(profile=profile, catalog=bad), self.assertRaises(OwnedFault):
                    propose(spec, self.profile, {**self.assets, 'initialImages': bad}, **self.args)

    def test_cannot_swap_profiles_roles_observation_or_loss(self):
        with self.assertRaises(OwnedFault):
            verify_image_proposal(self.proposal, approval_binding=self.args['approval_binding'])
        with self.assertRaises(OwnedFault):
            radiometric_template(replace(self.spec, profile='E01'), self.profile)
        for key in ('alias', 'validity', 'role', 'authority'):
            with self.subTest(key), self.assertRaises(OwnedFault):
                candidate = deepcopy(self.proposal)
                source = candidate['architecture']['source']
                step = candidate['acquisition']['stages'][4]
                if key == 'alias':
                    step['objectives'][0]['target'] = 'tokens'
                elif key == 'validity':
                    step['inputs']['reference_valid'] = 'brief_tokens'
                elif key == 'role':
                    source['acquisitionComponents'][4]['sequence_root'] = 'radiance_scene'
                else:
                    source['approvalBinding'] = digest('other')
                verify_radiometric_proposal(candidate, approval_binding=self.args['approval_binding'])

    def test_check_resource_limits_before_training(self):
        for bad in ({'steps': 5}, {'maximum_sample_bytes': 1032}):
            with self.subTest(bad), self.assertRaises(OwnedFault):
                radiometric_proposal(self.spec, self.profile, self.assets, **{**self.args, **bad})
        for views, tokens in ((1, 32), (False, 32), (1 << 40, 32), (2, 0), (2, 1 << 40)):
            with self.subTest(views=views, tokens=tokens), self.assertRaises(OwnedFault):
                profile = {**self.profile, 'physical': dict(inverse=dict(maximumViews=views, tokenCapacity=tokens))}
                radiometric_template(self.spec, profile)

    def test_spectral_extent_bound_independently_of_rgba_and_fit_count(self):
        for physical, bands in ((dict(spectralCount=3), 3),
                                (dict(transport=dict(wavelengthsNm=[430, 475, 512, 566, 620])), 5)):
            profile = dict(self.profile, physical={**self.profile['physical'], **physical})
            proposal = radiometric_proposal(self.spec, profile, self.assets, **self.args)
            chosen = proposal['architecture']['source']['imageProfile']
            self.assertEqual(chosen['spectralCount'], bands)
            self.assertEqual(chosen['inverse']['maximumViews'], 3)
            self.assertNotIn('transport', chosen)
            self.assertEqual(len(verify_radiometric_proposal(proposal,
                             approval_binding=self.args['approval_binding'])), 10)
        # Old acquisition-only topologies do not acquire a made-up spectral
        # extent just because the codec is RGB(A).
        self.assertNotIn('spectralCount', self.arch['source']['imageProfile'])

    def test_spectral_selection_rejects_ambiguous_or_unbounded_quadrature(self):
        for physical in (dict(spectralCount=0), dict(spectralCount=True), dict(spectralCount=(1 << 17) + 1),
                         dict(transport=dict(wavelengthsNm=[530, 500])),
                         dict(transport=dict(wavelengthsNm=[540, 540])),
                         dict(transport=dict(wavelengthsNm=[410, float('nan')])),
                         dict(transport=dict(wavelengthsNm=[420, 510, 590]), spectralCount=4)):
            profile = dict(self.profile, physical={**self.profile['physical'], **physical})
            with self.subTest(physical=physical), self.assertRaises(OwnedFault):
                radiometric_proposal(self.spec, profile, self.assets, **self.args)
