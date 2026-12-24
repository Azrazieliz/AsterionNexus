"""E01 selection parity and hostile-input checks. No learned quality claims."""
from copy import deepcopy
import json
from unittest import TestCase

from asterion.owned import portable
from asterion.owned.bootstrap_image import image_template, image_proposal, verify_image_proposal
from asterion.owned.contracts import Architecture, OwnedFault, canonical, digest
from asterion.owned.graph_contract import validate_graph


def selected():
    spec = Architecture('E01', width=4, depth=1, heads=1, codec_widths=(4,), input_channels=4,
                        latent_channels=2, context_width=4, vocabulary=264, window=4, memory_slots=2)
    profile = dict(id='neutral', extent=[4, 4], context_capacity=8, token_capacity=64,
                   construction=dict(nodes=2, label_tokens=4), steps=2, maximum_steps=4)
    args = dict(approval_binding=digest('engineering-image-regression-only'),
                steps=16, seed=19, checkpoint_every=4, learning_rate=.001)
    return spec, profile, dict(tokenizer=dict(merges=[])), args


class ImageBootstrapTest(TestCase):
    @classmethod
    def setUpClass(cls):
        cls.spec, cls.profile, cls.assets, cls.args = selected()
        cls.proposal = image_proposal(cls.spec, cls.profile, cls.assets, **cls.args)
        cls.arch = cls.proposal['architecture']

    def test_unsigned_template_carries_no_originals_or_grants(self):
        template = image_template(self.spec, {**self.profile, 'original': 'held out'})
        self.assertEqual(set(template), {'architecture', 'stages'})
        source = template['architecture']['source']
        self.assertFalse({'approvalBinding', 'ownedAssets', 'evidence', 'steps', 'seed'} & set(source))
        self.assertNotIn('original', source['imageProfile'])
        self.assertEqual(template['stages'], self.proposal['acquisition']['stages'])
        self.assertEqual(template['architecture']['programs'], self.arch['programs'])
        for slot in template['architecture']['parameters'].values():
            self.assertEqual(set(slot), {'dtype', 'trainable', 'shape', 'initializer'})

    def test_explicit_artwork_production_extent_and_actual_gradient_curriculum(self):
        from math import prod
        spec = Architecture('E01', width=256, depth=8, heads=8, codec_widths=(64,128,256),
                            input_channels=4, latent_channels=16, context_width=128,
                            vocabulary=4096, window=64, memory_slots=32)
        profile=dict(id='production-scale-architecture-check',extent=[384,384],context_capacity=48,
                     token_capacity=256,construction=dict(nodes=32,label_tokens=64),steps=24,maximum_steps=64,
                     architectureLimits=dict(maximum_nodes=15000,maximum_parameters=12000,
                                             maximum_tensor_elements=64<<20,maximum_total_elements=512<<20),
                     artworkGradientCurriculum=[dict(distance=2,weight=.25),dict(distance=8,weight=.15)])
        proposal=image_proposal(spec,profile,self.assets,**{**self.args,'steps':1000,'maximum_sample_bytes':32<<20})
        actual=proposal['architecture']; self.assertEqual(actual['limits'],profile['architectureLimits'])
        self.assertGreater(sum(prod(row['shape']) for row in actual['parameters'].values()),40_000_000)
        self.assertEqual(len(verify_image_proposal(proposal,approval_binding=self.args['approval_binding'])),8)
        extra=proposal['acquisition']['stages'][0]['objectives'][-2:]
        self.assertEqual([o['distance'] for o in extra],[2,8])
        self.assertTrue(all(o['kind']=='spatial_gradient' and o['target']=='media' for o in extra))
        tampered=deepcopy(proposal);tampered['acquisition']['stages'][0]['objectives'][-1]['distance']=4
        with self.assertRaises(OwnedFault):verify_image_proposal(tampered,approval_binding=self.args['approval_binding'])

    def test_same_original_texture_uses_identical_codec_parameters(self):
        texture=dict(scale=2,reconstructionWeight=1.0,residualWeight=.5,gradients=[dict(distance=2,weight=.25)])
        profile={**self.profile,'artworkTextureCurriculum':texture}
        proposal=image_proposal(self.spec,profile,self.assets,**self.args)
        arch=proposal['architecture'];codec=arch['programs']['codec'];check=validate_graph(codec,**arch['limits'])
        self.assertEqual(len(verify_image_proposal(proposal,approval_binding=self.args['approval_binding'])),8)
        self.assertEqual(check['output_dependencies']['reconstruction'],check['output_dependencies']['texture_reconstruction'])
        self.assertEqual(check['output_dependencies']['texture_reconstruction'],check['output_dependencies']['texture_residual'])
        self.assertEqual(codec['inputs']['texture_source']['shape'],codec['inputs']['media']['shape'])
        losses=proposal['acquisition']['stages'][0]['objectives'][-3:]
        self.assertEqual([o['target'] for o in losses],['media','texture_residual','media'])
        self.assertTrue(all(o['validity']=='texture_valid' for o in losses))
        altered=deepcopy(proposal);altered['acquisition']['stages'][0]['objectives'][-2]['target']='media'
        with self.assertRaises(OwnedFault):verify_image_proposal(altered,approval_binding=self.args['approval_binding'])

    def test_full_artwork_corpus_has_actual_banks_and_derived_targets(self):
        from asterion.owned.bootstrap_image import artwork_corpus_proposal
        names={role:"admitted-"+role for role in ("codec","image-flow","analytic-drawing","native-conditioning","edit-localization")}
        proposal=artwork_corpus_proposal(self.spec,self.profile,self.assets,corpora=names,
            allow_unlabeled=True,**{**self.args,'checkpoint_every':1})
        marker=proposal['architecture']['source']['imageProfile']['corpusFlowProjection']
        self.assertEqual(marker,dict(schema='asterion.e01-native-corpus-codec-flow/1',allowUnlabeled=True,corpora=names))
        self.assertEqual([r['corpus'] for r in proposal['acquisition']['stages']],list(names.values()))
        codec,flow=proposal['acquisition']['stages'][:2]
        self.assertEqual([r['validity'] for r in codec['objectives']],['media_valid','row_delta_valid','column_delta_valid'])
        self.assertEqual(flow['objectives'][0]['validity'],'latent_valid')
        self.assertEqual(len(verify_image_proposal(proposal,approval_binding=self.args['approval_binding'])),8)
        bad=deepcopy(proposal);bad['acquisition']['stages'][1]['objectives'][0]['target']='media'
        with self.assertRaises(OwnedFault):verify_image_proposal(bad,approval_binding=self.args['approval_binding'])
        weights={role:i+1 for i,role in enumerate(names)}
        batched=artwork_corpus_proposal(self.spec,self.profile,self.assets,corpora=names,stage_weights=weights,**self.args)
        self.assertEqual([row['weight'] for row in batched['acquisition']['stages']],list(weights.values()))
        self.assertEqual(batched['acquisition']['checkpoint_every'],self.args['checkpoint_every'])
        self.assertEqual(len(verify_image_proposal(batched,approval_binding=self.args['approval_binding'])),8)

    def test_same_original_interventions_are_explicit_and_preserve_full_document_boundaries(self):
        from asterion.owned.bootstrap_image import artwork_corpus_proposal
        names={role:"admitted-"+role for role in ("codec","image-flow","analytic-drawing","native-conditioning","edit-localization")}
        policy=dict(schema='asterion.e01-same-original-interventions/1',regions=True,contours=True)
        proposal=artwork_corpus_proposal(self.spec,self.profile,self.assets,corpora=names,self_supervision=policy,**self.args)
        self.assertEqual(proposal['architecture']['source']['imageProfile']['corpusFlowProjection']['selfSupervision'],policy)
        self.assertEqual(len(verify_image_proposal(proposal,approval_binding=self.args['approval_binding'])),8)
        with self.assertRaises(OwnedFault):
            artwork_corpus_proposal(self.spec,{**self.profile,'drawingFrame':'canvas'},self.assets,corpora=names,self_supervision=policy,**self.args)

    def test_production_shape_catalog_and_both_heun_fields_match(self):
        heads = verify_image_proposal(json.loads(canonical(self.proposal)),
                                          approval_binding=self.args['approval_binding'])
        self.assertEqual(len(heads), 8)
        actual = {}
        for graph in heads.values():
            for slot, p in graph['parameters'].items():
                name = p['owned_name']
                self.assertEqual(self.arch['source']['parameterNames'][slot], name)
                self.assertEqual(self.arch['parameters'][slot]['shape'], p['shape'])
                actual[name] = dict(shape=p['shape'], dtype=p['dtype'])
        self.assertEqual(len(actual), 202)
        self.assertEqual(set(actual), set(self.arch['source']['parameterNames'].values()))
        self.assertEqual(actual['codec.encoder.0.weight']['shape'], [4, 4, 4, 4])
        self.assertEqual(actual['edit.up.0.weight']['shape'], [4, 1, 4, 4])
        for operation in ('flow', 'flow-source'):
            graph = heads['owned/neutral/' + operation]
            lower = portable.lower_flow(dict(architecture=self.spec.record(), parameters=actual),
                {k: v['shape'] for k, v in graph['inputs'].items()}, steps=2, maximum_steps=4)
            self.assertEqual(lower['field'], graph)


    def test_all_five_acquisition_roles_reach_their_own_slots(self):
        roles = self.arch['source']['acquisitionComponents']
        self.assertEqual([row['component'] for row in roles], ['codec', 'image-flow', 'analytic-drawing',
                                                               'native-conditioning', 'edit-localization'])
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
                self.assertEqual(graph['inputs']['source']['shape'], [1, 4, 4, 4])
                self.assertNotIn('media', graph['inputs'])
                self.assertIn('parameter/codec.encoder.0.weight', used)
                self.assertIn('parameter/codec.decoder.2.weight', used)
            elif role['component'] == 'image-flow':
                self.assertFalse({'image', 'source', 'media'} & set(graph['inputs']))
                self.assertTrue({'parameter/output.weight', 'parameter/blocks.0.global_attention.v.weight',
                                 'parameter/blocks.0.local.v.weight', 'parameter/intent.tokens.weight'} <= used)
            elif role['component'] == 'edit-localization':
                self.assertEqual(step['objectives'][0]['validity'], 'editable_valid')
        self.assertEqual(seen, set(self.arch['parameters']))

    def test_protection_supervises_learned_endpoint_not_an_identity_branch(self):
        graph = self.arch['programs']['native-conditioning']
        stage = self.proposal['acquisition']['stages'][3]
        self.assertEqual(stage['objectives'][1], dict(kind='l1', output='protected_endpoint', target='media',
                                                      validity='protected', weight=1))
        nodes = {n['id']: n for n in graph['nodes']}
        outputs = graph['outputs']
        decoder = next(n for n in nodes.values() if 'parameter/codec.decoder.0.weight' in n['inputs'])
        endpoint = nodes[decoder['inputs'][0]]
        self.assertEqual((endpoint['op'], endpoint['inputs'][0]), ('add', 'state'))
        advance = nodes[endpoint['inputs'][1]]
        self.assertEqual((advance['op'], advance['inputs'][1]), ('mul', outputs['velocity']))
        remaining = nodes[nodes[advance['inputs'][0]]['inputs'][0]]
        self.assertEqual((remaining['op'], remaining['inputs'][1]), ('sub', 'time'))
        self.assertEqual(nodes[remaining['inputs'][0]]['attrs']['values'], [1])
        used = validate_graph(graph, **self.arch['limits'])['output_dependencies']
        self.assertTrue(set(used['velocity']) < set(used['protected_endpoint']))

    def test_spatial_gradients_follow_decoded_odd_extent(self):
        spec = Architecture('E01', width=8, depth=2, heads=2, codec_widths=(4, 8),
                            latent_channels=3, context_width=6, vocabulary=270, window=5, memory_slots=3)
        p = image_proposal(spec, {**self.profile, 'extent': [7, 9]}, self.assets, **self.args)
        graphs = p['architecture']['programs']
        self.assertEqual(graphs['image-flow']['inputs']['state']['shape'], [1, 3, 2, 3])
        codec = graphs['codec']
        self.assertEqual(codec['inputs']['media']['shape'], [1, 4, 7, 9])
        check = validate_graph(codec, **p['architecture']['limits'])
        nodes = {n['id']: n for n in codec['nodes']}
        original = codec['outputs']['reconstruction']
        for axis, key in enumerate(('row_delta', 'column_delta'), start=2):
            shape = [1, 4, 7, 9]
            shape[axis] -= 1
            delta = nodes[codec['outputs'][key]]
            self.assertEqual(delta['op'], 'sub')
            self.assertEqual(delta['shape'], shape)
            for offset, edge in zip((1, 0), delta['inputs'], strict=True):
                self.assertEqual(nodes[edge]['inputs'], [original])
                start = [0] * 4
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
                    graphs['native-conditioning']['outputs']['protected_endpoint'] = 'source'
                elif mutation == 'scope':
                    source['approvalBinding'] = digest('other')
                elif mutation == 'alias':
                    source['parameterNames']['parameter/analytic_drawing.logits.weight'] = 'output.weight'
                else:
                    stages[-1]['objectives'][0]['validity'] = 'editable'
                verify_image_proposal(candidate, approval_binding=self.args['approval_binding'])

    def test_fail_closed_before_unbounded_allocation_or_incomplete_schedule(self):
        for args in ({'steps': 4}, {'maximum_sample_bytes': 1024}, {'approval_binding': '0' * 64}, {'seed': -1}):
            with self.assertRaises(OwnedFault):
                image_proposal(self.spec, self.profile, self.assets, **{**self.args, **args})
        for overrides in ({'extent': [1, 8]}, {'extent': [8, 2**40]}, {'token_capacity': 2**40},
                          {'construction': {'nodes': 3_000, 'label_tokens': 500_000}}):
            with self.assertRaises(OwnedFault):
                image_template(self.spec, {**self.profile, **overrides})
