"""Fresh E04 + E07 private JNI regression, using no owner content or durable keys.

python3 native/qa/initial_animation_genesis_smoke.py <libasterion_store.so> <org.json.jar> [--verify] [--compact]
The tiny moving mark and detached flow observations are synthetic probes only.
This never publishes, assesses quality or claims a physical K06 witness.
"""
from hashlib import sha256
from fractions import Fraction
import json
import math
import os
from pathlib import Path
import struct
import subprocess
import sys
from tempfile import TemporaryDirectory
import zlib

import numpy as np

HERE = Path(__file__).resolve().parent
sys.path.insert(0, str(HERE))
from initial_animation_smoke import field, fixture, selected, animation_proposal, flow_training_coordinates
from initial_resolver_binding_smoke import materialize, selected as writing, writing_proposal, writing_samples
from initial_sound_genesis_smoke import stage
from asterion.owned.bootstrap_animation import verify_animation_proposal
from asterion.owned.contracts import canonical
from asterion.owned.tokenization import ByteTokenizer

PNG = b'\x89PNG\r\n\x1a\n'


def apng(frames, frequency):
    def chunk(name, data):
        return struct.pack('>I', len(data)) + name + data + struct.pack('>I', zlib.crc32(name + data))

    t, h, w, c = frames.shape
    assert c == 4 and len(frequency) == t
    raw = PNG + chunk(b'IHDR', struct.pack('>IIBBBBB', w, h, 8, 6, 0, 0, 0))
    raw += chunk(b'acTL', struct.pack('>II', t, 1))
    seq = 0
    for i, rgba in enumerate(frames):
        raw += chunk(b'fcTL', struct.pack('>IIIIIHHBB', seq, w, h, 0, 0, 1, frequency[i], 0, 0))
        seq += 1
        data = zlib.compress(b''.join(b'\0' + row.tobytes() for row in rgba))
        raw += chunk(b'IDAT' if not i else b'fdAT', data if not i else struct.pack('>I', seq) + data)
        seq += int(i != 0)
    return raw + chunk(b'IEND', b'')


def inspect_apng(raw, frames, frequency):
    """Independently unpack every exact clock, byte, sequence number and CRC."""
    t, h, w, c = frames.shape
    assert c == 4 and raw.startswith(PNG) and t == len(frequency)
    pos = 8
    seq = i = 0
    tags = []
    while pos < len(raw):
        assert len(raw) - pos >= 12
        n = int.from_bytes(raw[pos:pos+4], 'big')
        assert n <= len(raw) - pos - 12
        tag, body = raw[pos+4:pos+8], raw[pos+8:pos+8+n]
        pos += 12 + n
        assert zlib.crc32(tag + body) == int.from_bytes(raw[pos-4:pos], 'big')
        tags.append(tag)
        if tag == b'IHDR':
            assert tags == [b'IHDR']
            assert struct.unpack('>IIBBBBB', body) == (w, h, 8, 6, 0, 0, 0)
        elif tag == b'sRGB':
            assert tags == [b'IHDR', b'sRGB'] and body == b'\x00'
        elif tag == b'acTL':
            assert tags[:-1] in ([b'IHDR'], [b'IHDR', b'sRGB'])
            assert struct.unpack('>II', body) == (t, 1)
        elif tag == b'fcTL':
            assert i < t and tags[-2] == (b'acTL' if not i else b'IDAT' if i == 1 else b'fdAT')
            assert struct.unpack('>IIIIIHHBB', body) == (seq, w, h, 0, 0, 1, frequency[i], 0, 0)
            seq += 1
        elif tag in (b'IDAT', b'fdAT'):
            assert tags[-2] == b'fcTL' and (tag == b'IDAT') == (i == 0)
            if i:
                assert int.from_bytes(body[:4], 'big') == seq
                seq += 1
                body = body[4:]
            expected = b''.join(b'\0' + row.tobytes() for row in frames[i])
            decoder = zlib.decompressobj()
            assert decoder.decompress(body, len(expected) + 1) == expected
            assert decoder.eof and not decoder.unused_data and not decoder.unconsumed_tail
            i += 1
        else:
            assert tag == b'IEND' and not body and i == t and pos == len(raw)
    assert pos == len(raw) and tags[0] == b'IHDR' and tags[-1] == b'IEND'
    assert i == t == tags.count(b'fcTL') and tags.count(b'acTL') == 1


