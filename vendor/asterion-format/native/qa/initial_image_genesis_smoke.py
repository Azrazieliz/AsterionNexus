"""Private paired E01 JNI proof on generated PNG originals and one line.

The authorized evidence here is strictly synthetic. No anatomical competence,
independent quality result, release, owner data or device is implied.
Run with: python3 native/qa/initial_image_genesis_smoke.py <.so> <org.json.jar> [--verify]
"""
from hashlib import sha256
from io import BytesIO
import json
import math
import os
from pathlib import Path
import subprocess
import sys
from tempfile import TemporaryDirectory

import numpy as np
from PIL import Image

from initial_image_smoke import field, fixture
from initial_resolver_binding_smoke import (NATIVE, materialize, selected, writing_proposal, writing_samples)
from initial_sound_genesis_smoke import stage
from asterion.native_host import NativeLibrary
from asterion.owned.bootstrap_image import verify_image_proposal
from asterion.owned.contracts import canonical


def prepare(root, request=None):
    if request is None:
        request = fixture(projected=True)
    target = materialize(root, request['profile'], request['proposal'],
                         request['authority']['originals'], request['samples'])
    spec, args, assets, originals, examples = selected()
    writing = writing_proposal(spec, assets, **args)
    pages = writing_samples(writing, originals, examples, approval_binding=args['approval_binding'])
    resolver = materialize(root, 'E07', writing, [sha256(v).hexdigest() for v in originals.values()], pages)
    return target, resolver


def confirm_visual(target, resolver, plan_bytes, packed, *, domain, original, heads, extra=()):
    """Compare every learned program against the separate portable lowerer."""
    from asterion.owned.package import native_dispatch_body
    from asterion.owned.resolver_native import normalize_catalog, request_program
    if not __debug__:
        raise ValueError('This verifier requires assertions')
    plan = json.loads(plan_bytes)
    left = json.loads((target.parent / 'request.json').read_bytes())
    right = json.loads((resolver.parent / 'request.json').read_bytes())
    source = left['proposal']['architecture']['source']
    assert plan['profile'] == left['profile'] == domain and plan['namespace'] not in {left['job'], right['job']}
    by_digest = {}
    pos = 0
    for span in plan['chunks']:
        assert span['kind'] == 6 and span['offset'] == pos
        raw = packed[pos:pos + span['length']]
        assert len(raw) == span['length'] and sha256(raw).hexdigest() == span['expectedSha256']
        kind = b'chunk/v1/' + (6).to_bytes(2, 'little')
        digest = sha256(b'ASTERION\0SHA256\0' + len(kind).to_bytes(8, 'little') + kind +
                        len(raw).to_bytes(8, 'little') + raw).hexdigest()
        assert digest == span['expectedDigest']
        by_digest[digest] = raw
        pos += len(raw)
    assert pos == len(packed) and set(plan['ownedRoots']) == set(by_digest)
    assert {by_digest[k] for k in plan['evidenceRoots']} == original
    assert {sha256(raw).hexdigest() for raw in original} == set(left['authority']['originals'])
    records = plan['records']
    objects = records['objects']
    profile = objects[plan['exports']['asterion.profile']['object']]['payload']
    routes = profile['operations']
    bound = profile['data']['initialOwnedAcquisition']
    prefix = 'owned/' + source['imageProfile']['id'] + '/'
    assert bound['primaryOperations'] == sorted(heads) and bound['qualityAccepted'] is False
    assert bound['requestResolver']['job'] == right['job'] and 'asterion.request.decode' not in plan['exports']
    assert bound['requestResolver']['modelRevision'] != bound['modelRevision']
    catalog, = (i for i, row in objects.items() if row['type'] == 'owned:request-catalog')
    stored = objects[catalog]['payload']
    assert normalize_catalog(stored, plan['namespace'], records) == stored
    decoder = routes['asterion.request.decode']
    assert set(routes) == set(heads) | set(extra) | {prefix + 'export', 'produce/image', 'produce/image-edit',
                          'asterion.request.decode', 'asterion.request.resolve', 'asterion.acquire.parameters'}
    assert set(heads) <= set(plan['exports']) and 'produce/document' not in routes
    slots = set()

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
            if root == target:
                slots.add(wire)
        assert dict(actual, parameters=expected['parameters']) == expected
        assert set(actual['parameters']) == set(expected['parameters'])

    for name, mid in routes.items():
        body = records['mechanisms'][mid]['payload']
        program = objects[body['program']]['payload']
        if name in heads:
            assert body['nativeModelRevision'] == bound['modelRevision']
            suffix = name[len(prefix):]
            kernel = {'context': 'sequence.encode', 'flow': 'tensor.flow', 'flow-source': 'tensor.flow',
                      'analytic-drawing': 'sequence.decode', 'physical-scene': 'sequence.decode',
                      'inverse-hypotheses': 'sequence.decode'}.get(suffix, 'tensor.program')
            nested = {'sequence.encode': 'encoder', 'tensor.flow': 'field', 'sequence.decode': 'forward'}.get(kernel)
            check_graph(program[nested] if nested else program, heads[name], body, target)
            if kernel == 'sequence.decode':
                assert program['policy']['max_tokens'] == program['forward']['inputs']['tokens']['shape'][1]
                assert 'schema_input' not in program
            if kernel.startswith('sequence.'):
                assert program['tokenizer']['merges'] == source['ownedAssets']['tokenizer']['merges']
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
            assert len(program['graphs']) == len(heads) + 2 and body['acquisitionGrantRequired']
        elif name.startswith('produce/') or name in extra:
            kernel = 'native.program'
            assert body['mode'] == ('deterministic' if name in extra else 'creative')
            assert plan['exports'][name]['object'] == mid and '"@' not in json.dumps(program)
        else:
            assert name == prefix + 'export' and program['nativeRasterObservation']
            kernel = 'media.encode'
        wasm = native_dispatch_body(body['program'], max_input_bytes=4 << 20, kernel=kernel)
        assert sha256(wasm).hexdigest() == body['bodySha256'] and by_digest[body['body']['chunk']] == wasm
    assert slots == set(source['parameterNames'])
    observed = {}
    for item in profile['content']['executable.mechanisms']:
        study = objects[item]['payload']
        role, = study['competencies']
        assert set(study['mechanism']) <= {routes[n] for n in heads}
        observed[role] = set()
        for demo in study['demonstrations']:
            artifact = objects[demo['object']]['payload']
            resource = objects[artifact['resource']]['payload']
            raw = by_digest[resource['chunks'][0]['chunk']]
            assert raw in original and resource['sha256'] == sha256(raw).hexdigest()
            observed[role].add(resource['sha256'])
        assert sorted(observed[role]) == study['evidence']
    stages = left['proposal']['acquisition']['stages']
    assert set(observed) == {s['entry'] for s in stages}
    for i, s in enumerate(stages):
        assert observed[s['entry']] == {d for r in left['samples'] if r['stage'] == f'stage-{i}' for d in r['evidence']}
    print('PASS', len(heads), domain, 'graphs,', len(slots), 'actual acquired slots, E07 and', len(original), 'originals')
    return plan


