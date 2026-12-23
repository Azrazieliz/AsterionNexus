"""Private, neutral E05 tests. No owner observations, content or persistent keys.

prepare(root) creates only disposable material for the host JNI test. Tiny
waveforms and numerical labels exercise graph/clock/authority mechanics, not
calibration, musical judgment, training on the user's behalf or qualification.
"""
from io import BytesIO
from pathlib import Path
import json
import sys
import wave
from hashlib import sha256

import numpy as np

HERE = Path(__file__).resolve().parent
sys.path.insert(0, str(HERE))
from initial_resolver_binding_smoke import (SoundBootstrapTest, materialize, selected,
    synthetic_sound, writing_proposal, writing_samples)
from asterion.owned.bootstrap_sound import sound_proposal, verify_sound_proposal
from asterion.owned.contracts import canonical

STUDIES = {
    "musical-structure": ("sound-structure", "structure"),
    "arrangement": ("long-form-sound", "long-form"),
    "timbre": ("audio-codec", "decode"),
    "acoustics": ("audio-flow", "flow"),
    "production": ("audio-continuation", "flow-continuation"),
    "non-musical-sound": ("native-conditioning", "native-construction"),
}


def prepare(root):
    sound = SoundBootstrapTest()
    sound.setUp()
    inputs, roles = {}, {}
    for i, (role, (entry, _)) in enumerate(STUDIES.items()):
        # Quantize once, then use exact source PCM for both media-bearing
        # observations, including the actual prefix and both splice deltas.
        pcm = np.rint(np.sin(np.arange(16)[None, :] * (.17 + i*.013) +
                             np.array([[0.1], [1.1]])) * 12000).astype('<i2')
        data = BytesIO()
        with wave.open(data, 'wb') as fp:
            fp.setparams((2, 2, sound.spec.sample_rate, 0, 'NONE', 'not compressed'))
            fp.writeframes(pcm.T.copy().tobytes())
        raw = data.getvalue()
        inputs[entry] = (pcm.astype('<f4')[None, :, :] / np.float32(32768), sha256(raw).hexdigest())
        roles[role] = raw.hex()
    assets = dict(sound.assets, initialSound=dict(studies=roles,
                  declaredBoundaries=['Engineering probe only. No assessed competence.']))
    proposal = sound_proposal(sound.spec, sound.profile, assets, **sound.args)
    pages = []
    for i, stage in enumerate(proposal['acquisition']['stages']):
        pages.append(list(synthetic_sound(proposal, *inputs[stage['entry']]))[i])
    target = materialize(root, "E05", proposal, [v[1] for v in inputs.values()], pages)
    spec, args, assets, originals, examples = selected()
    writing = writing_proposal(spec, assets, **args)
    pages = writing_samples(writing, originals, examples, approval_binding=args["approval_binding"])
    resolver = materialize(root, "E07", writing, [sha256(v).hexdigest() for v in originals.values()], pages)
    return target, resolver


