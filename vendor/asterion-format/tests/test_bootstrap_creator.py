"""Generated tiny dimensions for E09 role and producer parity checks."""
from copy import deepcopy
import json
from unittest import TestCase

from asterion.owned.bootstrap_creator import creator_template, creator_proposal, verify_creator_proposal
from asterion.owned.contracts import Architecture, OwnedFault, canonical, digest
from asterion.owned.graph_contract import validate_graph


def selected():
    spec = Architecture('E09', width=4, depth=1, heads=1, codec_widths=(4,), input_channels=4,
                        latent_channels=2, context_width=4, vocabulary=264, window=4, memory_slots=2)
    profile = dict(id='neutral', context_capacity=12, token_capacity=16,
                   observation_profiles=dict(image=dict(source_extent=[4, 4, 4]), audio=dict(source_extent=[2, 16]),
                       video=dict(source_extent=[4, 3, 4, 4]), geometry=dict(construction_profile=dict(nodes=2, label_tokens=4)),
                       text={}))
    args = dict(approval_binding=digest('engineering-creator-regression-only'),
                steps=16, seed=19, checkpoint_every=4, learning_rate=.001)
    return spec, profile, dict(tokenizer=dict(merges=[])), args


def inputs_reached(graph, output):
    edges = {graph['outputs'][output]}
    for row in reversed(graph['nodes']):
        if row['id'] in edges:
            edges.update(row['inputs'])
    return edges.intersection(graph['inputs'])


