"""Numerical E03 JNI regression; synthetic articulated triangle, no package, private originals or quality claims.

Run with the directory containing libasterion_store. All keys and samples
are ephemeral. The detached surface-latent probe is not a learned codec.
"""
from hashlib import sha256
import json
from pathlib import Path
import shutil
import struct
import subprocess
import zlib
import sys
import tempfile
from uuid import uuid4

import numpy as np

from initial_acquisition_smoke import NATIVE, retain, reopen
sys.path[:0] = [str(NATIVE.parent), str(NATIVE.parent / 'tests')]
from asterion.owned.bootstrap_geometry import geometry_proposal, geometry_observation
from asterion.owned.contracts import canonical
from asterion.owned.flow_objective import flow_training_coordinates
from asterion.owned.tokenization import ByteTokenizer
from test_bootstrap_geometry import selected


def field(values, index=False):
    arr = np.asarray(values, dtype='<i4' if index else '<f4')
    return dict(shape=list(arr.shape), dtype='int32' if index else 'f32le', values=arr.flatten().tolist())


def png(pixels):
    def chunk(tag, data):
        return struct.pack('>I', len(data)) + tag + data + struct.pack('>I', zlib.crc32(tag + data))
    data = b''.join(b'\x00' + row.tobytes() for row in pixels)
    return (b'\x89PNG\r\n\x1a\n' + chunk(b'IHDR', struct.pack('>IIBBBBB', 4, 4, 8, 6, 0, 0, 0))
            + chunk(b'IDAT', zlib.compress(data)) + chunk(b'IEND', b''))