def digital():
    spec, profile, assets, args = selected()
    request = fixture(raw_clip=True)
    rows = request['samples']
    stages = request['proposal']['acquisition']['stages']
    examples = {s['entry']: row['fields'] for s, row in zip(stages, rows, strict=True)}
    media = examples['temporal-codec']['media']
    rgba = np.asarray(media['values']).reshape(media['shape'])[0].transpose(1, 2, 3, 0)
    rgba = np.rint((rgba + 1.) * 127.5).astype('u1')
    rates = [60, 30, 60, 24]
    clip = apng(rgba, rates)
    inspect_apng(clip, rgba, rates)
    samples = (rgba.transpose(3, 0, 1, 2)[None] / 127.5 - 1.).astype('<f4')
    examples['temporal-codec']['media'] = field(samples)
    for name in ('native-conditioning', 'artwork-correspondence', 'edit-localization'):
        examples[name]['media' if name == 'artwork-correspondence' else 'image'] = field(samples[:, :, 0])
    # Detached numerical coordinates only; never used as production latents.
    latent = samples[:, :2].reshape(1, 2, 2, 2, 2, 2, 2, 2).mean(axis=(3, 5, 7))
    for seed, name in enumerate(('temporal-flow', 'native-conditioning'), 1):
        noise = np.random.default_rng(seed).standard_normal(latent.shape).astype('<f4')
        state, target = flow_training_coordinates(latent, noise, np.float32(.35))
        examples[name].update(state=field(state), target_velocity=field(target))
    plans = {k: ByteTokenizer().decode(examples[k]['tokens']['values'])
             for k in ('spatial-motion', 'spatial-construction', 'artwork-correspondence')}
    digest = sha256(clip).hexdigest()
    notes = canonical(dict(schema='asterion.digital-animation-study/1', clipSha256=digest, instruction='move',
        durations=[dict(numerator=1, denominator=x) for x in rates], plays=1, plans=plans,
        construction={k: examples['native-conditioning'][k] for k in ('fields', 'labels', 'adjacency', 'valid')},
        correction={k: examples['edit-localization'][k] for k in ('editable', 'editable_valid')}))
    originals = [digest, sha256(notes).hexdigest()]
    for s, row in zip(stages, rows, strict=True):
        row['evidence'] = [digest] if s['entry'] == 'temporal-codec' else originals
    assets['initialAnimation'] = dict(studies=[dict(apng=clip.hex(), annotations=notes.decode())],
        declaredBoundaries=['Neutral digital clip regression; no owner data, motion qualification or quality claim.'])
    proposal = animation_proposal(spec, profile, assets, **args)
    verify_animation_proposal(proposal, approval_binding=args['approval_binding'])
    return proposal, originals, rows


def prepare(root):
    target = materialize(root, 'E04', *digital())
    spec, args, assets, originals, examples = writing()
    proposal = writing_proposal(spec, assets, **args)
    pages = writing_samples(proposal, originals, examples, approval_binding=args['approval_binding'])
    resolver = materialize(root, 'E07', proposal, [sha256(v).hexdigest() for v in originals.values()], pages)
    return target, resolver


def read_study(request, spans):
    """Audit the seven synthetic pages independently of JNI's journal checks."""
    source = request['proposal']['architecture']['source']
    study, = source['ownedAssets']['initialAnimation']['studies']
    clip = bytes.fromhex(study['apng'])
    notes = json.loads(study['annotations'])
    originals = [sha256(clip).hexdigest(), sha256(study['annotations'].encode()).hexdigest()]
    assert notes['clipSha256'] == originals[0] and request['authority']['originals'] == originals
    rates = [60, 30, 60, 24]
    assert notes['plays'] == 1 and notes['durations'] == [dict(numerator=1, denominator=d) for d in rates]
    stages = request['proposal']['acquisition']['stages']
    assert len(stages) == len(request['samples']) == 7
    pages = {}
    for i, stage in enumerate(stages):
        role = stage['entry']
        assert stage['corpus'] == role and role not in pages
        row, = (s for s in request['samples'] if s['stage'] == f'stage-{i}')
        data = (spans / ('sample-' + row['sampleSha256'] + '.json')).read_bytes()
        assert len(data) == row['sampleBytes'] and sha256(data).hexdigest() == row['sampleSha256']
        sample = json.loads(data)
        expected = originals[:1] if role == 'temporal-codec' else originals
        assert sample['stage'] == row['stage'] and sample['evidence'] == row['evidence'] == expected
        pages[role] = sample['fields']

    def array(port, shape):
        assert port['shape'] == shape and port['dtype'] == 'f32le'
        return np.asarray(port['values']).reshape(shape)

    samples = array(pages['temporal-codec']['media'], [1, 4, 4, 4, 4])
    rgba = np.rint((samples[0].transpose(1, 2, 3, 0) + 1.) * 127.5).astype('u1')
    inspect_apng(clip, rgba, rates)
    np.testing.assert_array_equal(samples[0], (rgba.transpose(3, 0, 1, 2) / 127.5 - 1.).astype('<f4'))
    assert not all(np.array_equal(rgba[0], frame) for frame in rgba[1:])
    for role, name in [('native-conditioning', 'image'), ('artwork-correspondence', 'media'),
                       ('edit-localization', 'image')]:
        np.testing.assert_array_equal(array(pages[role][name], [1, 4, 4, 4]), samples[:, :, 0])
    for role, group in [('native-conditioning', 'construction'), ('spatial-motion', 'construction'),
                        ('edit-localization', 'correction')]:
        assert all(pages[role][name] == item for name, item in notes[group].items())

    # This fixture uses the unmerged, eight-reserved-code byte alphabet.
    # Check every teacher-forcing position without reusing the tokenizer.
    brief = [1, *(8 + b for b in notes['instruction'].encode()), 2]
    brief += [0] * (8 - len(brief))
    for role, fields in pages.items():
        if role != 'temporal-codec':
            assert fields['brief_tokens'] == dict(shape=[1, 8], dtype='int32', values=brief)
    for role in ('spatial-motion', 'spatial-construction', 'artwork-correspondence'):
        ids = [8 + b for b in notes['plans'][role].encode()]
        pad = 24 - len(ids) - 1
        assert pad >= 0
        assert pages[role]['tokens'] == dict(shape=[1, 24], dtype='int32', values=[1, *ids] + [0]*pad)
        assert pages[role]['targets'] == dict(shape=[1, 24], dtype='f32le', values=[*ids, 2] + [-100]*pad)

    # Invert both detached numerical probes. The clean endpoint is the
    # measured 2x2x2 block mean, not a learned codec or quality witness.
    blocks = np.empty((1, 2, 2, 2, 2))
    for t, y, x in np.ndindex(2, 2, 2):
        blocks[:, :, t, y, x] = samples[:, :2, 2*t:2*t+2, 2*y:2*y+2, 2*x:2*x+2].mean(axis=(2, 3, 4))
    for role in ('temporal-flow', 'native-conditioning'):
        values = pages[role]
        time, = array(values['time'], [1])
        assert time == np.float32(.35)
        recovered = array(values['state'], list(blocks.shape)) + (1. - time) * array(
            values['target_velocity'], list(blocks.shape))
        np.testing.assert_allclose(recovered, blocks, rtol=0., atol=5e-7)
    return pages


