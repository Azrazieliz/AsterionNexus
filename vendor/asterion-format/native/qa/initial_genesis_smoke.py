"""Exercise private initial Genesis only with the checked-in E07 engineering fixture.

Usage: python -B native/qa/initial_genesis_smoke.py LIBASTERION_STORE_SO ORG_JSON_JAR
Needs a JDK, the host-only org.json jar and Python cryptography. No model, source
pack, user evidence, external key or destination path is accepted from a caller.
A temporary enrollment and independent operator are created by the JNI harness.
The Python side independently checks the exact lowering, then asks the ordinary
native writer to sign a private disposable candidate with a test-only trust root
and reopens it via the independent Files reader. There is no publication call.
"""
from hashlib import sha256
import json
import math
import os
from pathlib import Path
import subprocess
import sys
from tempfile import TemporaryDirectory
from types import SimpleNamespace
from uuid import uuid4

from cryptography.hazmat.primitives.asymmetric.ed25519 import Ed25519PrivateKey
from cryptography.hazmat.primitives.serialization import Encoding, NoEncryption, PrivateFormat, PublicFormat

ROOT = Path(__file__).resolve().parents[2]
sys.path[:0] = [str(ROOT), str(ROOT / 'tests')]

from asterion.native_host import NativeLibrary
from asterion.owned.bootstrap_writing import writing_proposal, writing_samples
from asterion.owned.contracts import Budget, canonical
from asterion.owned.initial_seed import _inspect_initial_seed
from asterion.owned.package import native_dispatch_body
from asterion.owned.resolver_native import normalize_catalog, request_program, resolver_contract
from test_bootstrap_writing import selected


def digest(raw):
    return sha256(raw).hexdigest()


def journal(directory):
    spec, args, assets, originals, examples = selected()
    proposal = writing_proposal(spec, assets, **args)
    job = str(uuid4())
    work = directory / 'nexus-creator-components' / job
    spans = work / 'spans'
    spans.mkdir(parents=True)
    records = []
    for page in writing_samples(proposal, originals, examples, approval_binding=args['approval_binding']):
        raw = canonical(page)
        pin = digest(raw)
        (spans / f'sample-{pin}.json').write_bytes(raw)
        records.append(dict(stage=page['stage'], evidence=page['evidence'],
                            sampleSha256=pin, sampleBytes=len(raw)))
    request = dict(schema='asterion.initial-native-acquisition/2', job=job, profile='E07',
                   authority=dict(partition='construction', learningAllowed=True, sealedTruth=False,
                                  originals=[digest(t) for t in originals.values()], maximumStorageBytes=512 << 20),
                   proposal=proposal, samples=records)
    (work / 'request.json').write_bytes(canonical(request))
    return work


