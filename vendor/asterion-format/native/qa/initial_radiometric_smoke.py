"""E02 numerical JNI regression, using a generated three-channel radiance chart.

No physical camera, training collection, owner labels or calibration claim.
The generated original PNGs and scene/hypothesis targets are construction
data only. Signed checkpoints and the registry stay in a private temp dir.
"""
from copy import deepcopy
from hashlib import sha256
from pathlib import Path
import struct
import sys
import tempfile
from uuid import uuid4
import zlib

import numpy as np

from initial_image_smoke import field
from asterion.owned.bootstrap_image import radiometric_proposal
from asterion.owned.contracts import Architecture, Budget, canonical, digest
from asterion.owned.flow_objective import flow_training_coordinates
from asterion.owned.tokenization import ByteTokenizer


def chart():
    # A two-sided emitting triangle at z=0 against a known flat background.
    # No reflected illumination. RGB channels are independent spectral bands.
    material = dict(kind='diffuse', albedo=[0, 0, 0], refractiveIndex=[1, 1, 1],
                    extinctionCoefficient=[0, 0, 0], emissionRadiance=[.2, .3, .4],
                    roughness=1, twoSidedEmission=True, interiorMedium=None)
    triangle = dict(vertices=[[-1, -1, 0], [1, -1, 0], [0, 1, 0]], material=0, object=0)
    scene = dict(lengthUnit='m', spectralUnit='per-nm', triangles=[triangle], materials=[material], media=[],
                 environmentRadiance=[.02, .04, .06], pointLights=[])
    camera = dict(lengthUnit='m', projection='thin-lens', position=[0, 0, 1], target=[0, 0, 0], up=[0, 1, 0],
                  focalLength=.01, sensorWidth=.02, sensorHeight=.02, focusDistance=1, apertureRadius=0,
                  principalPoint=[.5, .5], radialDistortion=[0, 0, 0], tangentialDistortion=[0, 0],
                  inverseDistortionTolerance=1e-8, inverseDistortionIterations=4, containingMedia=[])
    physical = dict(scene=scene, camera=camera, uncertainty=0, evidence=[], unobserved=[])
    inverse = dict(native=dict(scene=scene, cameras=[camera, camera], exposures=[1, 1.5], unobserved=[]),
                   parameters=[dict(id='red', value=.2, lower=0, upper=1,
                                    targets=[dict(path='/scene/materials/0/emissionRadiance/0', scale=1, offset=0)])],
                   directions=[[1]], constraints=[])
    return physical, inverse


def observation(document, exposure):
    scene, camera = document['scene'], document['camera']
    scale = camera['position'][2] * camera['sensorWidth'] / camera['focalLength']
    # Chief-ray centers in world coordinates. For the chart vertices, the two
    # sloping edges meet y=1 at x=0 and the bottom edge lies at y=-1.
    y, x = np.indices((4, 4))
    cx, cy = camera['principalPoint']
    x, y = ((x + .5) / 4 - cx) * scale, (cy - (y + .5) / 4) * scale
    active = (y >= -1) & (2 * np.abs(x) <= 1 - y)
    radiance = np.where(active[..., None], scene['materials'][0]['emissionRadiance'], scene['environmentRadiance'])
    codes = np.rint(255 * exposure * radiance).astype('uint8')
    rgba = np.concatenate((codes, np.full((4, 4, 1), 255, dtype='uint8')), axis=-1)

    def chunk(tag, payload):
        return struct.pack('>I', len(payload)) + tag + payload + struct.pack('>I', zlib.crc32(tag + payload))

    raw = b'\x89PNG\r\n\x1a\n' + chunk(b'IHDR', struct.pack('>IIBBBBB', 4, 4, 8, 6, 0, 0, 0))
    raw += chunk(b'IDAT', zlib.compress(b''.join(b'\0' + row.tobytes() for row in rgba))) + chunk(b'IEND', b'')
    return dict(sha256=sha256(raw).hexdigest(), bytes=raw.hex()), rgba.transpose(2, 0, 1)[None].astype('<f4') / 127.5 - 1


