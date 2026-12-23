"""Private host E08 + E07 paired replay on neutral shapes, no owner data.

python3 native/qa/initial_recognition_genesis_smoke.py <libasterion_store.so> <org.json.jar> [--verify]
Ephemeral signatures and an independent file readback are engineering
controls, not canonical attribution, calibration or empirical acceptance.
"""
from functools import partial
from hashlib import sha256
import json
import math
import os
from pathlib import Path
import subprocess
import sys
from tempfile import TemporaryDirectory

import numpy as np

from initial_recognition_smoke import prepare as observations, picture
from initial_resolver_binding_smoke import (NATIVE, field, materialize, selected,
                                            writing_proposal, writing_samples)
from initial_sound_genesis_smoke import stage
from asterion.native_host import NativeLibrary
from asterion.owned.bootstrap_identification import verify_identification_proposal
from asterion.owned.tokenization import ByteTokenizer


def prepare(root):
    target = observations(root, check_source=True)[0]
    spec, args, assets, originals, examples = selected()
    writing = writing_proposal(spec, assets, **args)
    pages = writing_samples(writing, originals, examples, approval_binding=args['approval_binding'])
    resolver = materialize(root, 'E07', writing, [sha256(v).hexdigest() for v in originals.values()], pages)
    return target, resolver


def confirm(target, resolver, plan_bytes, packed):
    from asterion.owned.package import native_dispatch_body
    from asterion.owned.resolver_native import normalize_catalog, request_program
    plan = json.loads(plan_bytes)
    left, right = (json.loads((d.parent / 'request.json').read_bytes()) for d in (target, resolver))
    source = left['proposal']['architecture']['source']
    heads = verify_identification_proposal(left['proposal'], approval_binding=source['approvalBinding'])
    assert len(heads) == 5 and plan['profile'] == left['profile'] == 'E08'
    assert plan['namespace'] not in {left['job'], right['job']}
    blocks = {}
    pos = 0
    kind = b'chunk/v1/' + (6).to_bytes(2, 'little')
    for span in plan['chunks']:
        assert span['kind'] == 6 and span['offset'] == pos
        raw = packed[pos:pos + span['length']]
        assert len(raw) == span['length'] and sha256(raw).hexdigest() == span['expectedSha256']
        digest = sha256(b'ASTERION\0SHA256\0' + len(kind).to_bytes(8, 'little') + kind +
                        len(raw).to_bytes(8, 'little') + raw).hexdigest()
        assert digest == span['expectedDigest']
        blocks[digest] = raw
        pos += len(raw)
    assert pos == len(packed) and set(plan['ownedRoots']) == set(blocks)
    original, _ = picture()
    pin = sha256(original).hexdigest()
    assert {blocks[k] for k in plan['evidenceRoots']} == {original} and left['authority']['originals'] == [pin]
    records = plan['records']
    objects = records['objects']
    profile = objects[plan['exports']['asterion.profile']['object']]['payload']
    routes = profile['operations']
    bound = profile['data']['initialOwnedAcquisition']
    prefix = 'owned/' + source['recognitionProfile']['id'] + '/'
    assert bound['primaryOperations'] == sorted(heads) and bound['qualityAccepted'] is False
    assert bound['requestResolver']['job'] == right['job'] and 'asterion.request.decode' not in plan['exports']
    assert bound['requestResolver']['modelRevision'] != bound['modelRevision']
    catalog, = (i for i, row in objects.items() if row['type'] == 'owned:request-catalog')
    stored = objects[catalog]['payload']
    assert normalize_catalog(stored, plan['namespace'], records) == stored
    decoder = routes['asterion.request.decode']
    assert set(routes) == set(heads) | {prefix + 'lexical', 'produce/identification', 'asterion.request.decode',
                                         'asterion.request.resolve', 'asterion.acquire.parameters'}
    assert set(heads) <= set(plan['exports']) and prefix + 'lexical' not in plan['exports']
    slots = set()

    def check_graph(graph, expected, body, directory):
        assert dict(graph, parameters=expected['parameters']) == expected
        assert set(graph['parameters']) == set(expected['parameters'])
        for wire, desc in graph['parameters'].items():
            ideal = expected['parameters'][wire]
            assert ideal['shape'] == desc['shape'] and desc['owned_name'] == ideal['owned_name']
            assert body['parameterAcquisition'][desc['owned_name']]['updates'] > 0
            raw = b''.join(blocks[c['chunk']] for c in desc['chunks'])
            assert sha256(raw).hexdigest() == desc['sha256'] and len(raw) == desc['bytes']
            for row in desc['chunks']:
                piece = blocks[row['chunk']]
                assert piece == (directory / ('acquisition-span-' + sha256(piece).hexdigest())).read_bytes()
            if directory == target:
                slots.add(wire)

    for name, mid in routes.items():
        body = records['mechanisms'][mid]['payload']
        program = objects[body['program']]['payload']
        if name in heads:
            assert body['nativeModelRevision'] == bound['modelRevision']
            kernel = 'tensor.program'
            check_graph(program, heads[name], body, target)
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
            assert len(program['graphs']) == 7 and body['acquisitionGrantRequired']
        elif name == 'produce/identification':
            kernel = 'native.program'
            assert body['mode'] == 'creative' and plan['exports'][name]['object'] == mid
            assert '"@' not in json.dumps(program)
            assert {r['id'] for r in plan['exports'][name]['closureRoots']} == (
                {routes[k] for k in heads} | {routes[prefix + 'lexical'], mid})
        else:
            assert name == prefix + 'lexical' and program['encode_only']
            assert program['tokenizer']['merges'] == source['ownedAssets']['tokenizer']['merges']
            kernel = 'sequence.encode'
        wasm = native_dispatch_body(body['program'], max_input_bytes=4 << 20, kernel=kernel)
        assert sha256(wasm).hexdigest() == body['bodySha256'] and blocks[body['body']['chunk']] == wasm
    assert slots == set(source['parameterNames'])
    stages = left['proposal']['acquisition']['stages']
    studied, covered, roles = set(), set(), set()
    for item in profile['content']['executable.mechanisms']:
        entry = objects[item]['payload']
        covered.update(entry['mechanism'])
        roles.update(entry['competencies'])
        studied.add(entry['sourceStage'])
        i, = (i for i, row in enumerate(stages) if row['entry'] == entry['sourceStage'])
        assert entry['sampleSha256'] == sorted(r['sampleSha256'] for r in left['samples'] if r['stage'] == f'stage-{i}')
        assert entry['evidence'] == [pin]
        demo, = entry['demonstrations']
        artifact = objects[demo['object']]['payload']
        resource = objects[artifact['resource']]['payload']
        assert blocks[resource['chunks'][0]['chunk']] == original and resource['sha256'] == pin
    assert studied == {r['entry'] for r in stages} and covered == {routes[n] for n in heads}
    assert roles == {'segmentation', 'recognition', 'correspondence', 'uncertainty', 'correction'}
    print('PASS 5 E08 graphs,', len(slots), 'acquired slots, 2 E07 resolver graphs, exact image and studies')
    return plan


