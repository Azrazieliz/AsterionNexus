"""Private host E03 + E07 neutral conformance. No issuance or release."""
from hashlib import sha256
from pathlib import Path
import json
import itertools
import zlib
import math
import os
import struct
import subprocess
import sys
import tempfile

import numpy as np

HERE = Path(__file__).resolve().parent
sys.path.insert(0, str(HERE))
from initial_geometry_smoke import fixture
from initial_resolver_binding_smoke import materialize, selected, writing_proposal, writing_samples
from initial_sound_genesis_smoke import stage
from geometry_genesis_template import window
from asterion.owned.bootstrap_geometry import verify_geometry_proposal
from asterion.owned.contracts import canonical


def prepare(root):
    q = fixture(with_mesh=True)
    target = materialize(root, 'E03', q['proposal'], q['authority']['originals'], q['samples'])
    spec, args, assets, originals, examples = selected()
    writing = writing_proposal(spec, assets, **args)
    pages = writing_samples(writing, originals, examples, approval_binding=args['approval_binding'])
    resolver = materialize(root, 'E07', writing, [sha256(v).hexdigest() for v in originals.values()], pages)
    return target, resolver


def page(target, request, name):
    row, = (r for r in request['samples'] if r['stage'] == name)
    data = (target / ('sample-' + row['sampleSha256'] + '.json')).read_bytes()
    assert len(data) == row['sampleBytes'] and sha256(data).hexdigest() == row['sampleSha256']
    sample = json.loads(data)
    assert sample['stage'] == name and sample['evidence'] == row['evidence']
    return sample