def fixture(*, projected=True):
    physical, inverse = chart()
    original = deepcopy(physical)
    original['scene']['materials'][0]['emissionRadiance'][0] = .08
    source_pin, source = observation(original, 1)
    target_pin, target = observation(physical, inverse['native']['exposures'][0])
    brighter_pin, brighter = observation(physical, inverse['native']['exposures'][1])
    originals = {p['sha256']: 'png' for p in (source_pin, target_pin, brighter_pin)}
    assert len(originals) == 3
    labels = {'radiometric-construction': physical, 'radiometric-inverse': inverse}
    texts = [canonical(d).decode() for d in labels.values()]
    # Only the two generated construction answers contribute BPE counts.
    tokenizer = ByteTokenizer.acquire(lambda: iter(texts), 768, Budget(1 << 20, 2 << 20, 1 << 20))
    capacities = [len(tokenizer.encode(text)) + 1 for text in texts]
    spec = Architecture('E02', width=4, depth=1, heads=1, codec_widths=(4,), input_channels=4,
                        latent_channels=2, context_width=4, vocabulary=tokenizer.vocabulary, window=4, memory_slots=2)
    profile = dict(id='neutral', extent=[4, 4], context_capacity=8, token_capacity=capacities[0],
                   construction=dict(nodes=2, label_tokens=4), steps=2, maximum_steps=4,
                   physical=dict(spectralCount=len(physical['scene']['environmentRadiance']),
                                 inverse=dict(maximumViews=3, tokenCapacity=capacities[1])))
    assets = dict(tokenizer=dict(merges=tokenizer.merges))
    if projected:
        assets['initialImages'] = originals
    proposal = radiometric_proposal(spec, profile, assets, approval_binding=digest('generated-chart-regression'),
                                    steps=16, seed=19, checkpoint_every=4, learning_rate=.001)
    samples = []
    changed = np.any(target != source, axis=1, keepdims=True)
    assert changed.sum() == 8
    for i, stage in enumerate(proposal['acquisition']['stages']):
        graph = proposal['architecture']['programs'][stage['entry']]
        role = stage['corpus']
        fields, evidence = {}, []
        sample = dict(stage=f'stage-{i}', evidence=evidence, fields=fields)

        def bind(name, pin, image):
            evidence.append(pin['sha256'])
            if projected:
                sample.setdefault('imageOriginals', {})[name] = pin
            else:
                fields[name] = field(image)

        if 'brief_tokens' in graph['inputs']:
            brief = tokenizer.encode('light', bos=True, eos=True)
            fields['brief_tokens'] = field([brief + [0] * (8 - len(brief))], True)
        if role in ('codec', 'radiometric-construction'):
            bind('media', target_pin, target)
            if role == 'codec' and not projected:
                for axis, key in enumerate(('row_delta', 'column_delta'), start=2):
                    fields[key] = field(np.diff(target, axis=axis))
        if role in ('native-conditioning', 'realistic-image-flow'):
            # Fixed numerical flow probe, not the output of an acquired encoder.
            latent = target[:, :2].reshape(1, 2, 2, 2, 2, 2).mean(axis=(3, 5))
            noise = np.random.default_rng(i).standard_normal(latent.shape).astype('<f4')
            time = np.float32(.35)
            state, velocity = flow_training_coordinates(latent, noise, time)
            fields.update(state=field(state), time=field([time]), target_velocity=field(velocity))
            if role == 'realistic-image-flow':
                evidence.append(target_pin['sha256'])
        if role == 'native-conditioning':
            bind('source', source_pin, source)
            bind('media', target_pin, target)
            tokens = [tokenizer.encode(label) for label in ('red', 'lamp')]
            fields.update(protected=field(np.broadcast_to(~changed, source.shape)),
                          labels=field([[t + [0] * (4 - len(t)) for t in tokens]], True),
                          fields=field([[[.08, .3, .4] + [0] * 13, [.2, .3, .4] + [0] * 13]]),
                          adjacency=field([[[.2, .8], [.5, .5]]]), valid=field([[1, 1]]))
        if role in labels:
            text = canonical(labels[role]).decode()
            tokens = tokenizer.encode(text)
            assert tokenizer.decode(tokens) == text
            assert len(tokens) + 1 == graph['inputs']['tokens']['shape'][1]
            fields.update(tokens=field([[tokenizer.BOS, *tokens]], True), targets=field([[*tokens, tokenizer.EOS]]))
            evidence.append(digest(labels[role]))
        if role == 'radiometric-inverse':
            evidence.extend((target_pin['sha256'], brighter_pin['sha256']))
            if projected:
                sample['fitOriginals'] = [target_pin, brighter_pin, None]
            else:
                fields.update(reference_images=field(np.stack([target, brighter, np.zeros_like(target)], axis=1)),
                              reference_valid=field([[1, 1, 0]]))
        if role == 'edit-localization':
            bind('image', source_pin, source)
            evidence.append(target_pin['sha256'])
            fields.update(editable=field(changed), editable_valid=field(np.ones_like(changed)))
        samples.append(sample)
    return dict(job=str(uuid4()), profile='E02', proposal=proposal, samples=samples,
                authority=dict(partition='construction', learningAllowed=True, sealedTruth=False,
                               originals=[*originals, *map(digest, labels.values())]))


if __name__ == '__main__':
    from initial_image_smoke import check_visual
    if len(sys.argv) not in (2, 3) or sys.argv[2:] not in ([], ['--numeric']) or not __debug__:
        raise SystemExit('Pass the native library directory, without -O')
    with tempfile.TemporaryDirectory(prefix='initial-radiometric-') as name:
        check_visual(Path(name).resolve(), Path(sys.argv[1]).resolve(strict=True),
                     fixture(projected=len(sys.argv) == 2), 6, 221)