def review_live(handle, retained, selection, classpath):
    """Relay only the three pinned, read-only host requests from the Android reader."""
    pin = {key: selection[key] for key in ('namespace', 'revision', 'object')}
    presentation = handle.request(dict(method='resultPresentation', expected=pin['revision'], **pin))
    budget = dict(work=1 << 24, read_bytes=4 << 20, output_bytes=1 << 20, memory_bytes=48 << 20,
                  depth=32, branches=256)
    common = dict(namespace=pin['namespace'], revision=pin['revision'], expected=pin['revision'], budget=budget)
    policy = dict(method='resultConsumption', object=pin['object'], after=0, limit=1, **common)
    get = dict(method='nativeQuery', operation='get', kind='objects', id=pin['object'], pointer='/payload', **common)
    with subprocess.Popen(['java', '-XX:-UsePerfData', '-Xmx96m', '-cp', classpath, 'org.asterion.runtime.InitialRecognitionObservationTest'],
                          stdin=subprocess.PIPE, stdout=subprocess.PIPE, text=True, encoding='utf-8') as verifier:
        for record in (retained, presentation):
            print(json.dumps(record), file=verifier.stdin, flush=True)
        for allowed in (policy, get, policy):
            wire = json.loads(verifier.stdout.readline())
            assert wire == allowed
            print(json.dumps(handle.request(wire)), file=verifier.stdin, flush=True)
        receipt = verifier.stdout.readline().strip()
        assert verifier.wait(timeout=15) == 0 and receipt.startswith('PASS selected local E08 review:')
        print(receipt)


