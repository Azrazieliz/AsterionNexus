"""Neutral Voice graph and enrollment tests; no acquired competence claims."""
from copy import deepcopy
from hashlib import sha256
import json
from unittest import TestCase

from asterion.owned.bootstrap_voice import (verify_voice_proposal, voice_proposal,
                                            voice_recording_page, voice_sequence_page, voice_template)
from asterion.owned.contracts import Architecture, OwnedFault, canonical, digest
from asterion.owned.graph_contract import validate_graph
from asterion.owned.portable import lower
from asterion.owned.tokenization import ByteTokenizer


def selected():
    spec = Architecture('E06', width=4, depth=1, heads=1, latent_channels=2, context_width=4,
                        codec_widths=(4,), vocabulary=264, window=4, region_classes=3, sample_rate=8000)
    profile = dict(id='test-voice', extent=[24], phone_capacity=3, token_capacity=256,
                   context_capacity=8, maximum_source_bytes=512, steps=1, maximum_steps=2)
    assets = dict(tokenizer=dict(merges=[]), phone_inventory=[
        dict(id=i, language='test', symbol=s, features={'voiced': True})
        for i, s in [(1, 'a'), (2, 'b')]])
    options = dict(approval_binding=digest('engineering-only'), steps=9, seed=7,
                   learning_rate=.001, checkpoint_every=3)
    return spec, profile, assets, options


