"""Private E03 graph and selected observation regression. No quality assertions."""
from copy import deepcopy
from unittest import TestCase
import json

from asterion.owned.bootstrap_geometry import geometry_template, geometry_proposal, geometry_observation, verify_geometry_proposal
from asterion.owned.contracts import Architecture, OwnedFault, canonical, digest
from asterion.owned.graph_contract import validate_graph


def selected():
    spec = Architecture('E03', width=4, depth=1, heads=1, codec_widths=(4,), input_channels=4,
                        latent_channels=2, context_width=4, vocabulary=264, window=4, memory_slots=2)
    solid = {k: 64 for k in (
        'maximumDepthPixels maximumSamples maximumComponents maximumCells maximumNodes maximumTetrahedra '
        'maximumNonzeros maximumStencil maximumVertices maximumFaces maximumPairChecks maximumSupportLeaves '
        'maximumFreeCells maximumBalancePasses maximumIterations maximumLevels smoothingSweeps coarseSweeps '
        'maximumLabelBytes').split()}
    solid.update({k: .001 for k in (
        'screeningWeight normalSupportScale resolutionSigmaScale normalFieldScale relativeResidualTolerance '
        'absoluteResidualTolerance maximumFitPotentialRms maximumHeldoutPotentialRms minimumConfidence '
        'minimumFacingCosine maximumRelativeDepthJump minimumPositiveDepth minimumDoubleArea cameraRankTolerance '
        'barycentricTolerance maximumNormalizedSigma minimumIsovalueSeparation minimumComponentVolume').split()})
    solid.update(maximumSources=2, isovalue=.5, maximumDepth=8, minimumDepth=1, minimumFittingSamples=1,
                 minimumHeldoutSamples=0, holdoutStride=2, freeSpaceSigmaMargin=3., requireExplicitDepthPartition=True)
    profile = dict(id='neutral', context_capacity=8, token_capacity=24,
                   construction=dict(nodes=2, label_tokens=4), vertex_capacity=3, joint_capacity=2,
                   texture=dict(height=4, width=4, steps=2, maximum_steps=4),
                   references=dict(extent=[4, 4], maximum_views=2), depth_conditioning=dict(extent=[4, 4]),
                   solid_reconstruction=solid)
    args = dict(approval_binding=digest('engineering-geometry-regression-only'),
                steps=16, seed=19, checkpoint_every=4, learning_rate=.001)
    return spec, profile, dict(tokenizer=dict(merges=[])), args