def exercise(handle, request, spans, plan, limits, revision, *, review_classpath=None):
    from asterion.store import Fault
    source = request['proposal']['architecture']['source']
    lex = ByteTokenizer(source['ownedAssets']['tokenizer']['merges'])
    prefix = 'owned/' + source['recognitionProfile']['id'] + '/'
    visits = set()

    def invoke(name, **args):
        operation = name if name.startswith('produce/') else prefix + name
        reply = handle.request(dict(method='nativeInvoke', operation=operation, inputs=args,
                                    budget=limits, revision=revision, seed=[0] * 32))
        assert not reply['acquisitionGranted'] and reply['receipt']['calls']
        assert reply['mechanism'] == plan['exports'][operation]['object'] and reply['revision'] == revision
        result = reply['result']
        if name.startswith('produce/'):
            return result
        visits.add(name)
        for tensor in result['outputs'].values():
            assert len(tensor['values']) == math.prod(tensor['shape']) and all(map(math.isfinite, tensor['values']))
        return result['outputs']

    raw, rgb = picture()
    pin = sha256(raw).hexdigest()
    rid, = (k for k, row in plan['records']['objects'].items() if row['type'] == 'native:resource'
            and row['payload']['sha256'] == pin)
    locator = dict(namespace=plan['namespace'], object=rid, revision=revision, sha256=pin)
    args = dict(nativeInputs=dict(source=[locator]), revision=revision, seed='read-only', instruction='grid')
    image = field(np.asarray(rgb, dtype='<f4').transpose(2, 0, 1)[None] / np.float32(127.5) - np.float32(1))

    def observe(**changes):
        return invoke('produce/identification', **dict(args, **changes))

    def check(result, role, tokens):
        assert result['state'] == 'unaccepted-candidate' and not result['artifacts']
        state, = (r['payload'] for r in result['objects'] if r['id'] == result['construction'])
        assert state['observationRole'] == role and state['briefTokens'] == tokens
        assert state['schema'] == 'asterion.initial-recognition-observation/1'
        assert state['source'] == dict(locator, size=len(raw), mime='image/png')
        assert state['source_revision'] == revision and state['empiricalAcceptance'] == 'pending'
        assert state['identification']['status'] == 'deferred-review' and state['canonical_write'] is False
        assert state['identification']['identity'] is None and state['identification']['probability'] is None
        return state

    first = observe()
    assert first == observe()
    tokens = lex.encode('grid') + [0] * 4
    state = check(first, 'native-observation', tokens)
    cue = check(observe(condition='hue'), 'native-conditioning', lex.encode('gridhue') + [0])
    prior = check(observe(prior='red?'), 'observation-correction', lex.encode('gridred?'))
    assert cue['observations'] != prior['observations'] != state['observations']
    # PackageView filters form input by signed roles. Exercise the same
    # foreground action followed by a pinned, read-only session query. A
    # plain nativeInvoke alone cannot detect an omitted condition/prior.
    card, = (k for k, row in plan['records']['objects'].items() if row['type'] == 'owned:production-interface')
    form = dict(method='derivativeAction', object=card, action='produce', budget=limits,
                namespace=plan['namespace'], revision=revision, expected=revision)
    prompt = handle.request(dict(form, operation='prepare'))['actionPrompt']
    assert prompt['execution'] == 'single' and prompt['inputDefaults'] == dict(condition='', prior='')
    assert set(prompt['contract']['inputs']) == {'instruction', 'condition', 'prior', 'seed', 'nativeInputs', 'revision'}
    retained = handle.request(dict(form, operation='invoke', inputs=dict(instruction='grid',
                                        prior='red?', nativeInputs=args['nativeInputs'])))
    assert not retained['published'] and not retained['actionResult']['canonicalPublication']
    assert retained['inputBinding']['contract'] == 'asterion.e08.produce/identification/1'
    selection, = retained['outputs']
    assert selection['outputView'] is False and selection['state'] == 'retained-native-production'
    assert selection['revision'] == revision and selection['namespace'] == plan['namespace']
    if review_classpath is not None:
        review_live(handle, retained, selection, review_classpath)
    reopened = handle.request(dict(method='nativeQuery', operation='get', kind='objects', id=selection['object'],
                                   pointer='/payload', namespace=plan['namespace'], revision=revision, budget=limits))
    row, = reopened['records']
    assert reopened['complete'] and reopened['revision'] == revision and row['id'] == selection['object']
    assert row['present'] and row['pointer'] == '/payload' and row['value']['role'] == 'executable.results'
    assert all(row['value'][key] == value for key, value in prior.items())
    intent = invoke('context', tokens=field([tokens], index=True))['context']
    observed = invoke('perception', image=image, native=intent)
    assert set(observed) == {'boxes', 'class_logits', 'depth_variance', 'features', 'knownness',
                             'landmarks', 'mask_logits', 'relative_inverse_depth', 'variance'}
    assert observed == state['observations']
    assert observed['mask_logits']['shape'] == [1, 2, 3, 4] and observed['landmarks']['shape'] == [1, 2, 2, 3]
    assert all(x >= 0 for key in ('depth_variance', 'variance') for x in observed[key]['values'])
    # A second direct invocation with no source structure must not reproduce
    # every original feature tensor. No identity calibration is inferred.
    assert invoke('perception', image=field(np.zeros(image['shape'])), native=intent) != observed
    rows = []
    for query in range(2):
        for name in ('boxes', 'variance'):
            rows.extend(observed[name]['values'][4*query:4*query + 4])
        rows += [observed['knownness']['values'][query]] + [0] * 7
    construction = state['constructionInput']
    assert construction['fields']['values'] == rows
    assert construction['labels']['values'] == [56, 0, 0, 0, 57, 0, 0, 0]
    typed = invoke('native-construction', **construction)
    context = dict(shape=[1, 10, 4], values=intent['values'] + typed['context']['values'])
    fused = invoke('evidence-context', native=context, features=observed['features'])['context']
    mask = dict(shape=[1, 1, 1, 12], values=[int(t != 0) for t in tokens] + typed['mask']['values'] + [1, 1])
    ids, scores = [1], []
    for i in range(6):
        result = invoke('native-evidence', native=fused, native_mask=mask, tokens=field([ids + [0] * (6 - len(ids))], index=True))
        logits = result['logits']
        assert logits['shape'] == [1, 6, 264]
        row = logits['values'][264*i:264*(i+1)]
        token = max([2, *lex.pieces], key=row.__getitem__)
        ids.append(token)
        scores.append(row[token])
        if token == 2:
            break
    assert state['proposal'] == dict(tokens=ids, scores=scores, complete=ids[-1] == 2)
    assert state['proposalBytes'] == list(b''.join(lex.pieces[n] for n in ids if n >= 8))
    assert len(visits) == 5
    for invalid in [dict(instruction=''), dict(instruction='123456789'), dict(instruction='12345', prior='?'),
                    dict(condition='red', prior='blue'), dict(condition='12345'), dict(nativeInputs=dict(source=[])),
                    dict(nativeInputs=dict(source=[locator, locator])),
                    dict(nativeInputs=dict(source=[dict(locator, sha256='1'*64)]))]:
        try:
            observe(**invalid)
        except Fault as error:
            assert any(code in str(error) for code in ('E_PREDICATE', 'E_BUDGET', 'E_LIMIT')), error
        else:
            raise AssertionError('Invalid source, prior or truncated brief was accepted')
    print('PASS all signed E08 heads, exact replay, cue and prior, all evidence logits, refusals; no identity authority')