class VoiceBootstrapTest(TestCase):
    def setUp(self):
        self.spec, self.profile, self.assets, self.options = selected()
        self.proposal = voice_proposal(self.spec, self.profile, self.assets, **self.options)
        self.binding = self.options['approval_binding']
        self.arch = self.proposal['architecture']

    def test_exact_native_roles_slots_and_unsupervised_template(self):
        verify_voice_proposal(json.loads(canonical(self.proposal)), approval_binding=self.binding)
        template = voice_template(self.spec, self.profile)
        self.assertEqual(set(template), {'architecture', 'stages'})
        self.assertNotIn('ownedAssets', template['architecture']['source'])
        self.assertNotIn('approvalBinding', template['architecture']['source'])
        stages = self.proposal['acquisition']['stages']
        self.assertEqual([s['corpus'] for s in stages], ['phonology', 'singing-score', 'singing-alignment',
            'vocal-identity-construction', 'speech-transcription', 'acoustic-alignment',
            'performance', 'waveform-codec', 'waveform-flow'])
        observed = set()
        for graph, stage in zip(self.arch['programs'].values(), stages, strict=True):
            checked = validate_graph(graph, **self.arch['limits'])
            self.assertEqual(set(stage['inputs']), set(graph['inputs']))
            self.assertEqual({loss['output'] for loss in stage['objectives']}, set(graph['outputs']))
            observed.update(*checked['output_dependencies'].values())
        self.assertEqual(len(observed), 216)
        self.assertEqual(observed, set(self.arch['parameters']))

    def test_exact_shared_acoustic_production_head_and_voice_feature_clock(self):
        spec = Architecture('E06', width=6, depth=2, heads=2, latent_channels=3, context_width=6,
                            codec_widths=(4, 8), vocabulary=270, window=4, region_classes=4)
        profile = dict(self.profile, extent=[33])
        arch = voice_template(spec, profile)['architecture']
        self.assertEqual(arch['programs']['speech-transcription']['inputs']['speech_mask']['shape'], [1, 1, 1, 3])
        self.assertEqual(arch['programs']['waveform-flow']['inputs']['state']['shape'], [1, 3, 9])
        manifest = dict(architecture=spec.record(), parameters={
            name: dict(shape=arch['parameters'][k]['shape'], dtype='f32le')
            for k, name in arch['source']['parameterNames'].items()})
        acquired = arch['programs']['acoustic-alignment']
        self.assertEqual(acquired, lower(manifest, 'voice.alignment', {'media': [1, 2, 33]}))
        self.assertEqual(acquired['nodes'][-1]['shape'], [1, 3, 270])
        for name in ('acoustic-alignment', 'speech-transcription'):
            self.assertIn('parameter/alignment_features.2.weight', arch['programs'][name]['parameters'])

    def test_masked_performance_and_waveform_conditions_reach_loss(self):
        goals = {o['output']: o for o in self.proposal['acquisition']['stages'][6]['objectives']}
        self.assertEqual(goals['hz']['validity'], 'voiced')
        self.assertEqual(goals['note_delta']['validity'], 'note_valid')
        self.assertEqual(goals['effort_logits']['kind'], 'binary_cross_entropy')
        flow = self.arch['programs']['waveform-flow']
        used = validate_graph(flow, **self.arch['limits'])['output_dependencies']['velocity']
        for k in ('linguistic.tokens', 'performance_controls', 'expression_controls', 'identity_controls',
                  'timeline_controls', 'waveform.source', 'pitch', 'effort', 'register', 'acoustic'):
            self.assertIn(f'parameter/{k}.weight', used)

    def test_page_retains_only_exact_enrolled_bytes_not_fabricated_tensors(self):
        # This writer does not act as a decoder. JNI validates the actual
        # container, transcript/phone pairing, clock and sample grant.
        wave, labels = b'opaque-test-original', 'neutral-annotation-é'.encode()
        def page(c, annotation):
            return voice_recording_page(self.proposal, c, wave, annotation, approval_binding=self.binding)
        row = page('acoustic-alignment', labels)
        self.assertEqual(set(row), {'stage', 'evidence', 'voice'})
        self.assertEqual(row['stage'], 'stage-5')
        self.assertEqual(row['evidence'], [sha256(x).hexdigest() for x in (wave, labels)])
        self.assertEqual(row['voice']['annotationUtf8'].encode(), labels)
        self.assertEqual(bytes.fromhex(row['voice']['waveHex']), wave)
        self.assertEqual(len(page('waveform-codec', None)['evidence']), 1)
        for args in [('speech-transcription', None), ('acoustic-alignment', b'\x80'),
                     ('waveform-codec', labels), ('performance', labels)]:
            with self.assertRaises(OwnedFault):
                page(*args)

    def test_reject_rebinding_substitution_and_invalid_grants(self):
        for mutation in ['ctc', 'wave', 'scope', 'role']:
            value = deepcopy(self.proposal)
            arch, stages = value['architecture'], value['acquisition']['stages']
            if mutation == 'ctc':
                stages[5]['objectives'][0]['target'] = 'other'
            elif mutation == 'wave':
                arch['programs']['acoustic-alignment']['nodes'][0]['attrs']['stride'] = [2]
            elif mutation == 'scope':
                arch['source']['voiceProfile']['extent'][0] = 23
            else:
                stages[3]['entry'] = 'singing-score'
            with self.assertRaises(OwnedFault):
                verify_voice_proposal(value, approval_binding=self.binding)
        for bad in [dict(steps=8), dict(seed=-1), dict(maximum_sample_bytes=1), dict(approval_binding='0' * 64)]:
            with self.assertRaises(OwnedFault):
                voice_proposal(self.spec, self.profile, self.assets, **{**self.options, **bad})
        for bad in [dict(extent=[0]), dict(phone_capacity=1 << 31), dict(token_capacity=1 << 24)]:
            with self.assertRaises(OwnedFault):
                voice_template(self.spec, dict(self.profile, **bad))
        self.assets['phone_inventory'][0]['id'] = 0
        with self.assertRaises(OwnedFault):
            voice_proposal(self.spec, self.profile, self.assets, **self.options)

    def test_signed_numerical_grant_counts_supervision_and_support_once(self):
        # The largest input-only row (speech) would wrongly accept a 1,600
        # byte grant. 48 samples, two 256-token vectors and a 6-step mask
        # actually consume exactly 2,264 bytes in the selected architecture.
        for n in (1600, 2263):
            with self.assertRaises(OwnedFault):
                voice_proposal(self.spec, self.profile, self.assets, maximum_sample_bytes=n, **self.options)
        voice_proposal(self.spec, self.profile, self.assets, maximum_sample_bytes=2264, **self.options)

    def test_bounded_sequence_pairs_preserve_actual_context_and_label_alignment(self):
        model = voice_proposal(self.spec, dict(self.profile, context_capacity=512), self.assets, **self.options)
        phonology = dict(language='test', units=[dict(start=0, end=1, phone=1, stress=.5, boundary='word')])
        note = dict(id='n', start=dict(numerator=0, denominator=1), duration=dict(numerator=3, denominator=1000),
                    frequency_hz=220, text_start=0, text_end=1, effort=.75, dynamics=.25, register='r1')
        score = dict(kind='singing', notes=[note])
        mapping = dict(segments=[dict(phone_index=0, note_id='n', weight=1)])
        samples = [
            ('phonology', dict(transcript='é', instruction='', sourceScore=None), phonology),
            ('singing-score', dict(transcript='é', instruction='', pronunciation=phonology), score),
            ('singing-alignment', dict(transcript='é', pronunciation=phonology, score=score), mapping),
            ('vocal-identity-construction', dict(transcript='é'), dict(observation={'pitchHz': 220})),
        ]

        def page(role, context, target, proposal=model, enrolled=None):
            raw = canonical(dict(component=role, captured_context=context, value=target))
            return voice_sequence_page(proposal, role, raw, approval_binding=self.binding,
                                       enrolled_sha256=enrolled or sha256(raw).hexdigest())

        tokenizer = ByteTokenizer()
        for i, (role, capture, target) in enumerate(samples):
            row = page(role, capture, target)
            self.assertEqual(row['stage'], f'stage-{i}')
            fields = row['fields']
            self.assertEqual(tokenizer.decode(fields['brief_tokens']['values']), canonical(capture).decode())
            tokens, labels = fields['tokens']['values'], fields['targets']['values']
            self.assertEqual(tokens[0], tokenizer.BOS)
            n = labels.index(tokenizer.EOS)
            self.assertEqual(tokens[1:n + 1], labels[:n])
            self.assertEqual(tokenizer.decode(labels[:n]), canonical(target).decode())
            self.assertEqual(labels[n + 1:], [-100] * (len(tokens) - n - 1))
        with self.assertRaises(OwnedFault):
            page(*samples[0], proposal=self.proposal)
        with self.assertRaises(OwnedFault):
            page(*samples[1], enrolled='2' * 64)
        with self.assertRaises(OwnedFault):
            page('phonology', dict(samples[0][1], transcript='é!'), phonology)
        with self.assertRaises(OwnedFault):
            page('singing-alignment', samples[2][1], dict(segments=[dict(phone_index=1, note_id='n', weight=1)]))
        with self.assertRaises(OwnedFault):
            page('singing-score', samples[1][1], dict(score, notes=[dict(note, frequency_hz=4100)]))
        with self.assertRaises(OwnedFault):
            page('vocal-identity-construction', dict(leak=samples[3][2]), samples[3][2])

    def test_reachable_voice_product_tensors_exclude_identity_authority(self):
        # Lower the actual independent production heads, not the combined loss
        # graphs. The curriculum also acquires an identity-structure decoder;
        # that decoder is not the supplier of canonical Character identity.
        spec, p = self.spec, self.profile
        manifest = dict(architecture=spec.record(), parameters={
            name: dict(shape=self.arch['parameters'][k]['shape'], dtype='f32le')
            for k, name in self.arch['source']['parameterNames'].items()})
        used = set()

        def apply(entry, inputs, **options):
            result = lower(manifest, entry, inputs, **options)
            admitted = validate_graph(result, **self.arch['limits'])
            if entry == 'voice.performance':
                outputs = admitted['output_dependencies']
                if 'note_frames' in inputs:
                    self.assertNotIn('parameter/duration.weight', result['parameters'])
                    self.assertFalse(outputs['duration'])
                    self.assertIn('parameter/note_pitch_delta.weight', outputs['hz'])
                else:
                    self.assertIn('parameter/duration.weight', outputs['duration'])
                    self.assertIn('parameter/pitch.weight', outputs['hz'])
                self.assertIn('parameter/pitch.weight', outputs['voiced'])
            used.update(slot['owned_name'] for slot in result['parameters'].values())

        def context(n):
            return dict(native=[1, n, spec.context_width], native_mask=[1, 1, 1, n])

        media, latent = [1, 2, 24], [1, 2, 12]
        brief = context(p['context_capacity'])
        apply('intent', dict(tokens=[1, 8]))
        for role in ('frontend', 'voice_score', 'singing_alignment', 'transcription'):
            apply('sequence', dict(tokens=[1, 256], **(context(6) if role == 'transcription' else brief)), root=role)
        apply('voice.alignment', dict(media=media))
        apply('voice.transcription.context', dict(media=media))
        phones, controls = [1, 3], [1, 3, 4]
        apply('voice.performance', dict(tokens=phones, **brief))
        apply('voice.performance', dict(tokens=phones, note_hz=phones, note_frames=phones, **brief))
        apply('voice.context', dict(duration=phones, hz=phones, voiced=phones, acoustic=controls, identity=controls,
                                    start=phones, end=phones, effort=phones, register_logits=[1, 3, 3],
                                    phone_mask=[1, 1, 1, 3], **brief))
        apply('codec.encode', dict(media=media), root='waveform')
        apply('codec.decode', dict(latent=latent), root='waveform', output_extent=p['extent'])
        for source in ({}, {'source': latent}):
            apply('media.velocity', dict(state=latent, time=[1], **context(11), **source), root='waveform')
        self.assertEqual(used, {slot for slot in manifest['parameters'] if not slot.startswith('identity_structure.')})
