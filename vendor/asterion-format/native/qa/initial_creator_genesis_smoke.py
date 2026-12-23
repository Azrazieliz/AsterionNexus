"""Private E09+E07 lowering/replay regression. No K06 or E09 file is signed.

Run with: python3 native/qa/initial_creator_genesis_smoke.py <libasterion_store.so> <org.json.jar>
Only synthetic journals, ephemeral P-256 keys and structural predecessor,
trial, and instrument fixtures. This does not pretend to measure motion, and
must not feed publication, qualification, the user or a production authority.
"""
from copy import deepcopy
from hashlib import sha256
import json
import os
from pathlib import Path
import subprocess
import sys
from tempfile import TemporaryDirectory

from initial_resolver_binding_smoke import materialize, selected as writing, writing_proposal, writing_samples
from test_bootstrap_creator_evidence import fixture, pages
from asterion.owned.bootstrap_creator import verify_creator_proposal
from asterion.owned.package import native_dispatch_body
from asterion.owned.resolver_native import normalize_catalog, request_program
from bootstrap_creator_emitter import compiled

HERE = Path(__file__).resolve().parent


def prepare(root):
    proposal, media = fixture()
    examples = pages(proposal, media)
    roots = sorted(d for row in examples for d in row['evidence'])
    assert len(roots) == len(set(roots)) == 13
    target = materialize(root, 'E09', proposal, roots, examples)
    # Give each changed page a fresh digest, request, journal and host
    # signature. The original bindings must still prevent its use during fit.
    changed = []
    for i, key in [(0, 'targets'), (1, 'family'), (2, 'media'), (6, 'creatorText')]:
        altered = deepcopy(examples)
        if key == 'creatorText':
            altered[i][key] += '!'
        elif key == 'media':
            altered[i]['fields'][key]['values'][0] = .125
        else:
            altered[i]['fields'][key]['values'][0] += 1
        changed.append(materialize(root, 'E09', proposal, roots, altered))
    spec, args, assets, originals, examples = writing()
    proposal = writing_proposal(spec, assets, **args)
    examples = writing_samples(proposal, originals, examples, approval_binding=args['approval_binding'])
    resolver = materialize(root, 'E07', proposal, sorted(sha256(v).hexdigest() for v in originals.values()), examples)
    return target, resolver, changed