def confirm(target, resolver, plan_bytes, packed):
    from asterion.owned.package import native_dispatch_body
    from asterion.owned.resolver_native import normalize_catalog, request_program
    plan = json.loads(plan_bytes)
    left, right = (json.loads((job.parent / 'request.json').read_bytes()) for job in (target, resolver))
    source = left['proposal']['architecture']['source']
    heads = verify_animation_proposal(left['proposal'], approval_binding=source['approvalBinding'])
    assert plan['profile'] == 'E04' and plan['namespace'] not in {left['job'], right['job']}
    blocks = {}
    pos = 0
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
    study, = source['ownedAssets']['initialAnimation']['studies']
    original = [bytes.fromhex(study['apng']), study['annotations'].encode()]
    assert {blocks[k] for k in plan['evidenceRoots']} == set(original)
    read_study(left, target)
    records = plan['records']
    objects = records['objects']
    profile = objects[plan['exports']['asterion.profile']['object']]['payload']
    routes = profile['operations']
    bound = profile['data']['initialOwnedAcquisition']
    prefix = 'owned/' + source['animationProfile']['id'] + '/'
    assert bound['primaryOperations'] == sorted(heads) and bound['qualityAccepted'] is False
    assert len(heads) == 11 and 'produce/document' not in routes
    assert bound['requestResolver']['job'] == right['job'] and 'asterion.request.decode' not in plan['exports']
    assert bound['requestResolver']['modelRevision'] != bound['modelRevision']
    catalog, = (i for i, row in objects.items() if row['type'] == 'owned:request-catalog')
    stored = objects[catalog]['payload']
    assert normalize_catalog(stored, plan['namespace'], records) == stored
    decoder = routes['asterion.request.decode']
    assert set(routes) == set(heads) | {prefix + 'export', 'produce/animation', 'asterion.request.decode',
                                         'asterion.request.resolve', 'asterion.acquire.parameters'}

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

    for name, mid in routes.items():
        body = records['mechanisms'][mid]['payload']
        program = objects[body['program']]['payload']
        if name in heads:
            assert body['nativeModelRevision'] == bound['modelRevision']
            suffix = name[len(prefix):]
            kernel = {'context': 'sequence.encode', 'flow': 'tensor.flow',
                      'flow-source': 'tensor.flow'}.get(suffix, 'tensor.program')
            nested = {'sequence.encode': 'encoder', 'tensor.flow': 'field'}.get(kernel)
            check_graph(program[nested] if nested else program, heads[name], body, target)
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
            assert len(program['graphs']) == 13 and body['acquisitionGrantRequired']
        elif name == 'produce/animation':
            kernel = 'native.program'
            assert body['mode'] == 'creative' and plan['exports'][name]['object'] == mid
        else:
            assert name == prefix + 'export' and program['format'] == 'apng'
            kernel = 'media.encode'
        wasm = native_dispatch_body(body['program'], max_input_bytes=4 << 20, kernel=kernel)
        assert sha256(wasm).hexdigest() == body['bodySha256'] and blocks[body['body']['chunk']] == wasm
    covered = []
    for item in profile['content']['executable.mechanisms']:
        entry = objects[item]['payload']
        covered.extend(entry['mechanism'])
        assert entry['evidence'] == [sha256(raw).hexdigest() for raw in original]
        for demo, raw in zip(entry['demonstrations'], original, strict=True):
            artifact = objects[demo['object']]['payload']
            resource = objects[artifact['resource']]['payload']
            assert artifact['sha256'] == resource['sha256'] == sha256(raw).hexdigest()
            assert artifact['bytes'] == resource['size'] == len(raw)
            assert blocks[resource['chunks'][0]['chunk']] == raw
    assert sorted(covered) == sorted(routes[name] for name in heads)
    print('PASS 11 E04 graphs, 2 E07 resolver graphs, dispatch and exact APNG + original annotations')
    return plan