def fixture(*, with_mesh=False):
    spec, profile, assets, args = selected()
    length = profile['token_capacity']
    tokenizer = ByteTokenizer()
    # Independent labels at the three mesh vertices and two hinge pivots.
    vertices = [[0, 0, 1], [1, 0, 1], [0, 1, 1]]
    joints = vertices[:2]
    material = [.8, .3, .1, 1, .2, .5, 0, .1, .2, .3, .4, .5]
    surface = dict(coordinates=vertices, normals=[[0, 0, 1]] * 3, uv=[[0, 0], [1, 0], [0, 1]],
                   material=[material], skin_weights=[[1, 0], [0, 1], [.5, .5]],
                   joint=[[*p, 0, 0, 1, 0, 1, 0, 0, 1, 0, 0, 0, 0, 1] for p in joints])
    measured_mesh = canonical(dict(surface=surface, triangles=[[0, 1, 2]], parents=[None, 0]))
    mesh = sha256(measured_mesh).hexdigest()
    if with_mesh:
        assets['initialGeometry'] = dict(mesh=measured_mesh.decode(), declaredBoundaries=[
            'Generated articulated triangle and synthetic camera; not scanned evidence.',
            'Single surface window and detached latent test. Not artistic, rig or motion acceptance.'])
    proposal = geometry_proposal(spec, profile, assets, **args)
    rgba = np.full((1, 4, 4, 4), -1., dtype='<f4')
    rgba[0, 3] = 1
    y, x = np.indices((4, 4))
    occupied = x + y < 4
    rgba[0, :3, occupied] = (2 * np.asarray(material[:3]) - 1)
    pixels = np.rint((rgba[0].transpose(1, 2, 0) + 1.) * 127.5).astype('uint8')
    reference = png(pixels)
    # Derive the detached flow observation from the same octets the surface
    # codec will see, never from unquantized pre-export colour coefficients.
    rgba = (pixels.transpose(2, 0, 1)[None] / 127.5 - 1.).astype('<f4')
    shot = sha256(reference).hexdigest()
    depth = canonical(dict(schema='asterion.depth-observations/1', depthConvention='projective-denominator',
        width=4, height=4, sourceGroup='generated-triangle', frame='metres', measurementState='synthetic',
        independentPartition=dict(schema='asterion.depth-independent-partition/1', role='fit',
                                  sourceWork='test-triangle', captureLineage=['synthetic-frame']),
        projection=[[3, 0, 0, 0], [0, 3, 0, 0], [0, 0, 1, 0]], valid=occupied.flatten().tolist(),
        depth=[1.] * 16, sigma=[.03] * 16, confidence=[.9] * 16, freeDepth=[.5] * 16))
    measured = sha256(depth).hexdigest()
    words = {'geometry': 'tri 0 1 2', 'reference-reconstruction': 'tri 0 1 2',
             'native-surface': '{"tri":[0,1,2]}', 'reference-correspondence': '{"pixel":[0,0]}',
             'native-conditioning': '{"parent":[null,0]}', 'solid-depth-construction': '{"depthSources":[0]}'}
    samples = []
    for i, stage in enumerate(proposal['acquisition']['stages']):
        role = stage['corpus']
        fields = {}
        evidence = [mesh]
        if 'brief_tokens' in stage['inputs']:
            fields['brief_tokens'] = field([tokenizer.encode('plate', bos=True, eos=True) + [0]], True)
        if role in words:
            tokens = tokenizer.encode(words[role])
            padding = length - len(tokens) - 1
            assert padding >= 0
            fields['tokens'] = field([[tokenizer.BOS, *tokens, *([0] * padding)]], True)
            fields['targets'] = field([[*tokens, tokenizer.EOS, *([-100] * padding)]])
        if 'vertices' in stage['inputs']:
            fields.update(vertices=field([vertices]), joints=field([joints]))
            for name, rows in surface.items():
                shape = (1, length, len(rows[0]))
                target = np.zeros(shape)
                valid = np.zeros(shape)
                target[0, :len(rows)] = rows
                valid[0, :len(rows)] = 1.
                fields[name] = field(target)
                fields[name + '_valid'] = field(valid)
            fields.update(vertex_target=field([[[0, 1, 2]] + [[-100] * 3] * (length - 1)]),
                          joint_parent_target=field([[-100, 0, *([-100] * (length - 2))]]))
        if role in ('surface-codec', 'reference-correspondence', 'reference-reconstruction', 'solid-depth-construction'):
            original = depth if role == 'solid-depth-construction' else reference
            samples.append(geometry_observation(proposal, role, [original], fields,
                            approval_binding=args['approval_binding'], label_roots=[] if role == 'surface-codec' else [mesh]))
            continue
        if role == 'native-conditioning':
            fields.update(labels=field([[tokenizer.encode('join'), tokenizer.encode('part')]], True),
                          fields=field([surface['joint']]), valid=field([[1, 1]]),
                          adjacency=field([[[1, 0], [.5, .5]]]))
        if role == 'surface-flow':
            latent = rgba[:, :2].reshape(1, 2, 2, 2, 2, 2).mean(axis=(3, 5))
            noise = np.random.default_rng(i).standard_normal(latent.shape).astype('<f4')
            time = np.float32(.35)
            state, velocity = flow_training_coordinates(latent, noise, time)
            fields.update(material=field([[material]]), state=field(state), time=field([time]),
                          target_velocity=field(velocity))
            evidence.append(shot)
        samples.append(dict(stage=f'stage-{i}', evidence=evidence, fields=fields))
    return dict(job=str(uuid4()), profile='E03', proposal=proposal, samples=samples,
                authority=dict(partition='construction', learningAllowed=True, sealedTruth=False,
                               originals=[shot, measured, mesh]))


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
    assert registry['profile'] == 'E03' and registry['checkpointSha256'] == previous
    assert registry['parameterCount'] == 238 and len(registry['components']) == 8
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
    assert all(f'parameter/{name}.weight' in moved for name in (
        'depth_projection', 'reference_projection', 'pointer_query', 'skin_query', 'joint_parent',
        'surface_texture.codec.decoder.2', 'surface_texture.output', 'material_context'))
    print(f"PASS: synthetic E03, 16 updates, 8 roles, {len(moved)}/238 slots moved, "
          "four authenticated checkpoints, no package or qualification.")


if __name__ == '__main__':
    if len(sys.argv) != 2 or not __debug__:
        raise SystemExit('Pass the native library directory, without -O')
    with tempfile.TemporaryDirectory(prefix='initial-geometry-') as name:
        execute(Path(name).resolve(), Path(sys.argv[1]).resolve(strict=True))
