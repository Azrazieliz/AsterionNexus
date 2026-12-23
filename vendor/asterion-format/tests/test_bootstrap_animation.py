"""E04 selection parity and hostile-input checks. No learned quality claims."""
from copy import deepcopy
import json
from unittest import TestCase

from asterion.owned import portable
from asterion.owned.bootstrap_animation import animation_template, animation_proposal, verify_animation_proposal
from asterion.owned.contracts import Architecture, OwnedFault, canonical, digest
from asterion.owned.graph_contract import validate_graph


def selected():
    spec = Architecture('E04', width=4, depth=1, heads=1, codec_widths=(4,), input_channels=4,
                        latent_channels=2, context_width=4, vocabulary=264, window=4, memory_slots=2)
    profile = dict(id='neutral', extent=[4, 4, 4], context_capacity=8, token_capacity=24,
                   construction=dict(nodes=2, label_tokens=4), steps=2, maximum_steps=4)
    args = dict(approval_binding=digest('engineering-motion-regression-only'),
                steps=16, seed=19, checkpoint_every=4, learning_rate=.001)
    return spec, profile, dict(tokenizer=dict(merges=[])), args


class AnimationBootstrapTest(TestCase):
    @classmethod
    def setUpClass(cls):
        cls.spec, cls.profile, cls.assets, cls.args = selected()
        cls.proposal = animation_proposal(cls.spec, cls.profile, cls.assets, **cls.args)
        cls.arch = cls.proposal['architecture']

    def test_unsigned_template_carries_no_originals_or_grants(self):
        template = animation_template(self.spec, {**self.profile, 'original': 'held out'})
        self.assertEqual(set(template), {'architecture', 'stages'})
        source = template['architecture']['source']
        self.assertFalse({'approvalBinding', 'ownedAssets', 'evidence', 'steps', 'seed'} & set(source))
        self.assertNotIn('original', source['animationProfile'])
        self.assertEqual(template['stages'], self.proposal['acquisition']['stages'])
        self.assertEqual(template['architecture']['programs'], self.arch['programs'])
        for slot in template['architecture']['parameters'].values():
            self.assertEqual(set(slot), {'dtype', 'trainable', 'shape', 'initializer'})

    def test_production_shape_catalog_and_both_heun_fields_match(self):
        heads = verify_animation_proposal(json.loads(canonical(self.proposal)),
                                          approval_binding=self.args['approval_binding'])
        self.assertEqual(len(heads), 11)
        actual = {}
        for graph in heads.values():
            for slot, p in graph['parameters'].items():
                name = p['owned_name']
                self.assertEqual(self.arch['source']['parameterNames'][slot], name)
                self.assertEqual(self.arch['parameters'][slot]['shape'], p['shape'])
                actual[name] = dict(shape=p['shape'], dtype=p['dtype'])
        self.assertEqual(len(actual), 238)
        self.assertEqual(set(actual), set(self.arch['source']['parameterNames'].values()))
        self.assertEqual(actual['codec.encoder.0.weight']['shape'], [4, 4, 4, 4, 4])
        self.assertEqual(actual['edit.up.0.weight']['shape'], [4, 1, 4, 4])
        for operation in ('flow', 'flow-source'):
            graph = heads['owned/neutral/' + operation]
            lower = portable.lower_flow(dict(architecture=self.spec.record(), parameters=actual),
                {k: v['shape'] for k, v in graph['inputs'].items()}, steps=2, maximum_steps=4)
            self.assertEqual(lower['field'], graph)

    def test_all_seven_acquired_roles_reach_their_own_slots(self):
        roles = self.arch['source']['acquisitionComponents']
        self.assertEqual({row['component'] for row in roles}, {'temporal-codec', 'temporal-flow',
            'spatial-motion', 'spatial-construction', 'artwork-correspondence', 'native-conditioning',
            'edit-localization'})
        seen = set()
        for role, step in zip(roles, self.proposal['acquisition']['stages'], strict=True):
            self.assertEqual((step['entry'], step['corpus']), (role['component'], role['component']))
            graph = self.arch['programs'][step['entry']]
            check = validate_graph(graph, **self.arch['limits'])
            self.assertEqual(set(check['output_dependencies']), {loss['output'] for loss in step['objectives']})
            used = set().union(*check['output_dependencies'].values())
            seen.update(used)
            if role['objective'] == 'sequence':
                self.assertIn('parameter/' + role['sequence_root'] + '.logits.weight', used)
            if role.get('requires_native_construction'):
                self.assertTrue({'fields', 'labels', 'adjacency', 'valid'} <= set(graph['inputs']))
                self.assertIn('parameter/construction.edge.3.weight', used)
            if role['component'] == 'native-conditioning':
                self.assertIn('parameter/source.weight', used)
                self.assertEqual(graph['inputs']['image']['shape'], [1, 4, 4, 4])
                self.assertNotIn('media', graph['inputs'])
            elif role['component'] == 'temporal-flow':
                self.assertFalse({'image', 'source', 'media'} & set(graph['inputs']))
            elif role['component'] == 'artwork-correspondence':
                self.assertEqual(graph['inputs']['media']['shape'], [1, 4, 4, 4])
                self.assertIn('parameter/artwork_source_context.weight', used)
                self.assertIn('parameter/codec.encoder.0.weight', used)
            elif role['component'] == 'edit-localization':
                self.assertEqual(step['objectives'][0]['validity'], 'editable_valid')
        self.assertEqual(seen, set(self.arch['parameters']))

    def test_temporal_and_spatial_gradients_follow_decoded_odd_extent(self):
        spec = Architecture('E04', width=8, depth=2, heads=2, codec_widths=(4, 8),
                            latent_channels=3, context_width=6, vocabulary=270, window=5, memory_slots=3)
        p = animation_proposal(spec, {**self.profile, 'extent': [5, 7, 9]}, self.assets, **self.args)
        graphs = p['architecture']['programs']
        self.assertEqual(graphs['temporal-flow']['inputs']['state']['shape'], [1, 3, 2, 2, 3])
        codec = graphs['temporal-codec']
        self.assertEqual(codec['inputs']['media']['shape'], [1, 4, 5, 7, 9])
        check = validate_graph(codec, **p['architecture']['limits'])
        nodes = {n['id']: n for n in codec['nodes']}
        original = codec['outputs']['reconstruction']
        for axis, key in enumerate(('frame_delta', 'row_delta', 'column_delta'), start=2):
            shape = [1, 4, 5, 7, 9]
            shape[axis] -= 1
            delta = nodes[codec['outputs'][key]]
            self.assertEqual(delta['op'], 'sub')
            self.assertEqual(delta['shape'], shape)
            for offset, edge in zip((1, 0), delta['inputs'], strict=True):
                self.assertEqual(nodes[edge]['inputs'], [original])
                start = [0] * 5
                start[axis] = offset
                self.assertEqual(nodes[edge]['attrs'], dict(start=start, shape=shape))
            self.assertIn('parameter/codec.decoder.4.weight', check['output_dependencies'][key])

    def test_reject_broken_supervision_or_ordinary_entry_substitution(self):
        for mutation in ('gradient', 'source', 'scope', 'alias', 'validity'):
            with self.subTest(mutation=mutation), self.assertRaises(OwnedFault):
                candidate = deepcopy(self.proposal)
                source = candidate['architecture']['source']
                graphs = candidate['architecture']['programs']
                stages = candidate['acquisition']['stages']
                if mutation == 'gradient':
                    stages[0]['objectives'][1]['target'] = 'column_delta'
                elif mutation == 'source':
                    graphs['artwork-correspondence']['inputs']['media']['shape'] = [1, 4, 1, 4, 4]
                elif mutation == 'scope':
                    source['approvalBinding'] = digest('other')
                elif mutation == 'alias':
                    source['parameterNames']['parameter/spatial_plan.logits.weight'] = 'artwork_plan.logits.weight'
                else:
                    stages[-1]['objectives'][0]['validity'] = 'editable'
                verify_animation_proposal(candidate, approval_binding=self.args['approval_binding'])

    def test_fail_closed_before_unbounded_allocation_or_incomplete_schedule(self):
        for args in ({'steps': 6}, {'maximum_sample_bytes': 1024}, {'approval_binding': '0' * 64}, {'seed': -1}):
            with self.assertRaises(OwnedFault):
                animation_proposal(self.spec, self.profile, self.assets, **{**self.args, **args})
        for overrides in ({'extent': [1, 8, 8]}, {'extent': [4, 8, 2**40]}, {'token_capacity': 2**40},
                          {'construction': {'nodes': 3_000, 'label_tokens': 500_000}}):
            with self.assertRaises(OwnedFault):
                animation_template(self.spec, {**self.profile, **overrides})

    def test_selected_apng_annotation_scope_must_survive_reconstruction(self):
        from pathlib import Path
        import sys
        from unittest.mock import patch
        qa = str(Path(__file__).resolve().parents[1] / 'native' / 'qa')
        with patch.object(sys, 'path', [qa, *sys.path]):
            from initial_animation_genesis_smoke import digital
            candidate, originals, samples = digital()
        from hashlib import sha256
        assets = candidate['architecture']['source']['ownedAssets']
        bank = assets['initialAnimation']
        entry, = bank['studies']
        self.assertEqual(originals, [sha256(bytes.fromhex(entry['apng'])).hexdigest(),
                                     sha256(entry['annotations'].encode()).hexdigest()])
        self.assertEqual([x['evidence'] for x in samples], [originals[:1]] + [originals] * 6)
        self.assertEqual(len(verify_animation_proposal(candidate, approval_binding=self.args['approval_binding'])), 11)
        for attack in ('changed', 'alias', 'timing', 'sealed', 'no-boundary'):
            modified = deepcopy(assets)
            bank = modified['initialAnimation']
            entry, = bank['studies']
            if attack == 'changed':
                entry['apng'] += '00'
            elif attack == 'alias':
                bank['studies'].append(deepcopy(entry))
            elif attack == 'timing':
                notes = json.loads(entry['annotations'])
                notes['durations'][1]['numerator'] = 0
                entry['annotations'] = canonical(notes).decode()
            elif attack == 'sealed':
                entry['heldOut'] = True
            else:
                bank['declaredBoundaries'] = []
            with self.subTest(attack=attack), self.assertRaises(OwnedFault):
                animation_proposal(self.spec, self.profile, modified, **self.args)