def exercise(handle, request, spans, plan, limits, revision):
    from asterion.store import Fault
    prefix = 'owned/' + request['proposal']['architecture']['source']['animationProfile']['id'] + '/'
    visited = set()

    def invoke(name, **args):
        operation = name if name == 'produce/animation' else prefix + name
        reply = handle.request(dict(method='nativeInvoke', operation=operation, inputs=args,
                                    budget=limits, revision=revision, seed=[0] * 32))
        assert not reply['acquisitionGranted'] and reply['receipt']['calls']
        assert reply['mechanism'] == plan['exports'][operation]['object'] and reply['revision'] == revision
        result = reply['result']
        if name == 'produce/animation':
            return result
        visited.add(name)
        outputs = result if name == 'context' else result['outputs']
        for field in outputs.values():
            if isinstance(field, dict) and 'values' in field:
                assert len(field['values']) == math.prod(field['shape']) and all(map(math.isfinite, field['values']))
        return outputs

    def join(left, right, shape):
        return dict(shape=shape, values=left['values'] + right['values'])

    context = invoke('context', text='turn')
    pages = read_study(request, spans)
    journal = pages['native-conditioning']
    typed = invoke('native-construction', **{k: journal[k] for k in ('fields', 'labels', 'adjacency', 'valid')})
    native = join(context['context'], typed['context'], [1, 10, 4])
    mask = join(context['mask'], typed['mask'], [1, 1, 1, 10])
    source = invoke('source-encode', media=journal['image'])['latent']
    args = dict(native=native, native_mask=mask, time=dict(shape=[1], values=[0]), state=journal['state'])
    latent = invoke('flow', **args)['state']
    conditioned = invoke('flow-source', source=source, **args)['state']
    assert latent['shape'] == conditioned['shape'] == [1, 2, 2, 2, 2] and latent['values'] != conditioned['values']
    assert invoke('decode', latent=conditioned)['media']['shape'] == [1, 4, 4, 4, 4]
    edit = invoke('edit-localization', image=journal['image'], native=native, native_mask=mask)
    np.testing.assert_allclose(edit['probability']['values'], 1. / (1. + np.exp(-np.asarray(edit['logits']['values']))),
                               rtol=2e-6, atol=1e-7)
    art = invoke('artwork-source', media=journal['image'])['context']
    for role, name in [('spatial-motion', 'spatial-motion'), ('spatial-construction', 'spatial-scene'),
                       ('artwork-correspondence', 'artwork-correspondence')]:
        ctx, pad = native, mask
        if name == 'artwork-correspondence':
            ctx, pad = join(native, art, [1, 14, 4]), join(mask, dict(values=[1]*4), [1, 1, 1, 14])
        logits = invoke(name, native=ctx, native_mask=pad, tokens=pages[role]['tokens'])['logits']
        assert logits['shape'] == [1, 24, 264] and min(logits['values']) < max(logits['values'])
    assert len(visited) == 11

    # Directed E04 continues through the same acquired heads. These are
    # shape, determinism and custody checks, never independent artistic proof.
    def window(**overrides):
        args = dict(method='nativeAnimationSequence', expected=revision, budget=limits, mode='generate',
                    instruction='turn', seed='00'*32, knowledge=[])
        return handle.request(dict(args, **overrides))

    layout = window(mode='inspect')
    assert layout['width'] == layout['height'] == layout['frames'] == 4
    movie = window(mode='movie', pngBytes=[113, 127, 191], fps=29, rate=48000)
    assert movie['audioFrames'] == (3*48000+28)//29
    head = bytes.fromhex(movie['header'])
    table = bytes.fromhex(movie['trailer'])
    assert movie['audioOffset'] == len(head) + 113 + 127 + 191
    assert movie['bytes'] == movie['audioOffset'] + 4*movie['audioFrames'] + len(table)
    assert head[4:8] == b'ftyp' and head[-12:-8] == b'mdat'
    assert table.count(b'trak') == 2 and b'sowt' in table and b'png ' in table
    def passage(i, text):
        data = text.encode('utf-8')
        return dict(bytes=len(data), text=text, sha256=sha256(data).hexdigest(), complete=True, section=i)
    document = dict(schema='nexus.e04-writing/1', profile='E07', producer='21'*32, revision='80'*32,
                    sha256='7b'*32, plan='c0'*32, section=2, count=2, duration=24, offset=0,
                    passages=[passage(1, 'A late walk.'), passage(2, 'Café on a clear morning.')])
    planning = window(writing=document, instruction='Turn toward the door.')
    assert planning['writing']['textWindows'] > 3 and planning['writing']['source'] == document['sha256']
    assert planning['writing']['sectionsUsed'] == 2 and len(planning['writing']['contextSha256']) == 64
    assert not planning['writing']['qualityAccepted']
    first_window = window()
    assert first_window == window() and not first_window['sourceConditioned']
    pixels = bytes.fromhex(first_window['orderedRgba'])
    assert len(pixels) == 4*4*4*4 and first_window['sha256'] == sha256(pixels).hexdigest()
    glimpse = window(mode='localize', image=pixels[:64].hex(), imageSha256=sha256(pixels[:64]).hexdigest())
    editable = bytes.fromhex(glimpse['probability'])
    assert len(editable) == 16 and sha256(editable).hexdigest() == glimpse['maskSha256']
    assert not glimpse['qualityAccepted'] and 'orderedRgba' not in glimpse
    pose = [0, 0, 1, 0, 0, 0, 90]
    tilt = [0, 0, 1, 0.1, 0, 8, 60]
    def camera(raw, offset, end):
        return window(mode='project', plates=raw.hex(), offset=offset, count=len(raw)//64,
                      duration=4, interpolation='ease', to=end, **{'from': pose})
    assert camera(pixels, 0, pose)['orderedRgba'] == pixels.hex()
    projected = camera(pixels, 0, tilt)
    assert projected['orderedRgba'] == (camera(pixels[:128], 0, tilt)['orderedRgba'] +
                                        camera(pixels[128:], 2, tilt)['orderedRgba'])
    assert projected['orderedRgba'][:128] == pixels[:64].hex()
    def layer(token, color, z):
        rgba = bytes(color)*16
        return dict(id=token, blend='over', ease=False, path=[[0,0,0,z,2,0,1]],
                    rgba=rgba.hex(), sha256=sha256(rgba).hexdigest())
    back = layer('20636d93-569f-4596-9de9-26779c3817a1', [0,0,255,255], -0.1)
    front = layer('49621036-6fe8-4528-a2fc-e89204d9f741', [255,0,0,255], -0.5)
    front['path'].append([3,2,0,-0.5,2,0,1])
    def stage(raw, offset, *layers):
        return window(mode='project', plates=raw.hex(), offset=offset, count=len(raw)//64,
                      duration=4, interpolation='linear', to=pose, layers=list(layers), **{'from':pose})
    staged = stage(pixels, 0, front, back)
    assert staged['projection'] == 'perspective-staged-planes/1'
    assert staged['orderedRgba'][:128] == front['rgba'] and staged['orderedRgba'][-128:] == back['rgba']
    assert staged['stageEvidence'][1]['sampled'] == 64 and staged['stageEvidence'][1]['unblocked'] < 64
    assert staged['orderedRgba'] == (stage(pixels[:128], 0, front, back)['orderedRgba'] +
                                     stage(pixels[128:], 2, front, back)['orderedRgba'])
    bend = [dict(frame=1,pose=tilt)]
    tracked = dict(front,path=[[0,-.12,0,-.5,.3,0,1],[3,.12,0,-.5,.3,0,1]])
    follow = {k:tracked[k] for k in ('id','path','ease')}
    def keyed(raw, offset, **changes):
        data = dict(mode='project', plates=raw.hex(), offset=offset, count=len(raw)//64,
                    duration=4, interpolation='ease', to=pose, cameraKeys=bend, focus=follow,
                    layers=[tracked], **{'from':pose})
        return window(**dict(data,**changes))
    frames = keyed(pixels,0)
    assert frames['cameraMotion']=='keyed-staged/1'
    assert frames['orderedRgba']==(keyed(pixels[:128],0)['orderedRgba']+
                                   keyed(pixels[128:],2)['orderedRgba'])
    # At frame zero the view through the target (x=-.12,z=-.5)
    # intersects the backdrop at x=-.24. No extra clock for tracking.
    lead = [0,0,1,-.24,0,0,90]
    ramp = b''.join(bytes((i*16,0,0,255)) for i in range(16))
    fixed = stage(ramp,0,tracked)
    first_focus = window(mode='project',plates=ramp.hex(),offset=0,count=1,
                         duration=4, interpolation='ease',to=pose,layers=[tracked],**{'from':lead})
    assert keyed(ramp,0)['orderedRgba']==first_focus['orderedRgba']!=fixed['orderedRgba']
    for change in [dict(cameraKeys=bend+bend),dict(cameraKeys=[dict(frame=3,pose=tilt)]),
                   dict(layers=[back]),dict(focus=dict(follow,path=front['path']))]:
        try:
            keyed(pixels,0,**change)
        except Fault:
            pass
        else:
            raise AssertionError('Ambiguous E04 optical path accepted')
    for invalid in [front, dict(back, sha256='00'*32), dict(back, path=[[0,0,0,-1,2,0,1]]),
                    dict(back, path=[[1,0,0,0,2,0,1]]), dict(back, blend='unknown')]:
        try:
            stage(pixels, 0, front, invalid)
        except Fault:
            pass
        else:
            raise AssertionError('Invalid E04 staging accepted')
    # A hidden rotating parent transports the child in world space even
    # though the child's detached pose is completely outside the view.
    root = dict(back,path=[[0,-.25,0,0,1,0,0],[3,-.25,0,0,1,90,0]])
    hinge = dict(parent=root['id'],socket=[1,.5],pivot=[0,.5],bindHeight=1)
    child = dict(front,path=[[0,-4,-5,0,1,0,1]],joint=hinge)
    attached = stage(pixels,0,child,root)
    motion = attached['stageEvidence'][0]['joint']
    assert motion['frames']==4 and motion['parent']==root['id'] and motion['maximumError']<1e-12
    assert motion['firstSocket']==[.25,0,0] and abs(motion['lastSocket'][1]-.5)<1e-12
    assert attached['stageEvidence'][0]['unblocked']>0
    assert attached['orderedRgba']!=pixels.hex() and attached['orderedRgba']==(
        stage(pixels[:128],0,child,root)['orderedRgba']+stage(pixels[128:],2,child,root)['orderedRgba'])
    follow_child = {k:child[k] for k in ('id','path','ease','joint')}
    follow_child['ancestors'] = [{k:root[k] for k in ('id','path','ease')}]
    follows = keyed(pixels,0,layers=[child,root],focus=follow_child)
    assert follows['stageEvidence'][0]['joint']==motion
    assert follows['orderedRgba']!=attached['orderedRgba']
    for bad in [[child],[child,dict(root,joint=dict(hinge,parent=child['id']))],
                [root,dict(child,joint=dict(hinge,bindHeight=0))],
                [root,dict(child,joint=dict(hinge,pivot=[-1,.5]))]]:
        try:
            stage(pixels,0,*bad)
        except Fault:
            pass
        else:
            raise AssertionError('Missing, cyclic or invalid articulated plate accepted')
    try:
        keyed(pixels,0,layers=[child,back],focus=follow_child)
    except Fault:
        pass
    else:
        raise AssertionError('Changed ancestor path accepted on a following camera')
    # Two independent end points on a moving rig carry a prop at frames
    # one and two only. A 90 degree turn, hidden drivers and stack order
    # must not change hold geometry; the detached pose is off the screen.
    right = dict(child,path=[[0,0,0,0,1,0,0]])
    contact = dict(schema='e04.planar-hold/1',start=1,end=2,factor=1,
        a=dict(source=root['id'],socket=[.5,.5],grip=[0,.5]),
        b=dict(source=right['id'],socket=[.5,.5],grip=[1,.5]))
    prop = dict(layer('033b01ef-4ffb-47a3-bc31-3bae356813e1',[0,255,0,255],0),
        path=[[0,4,0,0,1,0,1]],hold=contact)
    held = stage(pixels,0,prop,right,root)
    receipt = held['stageEvidence'][0]['hold']
    assert receipt['held']==2 and receipt['peakRelativeError']<1e-12
    assert abs(receipt['first'][3]-.5)<1e-12 and abs(receipt['last'][6]-.5)<1e-12
    assert held['stageEvidence'][0]['first']==1 and held['stageEvidence'][0]['last']==2
    assert held['orderedRgba'][:128]==pixels[:64].hex() and held['orderedRgba'][-128:]==pixels[-64:].hex()
    assert held['orderedRgba']==stage(pixels,0,root,right,prop)['orderedRgba']
    assert held['orderedRgba']==(stage(pixels[:128],0,prop,right,root)['orderedRgba']+
                                 stage(pixels[128:],2,prop,right,root)['orderedRgba'])
    outside = stage(pixels[:64],0,prop,right,root)['stageEvidence'][0]['hold']
    assert outside['held']==0 and outside['first'] is None and outside['last'] is None
    free = dict(right,joint=None)
    del free['joint']
    for bad in [[prop,root],[prop,root,dict(free,path=[[0,0,0,-.25,1,0,0]])],
                [prop,root,dict(free,path=[[0,-.25,0,0,1,0,0]])],
                [prop,root,dict(free,path=[[0,3,0,0,1,0,0]])],
                [prop,root,dict(right,joint=dict(hinge,parent=prop['id']))],
                [dict(prop,joint=hinge),root,right],
                [dict(prop,hold=dict(contact,end=4)),root,right],
                [dict(prop,hold=dict(contact,b=dict(contact['b'],source=prop['id']))),root,right],
                [dict(prop,hold=dict(contact,b=dict(contact['b'],grip=[0,.5]))),root,right]]:
        try:
            stage(pixels,0,*bad)
        except Fault:
            pass
        else:
            raise AssertionError('Unsatisfied or ambiguous E04 two-socket constraint accepted')
    # One metric E03 triangle and a computed camera-depth page. A closer
    # layer covers it; a farther layer and the learned background do not.
    import struct
    tri = struct.pack('<15f', -.5,.5,-1,0,0, -.5,-.5,-1,0,1, .5,.5,-1,1,0)
    tex = bytes([0,255,0,255])*16
    lens = dict(count=1, duration=4, offset=0, interpolation='linear', to=pose, **{'from':pose})
    motion = [0,0,-.5,.70,0,0,0]
    mesh = window(mode='surface', triangles=tri.hex(), firstTriangle=0, totalTriangles=1,
                  meshSha256=sha256(tri).hexdigest(), pageSha256=sha256(tri).hexdigest(),
                  texture=dict(data=tex.hex(),sha256=sha256(tex).hexdigest()),
                  placement=dict(center=[0,0,-1], diagonal=2**.5, ease=False, to=motion,
                                 **{'from':motion}), **lens)['surface']
    scene = dict(mode='project', plates=pixels[:64].hex(), surface=mesh, layers=[back], **lens)
    seen = window(**scene)
    assert seen['projection']=='perspective-rigid-surface/1' and seen['surfaceEvidence']['unblocked']>0
    assert '00ff00ff' in seen['orderedRgba']
    covered = window(**dict(scene,layers=[dict(front,path=[[0,0,0,-.7,2,0,1]])]))
    assert covered['surfaceEvidence']['sampled']>0 and covered['surfaceEvidence']['unblocked']==0
    for change in [dict(offset=1),dict(cameraKeys=bend),
                   dict(focus={k:back[k] for k in ('id','path','ease')}), dict(surface=dict(mesh,consumed=0)),dict(surface=dict(mesh,sha256='0'*64))]:
        try:
            window(**dict(scene,**change))
        except Fault:
            pass
        else:
            raise AssertionError('Stale E03 geometry accepted on E04 camera')
    prior = pixels[-128:].hex()
    cut = window(anchor=pixels[:64].hex())
    assert cut['sourceConditioned'] and cut['splice'] == 0 and not cut['qualityAccepted']
    continued = window(previous=prior, anchor=pixels[:64].hex(), recall=0.25)
    assert continued['splice'] == 2 and continued['boundaryResidual'] >= 0
    assert len(bytes.fromhex(continued['orderedRgba'])) == 128
    keys = {'from': pixels[:64].hex(), 'to': pixels[-64:].hex(), 'duration': 3, 'offset': 0}
    directed = window(keys=keys)
    assert directed['sourceConditioned'] and directed['keyframeSpace'] == 'unprojected-scene-plate/1'
    assert directed['orderedRgba'][:128] == keys['from'] and directed['orderedRgba'][256:384] == keys['to']
    joined = window(previous=prior, keys=dict(keys, offset=2))
    assert joined['orderedRgba'][:128] == keys['to']
    # Optional matching is performed on the actual learned artwork grid,
    # before temporal flow. The fit may legitimately find no reliable
    # moving pairs in a tiny fixture; both endpoint bytes remain exact.
    option = dict(schema='e04.reciprocal-latent/1', strength=80)
    transported = window(keys=keys,transport=option)
    assert transported==window(keys=keys,transport=option) and 'transport' not in directed
    stats=transported['transport']
    assert stats['grid']==[2,2,2,2] and 0<=stats['moving']<=stats['paired']<=4
    assert 0<=stats['changed']<=16 and (stats['moving']>0 or stats['changed']==0)
    assert transported['orderedRgba'][:128]==keys['from'] and transported['orderedRgba'][256:384]==keys['to']
    closing=window(previous=prior,keys=dict(keys,offset=2),transport=option)
    assert closing['transport']['changed']==0 and closing['orderedRgba']==joined['orderedRgba']
    # One actual sample remains after the seam. A full decoder window
    # must not overflow the authored shot or move the final drawing.
    timing = dict(offset=2,frames=3,fps=30)
    law = dict(kind='Motion',fps=24,tracks=[[[.01,0]]*16]*3,phase=[0,.3,.7,1])
    study = [dict(model=law, profile='K06',strength=1)]
    timed = window(previous=prior,keys=dict(keys,offset=2),motionClock=timing,knowledge=study)
    assert timed['motionClock']==timing and timed['orderedRgba'][:128]==keys['to']
    for invalid in [dict(previous=prior[:-2]), dict(anchor='ff'), dict(keys=dict(keys, offset=2)),
                    dict(transport=option),dict(keys=keys,transport=dict(option,strength=0)),
                    dict(keys=keys,transport=dict(option,strength=101)),
                    dict(keys=keys,transport=dict(option,embeddings=[])),
                    dict(previous=prior,motionClock=timing),dict(motionClock=timing,knowledge=study),
                    dict(previous=prior,motionClock=dict(timing,offset=3),knowledge=study),
                    dict(previous=prior,motionClock=timing,knowledge=study,keys=dict(keys,offset=1)),
                    dict(keys=dict(keys, duration=0)), dict(keys=dict(keys, to='00')),
                    dict(previous=prior, anchor=pixels[:64].hex(), recall=2),
                    dict(expected='ff'*32), dict(mode='overwrite')]:
        try:
            window(**invalid)
        except Fault:
            pass
        else:
            raise AssertionError('Invalid E04 continuation accepted')

    def render(**overrides):
        args = dict(instruction='turn', frameRate=60, seed='e04-neutral', revision=revision)
        return invoke('produce/animation', **dict(args, **overrides))

    first = render()
    assert first['state'] == 'unaccepted-candidate' and first == render()
    state, = (row['payload'] for row in first['objects'] if row['id'] == first['construction'])
    assert state['source_revision'] == revision and state['empiricalAcceptance'] == 'pending'
    assert state['rawFrames'] == invoke('decode', latent=state['latent'])['media']
    changed = render(instruction='slide')
    other, = (row['payload'] for row in changed['objects'] if row['id'] == changed['construction'])
    assert other['latent'] != state['latent']
    frames = np.asarray(state['rawFrames']['values']).reshape(4, 4, 4, 4).transpose(1, 2, 3, 0)
    rgba = np.rint((frames.clip(-1, 1) + 1.) * 127.5).astype('u1')
    for reply, rate in ((first, 60), (render(frameRate=24), 24)):
        saved, = (row['payload'] for row in reply['objects'] if row['id'] == reply['construction'])
        assert saved['latent'] == state['latent'] and saved['rawFrames'] == state['rawFrames']
        assert saved['durations'] == [dict(numerator=1, denominator=rate)] * 4
        proof = saved['exportObservation']
        duration = Fraction(4, rate)
        assert proof['duration'] == dict(numerator=duration.numerator, denominator=duration.denominator)
        assert proof['decodedFrames'] == 4 and proof['extent'] == [4, 4]
        assert proof['decodedOrderedRgba'] == 'exact' and proof['decodedOrderedTiming'] == 'exact-rational'
        assert proof['loopCountChecked'] is True and proof['decodedPlayCount'] == 1
        assert proof['artisticAcceptance'] is False
        data, = reply['artifacts']
        raw = bytes(data['bytes']['nativeBytes'])
        assert data['mime'] == 'image/apng' and sha256(raw).hexdigest() == data['sha256']
        inspect_apng(raw, rgba, [rate]*4)
    for invalid in [dict(instruction=''), dict(frameRate=0), dict(frameRate=65536), dict(instruction='far too long')]:
        try:
            render(**invalid)
        except Fault as error:
            assert 'E_PREDICATE' in str(error) or 'E_BUDGET' in str(error), error
        else:
            raise AssertionError('Invalid brief or clock was accepted')
    print('PASS 11 signed E04 invocations, exact APNG clocks and pixels, replay, conditioning and invalid controls')