class GeometryBootstrapTest(TestCase):
    @classmethod
    def setUpClass(cls):
        cls.spec, cls.profile, cls.assets, cls.args = selected()
        cls.proposal = geometry_proposal(cls.spec, cls.profile, cls.assets, **cls.args)
        cls.arch = cls.proposal['architecture']

    def test_exact_operational_heads_and_acquisition_slots(self):
        heads = verify_geometry_proposal(json.loads(canonical(self.proposal)),
                                         approval_binding=self.args['approval_binding'])
        self.assertEqual(len(heads), 13)
        slots = {k: v['shape'] for g in heads.values() for k, v in g['parameters'].items()}
        self.assertEqual(len(slots), 238)
        self.assertEqual(slots, {k: v['shape'] for k, v in self.arch['parameters'].items()})
        self.assertEqual(slots['parameter/depth_stages.0.0.weight'], [4, 6, 3, 3])
        self.assertEqual(slots['parameter/pointer_query.weight'], [12, 4])
        self.assertEqual(slots['parameter/material_context.weight'], [4, 12])
        self.assertNotIn('parameter/surface_texture.source.weight', slots)
        self.assertEqual(heads['owned/neutral/surface']['inputs']['native']['shape'], [1, 26, 4])
        self.assertEqual(heads['owned/neutral/reference-correspondence']['inputs']['native']['shape'], [1, 18, 4])

    def test_reachable_losses_cover_all_eight_roles(self):
        seen = set()
        components = self.arch['source']['acquisitionComponents']
        self.assertEqual({row['component'] for row in components}, {'geometry', 'native-surface',
            'solid-depth-construction', 'reference-reconstruction', 'reference-correspondence',
            'surface-codec', 'surface-flow', 'native-conditioning'})
        for step, row in zip(self.proposal['acquisition']['stages'], components, strict=True):
            role = row['component']
            self.assertEqual((step['entry'], step['corpus']), (role, role))
            graph = self.arch['programs'][role]
            self.assertEqual(step['inputs'], {k: k for k in graph['inputs']})
            deps = validate_graph(graph, **self.arch['limits'])['output_dependencies']
            self.assertEqual(set(deps), {loss['output'] for loss in step['objectives']})
            seen.update(set().union(*deps.values()))
            if row['objective'] == 'geometry':
                self.assertIn('parameter/vertex_encoding.2.weight', deps['vertex_pointer'])
                self.assertIn('parameter/skin_query.weight', deps['skin_weights'])
                self.assertIn('parameter/joint_parent.weight', deps['joint_parent_pointer'])
                self.assertEqual({loss.get('validity') for loss in step['objectives'] if loss['kind'] == 'mse'},
                                 {n + '_valid' for n in ('coordinates', 'uv', 'material', 'joint', 'skin_weights', 'normals')})
            if role.startswith('reference-'):
                self.assertIn('parameter/reference_projection.weight', deps['logits'])
                self.assertEqual(graph['inputs']['reference_images']['shape'], [1, 2, 4, 4, 4])
                self.assertIn('reference_valid', graph['inputs'])
            elif role == 'solid-depth-construction':
                self.assertIn('parameter/depth_projection.weight', deps['logits'])
                self.assertEqual(graph['inputs']['depth_images']['shape'], [1, 2, 6, 4, 4])
                self.assertNotIn('depth_heldout', graph['inputs'])
                self.assertIn('depth_valid', graph['inputs'])
                self.assertTrue(any(n['op'] == 'pad' and n['shape'] == [1, 18, 4] for n in graph['nodes']))
            elif role == 'native-conditioning':
                self.assertTrue(row['requires_native_construction'])
                self.assertIn('parameter/construction.edge.3.weight', deps['logits'])
            elif role == 'surface-flow':
                self.assertIn('parameter/material_context.weight', deps['velocity'])
                self.assertEqual(graph['inputs']['material']['shape'], [1, 1, 12])
            elif role == 'surface-codec':
                self.assertIn('parameter/surface_texture.codec.encoder.0.weight', deps['reconstruction'])
                self.assertIn('parameter/surface_texture.codec.decoder.2.weight', deps['reconstruction'])
        self.assertEqual(seen, set(self.arch['parameters']))

    def test_rgb_reference_is_not_a_three_channel_texture(self):
        spec = Architecture('E03', width=8, depth=2, heads=2, codec_widths=(4, 8), input_channels=3,
                            latent_channels=3, context_width=6, vocabulary=264, window=5)
        profile = deepcopy(self.profile)
        profile['texture'].update(height=7, width=9)
        profile['references'].update(extent=[3, 5], maximum_views=3)
        profile['depth_conditioning']['extent'] = [7, 5]
        p = geometry_proposal(spec, profile, self.assets, **self.args)
        graph = p['architecture']['programs']
        self.assertEqual(graph['surface-codec']['inputs']['media']['shape'], [1, 4, 7, 9])
        self.assertEqual(graph['surface-flow']['inputs']['state']['shape'], [1, 3, 2, 3])
        self.assertEqual(graph['reference-reconstruction']['inputs']['reference_images']['shape'], [1, 3, 3, 3, 5])
        self.assertEqual(graph['solid-depth-construction']['inputs']['depth_images']['shape'], [1, 2, 6, 7, 5])

    def test_template_does_not_embed_selected_data_or_permissions(self):
        t = geometry_template(self.spec, {**self.profile, 'evidence': 'not permitted'})
        self.assertEqual(t['stages'], self.proposal['acquisition']['stages'])
        self.assertEqual(t['architecture']['programs'], self.arch['programs'])
        self.assertNotIn('evidence', t['architecture']['source']['geometryProfile'])
        self.assertFalse({'approvalBinding', 'ownedAssets', 'evidence', 'steps', 'seed'} & set(t['architecture']['source']))

    def test_crossed_evidence_and_unreachable_slots_refused(self):
        for kind in ('approval', 'target', 'input', 'root', 'slot'):
            with self.subTest(kind=kind), self.assertRaises(OwnedFault):
                p = deepcopy(self.proposal)
                source = p['architecture']['source']
                stages = p['acquisition']['stages']
                if kind == 'approval':
                    source['approvalBinding'] = 'f' * 64
                if kind == 'target':
                    stages[0]['objectives'][1]['target'] = 'joint_parent_target'
                if kind == 'input':
                    next(s for s in stages if s['corpus'] == 'solid-depth-construction')['inputs']['depth_valid'] = 'depth_heldout'
                if kind == 'root':
                    source['acquisitionComponents'][0]['sequence_root'] = 'reference_observation'
                if kind == 'slot':
                    del p['architecture']['parameters']['parameter/material_context.weight']
                verify_geometry_proposal(p, approval_binding=self.args['approval_binding'])

    def test_bounds_checked_before_unbounded_lowering(self):
        for bad in (dict(joint_capacity=1), dict(vertex_capacity=2), dict(token_capacity=1 << 60),
                    dict(references=dict(extent=[512, 512], maximum_views=1)), dict(texture={})):
            with self.subTest(bad=bad), self.assertRaises(OwnedFault):
                geometry_proposal(self.spec, {**self.profile, **bad}, self.assets, **self.args)
        for args in (dict(steps=7), dict(maximum_sample_bytes=12), dict(checkpoint_every=65),
                     dict(approval_binding='0' * 64), dict(learning_rate=float('nan'))):
            with self.subTest(args=args), self.assertRaises(OwnedFault):
                geometry_proposal(self.spec, self.profile, self.assets, **{**self.args, **args})

    def test_exact_bytes_and_no_preprojected_depth(self):
        from hashlib import sha256
        role = 'solid-depth-construction'
        observation = dict(schema='asterion.depth-observations/1', depthConvention='projective-denominator',
                           independentPartition=dict(schema='asterion.depth-independent-partition/1', role='fit',
                                                     sourceWork='test', captureLineage=['test-fit']),
                           width=1, height=1, valid=[True], depth=[2], sigma=[.1], confidence=[1], freeDepth=[1],
                           projection=[[1, 0, 0, 0], [0, 1, 0, 0], [0, 0, 1, 0]], sourceGroup='neutral',
                           frame='metres', measurementState='synthetic')
        annotations = {k: dict(shape=[1, n], dtype='int32' if k != 'targets' else 'f32le',
                               values=[1] * n) for k, n in [('brief_tokens', 8), ('tokens', 24), ('targets', 24)]}
        def sample(originals, fields):
            return geometry_observation(self.proposal, role, originals, fields,
                                        approval_binding=self.args['approval_binding'])
        raw = json.dumps(observation, indent=2).encode()
        row = sample([raw], annotations)
        self.assertEqual(row['geometryOriginals'][0].encode(), raw)
        self.assertEqual(row['evidence'], [sha256(raw).hexdigest()])
        self.assertEqual(row['fields'], annotations)
        self.assertEqual(self.proposal['acquisition']['stages'][int(row['stage'][6:])]['entry'], role)
        for key in ('depth_images', 'depth_valid', 'depth_heldout'):
            with self.assertRaises(OwnedFault):
                sample([raw], {**annotations, key: annotations['tokens']})
        for sources in ([], [raw, raw], [b'\xff'], [b'{}']):
            with self.assertRaises(OwnedFault):
                sample(sources, annotations)
        observation['independentPartition']['role'] = 'heldout'
        with self.assertRaises(OwnedFault):
            sample([canonical(observation)], annotations)

    def test_texture_keeps_only_original_and_rejects_replaced_media(self):
        png = bytes.fromhex('89504e470d0a1a0a0000000d494844520000000200000002080600000072b60d24'
                            '0000001249444154789c63f8cfc0f01f0c813498000040d106fae66bebf80000000049454e44ae426082')
        def page(images, fields):
            return geometry_observation(self.proposal, 'surface-codec', images, fields,
                                        approval_binding=self.args['approval_binding'])
        row = page([png], {})
        self.assertEqual(row['fields'], {})
        self.assertEqual(row['geometryOriginals'], [dict(bytes=png.hex(), codec='png')])
        for media, fields in (([png], {'media': {}}), ([png, png], {}), ([b'not an image'], {})):
            with self.assertRaises(OwnedFault):
                page(media, fields)


