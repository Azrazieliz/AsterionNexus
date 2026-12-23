"""Private E01 JNI regression with an exact synthetic pixel edit.

The tiny generated raster, one line command and detached numerical flow
probe are for checking signed computations, never for a real first edition.
Run: python3 native/qa/initial_image_smoke.py <dir with libasterion_store> [--raw|--projected].
--projected exercises PNG decoding and native neighbour derivation at both reads.
"""
from hashlib import sha256
import json
from pathlib import Path
import shutil
import struct
import subprocess
import sys
import tempfile
from uuid import uuid4
import zlib

import numpy as np

from initial_acquisition_smoke import NATIVE, retain, reopen
sys.path[:0] = [str(NATIVE.parent), str(NATIVE.parent / 'tests')]
from asterion.owned.bootstrap_image import image_proposal
from asterion.owned.contracts import canonical
from asterion.owned.flow_objective import flow_training_coordinates
from asterion.owned.tokenization import ByteTokenizer
from test_bootstrap_image import selected


def field(values, index=False):
    arr = np.asarray(values, dtype='<i4' if index else '<f4')
    return dict(shape=list(arr.shape), dtype='int32' if index else 'f32le', values=arr.flatten().tolist())


def projected_line(tensor):
    """Encode the disposable line on the native 8-bit conditioning grid."""
    def chunk(name, body):
        return struct.pack('>I', len(body)) + name + body + struct.pack('>I', zlib.crc32(name + body))
    pixels = np.rint((tensor + 1) * 127.5).astype('uint8')
    data = b''.join(bytes(1) + row.tobytes() for row in pixels[0].transpose(1, 2, 0))
    header = struct.pack('>IIBBBBB', 4, 4, 8, 6, 0, 0, 0)
    png = bytes.fromhex('89504e470d0a1a0a') + chunk(b'IHDR', header) + chunk(b'IDAT', zlib.compress(data))
    png += chunk(b'IEND', b'')
    return dict(sha256=sha256(png).hexdigest(), bytes=png.hex()), pixels.astype('<f4') / 127.5 - 1


def fixture(*, raw=False, projected=False):
    spec, profile, assets, args = selected()
    tokenizer = ByteTokenizer()
    # Pixel-space analytic line: extend a two-code horizontal segment to
    # (3, 2). Exactly the terminal pixel changes. All other codes protected.
    source = np.full((1, 4, 4, 4), -.75, dtype='<f4')
    source[:, 3] = 1
    source[0, :3, 2, 1:3] = [[1], [.25], [-.5]]
    target = source.copy()
    target[0, :, 2, 3] = source[0, :, 2, 2]
    command = dict(op='line', point=[dict(constant=3), dict(constant=2)])
    original = sha256(source.tobytes()).hexdigest()
    raster = sha256(target.tobytes()).hexdigest()
    if projected:
        source_pin, source = projected_line(source)
        target_pin, target = projected_line(target)
        original, raster = source_pin['sha256'], target_pin['sha256']
        assets['initialImages'] = {original: 'png', raster: 'png'}
    proposal = image_proposal(spec, profile, assets, **args)
    drawing = sha256(canonical(command)).hexdigest()
    changed = np.any(target != source, axis=1, keepdims=True)
    samples = []
    for i, stage in enumerate(proposal['acquisition']['stages']):
        graph = proposal['architecture']['programs'][stage['entry']]
        role = stage['corpus']
        fields = {}
        evidence = []
        if 'brief_tokens' in graph['inputs']:
            fields['brief_tokens'] = field([tokenizer.encode('line', bos=True, eos=True) + [0, 0]], True)
            evidence.append(drawing)
        if role == 'codec':
            fields['media'] = field(target)
            if not raw and not projected:
                for axis, key in enumerate(('row_delta', 'column_delta'), start=2):
                    fields[key] = field(np.diff(target, axis=axis))
            evidence.append(raster)
        if role in ('native-conditioning', 'image-flow'):
            # Fixed detached arithmetic probe only, not an acquired codec.
            latent = target[:, :2].reshape(1, 2, 2, 2, 2, 2).mean(axis=(3, 5))
            noise = np.random.default_rng(i).standard_normal(latent.shape).astype('<f4')
            time = np.float32(.35)
            state, velocity = flow_training_coordinates(latent, noise, time)
            fields.update(state=field(state), time=field([time]), target_velocity=field(velocity))
            evidence.append(raster)
        if role == 'native-conditioning':
            fields.update(source=field(source), media=field(target),
                          protected=field(np.broadcast_to(~changed, source.shape)),
                          labels=field([[tokenizer.encode('line'), tokenizer.encode('mark')]], True),
                          fields=field([[list(range(16)), list(reversed(range(16)))]]),
                          adjacency=field([[[.2, .8], [.5, .5]]]), valid=field([[1, 1]]))
            evidence.append(original)
        if role == 'analytic-drawing':
            tokens = tokenizer.encode(canonical(command).decode())
            padding = profile['token_capacity'] - len(tokens) - 1
            assert padding >= 0
            fields['tokens'] = field([[tokenizer.BOS, *tokens, *([0] * padding)]], True)
            fields['targets'] = field([[*tokens, tokenizer.EOS, *([-100] * padding)]])
        if role == 'edit-localization':
            fields['image'] = field(source)
            fields['editable'] = field(changed)
            valid = np.ones_like(changed)
            valid[:, :, -1] = 0
            fields['editable_valid'] = field(valid)
            evidence.extend((original, raster))
        sample = dict(stage=f'stage-{i}', evidence=evidence, fields=fields)
        if projected:
            for name, pin in (('media', target_pin), ('source', source_pin), ('image', source_pin)):
                if fields.pop(name, None) is not None:
                    sample.setdefault('imageOriginals', {})[name] = pin
        samples.append(sample)
    return dict(job=str(uuid4()), profile='E01', proposal=proposal, samples=samples,
                authority=dict(partition='construction', learningAllowed=True, sealedTruth=False,
                               originals=[original, raster, drawing]))