def confirm(work):
    row = json.loads((work / 'registry.json').read_bytes())
    proof = json.loads((work / 'progress.json').read_bytes())
    plan = json.loads((work / 'plan.json').read_bytes())
    verification = json.loads((work / 'verification.json').read_bytes())
    assert digest((work / 'plan.json').read_bytes()) == verification['planSha256']
    assert digest(canonical(row['manifest'])) == row['modelRevision']
    assert digest(canonical(row['selector'])) == row['selectorDigest']
    assert row['step'] == 16 and len(row['components']) == 7 and row['parameterCount'] == 120
    assert row['productionSourceBound'] and plan['profile'] == 'E07' and plan['namespace'] != row['job']
    assert not any(verification[k] for k in ('accepted', 'qualityVerified', 'packageCreated', 'canonicalWrite'))
    assert proof['movedParameters'] == sorted(proof['checkpoint']['parameters'])
    expected = []
    source = json.loads((work / 'request.json').read_bytes())['proposal']['architecture']['source']
    for wire, name in sorted(source['parameterNames'].items()):
        entry = proof['checkpoint']['parameters'][wire]
        tensor = entry['tensor']
        assert row['manifest']['parameters'][name]['sha256'] == tensor['sha256']
        assert row['manifest']['parameter_acquisition'][name] == entry['acquisition']
        expected.extend(s['sha256'] for s in tensor['nativeSpans'])
    assert [r['expectedSha256'] for r in plan['chunks'][:len(expected)]] == expected
    pack = work / 'chunks.bin'
    by_digest = {}
    with pack.open('rb') as stream:
        for chunk in plan['chunks']:
            assert chunk['offset'] == stream.tell()
            raw = stream.read(chunk['length'])
            assert len(raw) == chunk['length'] and digest(raw) == chunk['expectedSha256']
            by_digest[chunk['expectedDigest']] = raw
            chunk['path'] = str(pack)
        assert not stream.read(1)
    observations = source['ownedAssets']['initialWriting']['studies']
    assert {by_digest[ref] for ref in plan['evidenceRoots']} == {text.encode() for text in observations.values()}
    records = plan['records']
    objects = records['objects']
    profile = objects[plan['exports']['asterion.profile']['object']]['payload']
    operations = profile['operations']
    catalog, = (k for k, v in objects.items() if v['type'] == 'owned:request-catalog')
    stored = objects[catalog]['payload']
    assert normalize_catalog(stored, plan['namespace'], records) == stored
    decoder = operations['asterion.request.decode']
    assert len(operations) == 11
    for name, mechanism in operations.items():
        body = records['mechanisms'][mechanism]['payload']
        program = objects[body['program']]['payload']
        if name == 'asterion.request.resolve':
            assert body['contract'] == resolver_contract()
            kernel = 'native.program'
            assert request_program(plan['namespace'], catalog, decoder) == program
        elif name == 'asterion.acquire.parameters':
            kernel = 'tensor.acquire'
            assert body['acquisitionGrantRequired'] and body['effects'] == ['candidate:parameters']
        elif name.startswith('writing/'):
            kernel = 'tensor.program'
        else:
            assert name in ('produce/document', 'asterion.request.decode')
            if name == 'asterion.request.decode':
                assert name not in plan['exports'] and body['contract'] == resolver_contract(decoder=True)
                assert program['schema_input'] == 'value_schema'
                assert program['context_encode']['input'] == 'captured_context'
            kernel = 'sequence.decode'
        wasm = native_dispatch_body(body['program'], max_input_bytes=4 << 20, kernel=kernel)
        assert digest(wasm) == body['bodySha256'] and by_digest[body['body']['chunk']] == wasm
    return row, plan