def confirm(target, resolver, plan_bytes, packed):
    """Independently recover the nine portable graphs, bindings and raw evidence."""
    from asterion.owned.package import native_dispatch_body
    from asterion.owned.resolver_native import normalize_catalog, request_program
    if not __debug__:
        raise ValueError('This engineering verifier requires Python assertions')
    plan = json.loads(plan_bytes)
    left = json.loads((target.parent / 'request.json').read_bytes())
    right = json.loads((resolver.parent / 'request.json').read_bytes())
    arch = left['proposal']['architecture']
    source = arch['source']
    heads = verify_sound_proposal(left['proposal'], approval_binding=source['approvalBinding'])
    assert plan['profile'] == 'E05' and plan['namespace'] not in {left['job'], right['job']}
    by_digest = {}
    pos = 0
    for span in plan['chunks']:
        assert span['kind'] == 6 and span['offset'] == pos
        raw = packed[pos:pos + span['length']]
        assert len(raw) == span['length'] and sha256(raw).hexdigest() == span['expectedSha256']
        domain = b'chunk/v1/' + (6).to_bytes(2, 'little')
        digest = sha256(b'ASTERION\0SHA256\0' + len(domain).to_bytes(8, 'little') + domain +
                        len(raw).to_bytes(8, 'little') + raw).hexdigest()
        assert digest == span['expectedDigest']
        by_digest[digest] = raw
        pos += len(raw)
    assert pos == len(packed) and set(plan['ownedRoots']) == set(by_digest)
    original = {key: bytes.fromhex(raw) for key, raw in source['ownedAssets']['initialSound']['studies'].items()}
    assert len(original) == 6 and {by_digest[k] for k in plan['evidenceRoots']} == set(original.values())
    records = plan['records']
    objects = records['objects']
    profile = objects[plan['exports']['asterion.profile']['object']]['payload']
    routes = profile['operations']
    bound = profile['data']['initialOwnedAcquisition']
    prefix = 'owned/' + source['soundProfile']['id'] + '/'
    portable = {prefix + k.rsplit('/', 1)[-1]: v for k, v in heads.items()}
    assert bound['primaryOperations'] == sorted(portable) and bound['qualityAccepted'] is False
    assert len(portable) == 9 and 'produce/document' not in routes
    assert bound['requestResolver']['job'] == right['job'] and 'asterion.request.decode' not in plan['exports']
    assert bound['requestResolver']['modelRevision'] != bound['modelRevision']
    catalog, = (i for i, row in objects.items() if row['type'] == 'owned:request-catalog')
    stored = objects[catalog]['payload']
    assert normalize_catalog(stored, plan['namespace'], records) == stored
    decoder = routes['asterion.request.decode']
    assert set(routes) == set(portable) | {prefix + 'score-tokens', prefix + 'wav', 'produce/sound',
                          'asterion.request.decode', 'asterion.request.resolve', 'asterion.acquire.parameters'}
    def check_graph(actual, expected, body, root):
        for wire, desc in actual['parameters'].items():
            reference = expected['parameters'][wire]
            assert reference['shape'] == desc['shape'] and desc['owned_name'] == reference['owned_name']
            assert body['parameterAcquisition'][desc['owned_name']]['updates'] > 0
            raw = b''.join(by_digest[c['chunk']] for c in desc['chunks'])
            assert sha256(raw).hexdigest() == desc['sha256'] and len(raw) == desc['bytes']
            for c in desc['chunks']:
                chunk = by_digest[c['chunk']]
                assert chunk == (root / ('acquisition-span-' + sha256(chunk).hexdigest())).read_bytes()
        assert dict(actual, parameters=expected['parameters']) == expected
        assert set(actual['parameters']) == set(expected['parameters'])
    for name, mid in routes.items():
        body = records['mechanisms'][mid]['payload']
        program = objects[body['program']]['payload']
        if name in portable:
            assert body['nativeModelRevision'] == bound['modelRevision']
            suffix = name[len(prefix):]
            kernel = {'context': 'sequence.encode', 'flow': 'tensor.flow',
                      'flow-continuation': 'tensor.flow'}.get(suffix, 'tensor.program')
            nested = {'sequence.encode': 'encoder', 'tensor.flow': 'field'}.get(kernel)
            check_graph(program[nested] if nested else program, portable[name], body, target)
        elif name == 'asterion.request.decode':
            assert body['nativeModelRevision'] == bound['requestResolver']['modelRevision']
            kernel = 'sequence.decode'
            for key, entry in [('encoder', 'request-encoder'), ('forward', 'request-decoder')]:
                check_graph(program[key], right['proposal']['architecture']['programs'][entry], body, resolver)
        elif name == 'asterion.request.resolve':
            kernel = 'native.program'
            assert request_program(plan['namespace'], catalog, decoder) == program
        elif name == 'asterion.acquire.parameters':
            kernel = 'tensor.acquire'
            assert len(program['graphs']) == 11 and body['acquisitionGrantRequired']
        elif name == 'produce/sound':
            kernel = 'native.program'
            assert body['mode'] == 'creative' and plan['exports'][name]['object'] == mid
        else:
            kernel = {prefix + 'score-tokens': 'sequence.encode', prefix + 'wav': 'media.encode'}[name]
        wasm = native_dispatch_body(body['program'], max_input_bytes=4 << 20, kernel=kernel)
        assert sha256(wasm).hexdigest() == body['bodySha256'] and by_digest[body['body']['chunk']] == wasm
    for item in profile['content']['executable.mechanisms']:
        study = objects[item]['payload']
        role, = study['competencies']
        assert study['mechanism'] == [routes[prefix + STUDIES[role][1]]]
        artifact = objects[study['demonstrations'][0]['object']]['payload']
        resource = objects[artifact['resource']]['payload']
        assert by_digest[resource['chunks'][0]['chunk']] == original[role]
        assert study['evidence'] == [sha256(original[role]).hexdigest()]
    print('PASS all nine E05 graphs, paired E07 resolver, dispatch, six original WAVE bindings')
    return plan