def execute(root, library, *, raw=False, projected=False):
    return check_visual(root, library, fixture(raw=raw, projected=projected), 5, 202)


def check_visual(root, library, req, roles, slots):
    """The same signed, retained four-slice regression for either image constructor."""
    profile = req['profile']
    spans = retain(root, req)
    raw = canonical(req)
    original = root / 'request.json'
    original.write_bytes(raw)
    out = root / 'output'
    javac = ['javac'] if shutil.which('javac') else ['java', '-m', 'jdk.compiler/com.sun.tools.javac.Main']
    subprocess.run([*javac, '-source', '8', '-target', '8', '-d', root,
                    NATIVE / 'android/src/org/asterion/runtime/InitialAcquisition.java',
                    NATIVE / 'qa/InitialAcquisitionSmoke.java'], check=True)
    subprocess.run(['java', '-XX:ActiveProcessorCount=1', '-Xmx128m', f'-Djava.library.path={library}', '-cp', root,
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
    assert checkpoint['checkpoint']['cursors'] == {f'stage-{i}': 16 // roles + (i < 16 % roles) for i in range(roles)}
    registry = json.loads((out / 'registry.json').read_bytes())
    assert registry['profile'] == profile and registry['checkpointSha256'] == previous
    assert registry['parameterCount'] == slots and len(registry['components']) == roles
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
    assert moved == set(checkpoint['movedParameters']) == set(checkpoint['checkpoint']['parameters'])
    print(f"PASS: synthetic {profile}, 16 updates, {roles} roles, {len(moved)}/{slots} slots moved, "
          "four authenticated checkpoints, no package or qualification.")


if __name__ == '__main__':
    if len(sys.argv) not in (2, 3) or sys.argv[2:] not in ([], ['--raw'], ['--projected']) or not __debug__:
        raise SystemExit('Pass the native library directory, without -O')
    with tempfile.TemporaryDirectory(prefix='initial-image-') as name:
        execute(Path(name).resolve(), Path(sys.argv[1]).resolve(strict=True), raw='--raw' in sys.argv,
                projected='--projected' in sys.argv)