def confirm(target, resolver, output):
    scope = (output / 'scope.json').read_bytes()
    grant = json.loads(scope)
    plan = json.loads((output / 'plan.json').read_bytes())
    packed = (output / 'chunks.bin').read_bytes()
    assert plan['profile'] == 'E09' and grant['schema'] == 'asterion.initial-native-genesis-creator-lowering/1'
    assert len(grant['creatorGateSha256']) == len(plan['seedObservationSha256']) == 64
    bound = plan['discovery']['requestResolver']
    assert bound['scopeSha256'] == sha256(scope).hexdigest()
    for name, directory, entry in [('target', target, plan['discovery']['initialOwnedRegistry']),
                                   ('resolver', resolver, bound)]:
        row = json.loads((output / (name + '.json')).read_bytes())
        assert row['requestSha256'] == sha256((directory.parent / 'request.json').read_bytes()).hexdigest()
        assert all(row[k] == v for k, v in grant[name].items()) and row['productionSourceBound']
        assert not any(row[k] for k in ('accepted', 'qualityVerified', 'packageCreated', 'canonicalWrite'))
        assert all(entry[k] == row[k] for k in ('selectorDigest', 'modelRevision', 'checkpointSha256', 'requestSha256'))

    left, right = (json.loads((job.parent / 'request.json').read_bytes()) for job in (target, resolver))
    source = left['proposal']['architecture']['source']
    heads = verify_creator_proposal(left['proposal'], approval_binding=source['approvalBinding'])
    assert plan['namespace'] == grant['namespace'] and plan['namespace'] not in {left['job'], right['job']}
    blocks, pos = {}, 0
    for span in plan['chunks']:
        assert span['kind'] == 6 and span['offset'] == pos
        raw = packed[pos:pos + span['length']]
        assert len(raw) == span['length'] and sha256(raw).hexdigest() == span['expectedSha256']
        domain = b'chunk/v1/' + (6).to_bytes(2, 'little')
        digest = sha256(b'ASTERION\0SHA256\0' + len(domain).to_bytes(8, 'little') + domain +
                        len(raw).to_bytes(8, 'little') + raw).hexdigest()
        assert digest == span['expectedDigest']
        blocks[digest] = raw
        pos += len(raw)
    assert pos == len(packed) and set(plan['ownedRoots']) == set(blocks)
    actual = {sha256(blocks[k]).hexdigest() for k in plan['evidenceRoots']}
    assert len(actual) == 13 and actual == set(left['authority']['originals'])
    records = plan['records']
    objects = records['objects']
    profile = objects[plan['exports']['asterion.profile']['object']]['payload']
    routes = profile['operations']
    bound = profile['data']['initialOwnedAcquisition']
    prefix = 'owned/' + source['creatorProfile']['id'] + '/'
    assert bound['primaryOperations'] == sorted(heads) and bound['qualityAccepted'] is False
    assert len(heads) == 13 and bound['requestResolver']['job'] == right['job']
    assert 'asterion.request.decode' not in plan['exports']
    assert bound['requestResolver']['modelRevision'] != bound['modelRevision']
    catalog, = (i for i, row in objects.items() if row['type'] == 'owned:request-catalog')
    stored = objects[catalog]['payload']
    assert normalize_catalog(stored, plan['namespace'], records) == stored
    decoder = routes['asterion.request.decode']
    templates = json.loads(compiled())
    assert set(routes) == set(heads) | {'produce/knowledge-proposal', 'asterion.request.decode',
                                         'asterion.request.resolve', 'asterion.acquire.parameters'} | {
                                             'interpret/' + m for m in templates['observations']}
    ids = {k[len(prefix):]: routes[k] for k in heads}
    ids['owner'] = plan['namespace']
    for modality in templates['observations']:
        if modality != 'text':
            inputs = heads[prefix + modality + '-source-interpretation']['inputs']
            ids[modality + 'Context'] = inputs['native']['shape']
            ids[modality + 'Mask'] = inputs['native_mask']['shape']
            ids[modality + 'Count'] = inputs['native']['shape'][1] - source['creatorProfile']['context_capacity']

    def bind(v):
        if type(v) is list:
            return [bind(s) for s in v]
        if type(v) is dict:
            return {k: bind(s) for k, s in v.items()}
        return ids[v[1:]] if type(v) is str and v.startswith('@') else v

    observed = set()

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
                observed.add(desc['owned_name'])

    for name, mid in routes.items():
        body = records['mechanisms'][mid]['payload']
        program = objects[body['program']]['payload']
        if name in heads:
            assert body['nativeModelRevision'] == bound['modelRevision']
            kernel = ('sequence.encode' if name == prefix + 'context' else
                      'sequence.decode' if heads[name]['entry'] == 'sequence' else 'tensor.program')
            nested = {'sequence.encode': 'encoder', 'sequence.decode': 'forward'}.get(kernel)
            check_graph(program[nested] if nested else program, heads[name], body, target)
            if nested:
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
            assert len(program['graphs']) == 15 and body['acquisitionGrantRequired']
        elif name == 'produce/knowledge-proposal':
            kernel = 'native.program'
            assert program == bind(templates['construction'])
            assert body['mode'] == 'creative' and plan['exports'][name]['object'] == mid
        else:
            kernel = 'native.program'
            assert program == bind(templates['observations'][name.split('/')[1]])
        wasm = native_dispatch_body(body['program'], max_input_bytes=4 << 20, kernel=kernel)
        assert sha256(wasm).hexdigest() == body['bodySha256'] and blocks[body['body']['chunk']] == wasm
    assert len(observed) == len(left['proposal']['architecture']['parameters'])
    expected = {stage['entry']: row['evidence'] for stage, row in zip(
        left['proposal']['acquisition']['stages'], left['samples'], strict=True)}
    covered = set()
    for item in profile['content']['executable.mechanisms']:
        entry = objects[item]['payload']
        covered.update(entry['mechanism'])
        assert entry['evidence'] == expected.pop(entry['title'])
        for demo, digest in zip(entry['demonstrations'], entry['evidence'], strict=True):
            artifact = objects[demo['object']]['payload']
            resource = objects[artifact['resource']]['payload']
            raw = blocks[resource['chunks'][0]['chunk']]
            assert sha256(raw).hexdigest() == digest == artifact['sha256'] == resource['sha256']
    assert not expected and covered == {routes[name] for name in heads}
    print('PASS: 13 E09 + 2 E07 graphs,', len(observed), 'Creator parameters, 13 originals,',
          len(routes), 'dispatches and exact typed controller relocation. No file signed or released.')


if __name__ == '__main__':
    if len(sys.argv) != 3 or not __debug__:
        raise SystemExit('Pass the compiled shared library and host org.json jar; assertions required')
    binary, jar = (Path(arg).resolve(strict=True) for arg in sys.argv[1:3])
    assert binary.name == 'libasterion_store.so'
    src = HERE.parent / 'android/src/org/asterion/runtime'
    with TemporaryDirectory(prefix='private-creator-') as name:
        root = Path(name).resolve()
        target, resolver, changed = prepare(root)
        output = root / 'output'
        output.mkdir()
        subprocess.run(['java', '-Xmx128m', '-m', 'jdk.compiler/com.sun.tools.javac.Main', '-source', '8', '-target', '8',
                        '-cp', str(jar), '-d', str(root), str(src / 'InitialAcquisition.java'),
                        str(src / 'InitialResolverBinding.java'), str(HERE / 'InitialResolverBindingSmoke.java')], check=True)
        subprocess.run(['java', '-Xmx220m', '-Djava.library.path=' + str(binary.parent), '-cp',
                        os.pathsep.join([str(root), str(jar)]), 'InitialResolverBindingSmoke', '--synthetic-creator',
                        str(target), str(resolver), str(output), *map(str, changed)], check=True)
        confirm(target, resolver, output)
