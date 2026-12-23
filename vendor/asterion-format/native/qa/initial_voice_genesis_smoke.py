"""Private E06 + E07. Tiny synthetic PCM and labels, never an identity or quality claim."""
from pathlib import Path
import json
import math
import os
import subprocess
import sys
import tempfile

import numpy as np

HERE = Path(__file__).resolve().parent
sys.path.insert(0, str(HERE))
from initial_voice_smoke import request, selected, wave_bytes, pin
from initial_resolver_binding_smoke import (materialize, selected as writing_case,
                                             writing_proposal, writing_samples)
from asterion.owned.bootstrap_voice import voice_proposal, voice_sequence_page, verify_voice_proposal
from asterion.owned.contracts import canonical
from asterion.owned.portable import lower


def prepare(root):
    spec, profile, assets, args = selected()
    profile.update(context_capacity=416)
    args.update(steps=16, checkpoint_every=4)
    examples = request()['samples']
    pronunciation = dict(language='test', units=[dict(start=0, end=1, phone=1, stress=.5, boundary='word')])
    note = dict(id='n', start=dict(numerator=0, denominator=1), duration=dict(numerator=3, denominator=1000),
                frequency_hz=220, text_start=0, text_end=1, effort=.75, dynamics=.25, register='r1')
    score = dict(kind='singing', notes=[note])
    pairs = [
        ('phonology', dict(transcript='a', instruction='', sourceScore=None), pronunciation),
        ('singing-score', dict(transcript='a', instruction='', pronunciation=pronunciation), score),
        ('singing-alignment', dict(transcript='a', pronunciation=pronunciation, score=score),
                              dict(segments=[dict(phone_index=0, note_id='n', weight=1)])),
        ('vocal-identity-construction', dict(transcript='a'), dict(observation={'pitchHz': 220})),
    ]
    text = [canonical(dict(component=name, captured_context=context, value=value))
            for name, context, value in pairs]
    for i, role in [(6, 'performance'), (8, 'waveform-flow')]:
        fields = examples[i]['fields']
        brief = fields['brief_tokens']
        brief['values'].extend([0] * (profile['context_capacity'] - len(brief['values'])))
        brief['shape'] = [1, len(brief['values'])]
        # Synthetic detached controls, not evidence of an acoustic identity.
        # The approved original is the value record, not a hash of the journal.
        raw = canonical(dict(schema='asterion.voice-controls/1', component=role,
            waveSha256=pin(wave_bytes(24)), observations={k: v['values'] for k, v in fields.items()}))
        examples[i]['evidence'] = [pin(raw)]
        text.append(raw)
    assets['acoustic_hop_samples'] = 1
    assets['initialVoice'] = dict(observations={pin(x): x.decode() for x in text},
        declaredBoundaries=['Synthetic engineering checks. No independent quality, speaker or singing acceptance.'])
    proposal = voice_proposal(spec, profile, assets, **args)
    for i, (name, _, _) in enumerate(pairs):
        examples[i] = voice_sequence_page(proposal, name, text[i], approval_binding=args['approval_binding'],
                                           enrolled_sha256=pin(text[i]))
    originals = sorted({h for page in examples for h in page['evidence']})
    left = materialize(root, 'E06', proposal, originals, examples)
    spec, args, assets, originals, examples = writing_case()
    writing = writing_proposal(spec, assets, **args)
    pages = writing_samples(writing, originals, examples, approval_binding=args['approval_binding'])
    right = materialize(root, 'E07', writing, [pin(v) for v in originals.values()], pages)
    return left, right