def exercise(handle, request, spans, plan, limits, revision):
    """Call all nine independently reopened E05 paths. Never replay a target."""
    import math
    from asterion.store import Fault
    prefix = 'owned/' + request['proposal']['architecture']['source']['soundProfile']['id'] + '/'
    visited = set()

    def invoke(name, **args):
        operation = name if name == 'produce/sound' else prefix + name
        reply = handle.request(dict(method='nativeInvoke', operation=operation, inputs=args,
                                    budget=limits, revision=revision, seed=[0] * 32))
        assert not reply['acquisitionGranted'] and reply['receipt']['calls']
        assert reply['mechanism'] == plan['exports'][operation]['object'] and reply['revision'] == revision
        result = reply['result']
        if name == 'produce/sound':
            return result
        visited.add(name)
        outputs = result if name == 'context' else result['outputs']
        for field in outputs.values():
            if isinstance(field, dict) and 'values' in field:
                assert len(field['values']) == math.prod(field['shape']) and all(map(math.isfinite, field['values']))
        return outputs

    def page(component):
        stages = request['proposal']['acquisition']['stages']
        i, = (i for i, stage in enumerate(stages) if stage['entry'] == component)
        row, = (s for s in request['samples'] if s['stage'] == f'stage-{i}')
        return json.loads((spans / ('sample-' + row['sampleSha256'] + '.json')).read_bytes())['fields']

    def join(left, right, shape):
        return dict(shape=shape, values=left['values'] + right['values'])

    context = invoke('context', text='pa')
    journal = page('native-conditioning')
    typed = invoke('native-construction', **{k: journal[k] for k in ('fields', 'labels', 'adjacency', 'valid')})
    native = join(context['context'], typed['context'], [1, 6, 4])
    mask = join(context['mask'], typed['mask'], [1, 1, 1, 6])
    for entry, name, key in [('sound-structure', 'structure', 'tokens'), ('long-form-sound', 'long-form', 'form')]:
        logits = invoke(name, native=native, native_mask=mask, tokens=page(entry)[key])['logits']
        assert logits['shape'] == [1, 8, 264] and min(logits['values']) < max(logits['values'])
    score = invoke('score-context', native=native, native_mask=mask, tokens=journal['score_tokens'])
    args = dict(native=score['context'], native_mask=score['mask'], time=dict(shape=[1], values=[0]),
                state=journal['state'])
    latent = invoke('flow', **args)['state']
    prefix_samples = page('audio-continuation')['prefix']
    padded = np.zeros((1, 2, 16))
    padded[:, :, :4] = np.asarray(prefix_samples['values']).reshape(1, 2, 4)
    source = invoke('source-audio-context', media=dict(shape=list(padded.shape), values=padded.flatten().tolist()))
    continued = invoke('flow-continuation', source=source['latent'], **args)['state']
    assert latent['shape'] == continued['shape'] == [1, 2, 8] and latent['values'] != continued['values']
    assert invoke('decode', latent=continued)['media']['shape'] == [1, 2, 16]
    assert len(visited) == 9

    args = dict(instruction='pa', score='b', seed='seed', revision=revision)
    first = invoke('produce/sound', **args)
    assert first['state'] == 'unaccepted-candidate'
    assert invoke('produce/sound', **args) == first
    changed = invoke('produce/sound', **dict(args, score='c'))
    assert changed['artifacts'][0]['sha256'] != first['artifacts'][0]['sha256']
    for invalid in [dict(args, instruction=''), dict(args, score=''), dict(args, score='too long for this resource')]:
        try:
            invoke('produce/sound', **invalid)
        except Fault as error:
            assert 'E_PREDICATE' in str(error) or 'E_BUDGET' in str(error), error
        else:
            raise AssertionError('Missing or overlong instruction/score was accepted')

    data, = first['artifacts']
    raw = bytes(data['bytes']['nativeBytes'])
    assert data['mime'] == 'audio/wav' and sha256(raw).hexdigest() == data['sha256']
    assert raw[:4] == b'RIFF' and raw[8:16] == b'WAVEfmt ' and int.from_bytes(raw[4:8], 'little') == len(raw) - 8
    assert int.from_bytes(raw[22:24], 'little') == 2 and int.from_bytes(raw[24:28], 'little') == 8000
    assert int.from_bytes(raw[34:36], 'little') == 24
    start = int.from_bytes(raw[16:20], 'little') + 20
    assert raw[start:start + 4] == b'data' and int.from_bytes(raw[start + 4:start + 8], 'little') == 96
    # Compare every independently interleaved 24-bit sample to the retained
    # unmodified decoder output, not merely a MIME label or a RIFF header.
    state, = (obj['payload'] for obj in first['objects'] if obj['id'] == first['construction'])
    assert state['source_revision'] == revision and state['score'] == 'b' and state['empiricalAcceptance'] == 'pending'
    assert state['audio'] == invoke('decode', latent=state['latent'])['media']
    samples = np.asarray(state['audio']['values']).reshape(2, 16)
    gain = 1. / max(1., abs(samples).max())
    assert math.isclose(state['exportSampleGain'], gain, rel_tol=1e-12)
    pcm = np.rint(samples.T.flatten() * gain * (1 << 23)).clip(-(1 << 23), (1 << 23) - 1).astype(int)
    assert b''.join(int(v).to_bytes(3, 'little', signed=True) for v in pcm) == raw[start + 8:]
    print('PASS nine signed E05 invocations, exact 24-bit WAV, replay, changed score and rejected invalid inputs')


