"""Engineering-only ByteTokenizer examples. Not acquired user material."""
from copy import deepcopy
from hashlib import sha256
import json
from unittest import TestCase

from asterion.owned import portable
from asterion.owned.bootstrap_writing import verify_writing_proposal, writing_proposal, writing_samples, writing_template
from asterion.owned.contracts import Architecture, OwnedFault, canonical, digest
from asterion.owned.graph_contract import validate_graph
from asterion.owned.tokenization import ByteTokenizer


def observations():
    studies = dict(language='It rains.\nClouds pass.', narrative='Cloud.\nRain.\nSun.',
                   continuity='Rain fell.\nRain fell.\nentailed', revision='rain.\nRain.\nIt rained.')
    originals = {k: v.encode() for k, v in studies.items()}

    def ranges(role):
        start = 0
        for line in originals[role].splitlines():
            yield (role, start, start + len(line))
            start += len(line) + 1
    l, n, c, r = [list(ranges(k)) for k in ('language', 'narrative', 'continuity', 'revision')]
    examples = {
        'discourse-plan': [dict(brief_tokens=n[0], targets=n[1])],
        'discourse-revision': [dict(brief_tokens=n[0], prior_plan=n[1], targets=n[2])],
        'language-realization': [dict(brief_tokens=l[0], plan_tokens=n[2], targets=l[1])],
        'document-revision': [dict(brief_tokens=n[0], source_text=r[0], targets=r[1])],
        'semantic-repair': [dict(brief_tokens=n[0], source_text=r[1], conflict=c[0], targets=r[2])],
        'duplex-semantic-parser': [dict(source_text=l[0], targets=n[1])],
        'semantic-entailment': [dict(brief_tokens=c[0], plan_tokens=n[1], statement_tokens=c[1], truth=c[2])],
    }
    assets = dict(tokenizer=dict(merges=[]), initialWriting=dict(studies=studies,
        declaredBoundaries=['Engineering-only synthetic test. Not trained competence, release or authority.']))
    return originals, examples, assets


def selected():
    originals, examples, assets = observations()
    spec = Architecture('E07', width=8, depth=1, heads=1, latent_channels=2, context_width=8,
                        codec_widths=(4,), vocabulary=264, window=4, memory_slots=2, sample_rate=8000)
    args = dict(approval_binding=digest('engineering-test-only'), context=12, tokens=16, request_context=2944,
                request_tokens=256, steps=16, seed=7, checkpoint_every=4, learning_rate=.001)
    return spec, args, assets, originals, examples