def confirm(target, resolver, plan_bytes, packed):
    """Compare every recovered weighted graph to a separate portable lowering."""
    from asterion.owned.package import native_dispatch_body
    from asterion.owned.resolver_native import normalize_catalog
    left = json.loads((target.parent / 'request.json').read_bytes())
    right = json.loads((resolver.parent / 'request.json').read_bytes())
    arch = left['proposal']['architecture']
    src = arch['source']
    verify_voice_proposal(left['proposal'], approval_binding=src['approvalBinding'])
    plan = json.loads(plan_bytes)
    assert plan['profile'] == 'E06' and plan['namespace'] not in {left['job'], right['job']}
    manifest = dict(architecture=src['ownedArchitecture'], parameters={
        k.removeprefix('parameter/'): dict(shape=v['shape'], dtype='f32le') for k, v in arch['parameters'].items()})
    by_digest, pos = {}, 0
    for span in plan['chunks']:
        assert span['kind'] == 6 and span['offset'] == pos
        raw = packed[pos:pos + span['length']]
        assert len(raw) == span['length'] and pin(raw) == span['expectedSha256']
        domain = b'chunk/v1/' + (6).to_bytes(2, 'little')
        digest = pin(b'ASTERION\0SHA256\0' + len(domain).to_bytes(8, 'little') + domain +
                     len(raw).to_bytes(8, 'little') + raw)
        assert digest == span['expectedDigest']
        by_digest[digest] = raw
        pos += len(raw)
    assert pos == len(packed) and set(plan['ownedRoots']) == set(by_digest)
    assert {pin(by_digest[h]) for h in plan['evidenceRoots']} == set(left['authority']['originals'])
    records = plan['records']
    objects = records['objects']
    profile = objects[plan['exports']['asterion.profile']['object']]['payload']
    routes = profile['operations']
    bound = profile['data']['initialOwnedAcquisition']
    prefix = 'owned/' + src['voiceProfile']['id'] + '/'
    assert bound['requestResolver']['job'] == right['job'] and 'produce/document' not in routes
    assert len(bound['primaryOperations']) == 15 and not bound['qualityAccepted']
    catalog, = (r['payload'] for r in objects.values() if r['type'] == 'owned:request-catalog')
    assert normalize_catalog(catalog, plan['namespace'], records) == catalog
    roots = {'phonology': 'frontend', 'singing-score': 'voice_score', 'singing-alignment': 'singing_alignment',
             'vocal-identity-construction': 'identity_structure', 'speech-transcription': 'transcription',
             'source-encode': 'waveform', 'decode': 'waveform', 'flow': 'waveform', 'flow-source': 'waveform'}
    checked = set()
    for name in bound['primaryOperations']:
        assert name.startswith(prefix)
        key = name[len(prefix):]
        body = records['mechanisms'][routes[name]]['payload']
        assert body['nativeModelRevision'] == bound['modelRevision']
        kernel, nested = {'context': ('sequence.encode', 'encoder'), 'phonology': ('sequence.decode', 'forward'),
                          'flow': ('tensor.flow', 'field'), 'flow-source': ('tensor.flow', 'field')}.get(
                              key, ('tensor.program', None))
        wasm = native_dispatch_body(body['program'], max_input_bytes=4 << 20, kernel=kernel)
        assert by_digest[body['body']['chunk']] == wasm
        program = objects[body['program']]['payload']
        graph = program[nested] if nested else program
        expected = lower(manifest, graph['entry'], {k: v['shape'] for k, v in graph['inputs'].items()},
                         root=roots.get(key, ''), output_extent=src['voiceProfile']['extent'] if key == 'decode' else None)
        assert dict(graph, parameters=expected['parameters']) == expected
        assert set(graph['parameters']) == set(expected['parameters'])
        for wire, desc in graph['parameters'].items():
            checked.add(wire)
            assert desc['owned_name'] == expected['parameters'][wire]['owned_name']
            assert desc['shape'] == expected['parameters'][wire]['shape']
            assert body['parameterAcquisition'][desc['owned_name']]['updates'] > 0
            raw = b''.join(by_digest[s['chunk']] for s in desc['chunks'])
            assert pin(raw) == desc['sha256']
            for span in desc['chunks']:
                chunk = by_digest[span['chunk']]
                assert chunk == (target / ('acquisition-span-' + pin(chunk))).read_bytes()
    assert checked == set(arch['parameters']) and len(checked) == 216
    studies = [objects[s]['payload'] for s in profile['content']['executable.mechanisms']]
    assert len(studies) == 9
    for study in studies:
        assert set(study['mechanism']) <= {routes[n] for n in bound['primaryOperations']}
        assert set(study['evidence']) == {objects[x['object']]['payload']['sha256'] for x in study['demonstrations']}
    print('PASS 15 E06 graph equivalences, 216 acquired weights, nine native source bindings')
    return plan