def stage(library, target, resolver, output, *, confirm=confirm, exercise=exercise, heads=9, compact=False, session_jar=None):
    """Private host test only. Profiles supply independent graph and invocation probes.

    Keep authority, reopening, signed-closure checks and nonpublication identical
    across pairs. E05's existing probes are the default, not permissive stubs.
    """
    if not __debug__ or type(heads) is not int or heads < 1:
        raise ValueError('Require assertions and the exact positive learned-head count')
    import os
    from types import SimpleNamespace
    from cryptography.hazmat.primitives.asymmetric.ed25519 import Ed25519PrivateKey
    from cryptography.hazmat.primitives.serialization import Encoding, NoEncryption, PrivateFormat, PublicFormat
    from asterion.owned.contracts import Budget
    from asterion.owned.initial_seed import _inspect_initial_seed

    pack = output / 'chunks.bin'
    plan = confirm(target, resolver, (output / 'plan.json').read_bytes(), pack.read_bytes())
    scope_raw = (output / 'scope.json').read_bytes()
    scope = json.loads(scope_raw)
    actual = plan['discovery']['requestResolver']
    assert actual['scopeSha256'] == sha256(scope_raw).hexdigest()
    assert scope['namespace'] == plan['namespace'] and scope['authorityEpoch'] == plan['authorityEpoch']
    for side, directory, entry in [('target', target, plan['discovery']['initialOwnedRegistry']),
                                   ('resolver', resolver, actual)]:
        row = json.loads((output / (side + '.json')).read_bytes())
        assert row['requestSha256'] == sha256((directory.parent / 'request.json').read_bytes()).hexdigest()
        assert all(row[k] == v for k, v in scope[side].items()) and row['productionSourceBound']
        assert not any(row[k] for k in ('accepted', 'qualityVerified', 'packageCreated', 'canonicalWrite'))
        assert all(entry[k] == row[k] for k in ('selectorDigest', 'modelRevision', 'checkpointSha256', 'requestSha256'))
    if compact:
        plan['sourcePack'] = {'path': str(pack), 'bytes': pack.stat().st_size}
    else:
        for chunk in plan['chunks']:
            chunk['path'] = str(pack)
    owner = Ed25519PrivateKey.generate()
    public = owner.public_key().public_bytes(Encoding.Raw, PublicFormat.Raw).hex()
    trust = dict(trustedKeys={plan['namespace']: [public]}, revokedKeys=[], minimumEpochs={})
    path = output / 'test-only.private.asterion'
    forbidden = output / 'never-published.asterion'
    key = output / 'ephemeral'
    maximum = 128 << 20
    limits = dict(work=2_000_000_000, read_bytes=512 << 20, output_bytes=128 << 20,
                  memory_bytes=1 << 30, depth=128, branches=500000)
    plan.update(construct=True, edit=True, maximumCandidateBytes=maximum, stagingPath=str(path), path=str(forbidden),
                signingKeyFile=str(key), **trust, budget=limits)
    with os.fdopen(os.open(key, os.O_CREAT | os.O_EXCL | os.O_WRONLY, 0o600), 'wb') as f:
        f.write(owner.private_bytes(Encoding.Raw, PrivateFormat.Raw, NoEncryption()))
    try:
        if session_jar is None:
            signed = library.stage_candidate(plan)
        else:
            # Explicit, separately signed private host. Never retry a failed
            # standalone call or silently relax the host parser's defaults.
            from initial_session_smoke import stage_in_host
            signed = stage_in_host(library, plan, session_jar)
    finally:
        key.unlink()
    assert signed['state'] == 'private_unpublished_candidate' and not signed['published']
    item = SimpleNamespace(derivative=plan['profile'], authority=plan['namespace'])
    closure = _inspect_initial_seed(path, item, signed, maximum, trust, Budget(1 << 30, 2_000_000_000, maximum),
        expected_model=(scope['target']['modelRevision'], scope['target']['selectorDigest']))
    status = closure['initialOwnedExecutable']
    assert closure['complete'] and status['qualityAccepted'] is False
    assert status['weightedPrimaryOperations'] == status['checkedPrimaryOperations'] == heads
    request = json.loads((target.parent / 'request.json').read_bytes())
    with library.open(path, **trust, compute=True, budget=limits, revision=signed['revision']) as handle:
        exercise(handle, request, target, plan, limits, signed['revision'])
    assert not forbidden.exists() and sha256(path.read_bytes()).hexdigest() == signed['candidateSha256']
    print('PASS paired private signed closure,', len(plan['chunks']), 'chunks,', signed['candidateBytes'], 'bytes; no release')


