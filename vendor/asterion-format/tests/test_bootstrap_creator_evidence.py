"""Synthetic source-binding tests. Not user evidence, approval or measurement."""
from copy import deepcopy
from dataclasses import replace
from hashlib import sha256
import json
import math
import struct
from unittest import TestCase

from asterion.knowledge_providers import encode_native_candidate
from asterion.owned.bootstrap_creator import creator_proposal, creator_samples
from asterion.owned.contracts import Budget, OwnedFault, canonical
from asterion.owned.tokenization import ByteTokenizer
from test_bootstrap_creator import selected


def fixture():
    spec, profile, assets, args = selected()
    budget = Budget(4 << 20, 1 << 20, 1 << 20)
    tree = encode_native_candidate({'derivative': 'K03', 'name': 'arc'}, budget)
    target = canonical(tree).decode()
    # Fit only on the synthetic construction target, but stop before a
    # whole-answer piece: the acquired decoder must visit a real prefix.
    tok = ByteTokenizer.acquire(lambda: iter([target, target]), 348, budget)
    assert 16 <= len(tok.encode(target)) <= 32 and max(map(len, tok.pieces.values())) < 40
    spec = replace(spec, vocabulary=tok.vocabulary)
    profile['token_capacity'] = max(16, 2 + len(tok.encode(target)))
    assets['tokenizer']['merges'] = [list(pair) for pair in tok.merges]
    template = creator_proposal(spec, profile, assets, **args)
    lessons, media = {}, {}
    for i, stage in enumerate(template['acquisition']['stages']):
        role = stage['entry']
        inputs = template['architecture']['programs'][role]['inputs']
        lesson = dict(schema='asterion.creator-lesson/1', role=role,
                      brief='K03:arc' if not i else 'arc ' + str(i),
                      answer=target if not i else '{"v":%d}' % i)
        if 'media' in inputs:
            shape = inputs['media']['shape']
            raw = b''.join(struct.pack('<f', ((k + i) % 17 - 8) / 8) for k in range(math.prod(shape)))
            media[role[7:]] = raw
            lesson['source'] = dict(dtype='f32le', shape=shape, sha256=sha256(raw).hexdigest())
        if role == 'source-geometry':
            scene = dict(valid=[1, 1], adjacency=[0.75, 0.25, 0.25, 0.75],
                         labels=[1, 72, 2, 0, 1, 73, 2, 0],
                         fields=[(k % 9 - 4) / 8 for k in range(math.prod(inputs['fields']['shape']))])
            lesson['source'] = canonical(scene).decode()
        if role == 'operator-induction':
            t = profile['token_capacity']
            n = len(tok.encode(lesson['answer'])) + 1
            lesson['induction'] = dict(family=[2] * n + [-100] * (t - n),
                                       obligations=[.25] * (t * spec.context_width),
                                       parameters=[.25] * (t * 8), resource_prediction=[.5] * (t * 3))
        lessons[role] = canonical(lesson).decode()
    assets['initialCreator'] = dict(lessons=lessons, declaredBoundaries=['Engineering probe, not authorized content'])
    return creator_proposal(spec, profile, assets, **args), media


def pages(proposal, media):
    return creator_samples(proposal, media, approval_binding=proposal['architecture']['source']['approvalBinding'])