def exercise(handle, request, spans, plan, limits, revision):
    from asterion.store import Fault
    seen = set()

    def invoke(key, **args):
        operation = key if key == 'produce/voice' else 'owned/test-voice/' + key
        reply = handle.request(dict(method='nativeInvoke', operation=operation, inputs=args, budget=limits,
                                    revision=revision, seed=[0] * 32))
        assert not reply['acquisitionGranted'] and reply['receipt']['calls']
        assert reply['mechanism'] == plan['exports'][operation]['object']
        if key == 'produce/voice':
            return reply['result']
        seen.add(key)
        return reply['result'] if key in ('context', 'phonology') else reply['result']['outputs']

    def field(shape, values):
        assert len(values) == math.prod(shape)
        return dict(shape=shape, values=values)

    brief = invoke('context', captured_context=dict(transcript='ab', instruction='', sourceScore=None))
    ctx = dict(native=brief['context'], native_mask=brief['mask'])
    decoded = invoke('phonology', context_tensor=ctx['native'], context_mask=ctx['native_mask'])
    assert decoded['complete'] != decoded['bounded_search']['truncated']
    print('Observed phonology completeness:', decoded['complete'], 'alternatives:', len(decoded['values']))
    tokens = dict(field([1, 256], [1] + [0]*255), dtype='int32')
    for role in ('singing-score', 'singing-alignment', 'vocal-identity-construction'):
        out = invoke(role, tokens=tokens, **ctx)['logits']
        assert out['shape'] == [1, 256, 264] and min(out['values']) < max(out['values'])
    audio = field([1, 2, 24], [math.sin(i*.25)*.5 for i in range(48)])
    memory = invoke('speech-context', media=audio)['context']
    assert invoke('acoustic-alignment', media=audio)['logits']['shape'] == [1, 6, 264]
    assert invoke('speech-transcription', tokens=tokens, native=memory,
                  native_mask=field([1, 1, 1, 6], [1]*6))['logits']['shape'] == [1, 256, 264]
    phones = dict(field([1, 3], [1, 2, 0]), dtype='int32')
    spoken = invoke('performance', tokens=phones, **ctx)
    sung = invoke('singing-performance', tokens=phones, note_hz=field([1, 3], [220, 330, 30]),
                  note_frames=field([1, 3], [6, 10, 1]), **ctx)
    assert sung['duration']['values'] == [6, 10, 1] and spoken['duration'] != sung['duration']
    condition = invoke('performance-context', **sung, **ctx, identity=sung['acoustic'], start=field([1, 3], [0, 6, 0]),
                       end=field([1, 3], [6, 16, 0]), phone_mask=field([1, 1, 1, 3], [1, 1, 0]))
    source = invoke('source-encode', media=audio)['latent']
    args = dict(state=field([1, 2, 12], [0]*24), time=field([1], [0]), native=condition['context'],
                native_mask=condition['mask'])
    assert invoke('flow-source', source=source, **args)['state'] != invoke('flow', **args)['state']
    notes = [dict(frequency_hz=220, samples=6), dict(frequency_hz=330, samples=10)]
    args = dict(instruction='ab', seed='seed', revision=revision, phones=[1, 2], notes=notes)
    first = invoke('produce/voice', **args)
    assert first['state'] == 'unaccepted-candidate' and first == invoke('produce/voice', **args)
    assert first['artifacts'][0]['sha256'] != invoke('produce/voice', **dict(args, notes=[]))['artifacts'][0]['sha256']
    state, = (r['payload'] for r in first['objects'] if r['id'] == first['construction'])
    assert state['canonicalIdentity'] is None and state['timeline']['end'] == 16 and state['explicitCorrection']
    assert state['audio'] == invoke('decode', latent=state['latent'])['media']
    wave = np.asarray(state['audio']['values']).reshape(2, 24)[:, :16]
    gain = 1. / max(1., abs(wave).max())
    assert math.isclose(state['exportSampleGain'], gain, rel_tol=1e-12)
    pcm = np.rint(wave.T.flatten() * gain * (1 << 23)).clip(-(1 << 23), (1 << 23) - 1).astype(int)
    data, = first['artifacts']
    raw = bytes(data['bytes']['nativeBytes'])
    assert pin(raw) == data['sha256'] and raw[:4] == b'RIFF' and raw[8:16] == b'WAVEfmt '
    assert int.from_bytes(raw[22:24], 'little') == 2 and int.from_bytes(raw[24:28], 'little') == 8000
    assert int.from_bytes(raw[34:36], 'little') == 24
    start = int.from_bytes(raw[16:20], 'little') + 20
    assert raw[start:start + 4] == b'data' and b''.join(int(v).to_bytes(3, 'little', signed=True) for v in pcm) == raw[start+8:]
    assert len(seen) == 15
    for edit in [dict(phones=[1, 3]), dict(notes=notes[:1]), dict(notes=[notes[0], dict(samples=23, frequency_hz=200)])]:
        try:
            invoke('produce/voice', **dict(args, **edit))
        except Fault as error:
            assert 'E_PREDICATE' in str(error), error
        else:
            raise AssertionError('Substituted Voice controls admitted')
    print('PASS 15 weighted E06 paths, explicit speech/song segments and 24-bit native export, no quality claim')


if __name__ == '__main__':
    from initial_sound_genesis_smoke import stage
    from asterion.native_host import NativeLibrary
    if len(sys.argv) not in (3, 4) or sys.argv[3:] not in ([], ['--verify']) or not __debug__:
        raise SystemExit('Pass the compiled shared library and host org.json jar [--verify]; assertions required')
    binary, jar = (Path(arg).resolve(strict=True) for arg in sys.argv[1:3])
    action = '--synthetic-verify' if sys.argv[3:] else '--synthetic-lower'
    src = HERE.parent / 'android/src/org/asterion/runtime'
    with tempfile.TemporaryDirectory(prefix='private-voice-') as name:
        root = Path(name).resolve()
        target, resolver = prepare(root)
        output = root / 'output'
        output.mkdir()
        subprocess.run(['java', '-m', 'jdk.compiler/com.sun.tools.javac.Main', '-source', '8', '-target', '8',
                        '-cp', str(jar), '-d', str(root), str(src / 'InitialAcquisition.java'),
                        str(src / 'InitialResolverBinding.java'), str(HERE / 'InitialResolverBindingSmoke.java')], check=True)
        subprocess.run(['java', '-Xmx220m', '-Djava.library.path=' + str(binary.parent), '-cp',
                        os.pathsep.join([str(root), str(jar)]), 'InitialResolverBindingSmoke', action,
                        str(target), str(resolver), str(output), 'E06'], check=True)
        stage(NativeLibrary(binary), target, resolver, output, confirm=confirm, exercise=exercise, heads=15)