def confirm(target, resolver, plan_bytes, packed):
    from bootstrap_image_emitter import command
    proposal = json.loads((target.parent / 'request.json').read_bytes())['proposal']
    heads = verify_image_proposal(proposal, approval_binding=proposal['architecture']['source']['approvalBinding'])
    assert len(heads) == 8
    raw = {bytes.fromhex(pin['bytes']) for s in fixture(projected=True)['samples']
           for pin in s.get('imageOriginals', {}).values()}
    raw.add(canonical(dict(op='line', point=[dict(constant=3), dict(constant=2)])))
    plan = confirm_visual(target, resolver, plan_bytes, packed, domain='E01', original=raw, heads=heads)
    mechanism = plan['exports']['owned/neutral/analytic-drawing']['object']
    program = plan['records']['mechanisms'][mechanism]['payload']['program']
    assert plan['records']['objects'][program]['payload']['schema'] == command()
    return plan


def exercise_visual(handle, request, spans, plan, limits, revision):
    """Invoke the real text, source, localization, editing, flow and PNG paths."""
    from asterion.store import Fault
    prefix = 'owned/' + request['proposal']['architecture']['source']['imageProfile']['id'] + '/'
    visited = set()

    def invoke(name, **args):
        operation = name if name.startswith('produce/') else prefix + name
        reply = handle.request(dict(method='nativeInvoke', operation=operation, inputs=args,
                                    budget=limits, revision=revision, seed=[0] * 32))
        assert not reply['acquisitionGranted'] and reply['receipt']['calls']
        assert reply['mechanism'] == plan['exports'][operation]['object'] and reply['revision'] == revision
        result = reply['result']
        if name.startswith('produce/'):
            return result
        visited.add(name)
        outputs = result if name == 'context' else result['outputs']
        for field in outputs.values():
            if isinstance(field, dict) and 'values' in field:
                assert len(field['values']) == math.prod(field['shape']) and all(map(math.isfinite, field['values']))
        return outputs

    def page(name):
        stages = request['proposal']['acquisition']['stages']
        i, = (i for i, r in enumerate(stages) if r['entry'] == name)
        row, = (s for s in request['samples'] if s['stage'] == f'stage-{i}')
        return json.loads((spans / ('sample-' + row['sampleSha256'] + '.json')).read_bytes())

    def joined(left, right, shape):
        return dict(shape=shape, values=left['values'] + right['values'])

    def image(key):
        raw = bytes.fromhex(pair['imageOriginals'][key]['bytes'])
        with Image.open(BytesIO(raw)) as im:
            return np.asarray(im.convert('RGBA')).transpose(2, 0, 1)[None].astype('<f4') / 127.5 - 1

    def checked_png(candidate):
        assert candidate['state'] == 'unaccepted-candidate'
        artifact, = candidate['artifacts']
        payload, = (r['payload'] for r in candidate['objects'] if r['id'] == candidate['construction'])
        assert payload['source_revision'] == revision and payload['empiricalAcceptance'] == 'pending'
        assert payload['raw'] == invoke('decode', latent=payload['latent'])['media']
        raw = bytes(artifact['bytes']['nativeBytes'])
        assert artifact['mime'] == 'image/png' and artifact['sha256'] == sha256(raw).hexdigest()
        with Image.open(BytesIO(raw)) as im:
            assert im.format == 'PNG' and im.mode == 'RGBA' and im.size == (4, 4)
            rgba = np.asarray(im).copy()
        assert sha256(rgba.tobytes()).hexdigest() == payload['raster']['rgbaSha256']
        actual = np.asarray(payload.get('corrected', payload['raw'])['values']).reshape(4, 4, 4).transpose(1, 2, 0)
        np.testing.assert_array_equal(np.rint((actual.clip(-1, 1) + 1) * 127.5).astype('uint8'), rgba)
        return payload, rgba

    pair = page('native-conditioning')
    source, target = image('source'), image('media')
    editable = np.any(source != target, axis=1, keepdims=True)
    assert editable.any() and not editable.all()
    typed = {k: pair['fields'][k] for k in ('fields', 'labels', 'adjacency', 'valid')}
    text = invoke('context', text='line')
    graph = invoke('native-construction', **typed)
    native = joined(text['context'], graph['context'], [1, 10, 4])
    mask = joined(text['mask'], graph['mask'], [1, 1, 1, 10])
    encoded = invoke('source-encode', media=field(source))['latent']
    args = dict(native=native, native_mask=mask, state=pair['fields']['state'], time=dict(shape=[1], values=[0]))
    free = invoke('flow', **args)['state']
    conditioned = invoke('flow-source', **args, source=encoded)['state']
    assert free['shape'] == conditioned['shape'] == [1, 2, 2, 2] and free['values'] != conditioned['values']
    loc = invoke('edit-localization', image=field(source), native=native, native_mask=mask)
    np.testing.assert_allclose(1 / (1 + np.exp(-np.asarray(loc['logits']['values']))),
                               loc['probability']['values'], atol=1e-6)
    args = dict(instruction='line', seed='seed', revision=revision)
    first = invoke('produce/image', **args)
    payload, pixels = checked_png(first)
    assert invoke('produce/image', **args) == first
    changed = invoke('produce/image', **dict(args, seed='different'))
    other, new = checked_png(changed)
    assert payload['latent'] != other['latent'] and not np.array_equal(pixels, new)
    assert invoke('produce/image', **dict(args, instruction='dot'))['artifacts'][0]['sha256'] != first['artifacts'][0]['sha256']
    edit = dict(args, source=field(source), editable=field(editable), **typed)
    edited, rgba = checked_png(invoke('produce/image-edit', **edit))
    assert edited['localizationAuthority'] == 'proposal-only' and edited['localization'] == loc['probability']
    corrected = np.asarray(edited['corrected']['values']).reshape(source.shape)
    raw = np.asarray(edited['raw']['values']).reshape(source.shape)
    allow = np.broadcast_to(editable, source.shape).copy()
    allow[:, 3] = False
    np.testing.assert_array_equal(corrected, np.where(allow, raw, source))
    assert np.any(corrected[allow] != source[allow]) and len(visited) == 7
    for op, invalid in [('produce/image', dict(args, instruction='')),
                        ('produce/image-edit', dict(edit, editable=field(np.zeros_like(editable)))),
                        ('produce/image-edit', dict(edit, editable=field(editable * .5))),
                        ('produce/image-edit', dict(edit, source=field(source * 2)))]:
        try:
            invoke(op, **invalid)
        except Fault as error:
            assert 'E_PREDICATE' in str(error), error
        else:
            raise AssertionError('Invalid visual input was accepted')
    # Exercise the user-facing signed production form, not just direct
    # machine calls. Only supply the brief. The host must bind revision
    # and seed, retain the PNG and return exactly the bytes from replay.
    card, = (i for i, o in plan['records']['objects'].items() if o['type'] == 'owned:production-interface')
    form = dict(action='produce', object=card, budget=limits, revision=revision)
    prompt = handle.request(dict(form, method='viewOperation'))['actionPrompt']
    assert prompt['execution'] == 'single' and prompt['revision'] == revision
    assert set(prompt['contract']['inputs']) == {'instruction', 'revision', 'seed'}
    assert prompt['object'] == card and prompt['action'] == 'produce'
    result = handle.request(dict(form, method='derivativeAction', operation='invoke', inputs=dict(instruction='line')))
    assert result['actionResult']['operation'] == 'produce/image'
    assert not result['published'] and not result['actionResult']['canonicalPublication']
    assert result['inputBinding']['revision'] == revision and result['namespace'] == plan['namespace']
    bound_seed = result['inputBinding']['seed']
    assert len(bytes(bound_seed)) == 32
    media, = result['artifacts']
    assert media['revision'] == revision and media['mime'] == 'image/png'
    stored = b''.join(handle.stream(media['resource'], revision, handle=media))
    assert len(stored) == media['size'] and sha256(stored).hexdigest() == media['sha256']
    replay = invoke('produce/image', **dict(args, seed=bound_seed))
    assert stored == bytes(replay['artifacts'][0]['bytes']['nativeBytes'])
    checked_png(replay)
    print('PASS signed Create image form, bound seed, retained PNG stream and exact native replay')
    print('PASS 7 shared signed image heads, two exact PNG workflows, replay, changed brief/seed and protected edits')
    return dict(context_tensor=native, context_mask=mask)


