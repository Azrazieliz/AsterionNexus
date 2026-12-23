"""Fresh E04 JNI acquisition regression on a generated, nonphysical animation.

Usage: python3 native/qa/initial_animation_smoke.py <dir with libasterion_store> [--raw].
--raw sends the unmodified synthetic clip alone; the native reader must derive targets.
No owner evidence, package, ability assessment, or camera recording. All keys,
media and journals are disposable. The small scene and latent observations are
for exercising signed numerical paths only, not a curriculum for delivery.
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
from asterion.owned.bootstrap_animation import animation_proposal
from asterion.owned.contracts import canonical
from asterion.owned.flow_objective import flow_training_coordinates
from asterion.owned.tokenization import ByteTokenizer
from test_bootstrap_animation import selected


def field(values, index=False):
    arr = np.asarray(values, dtype='<i4' if index else '<f4')
    return dict(shape=list(arr.shape), dtype='int32' if index else 'f32le', values=arr.flatten().tolist())


def fixture(*, raw_clip=False):
    spec, profile, assets, args = selected()
    proposal = animation_proposal(spec, profile, assets, **args)
    tokenizer = ByteTokenizer()
    # Synthetic RGBA in native signed-unit NCTHW, one moving two-pixel mark.
    clip = np.full((1, 4, 4, 4, 4), -.75, dtype='<f4')
    clip[:, 3] = 1
    for t in range(4):
        clip[0, :3, t, 1:3, t] = [[1], [.25], [-.5]]
    art = clip[:, :, 0].copy()
    instructions = {'spatial-motion': '{"x":[0,1,2,3]}', 'spatial-construction': '{"box":[1,2,1]}',
                    'artwork-correspondence': '{"box":[0,1,1,2]}'}
    shot = sha256(clip.tobytes()).hexdigest()
    still = sha256(art.tobytes()).hexdigest()
    notes = sha256(canonical(instructions)).hexdigest()
    samples = []
    for i, stage in enumerate(proposal['acquisition']['stages']):
        graph = proposal['architecture']['programs'][stage['entry']]
        role = stage['corpus']
        fields = {}
        evidence = []
        if 'brief_tokens' in graph['inputs']:
            fields['brief_tokens'] = field([tokenizer.encode('move', bos=True, eos=True) + [0, 0]], True)
        if role == 'temporal-codec':
            fields['media'] = field(clip)
            if not raw_clip:
                for axis, key in enumerate(('frame_delta', 'row_delta', 'column_delta'), start=2):
                    fields[key] = field(np.diff(clip, axis=axis))
            evidence.append(shot)
        if role in ('native-conditioning', 'temporal-flow'):
            # Tiny detached numerical probe derived from the exact clip;
            # not a learned codec or a source for an operational animation.
            latent = clip[:, :2].reshape(1, 2, 2, 2, 2, 2, 2, 2).mean(axis=(3, 5, 7))
            noise = np.random.default_rng(i).standard_normal(latent.shape).astype('<f4')
            time = np.float32(.35)
            state, velocity = flow_training_coordinates(latent, noise, time)
            fields.update(state=field(state), time=field([time]), target_velocity=field(velocity))
            evidence.append(shot)
        if 'image' in graph['inputs']:
            fields['image'] = field(art)
            evidence.append(still)
        if 'fields' in graph['inputs']:
            fields.update(labels=field([[tokenizer.encode('mark'), tokenizer.encode('path')]], True),
                          fields=field([[list(range(16)), list(reversed(range(16)))]]),
                          adjacency=field([[[.2, .8], [.5, .5]]]), valid=field([[1, 1]]))
        if role in instructions:
            tokens = tokenizer.encode(instructions[role])
            padding = profile['token_capacity'] - len(tokens) - 1
            assert padding >= 0
            fields['tokens'] = field([[tokenizer.BOS, *tokens, *([0] * padding)]], True)
            fields['targets'] = field([[*tokens, tokenizer.EOS, *([-100] * padding)]])
            evidence.append(notes)
        if role == 'artwork-correspondence':
            fields['media'] = field(art)
            evidence.append(still)
        if role == 'edit-localization':
            fields['editable'] = field(art[:, :1] > .5)
            valid = np.ones_like(art[:, :1])
            valid[:, :, -1] = 0
            fields['editable_valid'] = field(valid)
        samples.append(dict(stage=f'stage-{i}', evidence=evidence, fields=fields))
    return dict(job=str(uuid4()), profile='E04', proposal=proposal, samples=samples,
                authority=dict(partition='construction', learningAllowed=True, sealedTruth=False,
                               originals=[shot, still, notes]))


def execute(root, library, *, raw_clip=False):
    req = fixture(raw_clip=raw_clip)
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
    assert checkpoint['checkpoint']['cursors'] == {f'stage-{i}': 3 if i < 2 else 2 for i in range(7)}
    registry = json.loads((out / 'registry.json').read_bytes())
    assert registry['profile'] == 'E04' and registry['checkpointSha256'] == previous
    assert registry['parameterCount'] == 238 and len(registry['components']) == 7
    assert not any(registry[k] for k in ('accepted', 'canonicalWrite', 'packageCreated', 'qualityVerified'))
    assert set(registry['manifest']['evidence_roots']) == set(req['authority']['originals'])
    moved = set()
    for key, row in checkpoint['checkpoint']['parameters'].items():
        raw = reopen(spans, row['tensor'])
        assert sha256(raw).hexdigest() == registry['manifest']['parameters'][key.removeprefix('parameter/')]['sha256']
        first, second = (np.frombuffer(reopen(spans, row[k]), dtype='<f8') for k in ('first', 'second'))
        assert first.size == second.size == len(raw) // 4
        assert np.isfinite(first).all() and np.isfinite(second).all()
        if (second > 0).any():
            moved.add(key)
    assert moved == set(checkpoint['movedParameters'])
    print(f"PASS: synthetic E04, 16 updates, 7 roles, {len(moved)}/238 slots moved, "
          "four authenticated checkpoints, no package or qualification.")


if __name__ == '__main__':
    if len(sys.argv) not in (2, 3) or sys.argv[2:] not in ([], ['--raw']) or not __debug__:
        raise SystemExit('Pass the native library directory, without -O')
    with tempfile.TemporaryDirectory(prefix='initial-motion-') as name:
        execute(Path(name).resolve(), Path(sys.argv[1]).resolve(strict=True), raw_clip=bool(sys.argv[2:]))