if __name__ == '__main__':
    import os
    import subprocess
    from tempfile import TemporaryDirectory
    from asterion.native_host import NativeLibrary

    options = set(sys.argv[3:])
    if len(sys.argv) < 3 or options - {'--verify', '--compact'} or len(options) != len(sys.argv[3:]) or not __debug__:
        raise SystemExit('Pass the compiled shared library and host org.json jar [--verify] [--compact]; assertions required')
    binary, jar = (Path(arg).resolve(strict=True) for arg in sys.argv[1:3])
    qa_action = '--synthetic-verify' if '--verify' in options else '--synthetic-lower'
    if binary.name != 'libasterion_store.so':
        raise SystemExit('This host smoke targets the ordinary Linux JNI artifact')
    src = HERE.parent / 'android/src/org/asterion/runtime'
    with TemporaryDirectory(prefix='private-sound-') as directory:
        root = Path(directory).resolve()
        target, resolver = prepare(root)
        output = root / 'output'
        output.mkdir()
        subprocess.run(['java', '-m', 'jdk.compiler/com.sun.tools.javac.Main', '-source', '8', '-target', '8',
                        '-cp', str(jar), '-d', str(root), str(src / 'InitialAcquisition.java'),
                        str(src / 'InitialResolverBinding.java'), str(HERE / 'InitialResolverBindingSmoke.java')], check=True)
        subprocess.run(['java', '-Xmx220m', '-Djava.library.path=' + str(binary.parent), '-cp',
                        os.pathsep.join([str(root), str(jar)]), 'InitialResolverBindingSmoke', qa_action,
                        str(target), str(resolver), str(output)], check=True)
        stage(NativeLibrary(binary), target, resolver, output, compact='--compact' in options)