if __name__ == '__main__':
    from asterion.native_host import NativeLibrary
    options = set(sys.argv[3:])
    if len(sys.argv) < 3 or options - {'--verify', '--compact'} or len(options) != len(sys.argv[3:]) or not __debug__:
        raise SystemExit('Pass the shared library and host org.json jar [--verify] [--compact]; assertions required')
    binary, jar = (Path(arg).resolve(strict=True) for arg in sys.argv[1:3])
    if binary.name != 'libasterion_store.so':
        raise SystemExit('Use the same Linux libasterion_store.so for JNI and native readback')
    action = '--synthetic-verify' if '--verify' in options else '--synthetic-lower'
    src = HERE.parent / 'android/src/org/asterion/runtime'
    with TemporaryDirectory(prefix='private-animation-') as name:
        root = Path(name).resolve()
        target, resolver = prepare(root)
        output = root / 'output'
        output.mkdir()
        subprocess.run(['java', '-m', 'jdk.compiler/com.sun.tools.javac.Main', '-source', '8', '-target', '8',
                        '-cp', str(jar), '-d', str(root), str(src / 'InitialAcquisition.java'),
                        str(src / 'InitialResolverBinding.java'), str(HERE / 'InitialResolverBindingSmoke.java')], check=True)
        subprocess.run(['java', '-Xmx220m', '-Djava.library.path=' + str(binary.parent), '-cp',
                        os.pathsep.join([str(root), str(jar)]), 'InitialResolverBindingSmoke', action,
                        str(target), str(resolver), str(output), 'E04'], check=True)
        stage(NativeLibrary(binary), target, resolver, output, confirm=confirm, exercise=exercise, heads=11,
              compact='--compact' in options)