def confirm(target, resolver, plan_bytes, packed):
    from asterion.owned.package import native_dispatch_body
    from asterion.owned.resolver_native import normalize_catalog, request_program
    plan = json.loads(plan_bytes)
    left = json.loads((target.parent / 'request.json').read_bytes())
    right = json.loads((resolver.parent / 'request.json').read_bytes())
    source = left['proposal']['architecture']['source']
    heads = verify_geometry_proposal(left['proposal'], approval_binding=source['approvalBinding'])
    assert len(heads) == 13 and plan['profile'] == 'E03' and plan['namespace'] not in {left['job'], right['job']}
    objects = plan['records']['objects']
    profile = objects[plan['exports']['asterion.profile']['object']]['payload']
    routes = profile['operations']
    bound = profile['data']['initialOwnedAcquisition']
    prefix = 'owned/' + source['geometryProfile']['id'] + '/'
    assert bound['primaryOperations'] == sorted(heads) and not bound['qualityAccepted']
    assert bound['requestResolver']['job'] == right['job']
    assert bound['requestResolver']['modelRevision'] != bound['modelRevision']
    assert set(routes) == set(heads) | {prefix + 'construction-tokens', prefix + 'glb', 'produce/geometry',
        'asterion.request.decode', 'asterion.request.resolve', 'asterion.acquire.parameters'}
    assert set(plan['exports']) >= set(heads) | {'produce/geometry'}
    catalog, = (i for i, row in objects.items() if row['type'] == 'owned:request-catalog')
    stored = objects[catalog]['payload']
    assert normalize_catalog(stored, plan['namespace'], plan['records']) == stored
    assert (HERE.parent / 'src/bootstrap_geometry.json').read_bytes() == canonical(window()) + b'\n'
    chunks, pos = {}, 0
    for span in plan['chunks']:
        assert span['kind'] == 6 and span['offset'] == pos
        raw = packed[pos:pos + span['length']]
        assert len(raw) == span['length'] and sha256(raw).hexdigest() == span['expectedSha256']
        domain = b'chunk/v1/' + (6).to_bytes(2, 'little')
        digest = sha256(b'ASTERION\0SHA256\0' + len(domain).to_bytes(8, 'little') + domain +
                        len(raw).to_bytes(8, 'little') + raw).hexdigest()
        assert digest == span['expectedDigest']
        chunks[digest] = raw
        pos += len(raw)
    assert pos == len(packed) and set(plan['ownedRoots']) == set(chunks)
    known = {source['ownedAssets']['initialGeometry']['mesh'].encode()}
    observed = {stage['entry']: page(target, left, f'stage-{i}')
                for i, stage in enumerate(left['proposal']['acquisition']['stages'])}
    assert len(observed) == len(left['samples']) == 8
    inspect_surface_flow(observed)
    for row in observed.values():
        for obs in row.get('geometryOriginals', []):
            known.add(obs.encode() if type(obs) is str else bytes.fromhex(obs['bytes']))
    assert known == {chunks[k] for k in plan['evidenceRoots']}
    assert set(left['authority']['originals']) == {sha256(raw).hexdigest() for raw in known}

    def check(actual, expected, body, root):
        assert dict(actual, parameters=expected['parameters']) == expected
        assert set(actual['parameters']) == set(expected['parameters'])
        for wire, desc in actual['parameters'].items():
            reference = expected['parameters'][wire]
            assert reference['shape'] == desc['shape'] and desc['owned_name'] == reference['owned_name']
            assert body['parameterAcquisition'][desc['owned_name']]['updates'] > 0
            raw = b''.join(chunks[c['chunk']] for c in desc['chunks'])
            assert sha256(raw).hexdigest() == desc['sha256'] and len(raw) == desc['bytes']
            for c in desc['chunks']:
                raw = chunks[c['chunk']]
                assert raw == (root / ('acquisition-span-' + sha256(raw).hexdigest())).read_bytes()

    for name, mid in routes.items():
        body = plan['records']['mechanisms'][mid]['payload']
        program = objects[body['program']]['payload']
        if name in heads:
            assert body['nativeModelRevision'] == bound['modelRevision']
            kernel = {'context': 'sequence.encode', 'texture-flow': 'tensor.flow'}.get(name[len(prefix):], 'tensor.program')
            nested = {'sequence.encode': 'encoder', 'tensor.flow': 'field'}.get(kernel)
            check(program[nested] if nested else program, heads[name], body, target)
        elif name == 'asterion.request.decode':
            assert body['nativeModelRevision'] == bound['requestResolver']['modelRevision']
            kernel = 'sequence.decode'
            for key, entry in [('encoder', 'request-encoder'), ('forward', 'request-decoder')]:
                check(program[key], right['proposal']['architecture']['programs'][entry], body, resolver)
        elif name == 'asterion.request.resolve':
            kernel = 'native.program'
            assert request_program(plan['namespace'], catalog, routes['asterion.request.decode']) == program
        elif name == 'asterion.acquire.parameters':
            kernel = 'tensor.acquire'
            assert len(program['graphs']) == 15 and body['acquisitionGrantRequired']
        elif name == 'produce/geometry':
            kernel = 'native.program'
            assert body['mode'] == 'creative' and plan['exports'][name]['object'] == mid
        else:
            kernel = {prefix + 'construction-tokens': 'sequence.encode', prefix + 'glb': 'media.encode'}[name]
        wasm = native_dispatch_body(body['program'], max_input_bytes=4 << 20, kernel=kernel)
        assert sha256(wasm).hexdigest() == body['bodySha256'] and chunks[body['body']['chunk']] == wasm
    competencies = set()
    for item in profile['content']['executable.mechanisms']:
        study = objects[item]['payload']
        role, = study['competencies']
        competencies.add(role)
        assert study['mechanism'] and set(study['mechanism']) <= {routes[n] for n in heads}
        seen = set()
        for demo in study['demonstrations']:
            artifact = objects[demo['object']]['payload']
            resource = objects[artifact['resource']]['payload']
            raw = chunks[resource['chunks'][0]['chunk']]
            assert raw in known and sha256(raw).hexdigest() == artifact['sha256'] == resource['sha256']
            seen.add(artifact['sha256'])
        assert set(study['evidence']) == seen and seen
    assert competencies == {'topology', 'reconstruction', 'rigging', 'correction', 'materials'}
    print('PASS 13 E03 graphs, exact acquired values, E07 resolver, dispatch and original observation closure')
    return plan


