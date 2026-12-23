"""Fresh E09 JNI acquisition on generated, disposable neutral observations.

Usage: python3 native/qa/initial_creator_smoke.py <dir with libasterion_store>.
This exercises supervised paths, signatures and retained bytes. It neither
creates a first edition nor grants permission or claims a Motion witness.
"""
from hashlib import sha256
import json
from pathlib import Path
import shutil
import subprocess
import sys
import tempfile
from uuid import uuid4

import numpy as np

from initial_acquisition_smoke import NATIVE, retain, reopen
sys.path[:0] = [str(NATIVE.parent), str(NATIVE.parent / 'tests')]
from asterion.owned.bootstrap_creator import creator_proposal
from asterion.owned.contracts import canonical
from asterion.owned.tokenization import ByteTokenizer
from test_bootstrap_creator import selected


def field(values, index=False):
    arr = np.asarray(values, dtype='<i4' if index else '<f4')
    return dict(shape=list(arr.shape), dtype='int32' if index else 'f32le', values=arr.flatten().tolist())


def fixture():
    spec, profile, assets, args = selected()
    proposal = creator_proposal(spec, profile, assets, **args)
    tokenizer = ByteTokenizer()
    # Synthetic moving red column, a stereo cycle and a two-node typed scene.
    video = np.full((1, 4, 3, 4, 4), -1, dtype='<f4')
    video[:, 3] = 1
    for t in range(3):
        video[0, 0, t, :, t] = 1
    phase = np.arange(16) * np.pi / 8
    audio = np.asarray([[np.sin(phase), np.cos(phase)]], dtype='<f4')
    media = dict(image=video[:, :, 0].copy(), video=video, audio=audio)
    scene = dict(labels=field([[tokenizer.encode('base'), tokenizer.encode('mark')]], True),
                 fields=field([[list(range(16)), list(reversed(range(16)))]]),
                 adjacency=field([[[1, 0], [.5, .5]]]), valid=field([[1, 1]]))
    lessons = {'native-construction': ('draw dot', '{"dot":[0,1]}'),
               'operator-induction': ('sum 2 3', '{"add":[2,3]}'),
               'source-image': ('color', '{"red":1}'),
               'source-audio': ('channels', '{"channels":2}'),
               'source-video': ('movement', '{"x":[0,1,2]}'),
               'source-geometry': ('relations', '{"base":"mark"}'),
               'source-text': ('dot is red', '{"dot":"red"}'),
               'architecture-synthesis': ('add node', '{"arity":2}')}
    samples, originals = [], set()
    for i, stage in enumerate(proposal['acquisition']['stages']):
        role = stage['corpus']
        brief, answer = lessons[role]
        evidence = [sha256(canonical(lessons[role])).hexdigest()]
        context = tokenizer.encode(brief, bos=True, eos=True)
        tokens = tokenizer.encode(answer)
        pad = profile['token_capacity'] - len(tokens) - 1
        assert pad >= 0 and len(context) <= profile['context_capacity']
        direction = {'source-text': 'source_text', 'architecture-synthesis': 'architecture_brief'}.get(role, 'brief_tokens')
        terms = 'terms' if role == 'operator-induction' else 'tokens'
        fields = {direction: field([[*context, *([0] * (profile['context_capacity'] - len(context)))]], True),
                  terms: field([[tokenizer.BOS, *tokens, *([0] * pad)]], True),
                  'targets': field([[*tokens, tokenizer.EOS, *([-100] * pad)]])}
        if role == 'operator-induction':
            n = profile['token_capacity']
            fields.update(family=field([[1] * (n - pad) + [-100] * pad]),
                          obligations=field([[[1, 1, 0, 1]] * n]), resource_prediction=field([[[2, 1, 1]] * n]),
                          parameters=field([[[2, 3, 5, 0, 0, 0, 0, 0]] * n]))
        if role == 'source-geometry':
            fields.update(scene)
            evidence.append(sha256(canonical(scene)).hexdigest())
        if role.removeprefix('source-') in media:
            original = media[role.removeprefix('source-')]
            fields['media'] = field(original)
            evidence.append(sha256(original.tobytes()).hexdigest())
        sample = dict(stage=f'stage-{i}', evidence=evidence, fields=fields)
        if role == 'source-text':
            del fields['source_text']
            evidence.insert(0, sha256(brief.encode('utf-8')).hexdigest())
            sample['creatorText'] = brief
        originals.update(evidence)
        samples.append(sample)
    return dict(job=str(uuid4()), profile='E09', proposal=proposal, samples=samples,
                authority=dict(partition='construction', learningAllowed=True, sealedTruth=False,
                               originals=sorted(originals)))


def execute(root, library):
    req = fixture()
    spans = retain(root, req)
    raw = canonical(req)
    original = root / 'request.json'
    original.write_bytes(raw)
    out = root / 'output'
    javac = ['javac'] if shutil.which('javac') else ['java', '-m', 'jdk.compiler/com.sun.tools.javac.Main']
    subprocess.run([*javac, '-source', '8', '-target', '8', '-d', root,
                    NATIVE / 'android/src/org/asterion/runtime/InitialAcquisition.java',
                    NATIVE / 'qa/InitialAcquisitionSmoke.java'], check=True)
    subprocess.run(['java', '-Xmx128m', f'-Djava.library.path={library}', '-cp', root,
                    'InitialAcquisitionSmoke', original, out, '4', spans,
                    str(req['authority']['maximumStorageBytes']), '--inspect-first'], check=True)
    previous = None
    for i in range(4):
        blob = (out / f'{i}.json').read_bytes()
        checkpoint = json.loads(blob)
        assert checkpoint['requestSha256'] == sha256(raw).hexdigest()
        assert checkpoint['previousSha256'] == previous
        assert checkpoint['checkpoint']['step'] == 4 * (i + 1)
        assert checkpoint['complete'] is (i == 3)
        previous = sha256(blob).hexdigest()
    assert checkpoint['checkpoint']['cursors'] == {f'stage-{i}': 2 for i in range(8)}
    registry = json.loads((out / 'registry.json').read_bytes())
    assert registry['profile'] == 'E09' and registry['checkpointSha256'] == previous
    assert registry['parameterCount'] == 168 and len(registry['components']) == 8
    assert not any(registry[k] for k in ('accepted', 'canonicalWrite', 'packageCreated', 'qualityVerified'))
    assert set(registry['manifest']['evidence_roots']) == set(req['authority']['originals'])
    moved = set()
    for key, row in checkpoint['checkpoint']['parameters'].items():
        raw = reopen(spans, row['tensor'])
        assert np.isfinite(np.frombuffer(raw, dtype='<f4')).all()
        assert sha256(raw).hexdigest() == registry['manifest']['parameters'][key.removeprefix('parameter/')]['sha256']
        first, second = (np.frombuffer(reopen(spans, row[k]), dtype='<f8') for k in ('first', 'second'))
        assert first.size == second.size == len(raw) // 4
        assert np.isfinite(first).all() and np.isfinite(second).all()
        if (second > 0).any():
            moved.add(key)
    assert moved == set(checkpoint['movedParameters']) == set(req['proposal']['architecture']['parameters'])
    print(f"PASS: synthetic E09, 16 updates, 8 roles, {len(moved)}/168 slots moved, "
          "four authenticated checkpoints, no package or qualification.")


if __name__ == '__main__':
    if len(sys.argv) != 2 or not __debug__:
        raise SystemExit('Pass the native library directory, without -O')
    with tempfile.TemporaryDirectory(prefix='initial-creator-') as name:
        execute(Path(name).resolve(), Path(sys.argv[1]).resolve(strict=True))