class GeometryCorpusTopologyTest(TestCase):
    def test_explicit_corpus_graph_carries_all_actual_roles_and_original_preparations(self):
        from asterion.owned.synthesis_native import geometry_corpus_template, geometry_corpus_architecture_program, GEOMETRY_ROLES
        from asterion.owned.preparation_native import geometry_corpus_preparation_profiles, source_program
        from asterion.owned.tokenization import ByteTokenizer
        spec,resources,_,_=selected()
        resources.update(token_capacity=2048,vertex_capacity=32,joint_capacity=8,context_capacity=32,
                         construction={"nodes":8,"label_tokens":32})
        limits={"maximum_nodes":8192,"maximum_parameters":8192,
                "maximum_tensor_elements":8<<20,"maximum_total_elements":128<<20}
        context={"architecture_limits":limits,"maximum_constructed_input_bytes":32<<20,
            "geometry_corpus_topology":{"architecture":spec.record(),"geometryProfile":resources,
                "originalPreparation":{"maximumNodes":1024,"maximumFaces":128,
                    "render":{"resourceBytes":1<<27,"decodedBytes":1<<28}}}}
        template=geometry_corpus_template(context,ByteTokenizer([]))
        self.assertEqual(set(template["architecture"]["programs"]),set(GEOMETRY_ROLES))
        self.assertEqual(template["architecture"]["programs"]["geometry"]["inputs"]["tokens"]["shape"],[1,2048])
        operation="construct/architecture/E03/main/geometry-corpus"
        plan={"operation":operation,"geometry_corpus_template":template}
        self.assertEqual(geometry_corpus_architecture_program("owner",plan)["schema"],"asterion.program/1")
        parent={"kind":"native-source-observation","modality":"geometry","operation":"observe/geometry/main",
                "maximum_source_bytes":1<<20,"entries":{"decode":"glb"}}
        _,descriptor,name,_=list(geometry_corpus_preparation_profiles([plan,parent]))[0]
        self.assertTrue(name.endswith("/geometry-corpus"))
        self.assertEqual(descriptor["geometry_events"]["tokenCapacity"],2048)
        text=json.dumps(source_program("owner",descriptor,{"glb":"owner:actual-glb"}))
        for operation in ("geometry.prepare-acquisition-events","geometry.prepare-acquisition-views","geometry.prepare-acquisition-surface"):
            self.assertIn(operation,text)