class CreatorEvidenceTest(TestCase):
    @classmethod
    def setUpClass(cls):
        cls.proposal, cls.media = fixture()

    def modified(self, role, edit):
        proposal = deepcopy(self.proposal)
        lessons = proposal['architecture']['source']['ownedAssets']['initialCreator']['lessons']
        obj = json.loads(lessons[role])
        edit(obj)
        lessons[role] = canonical(obj).decode()
        return proposal

    def test_exact_owners_and_shifts(self):
        rows = pages(self.proposal, self.media)
        assets = self.proposal['architecture']['source']['ownedAssets']
        tok = ByteTokenizer(assets['tokenizer']['merges'])
        self.assertEqual(len(rows), 8)
        self.assertEqual(len(set(k for row in rows for k in row['evidence'])), 13)
        for i, row in enumerate(rows):
            role = self.proposal['acquisition']['stages'][i]['entry']
            lesson = json.loads(assets['initialCreator']['lessons'][role])
            self.assertIn(sha256(assets['initialCreator']['lessons'][role].encode()).hexdigest(), row['evidence'])
            ids = tok.encode(lesson['answer'])
            self.assertEqual(row['stage'], f'stage-{i}')
            actual = row['fields']['terms' if i == 1 else 'tokens']['values']
            expected = row['fields']['targets']['values']
            self.assertEqual(actual, [1] + ids + [0] * (len(actual) - 1 - len(ids)))
            self.assertEqual(expected, ids + [2] + [-100] * (len(actual) - 1 - len(ids)))
            if role == 'source-text':
                self.assertNotIn('source_text', row['fields'])
                self.assertEqual(row['creatorText'], lesson['brief'])
                self.assertEqual(row['evidence'][0], sha256(row['creatorText'].encode()).hexdigest())
            if role[7:] in self.media:
                raw = b''.join(struct.pack('<f', x) for x in row['fields']['media']['values'])
                self.assertEqual(raw, self.media[role[7:]])
                self.assertEqual(sha256(raw).hexdigest(), row['evidence'][1])

    def test_raw_substitution_and_wrong_domain(self):
        for modality, original in self.media.items():
            for new in [original[:-4], bytes(len(original)), struct.pack('<f', 2.) + original[4:],
                        struct.pack('<f', float('nan')) + original[4:]]:
                with self.subTest(modality=modality), self.assertRaises(OwnedFault):
                    proposal = self.modified('source-' + modality,
                        lambda v: v['source'].update(sha256=sha256(new).hexdigest()) if new[:4] != bytes(4) else None)
                    pages(proposal, dict(self.media, **{modality: new}))

    def test_cross_role_truncation_or_forged_annotation(self):
        for role, edit in [
            ('operator-induction', lambda v: v['induction']['family'].__setitem__(0, 16)),
            ('operator-induction', lambda v: v['induction']['resource_prediction'].__setitem__(0, -1)),
            ('operator-induction', lambda v: v['induction']['obligations'].pop()),
            ('source-geometry', lambda v: v.update(source=canonical(dict(json.loads(v['source']), valid=[0, 0])).decode())),
            ('source-text', lambda v: v.update(brief='a' * 40)),
            ('source-audio', lambda v: v.update(role='source-image')),
            ('source-video', lambda v: v.update(answer='{"k":1,"k":2}')),
            ('architecture-synthesis', lambda v: v.update(answer='{"k":NaN}')),
            ('architecture-synthesis', lambda v: v.update(answer='{"k":"' + 'b' * 260 + '"}')),
            ('native-construction', lambda v: v.update(brief='K05:arc')),
            ('native-construction', lambda v: v.update(answer='{"k":1}')),
        ]:
            with self.subTest(role=role), self.assertRaises(OwnedFault):
                pages(self.modified(role, edit), self.media)

    def test_rejects_malformed_typed_trees(self):
        for change in [
            lambda tree: tree.update(root=2),
            lambda tree: tree.update(derivative='K01'),
            lambda tree: tree['nodes'][1].update(kind='null'),
            lambda tree: tree['nodes'][1].update(hidden=True),
            lambda tree: tree['nodes'][0]['entries'][1].update(value=1),
            lambda tree: tree['nodes'][0]['entries'].reverse(),
            lambda tree: tree['nodes'][0]['entries'][1].update(key='derivative'),
        ]:
            def edit(lesson):
                tree = json.loads(lesson['answer'])
                change(tree)
                lesson['answer'] = canonical(tree).decode()
            with self.assertRaises(OwnedFault):
                pages(self.modified('native-construction', edit), self.media)