def decode_png(png, *, tagged):
    """Unpack exactly one RGBA8 image from this synthetic window."""
    assert png[:8] == b'\x89PNG\r\n\x1a\n'
    pos = 8
    kinds = (b'IHDR', b'sRGB', b'IDAT', b'IEND') if tagged else (b'IHDR', b'IDAT', b'IEND')
    for kind in kinds:
        assert len(png) - pos >= 12
        size, tag = struct.unpack_from('>I4s', png, pos)
        assert tag == kind and size <= len(png) - pos - 12
        body = png[pos+8:pos+8+size]
        assert zlib.crc32(kind + body) == struct.unpack_from('>I', png, pos+8+size)[0]
        if kind == b'IHDR':
            assert body == struct.pack('>IIBBBBB', 4, 4, 8, 6, 0, 0, 0)
        elif kind == b'sRGB':
            assert body == b'\0'
        elif kind == b'IDAT':
            decoder = zlib.decompressobj()
            data = decoder.decompress(body, 69)
            assert len(data) == 68 and not any(data[::17])
            assert decoder.eof and not decoder.unused_data and not decoder.unconsumed_tail
        else:
            assert not body
        pos += size + 12
    assert pos == len(png)
    return np.frombuffer(data, 'u1').reshape(4, 17)[:, 1:].reshape(4, 4, 4)


def inspect_texture(png, texture):
    """Check the complete, straight RGBA8 sRGB image used by the E03 producer."""
    assert texture['shape'] == [4, 4, 4] and len(texture['values']) == 64
    assert decode_png(png, tagged=True).flatten().tolist() == texture['values']


def inspect_surface_flow(observed):
    """Recover the detached source endpoint without using the training helper."""
    codec, flow = observed['surface-codec'], observed['surface-flow']
    original, = codec['geometryOriginals']
    raw = bytes.fromhex(original['bytes'])
    assert codec['evidence'] == [sha256(raw).hexdigest()] == flow['evidence'][1:]
    pixels = decode_png(raw, tagged=False)[:, :, :2] / 127.5 - 1.
    blocks = np.empty((1, 2, 2, 2))
    for y, x in np.ndindex(2, 2):
        blocks[0, :, y, x] = pixels[2*y:2*y+2, 2*x:2*x+2].mean(axis=(0, 1))
    def read(name, shape):
        port = flow['fields'][name]
        assert port['shape'] == list(shape) and port['dtype'] == 'f32le'
        return np.asarray(port['values']).reshape(shape)
    time, = read('time', [1])
    assert time == np.float32(.35)
    endpoint = read('state', blocks.shape) + (1. - time) * read('target_velocity', blocks.shape)
    np.testing.assert_allclose(endpoint, blocks, rtol=0., atol=5e-7)