def exercise(handle, request, spans, plan, limits, revision):
    context = exercise_visual(handle, request, spans, plan, limits, revision)
    op = 'owned/neutral/analytic-drawing'
    reply = handle.request(dict(method='nativeInvoke', operation=op, inputs=context,
                                budget=limits, revision=revision, seed=[0] * 32))
    assert not reply['acquisitionGranted'] and reply['receipt']['calls']
    assert reply['mechanism'] == plan['exports'][op]['object']
    result = reply['result']
    assert result['bounded_search']['tokens'] == 64 and isinstance(result['complete'], bool)
    for proposal in result['values']:
        assert proposal['value']['op'] in ('move', 'line', 'cubic', 'close')
    print('PASS acquired drawing decoder invoked; complete:', result['complete'],
          'proposals:', len(result['values']), '(no artistic claim)')


def run(binary, jar, request, verify, check, replay, total, *, live_session=False):
    src = NATIVE / 'android/src/org/asterion/runtime'
    if binary.name != 'libasterion_store.so' or not __debug__:
        raise SystemExit('Pass the compiled shared library and host org.json jar; assertions required')
    with TemporaryDirectory(prefix='private-visual-') as name:
        root = Path(name).resolve()
        target, resolver = prepare(root, request)
        output = root / 'output'
        output.mkdir()
        subprocess.run(['java', '-m', 'jdk.compiler/com.sun.tools.javac.Main', '-source', '8', '-target', '8',
                        '-cp', jar, '-d', root, src / 'InitialAcquisition.java', src / 'InitialResolverBinding.java',
                        NATIVE / 'qa/InitialResolverBindingSmoke.java'], check=True)
        subprocess.run(['java', '-Xmx220m', '-XX:ActiveProcessorCount=1', '-Djava.library.path=' + str(binary.parent),
                        '-cp', os.pathsep.join([str(root), str(jar)]), 'InitialResolverBindingSmoke',
                        '--synthetic-verify' if verify else '--synthetic-lower', target, resolver, output,
                        request['profile']], check=True)
        stage(NativeLibrary(binary), target, resolver, output, confirm=check, exercise=replay, heads=total,
              session_jar=jar if live_session else None)


if __name__ == '__main__':
    if len(sys.argv) not in (3, 4) or sys.argv[3:] not in ([], ['--verify']):
        raise SystemExit('Pass <libasterion_store.so> <org.json.jar> [--verify]')
    binary, jar = (Path(arg).resolve(strict=True) for arg in sys.argv[1:3])
    run(binary, jar, fixture(projected=True), bool(sys.argv[3:]), confirm, exercise, 8)
