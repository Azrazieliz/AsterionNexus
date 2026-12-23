"""Symbolic and hostile E05 build checks. No music, model or self-approval."""
from copy import deepcopy
import json
from unittest import TestCase

from asterion.owned import portable
from asterion.owned.bootstrap_sound import sound_proposal, verify_sound_proposal
from asterion.owned.contracts import Architecture, OwnedFault, canonical, digest
from asterion.owned.graph_contract import validate_graph


class SoundBootstrapTest(TestCase):
    def setUp(self):
        self.spec = Architecture('E05', width=4, depth=1, heads=1, latent_channels=2, context_width=4,
                                 codec_widths=(4,), vocabulary=264, window=4, memory_slots=2, sample_rate=8000)
        self.profile = dict(id='neutral', extent=[16], context_capacity=4, token_capacity=8,
                            construction=dict(nodes=2, label_tokens=4),
                            long_form=dict(prefixSamples=4, formTokenCapacity=8), steps=2, maximum_steps=4)
        self.approval = digest('engineering-test-only')
        self.args = dict(approval_binding=self.approval, steps=16, seed=7, checkpoint_every=4, learning_rate=.001)
        self.assets = {'tokenizer': {'merges': []}}
        self.proposal = sound_proposal(self.spec, self.profile, self.assets, **self.args)
        self.arch = self.proposal['architecture']

    def test_symbolic_topology_is_exact_and_contains_no_selection_or_session_data(self):
        from asterion.owned.bootstrap_sound import sound_template
        template = sound_template(self.spec, self.profile)
        self.assertEqual(set(template), {'architecture', 'stages'})
        signed = deepcopy(self.proposal['architecture'])
        signed['source'].pop('approvalBinding')
        signed['source'].pop('ownedAssets')
        self.assertEqual(template['architecture'], signed)
        self.assertEqual(template['stages'], self.proposal['acquisition']['stages'])
        self.assertEqual(set(signed['source']), {'author', 'purpose', 'ownedArchitecture',
            'acquisitionComponents', 'soundProfile', 'parameterNames'})
        with self.assertRaises(OwnedFault):
            sound_template(self.spec, self.profile, maximum_sample_bytes=0)

    def test_exact_v2_graphs_and_ordinary_slots_are_the_same_set(self):
        programs = verify_sound_proposal(json.loads(canonical(self.proposal)), approval_binding=self.approval)
        self.assertEqual(len(programs), 9)
        self.assertEqual(len(self.arch['parameters']), 182)
        symbols = {}
        for g in programs.values():
            for k, row in g['parameters'].items():
                self.assertEqual(row['owned_name'], self.arch['source']['parameterNames'][k])
                self.assertEqual(row['shape'], self.arch['parameters'][k]['shape'])
                self.assertEqual(set(row), {'shape', 'dtype', 'owned_name'})
                symbols[row['owned_name']] = {k: row[k] for k in ('shape', 'dtype')}
        self.assertEqual(set(symbols), set(self.arch['source']['parameterNames'].values()))
        # The exact field consumed by both ordinary Heun integrations, not a
        # codec output, assembled by the ordinary materializer's own lowerer.
        for name in ('flow', 'flow-continuation'):
            graph = programs['owned/neutral/' + name]
            inputs = {k: row['shape'] for k, row in graph['inputs'].items()}
            flow = portable.lower_flow(dict(architecture=self.spec.record(), parameters=symbols), inputs,
                                       steps=2, maximum_steps=4, root='audio')
            self.assertEqual(flow['field'], graph)
            self.assertEqual('source' in inputs, name == 'flow-continuation')

    def test_distinct_stage_outputs_reach_every_actual_slot(self):
        roles = self.arch['source']['acquisitionComponents']
        self.assertEqual([r['component'] for r in roles], ['sound-structure', 'long-form-sound',
                         'audio-codec', 'audio-flow', 'audio-continuation', 'native-conditioning'])
        used = set()
        for role, step in zip(roles, self.proposal['acquisition']['stages'], strict=True):
            self.assertEqual((role['component'], role['component']), (step['entry'], step['corpus']))
            graph = self.arch['programs'][step['entry']]
            check = validate_graph(graph, **self.arch['limits'])
            dependencies = check['output_dependencies']
            outputs = {row['output'] for row in step['objectives']}
            self.assertEqual(outputs, set(dependencies))
            used.update(*dependencies.values())
            if role['component'] == 'native-conditioning':
                self.assertTrue({'labels', 'fields', 'adjacency', 'valid'} <= set(graph['inputs']))
                self.assertTrue({'parameter/construction.numeric.0.weight', 'parameter/construction.edge.3.weight',
                    'parameter/intent.tokens.weight', 'parameter/score_context.weight',
                    'parameter/structure.tokens.weight', 'parameter/audio.output.weight'} <= set(dependencies['velocity']))
        self.assertEqual(used, set(self.arch['parameters']))

    def test_continuation_can_only_see_exact_prefix_and_measures_output_splice(self):
        graph = self.arch['programs']['audio-continuation']
        users = [node for node in graph['nodes'] if 'media' in node['inputs']]
        self.assertEqual(len(users), 1)
        self.assertEqual((users[0]['op'], users[0]['attrs']), ('slice', {'start': [0, 0, 0], 'shape': [1, 2, 4]}))
        self.assertNotIn('source', graph['inputs'])
        checked = validate_graph(graph, **self.arch['limits'])
        for name, length in [('retained_prefix', 4), ('splice_delta', 3)]:
            self.assertEqual(checked['shapes'][graph['outputs'][name]], (1, 2, length))
            self.assertIn('parameter/audio.source.weight', checked['output_dependencies'][name])
            self.assertIn('parameter/audio.codec.decoder.2.weight', checked['output_dependencies'][name])

    def test_different_capacity_including_odd_pcm_extent(self):
        spec = Architecture('E05', width=8, depth=2, heads=2, latent_channels=3, context_width=6,
                            codec_widths=(4, 8), vocabulary=270, window=4, memory_slots=2)
        profile = deepcopy(self.profile)
        profile['extent'] = [31]
        profile['long_form']['formTokenCapacity'] = 16
        p = sound_proposal(spec, profile, self.assets, **self.args)
        heads = verify_sound_proposal(p, approval_binding=self.approval)
        self.assertEqual(heads['owned/neutral/long-form']['inputs']['tokens']['shape'], [1, 16])
        self.assertEqual(heads['owned/neutral/flow']['inputs']['state']['shape'], [1, 3, 8])
        self.assertEqual(heads['owned/neutral/decode']['nodes'][-1]['shape'], [1, 2, 31])

    def test_reject_substitutions_even_when_scalar_and_tensor_counts_match(self):
        for mutation in ('mapping', 'gradient', 'stage', 'scope', 'approval'):
            with self.subTest(mutation=mutation), self.assertRaises(OwnedFault):
                value = deepcopy(self.proposal)
                source = value['architecture']['source']
                if mutation == 'mapping':
                    source['parameterNames']['parameter/long_form.logits.weight'] = 'structure.logits.weight'
                elif mutation == 'gradient':
                    value['architecture']['programs']['audio-flow']['nodes'][-1]['attrs']['padding'] = [0]
                elif mutation == 'stage':
                    value['acquisition']['stages'][1]['entry'] = 'sound-structure'
                elif mutation == 'scope':
                    source['soundProfile']['long_form']['prefixSamples'] += 1
                else:
                    source['approvalBinding'] = digest('different selected authority')
                verify_sound_proposal(value, approval_binding=self.approval)

    def test_fail_closed_before_unbounded_allocation_or_incomplete_schedule(self):
        for args in ({'steps': 5}, {'maximum_sample_bytes': 3}, {'approval_binding': '0' * 64}, {'seed': -1}):
            with self.assertRaises(OwnedFault):
                sound_proposal(self.spec, self.profile, self.assets, **{**self.args, **args})
        for profile in ({'extent': [4]}, {'long_form': {}}, {'token_capacity': 2**40},
                        {'construction': {'nodes': 3_000, 'label_tokens': 500_000}}):
            with self.assertRaises(OwnedFault):
                sound_proposal(self.spec, {**self.profile, **profile}, self.assets, **self.args)