def reopen(raw, asset):
    """Compare separately decoded geometry, indices, skinned palette and texture."""
    assert raw[:4] == b'glTF' and struct.unpack_from('<II', raw, 4) == (2, len(raw))
    size, tag = struct.unpack_from('<I4s', raw, 12)
    assert tag == b'JSON'
    doc = json.loads(raw[20:20 + size])
    n, tag = struct.unpack_from('<I4s', raw, 20 + size)
    binary = raw[28 + size:]
    assert tag == b'BIN\0' and n == len(binary)
    assert doc['asset']['version'] == '2.0' and doc['buffers'] == [{'byteLength': n}]

    def view(i):
        desc = doc['bufferViews'][i]
        offset = desc.get('byteOffset', 0)
        assert desc['buffer'] == 0 and 0 <= offset <= n and desc['byteLength'] > 0
        data = binary[offset:offset + desc['byteLength']]
        assert len(data) == desc['byteLength']
        return data

    def accessor(i):
        a = doc['accessors'][i]
        dtype = {5121: 'u1', 5123: '<u2', 5125: '<u4', 5126: '<f4'}[a['componentType']]
        width = {'VEC2': 2, 'VEC3': 3, 'VEC4': 4, 'SCALAR': 1, 'MAT4': 16}[a['type']]
        return np.frombuffer(view(a['bufferView']), dtype=dtype,
                             count=a['count'] * width, offset=a.get('byteOffset', 0)).reshape(a['count'], width)

    prim, = doc['meshes'][0]['primitives']
    attrs = prim['attributes']
    for key, name in [('POSITION', 'vertices'), ('NORMAL', 'normals'), ('TEXCOORD_0', 'uv')]:
        np.testing.assert_array_equal(accessor(attrs[key]), np.asarray(asset[name], dtype='<f4'))
    np.testing.assert_array_equal(accessor(prim['indices']).reshape(-1, 3), asset['faces'])
    # The palette, not the mere presence of two buffers, determines which
    # transforms will actually move each point. Reconstruct the active scene.
    roots = doc['scenes'][doc['scene']]['nodes']
    mesh_index, = (i for i, node in enumerate(doc['nodes']) if node.get('mesh') == 0)
    assert mesh_index in roots and prim['mode'] == 4
    skin = doc['skins'][doc['nodes'][mesh_index]['skin']]
    palette = skin['joints']
    assert len(set(palette)) == len(palette) == len(asset['joints']) == 2
    assert set(roots) == {mesh_index, palette[0]}
    joints, weights = accessor(attrs['JOINTS_0']), accessor(attrs['WEIGHTS_0'])
    assert not joints[:, 2:].any() and not weights[:, 2:].any()
    np.testing.assert_array_equal(joints[:, :2], asset['joint_indices'])
    np.testing.assert_array_equal(weights[:, :2], np.asarray(asset['weights'], dtype='<f4'))
    np.testing.assert_allclose(weights.sum(axis=1), 1., atol=1e-6, rtol=0.)
    inverse = accessor(skin['inverseBindMatrices'])
    np.testing.assert_array_equal(inverse.reshape(-1, 4, 4), np.asarray(asset['inverse_bind_matrices'], dtype='<f4'))
    translations = []
    for i, (node_index, joint) in enumerate(zip(palette, asset['joints'], strict=True)):
        node = doc['nodes'][node_index]
        assert node['name'] == joint['id'] and node['translation'] == joint['translation']
        assert node['rotation'] == [0, 0, 0, 1] and node['scale'] == [1, 1, 1] and 'matrix' not in node
        assert node.get('children', []) == [palette[k] for k, j in enumerate(asset['joints']) if j['parent'] == i]
        parent = joint['parent']
        assert (parent is None) if i == 0 else (0 <= parent < i)
        position = np.asarray(node['translation']) + (translations[parent] if i else 0)
        translations.append(position)
        rest = np.eye(4)
        rest[:3, 3] = position
        np.testing.assert_allclose(rest @ inverse[i].reshape(4, 4).T, np.eye(4), atol=1e-6, rtol=0.)
    pbr = doc['materials'][prim['material']]['pbrMetallicRoughness']
    assert pbr['baseColorFactor'] == asset['material']['base_color']
    assert pbr['metallicFactor'] == asset['material']['metallic']
    assert pbr['roughnessFactor'] == asset['material']['roughness']
    assert doc['materials'][prim['material']]['doubleSided'] is asset['material']['doubleSided']
    image = doc['images'][doc['textures'][pbr['baseColorTexture']['index']]['source']]
    assert image['mimeType'] == 'image/png'
    inspect_texture(view(image['bufferView']), asset['material']['texture_rgba'])