def stage(library, work):
    row, plan = confirm(work)
    owner = Ed25519PrivateKey.generate()
    public = owner.public_key().public_bytes(Encoding.Raw, PublicFormat.Raw).hex()
    trust = dict(trustedKeys={plan['namespace']: [public]}, revokedKeys=[], minimumEpochs={})
    path = work / 'test-only.private.asterion'
    target = work / 'never-published.asterion'
    key = work / 'ephemeral'
    maximum = 128 << 20
    limits = dict(work=2_000_000_000, read_bytes=512 << 20, output_bytes=128 << 20,
                  memory_bytes=1 << 30, depth=128, branches=500000)
    plan.update(construct=True, edit=True, maximumCandidateBytes=maximum, stagingPath=str(path), path=str(target),
                signingKeyFile=str(key), **trust, budget=limits)
    with os.fdopen(os.open(key, os.O_CREAT | os.O_EXCL | os.O_WRONLY, 0o600), 'wb') as f:
        f.write(owner.private_bytes(Encoding.Raw, PrivateFormat.Raw, NoEncryption()))
    try:
        signed = library.stage_candidate(plan)
    finally:
        key.unlink()
    assert signed['state'] == 'private_unpublished_candidate' and not signed['published']
    assert digest(path.read_bytes()) == signed['candidateSha256'] and not target.exists()
    item = SimpleNamespace(derivative=plan['profile'], authority=plan['namespace'])
    closure = _inspect_initial_seed(path, item, signed, maximum, trust, Budget(1 << 30, 2_000_000_000, maximum),
                                    expected_model=(row['modelRevision'], row['selectorDigest']))
    status = closure['initialOwnedExecutable']
    assert closure['complete'] and status['qualityAccepted'] is False
    assert status['weightedPrimaryOperations'] == status['checkedPrimaryOperations'] == 9
    request = json.loads((work / 'request.json').read_bytes())
    # Exercise every supervised entry through the actual signed package,
    # never its in-memory proposal. Do not feed any targets to inference.
    with library.open(path, **trust, compute=True, budget=limits, revision=signed['revision']) as handle:
        for index, step in enumerate(request['proposal']['acquisition']['stages']):
            sample = request['samples'][index]
            page = work / 'spans' / ('sample-' + sample['sampleSha256'] + '.json')
            fields = json.loads(page.read_bytes())['fields']
            inputs = {k: fields[v] for k, v in step['inputs'].items()}
            name = 'writing/' + step['corpus']
            output = handle.request(dict(method='nativeInvoke', operation=name, inputs=inputs, budget=limits,
                                         revision=signed['revision'], seed=[0] * 32))
            assert output['receipt']['calls'] and not output['acquisitionGranted'] and output['validatedPure']
            assert output['mechanism'] == plan['exports'][name]['object'] and output['revision'] == signed['revision']
            logits = output['result']['outputs']['logits']
            assert logits['shape'] == ([1, 3] if step['corpus'] == 'semantic-entailment' else [1, 16, 264])
            assert len(logits['values']) == math.prod(logits['shape'])
            assert all(map(math.isfinite, logits['values'])) and max(logits['values']) > min(logits['values'])
        # Reopen both actual weighted sequence routes. Neither uses a target
        # as input, raises the work grant, or counts pruning as qualification.
        profile = plan['records']['objects'][plan['exports']['asterion.profile']['object']]['payload']
        def decode(name, fields):
            mechanism = profile['operations'][name]
            operation = name if name in plan['exports'] else mechanism
            output = handle.request(dict(method='nativeInvoke', operation=operation, inputs=fields,
                                         budget=limits, revision=signed['revision'], seed=[0] * 32))
            assert output['receipt']['calls'] and not output['acquisitionGranted'] and output['validatedPure']
            assert output['mechanism'] == mechanism and output['revision'] == signed['revision']
            result = output['result']
            body = plan['records']['mechanisms'][mechanism]['payload']
            graph = plan['records']['objects'][body['program']]['payload']
            policy, codec = graph['policy'], graph['tokenizer']
            assert set(fields) == set(body['contract']['inputs'])
            assert set(result) == set(body['contract']['outputs'])
            assert 0 < output['budget']['work'] <= limits['work']
            assert 0 < output['budget']['readBytes'] <= limits['read_bytes']
            assert result['decode_policy'] == policy['revision']
            assert result['bounded_search'] == dict(beam=policy['beam_width'], tokens=policy['max_tokens'],
                                                     truncated=not result['complete'])
            assert 0 < len(result['values']) <= policy['max_interpretations']
            for row in result['values']:
                tokens = row['tokens']
                assert tokens[0] == codec['bos'] and tokens[-1] == codec['eos']
                assert len(tokens) <= policy['max_tokens'] + 1 and math.isfinite(row['log_probability'])
                raw = bytes(byte for token in tokens[1:-1] for byte in codec['pieces'][str(token)])
                assert json.loads(raw.decode('utf-8')) == row['value']
            return result
        captured = dict(context=dict(utterance='Weather'), native_catalog={})
        request_result = decode('asterion.request.decode', dict(captured_context=captured,
                                                                 value_schema=dict(type='boolean')))
        assert request_result['complete'] and all(isinstance(r['value'], bool) for r in request_result['values'])
        document = decode('produce/document', dict(captured_context='Weather'))
        assert document['bounded_search']['truncated'] and not document['complete']
        for result in document['values']:
            value = result['value']
            assert set(value) == {'text'} and isinstance(value['text'], str) and value['text']
    assert not target.exists() and digest(path.read_bytes()) == signed['candidateSha256']
    print('PASS seven signed tensor and two sequence invocations; document search bounded, not quality accepted')
    print('PASS exact private signed closure,', len(plan['chunks']), 'chunks,',
          signed['candidateBytes'], 'bytes,', status['checkedPrimaryOperations'], 'weighted operations')


if __name__ == '__main__':
    if len(sys.argv) != 3 or not __debug__:
        raise SystemExit('Pass the compiled shared library and host org.json jar; assertions required')
    binary, jar = (Path(arg).resolve(strict=True) for arg in sys.argv[1:])
    if binary.name != 'libasterion_store.so':
        raise SystemExit('This host smoke targets the ordinary Linux JNI artifact')
    with TemporaryDirectory() as temporary:
        root = Path(temporary).resolve()
        source = ROOT / 'native/android/src/org/asterion/runtime/InitialAcquisition.java'
        harness = ROOT / 'native/qa/InitialGenesisSmoke.java'
        subprocess.run(['java', '-m', 'jdk.compiler/com.sun.tools.javac.Main', '-source', '8', '-target', '8',
                        '-cp', str(jar), '-d', str(root), str(source), str(harness)], check=True)
        job = journal(root)
        subprocess.run(['java', '-Djava.library.path=' + str(binary.parent), '-cp',
                        os.pathsep.join([str(root), str(jar)]), 'InitialGenesisSmoke', '--synthetic',
                        str(job / 'spans')], check=True)
        stage(NativeLibrary(binary), job)