class WritingBootstrapTest(TestCase):
    def setUp(self):
        self.spec, self.args, self.assets, self.originals, self.examples = selected()
        self.proposal = writing_proposal(self.spec, self.assets, **self.args)
        self.binding = self.args['approval_binding']
        self.arch = self.proposal['architecture']

    def samples(self):
        return list(writing_samples(self.proposal, self.originals, self.examples, approval_binding=self.binding))

    def test_build_time_topology_excludes_approvals_and_originals(self):
        template = writing_template(self.spec, context=12, tokens=16, request_context=2944, request_tokens=256)
        self.assertEqual({'architecture', 'stages'}, set(template))
        self.assertEqual(template['stages'], self.proposal['acquisition']['stages'])
        arch = deepcopy(self.arch)
        del arch['source']['ownedAssets'], arch['source']['approvalBinding']
        self.assertEqual(arch, template['architecture'])
        with self.assertRaises(OwnedFault):
            verify_writing_proposal(template, approval_binding=self.binding)

    def test_exact_native_resolver_not_a_second_trainable_model(self):
        p = json.loads(canonical(self.proposal))
        self.assertEqual(len(verify_writing_proposal(p, approval_binding=self.binding)), 4)
        catalog = self.arch['source']['parameterNames']
        model = dict(architecture=self.spec.record(), parameters={name: dict(shape=self.arch['parameters'][wire]['shape'],
                     dtype='f32le') for wire, name in catalog.items()})
        # Ordinary OwnedNeutralMaterializer.stage request interpreter.
        actual = portable.lower_decoder(model, {'type': 'null'}, {}, ByteTokenizer(), token_capacity=256,
                                        context_capacity=2944, schema_input='value_schema')
        graphs = self.arch['programs']
        self.assertEqual(actual['encoder'], graphs['request-encoder'])
        self.assertEqual(actual['forward'], graphs['request-decoder'])
        self.assertEqual(validate_graph(actual['encoder'], **self.arch['limits'])['total_elements'], 4072032)
        reached = {wire for s in self.proposal['acquisition']['stages'] for wire in graphs[s['entry']]['parameters']}
        self.assertEqual(set(catalog), reached)
        self.assertEqual(len(reached), 120)
        self.assertEqual(set(graphs) - set(self.examples), {'request-encoder', 'request-decoder'})

    def test_seven_distinct_supervised_routes(self):
        roles = self.arch['source']['acquisitionComponents']
        self.assertEqual([r['component'] for r in roles], list(self.examples))
        graphs = self.arch['programs']
        for name in ('language-realization', 'semantic-entailment'):
            graph = graphs[name]
            metrics = validate_graph(graph, **self.arch['limits'])
            keys = metrics['output_dependencies']['logits']
            self.assertIn('parameter/planner.state_projection.weight', keys)
            self.assertIn('parameter/intent.tokens.weight', keys)
        self.assertIn('parameter/statement_truth.weight', keys)
        self.assertEqual(metrics['shapes'][graph['outputs']['logits']], (1, 3))
        self.assertIn('prior_plan', graphs['discourse-revision']['inputs'])
        self.assertIn('conflict', graphs['semantic-repair']['inputs'])
        self.assertNotIn('conflict', graphs['document-revision']['inputs'])

    def test_original_linkage_byte_teacher_forcing_and_explicit_truth(self):
        pages = self.samples()
        self.assertEqual([row['stage'] for row in pages], [f'stage-{i}' for i in range(7)])
        for role, index in [('language', 2), ('narrative', 0), ('continuity', 6), ('revision', 3)]:
            self.assertIn(sha256(self.originals[role]).hexdigest(), pages[index]['evidence'])
        self.assertEqual(pages[-1]['fields']['truth']['values'], [0])
        fields = pages[2]['fields']
        tags = fields['targets']['values']
        self.assertEqual(fields['tokens']['values'], [1] + ByteTokenizer().encode('Clouds pass.') + [0] * 3)
        self.assertEqual(tags, ByteTokenizer().encode('Clouds pass.') + [2] + [-100] * 3)

    def test_refuse_changed_original_hidden_targets_and_empty_roles(self):
        for case in ('tamper', 'alias', 'overlap', 'unread', 'missing', 'overflow', 'truth', 'range'):
            with self.subTest(case=case), self.assertRaises(OwnedFault):
                self.originals, self.examples, _ = observations()
                first = self.examples['discourse-plan'][0]
                if case == 'tamper':
                    self.originals['language'] += b'!'
                elif case == 'alias':
                    first['targets'] = first['brief_tokens']
                elif case == 'overlap':
                    first['targets'] = ('narrative', 2, 8)
                elif case == 'unread':
                    self.examples['semantic-repair'] *= 3
                elif case == 'missing':
                    del self.examples['document-revision']
                elif case == 'overflow':
                    first['brief_tokens'] = ('narrative', 0, len(self.originals['narrative']))
                elif case == 'truth':
                    self.examples['semantic-entailment'][0]['truth'] = ('continuity', 0, 4)
                else:
                    first['targets'] = ('narrative', -1, 3)
                self.samples()

    def test_multibyte_selection_is_never_silently_truncated(self):
        text = 'Été.\nClear.'
        self.assets['initialWriting']['studies']['language'] = text
        self.originals['language'] = text.encode('utf-8')
        self.proposal = writing_proposal(self.spec, self.assets, **self.args)
        row = self.examples['language-realization'][0]
        row['brief_tokens'] = ('language', 0, 6)
        row['targets'] = ('language', 7, len(self.originals['language']))
        self.examples['duplex-semantic-parser'][0]['source_text'] = row['brief_tokens']
        self.assertEqual(len(self.samples()), 7)
        row['brief_tokens'] = ('language', 1, 6)
        with self.assertRaises(OwnedFault):
            self.samples()

    def test_reject_weight_mapping_route_and_approval_substitutions(self):
        for case in ('head', 'recipe', 'binding', 'renderer'):
            with self.subTest(case=case), self.assertRaises(OwnedFault):
                p = deepcopy(self.proposal)
                if case == 'head':
                    p['architecture']['source']['parameterNames']['parameter/logits.weight'] = 'revision.logits.weight'
                elif case == 'recipe':
                    p['acquisition']['stages'][0]['entry'] = 'discourse-revision'
                elif case == 'binding':
                    p['architecture']['source']['approvalBinding'] = digest('another selection')
                else:
                    p['architecture']['programs']['request-decoder']['nodes'][-1]['inputs'][-1] = 'parameter/tokens.weight'
                verify_writing_proposal(p, approval_binding=self.binding)

    def test_resource_and_schedule_limits_are_not_relaxed(self):
        for args in ({'request_context': 4096}, {'tokens': 0}, {'steps': 6}, {'request_tokens': 255}):
            with self.assertRaises(OwnedFault):
                writing_proposal(self.spec, self.assets, **{**self.args, **args})