def inspect_projections(state):
    """Do not accept a matching GLB and editable state detached from the heads."""
    geometry, asset = state['geometry'], state['asset']
    for role, field, width in [('coordinates', 'vertices', 3), ('normals', 'normals', 3),
                               ('uv', 'uv', 2), ('skin_weights', 'weights', 2)]:
        rows = np.asarray(geometry[role]['values'][:3*width]).reshape(3, width)
        np.testing.assert_array_equal(rows, asset[field])
    pivots = np.asarray(geometry['joint']['values'][:32]).reshape(2, 16)[:, :3]
    np.testing.assert_array_equal(-pivots, np.asarray(asset['inverse_bind_matrices'])[:, 3, :3])
    material = asset['material']
    coefficients = np.clip(geometry['material']['values'][:6], 0., 1.)
    np.testing.assert_array_equal(coefficients, [*material['base_color'], material['metallic'], material['roughness']])
    decoded = state['decoded']
    assert decoded['shape'] == [1, 4, 4, 4]
    hwc = np.asarray(decoded['values']).reshape(4, 4, 4).transpose(1, 2, 0)
    expected = np.rint((hwc.clip(-1., 1.) + 1.) * 127.5).astype('u1')
    np.testing.assert_array_equal(expected.flatten(), material['texture_rgba']['values'])


def exercise(handle, request, spans, plan, limits, revision):
    from asterion.store import Fault
    prefix = 'owned/' + request['proposal']['architecture']['source']['geometryProfile']['id'] + '/'
    visited = set()

    def invoke(name, **args):
        operation = name if name == 'produce/geometry' else prefix + name
        reply = handle.request(dict(method='nativeInvoke', operation=operation, inputs=args,
                                    budget=limits, revision=revision, seed=[0] * 32))
        assert not reply['acquisitionGranted'] and reply['receipt']['calls']
        assert reply['mechanism'] == plan['exports'][operation]['object'] and reply['revision'] == revision
        result = reply['result']
        if name == 'produce/geometry':
            return result
        visited.add(name)
        outputs = result if name == 'context' else result['outputs']
        for field in outputs.values():
            if isinstance(field, dict) and 'values' in field:
                assert len(field['values']) == math.prod(field['shape']) and all(map(math.isfinite, field['values']))
        return outputs

    args = dict(instruction='plate', construction='tri 0 1 2', seed='seed', revision=revision)
    first = invoke('produce/geometry', **args)
    assert first['state'] == 'unaccepted-candidate'
    assert invoke('produce/geometry', **args) == first
    changed = invoke('produce/geometry', **dict(args, instruction='frame'))
    assert changed['artifacts'][0]['sha256'] != first['artifacts'][0]['sha256']
    state, = (obj['payload'] for obj in first['objects'] if obj['id'] == first['construction'])
    assert state['source_revision'] == revision and state['empiricalAcceptance'] == 'pending'
    asset = state['asset']
    data, = first['artifacts']
    raw = bytes(data['bytes']['nativeBytes'])
    assert data['mime'] == 'model/gltf-binary' and sha256(raw).hexdigest() == data['sha256']
    reopen(raw, asset)
    inspect_projections(state)
    # Exhaustively solve this tiny independent pointer assignment, checking
    # the exported triangle was actually selected by the learned scores.
    scores = state['geometry']['vertex_pointer']['values'][:9]
    def support(face):
        return sum(scores[corner * 3 + vertex] for corner, vertex in enumerate(face))
    assert support(asset['faces'][0]) == max(map(support, itertools.permutations(range(3))))
    for invalid in [dict(args, instruction=''), dict(args, construction=''), dict(args, instruction='too long for this resource')]:
        try:
            invoke('produce/geometry', **invalid)
        except Fault as error:
            assert 'E_PREDICATE' in str(error) or 'E_BUDGET' in str(error), error
        else:
            raise AssertionError('Missing or overlong E03 controls were accepted')

    def values(array):
        x = np.asarray(array)
        return dict(shape=list(x.shape), values=x.flatten().tolist())

    def tensor(item):
        return np.asarray(item['values']).reshape(item['shape'])

    def project(component):
        stages = request['proposal']['acquisition']['stages']
        i, = (i for i, stage in enumerate(stages) if stage['entry'] == component)
        return page(spans, request, f'stage-{i}')['fields']

    context = invoke('context', text='plate')
    typed = project('native-conditioning')
    nodes = invoke('native-construction', **{k: typed[k] for k in ('fields', 'labels', 'adjacency', 'valid')})
    native = np.concatenate((tensor(context['context']), tensor(nodes['context'])), axis=1)
    mask = np.concatenate((tensor(context['mask']), tensor(nodes['mask'])), axis=-1)
    tokens = typed['tokens']
    mesh = dict(vertices=values([asset['vertices']]),
                joints=values([-np.asarray(asset['inverse_bind_matrices'])[:, 3, :3]]))

    def args(n, m):
        return dict(tokens=tokens, native=values(n), native_mask=values(m))
    assert invoke('rig-construction', **args(native, mask))['logits']['shape'] == [1, 24, 264]
    assert invoke('geometry', **args(native, mask), **mesh)['coordinates']['shape'] == [1, 24, 3]
    for stem, channels in [('reference', 4), ('depth', 6)]:
        view = invoke(stem + '-fields', media=values(np.arange(16*channels).reshape(1, channels, 4, 4) / 64))
        native = np.concatenate((native, tensor(view['context']), np.zeros((1, 4, 4))), axis=1)
        mask = np.concatenate((mask, np.ones((1, 1, 1, 4)), np.zeros((1, 1, 1, 4))), axis=-1)
        if stem == 'reference':
            assert invoke('reference-reconstruction', **args(native, mask), **mesh)['vertex_pointer']['shape'] == [1, 24, 3, 3]
            assert invoke('reference-correspondence', **args(native, mask))['logits']['shape'] == [1, 24, 264]
    assert invoke('surface', **args(native, mask))['logits']['shape'] == [1, 24, 264]
    material = invoke('texture-material', native=values(native[:, :10]), material=values(tensor(state['geometry']['material'])[:, :1]))
    encoded = invoke('texture-encode', media=state['decoded'])['latent']
    flow = invoke('texture-flow', native=material['context'], state=encoded,
                  time=values([0]), native_mask=values(mask[:, :, :, :11]))
    assert flow['state']['shape'] == state['latent']['shape']
    assert invoke('texture-decode', latent=state['latent'])['media'] == state['decoded']
    assert len(visited) == 13
    print('PASS 13 E03 calls, reopened rigged textured GLB, deterministic replay, input sensitivity, invalid controls')