class CreatorBootstrapTest(TestCase):
    @classmethod
    def setUpClass(cls):
        cls.spec, cls.profile, cls.assets, cls.args = selected()
        cls.proposal = creator_proposal(cls.spec, cls.profile, cls.assets, **cls.args)
        cls.arch = cls.proposal['architecture']

    def test_only_graphs_no_originals_or_grants_in_template(self):
        profile = deepcopy(self.profile)
        profile['observation_profiles']['video']['evidence'] = ['not-an-asset']
        profile['observation_profiles']['text']['sealed'] = 'never-copy'
        template = creator_template(self.spec, profile)
        self.assertNotIn(b'never-copy', canonical(template))
        self.assertNotIn(b'not-an-asset', canonical(template))
        source = template['architecture']['source']
        self.assertFalse({'approvalBinding', 'ownedAssets', 'evidence', 'steps', 'seed'} & set(source))
        self.assertEqual(template['stages'], self.proposal['acquisition']['stages'])
        self.assertEqual(template['architecture']['programs'], self.arch['programs'])
        for slot in template['architecture']['parameters'].values():
            self.assertEqual(set(slot), {'dtype', 'trainable', 'shape', 'initializer'})

    def test_production_shape_catalog_and_positions_match(self):
        heads = verify_creator_proposal(json.loads(canonical(self.proposal)),
                                        approval_binding=self.args['approval_binding'])
        actual = set()
        for graph in heads.values():
            for slot, p in graph['parameters'].items():
                actual.add(slot)
                self.assertEqual(self.arch['source']['parameterNames'][slot], p['owned_name'])
                self.assertEqual(self.arch['parameters'][slot]['shape'], p['shape'])
        self.assertEqual(len(actual), 168)
        self.assertEqual(actual, set(self.arch['parameters']))
        for modality, extra in [('image', 4), ('audio', 8), ('video', 8), ('geometry', 2), ('text', 0)]:
            graph = heads[f'owned/neutral/{modality}-source-interpretation']
            self.assertEqual(graph['inputs']['native']['shape'], [1, 12 + extra, 4])
            self.assertEqual(graph['inputs']['native_mask']['shape'], [1, 1, 1, 12 + extra])
        for modality, rank, channels in [('image', 2, 4), ('audio', 1, 2), ('video', 3, 4)]:
            graph = heads[f'owned/neutral/{modality}-source-features']
            slot = f'parameter/{modality}_source.stages.0.0.weight'
            self.assertEqual(graph['parameters'][slot]['shape'], [4, channels, *([3] * rank)])

    def test_eight_connected_roles_and_all_five_induction_losses(self):
        roles = self.arch['source']['acquisitionComponents']
        self.assertEqual([x['component'] for x in roles], ['native-construction', 'operator-induction',
            'source-image', 'source-audio', 'source-video', 'source-geometry', 'source-text', 'architecture-synthesis'])
        seen = set()
        for row, step in zip(roles, self.proposal['acquisition']['stages'], strict=True):
            role = row['component']
            self.assertEqual((step['entry'], step['corpus']), (role, role))
            graph = self.arch['programs'][role]
            check = validate_graph(graph, **self.arch['limits'])
            outputs = check['output_dependencies']
            self.assertEqual(set(outputs), {loss['output'] for loss in step['objectives']})
            for output, slots in outputs.items():
                self.assertEqual(inputs_reached(graph, output), set(graph['inputs']))
                self.assertIn('parameter/intent.attention.3.q.weight', slots)
                seen.update(slots)
            if role == 'operator-induction':
                self.assertEqual(set(graph['inputs']), {'terms', 'brief_tokens'})
                for port, head in [('family', 'family'), ('resource_prediction', 'cost'), ('parameters', 'parameter'),
                                   ('obligations', 'obligation'), ('logits', 'program.logits')]:
                    self.assertIn('parameter/' + head + '.weight', outputs[port])
                    self.assertIn('parameter/program.blocks.0.native_attention.v.weight', outputs[port])
            elif role.startswith('source-'):
                modality = role[7:]
                self.assertEqual(row['observation_modality'], modality)
                self.assertIn('parameter/observation.logits.weight', outputs['logits'])
                if modality == 'geometry':
                    self.assertIn('parameter/construction.edge.3.weight', outputs['logits'])
                    self.assertTrue({'fields', 'labels', 'adjacency', 'valid'} <= set(graph['inputs']))
                elif modality == 'text':
                    self.assertEqual(set(graph['inputs']), {'source_text', 'tokens'})
                else:
                    self.assertIn(f'parameter/{modality}_source.project.weight', outputs['logits'])
                    self.assertIn('media', graph['inputs'])
            else:
                self.assertIn('parameter/program.logits.weight', outputs['logits'])
                self.assertIn('architecture_brief' if role == 'architecture-synthesis' else 'brief_tokens',
                              graph['inputs'])
        self.assertEqual(seen, set(self.arch['parameters']))

    def test_alias_or_replaced_graph_rejected(self):
        for corruption in ('swapped', 'text', 'targets', 'authority'):
            with self.subTest(corruption=corruption), self.assertRaises(OwnedFault):
                candidate = deepcopy(self.proposal)
                stages = candidate['acquisition']['stages']
                graphs = candidate['architecture']['programs']
                if corruption == 'swapped':
                    graphs['source-image'] = graphs['source-video']
                if corruption == 'text':
                    stages[6]['inputs']['source_text'] = 'tokens'
                if corruption == 'targets':
                    stages[1]['objectives'][-1]['target'] = 'family'
                if corruption == 'authority':
                    candidate['architecture']['source']['approvalBinding'] = 'a' * 64
                verify_creator_proposal(candidate, approval_binding=self.args['approval_binding'])

    def test_incomplete_oversized_or_invalid_grant_refused(self):
        for change in (dict(steps=7), dict(approval_binding='0' * 64), dict(gradient_clip=float('nan')),
                       dict(maximum_sample_bytes=128)):
            with self.subTest(change=change), self.assertRaises(OwnedFault):
                creator_proposal(self.spec, self.profile, self.assets, **{**self.args, **change})
        with self.assertRaises(OwnedFault):
            creator_template(self.spec, {**self.profile, 'context_capacity': 2})
        for key in ('text', 'geometry', 'video', 'audio', 'image'):
            profile = deepcopy(self.profile)
            del profile['observation_profiles'][key]
            with self.assertRaises(OwnedFault):
                creator_template(self.spec, profile)
        for extent in ([3, 4, 4], [4, True, 4], [4, 50000, 50000], [4, 3, 4, 4]):
            profile = deepcopy(self.profile)
            profile['observation_profiles']['image']['source_extent'] = extent
            with self.assertRaises(OwnedFault):
                creator_template(self.spec, profile)