if __name__ == '__main__':
    if len(sys.argv) not in (3, 4) or sys.argv[3:] not in ([], ['--verify']) or not __debug__:
        raise SystemExit('Pass Linux shared library, org.json jar and optionally --verify; assertions required')
    binary, jar = (Path(arg).resolve(strict=True) for arg in sys.argv[1:3])
    action = '--synthetic-verify' if sys.argv[3:] else '--synthetic-lower'
    src = NATIVE / 'android/src/org/asterion/runtime'
    with TemporaryDirectory(prefix='private-recognition-') as name:
        root = Path(name).resolve()
        target, resolver = prepare(root)
        output = root / 'output'
        output.mkdir()
        subprocess.run(['java', '-m', 'jdk.compiler/com.sun.tools.javac.Main', '-source', '8', '-target', '8',
                        '-cp', str(jar), '-d', str(root), str(src / 'InitialAcquisition.java'),
                        str(src / 'InitialResolverBinding.java'), str(NATIVE / 'qa/InitialResolverBindingSmoke.java'),
                        str(src / 'InitialRecognitionObservation.java'),
                        str(NATIVE / 'android/tests/org/asterion/runtime/InitialRecognitionObservationTest.java')], check=True)
        subprocess.run(['java', '-Xmx220m', '-Djava.library.path=' + str(binary.parent), '-cp',
                        os.pathsep.join([str(root), str(jar)]), 'InitialResolverBindingSmoke', action,
                        str(target), str(resolver), str(output), 'E08'], check=True)
        checked = partial(exercise, review_classpath=os.pathsep.join([str(root), str(jar)]))
        stage(NativeLibrary(binary), target, resolver, output, confirm=confirm, exercise=checked, heads=5)