if __name__ == '__main__':
    from asterion.native_host import NativeLibrary
    options = set(sys.argv[3:])
    if len(sys.argv) < 3 or options - {'--verify', '--compact'} or len(options) != len(sys.argv[3:]) or not __debug__:
        raise SystemExit('Pass the compiled shared library and host org.json jar [--verify] [--compact]; assertions required')
    binary, jar = (Path(arg).resolve(strict=True) for arg in sys.argv[1:3])
    if binary.name != 'libasterion_store.so':
        raise SystemExit('Use the same Linux libasterion_store.so for JNI and native readback')
    action = '--synthetic-verify' if '--verify' in options else '--synthetic-lower'
    src = HERE.parent / 'android/src/org/asterion/runtime'
    with tempfile.TemporaryDirectory(prefix='private-geometry-') as directory:
        root = Path(directory).resolve()
        target, resolver = prepare(root)
        output = root / 'output'
        output.mkdir()
        subprocess.run(['java', '-m', 'jdk.compiler/com.sun.tools.javac.Main', '-source', '8', '-target', '8',
                        '-cp', str(jar), '-d', str(root), str(src / 'InitialAcquisition.java'),
                        str(src / 'InitialResolverBinding.java'), str(HERE / 'InitialResolverBindingSmoke.java')], check=True)
        subprocess.run(['java', '-Xmx220m', '-Djava.library.path=' + str(binary.parent), '-cp',
                        os.pathsep.join([str(root), str(jar)]), 'InitialResolverBindingSmoke', action,
                        str(target), str(resolver), str(output), 'E03'], check=True)
        stage(NativeLibrary(binary), target, resolver, output, confirm=confirm, exercise=exercise, heads=13,
              compact='--compact' in options)
