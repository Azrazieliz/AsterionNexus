"""E06 test-only: actual native projection vs independently prepared observations.

Pass the directory containing the integrated Linux libasterion_store.so.
Everything runs in disposable directories. No user audio, signed application
identity, publication, voice qualification or end-to-end issuance is involved.
"""
from copy import deepcopy
from hashlib import sha256
from io import BytesIO
import json
import math
from pathlib import Path
import shutil
import struct
import subprocess
import sys
import tempfile
from uuid import uuid4
import wave

from initial_acquisition_smoke import retain, reopen, NATIVE

sys.path[:0] = [str(NATIVE.parent), str(NATIVE.parent / 'tests')]
from asterion.owned.bootstrap_voice import voice_proposal, voice_recording_page
from asterion.owned.contracts import canonical
from test_bootstrap_voice import selected


def pin(raw):
    return sha256(raw).hexdigest()


def wave_bytes(frames, rate=8000):
    # Synthetic engineering values only, with distinct L/R and signed extrema.
    out = BytesIO()
    with wave.open(out, 'wb') as f:
        f.setnchannels(2)
        f.setsampwidth(2)
        f.setframerate(rate)
        for t in range(frames):
            f.writeframesraw(struct.pack('<hh', t*2011 - 32768, 32767 - t*1024))
    return out.getvalue()


def measured(proposal, approval, role, original, label):
    annotation = None if label is None else canonical(dict(
        schema='asterion.voice-observation/1', waveSha256=pin(original), **label))
    return voice_recording_page(proposal, role, original, annotation, approval_binding=approval)


def field(shape, values, dtype='f32le'):
    assert math.prod(shape) == len(values)
    return dict(shape=shape, dtype=dtype, values=values)


def literals(raw, n):
    tokens = [x + 8 for x in raw]
    pad = n - 1 - len(tokens)
    assert pad >= 0
    return dict(tokens=field([1, n], [1] + tokens + [0]*pad, 'int32'),
                targets=field([1, n], tokens + [2] + [-100]*pad, 'int32'))


def request():
    spec, profile, assets, args = selected()
    proposal = voice_proposal(spec, profile, assets, **args)
    binding = args['approval_binding']
    rows = []
    for i, observation in enumerate([
        {'language': 'test', 'units': [{'phone': 1, 'start': 0, 'end': 1, 'stress': 1, 'boundary': 'word'}]},
        {'kind': 'singing', 'notes': [{'id': 'a', 'frequency_hz': 220, 'start': {'numerator': 0, 'denominator': 1},
          'duration': {'numerator': 1, 'denominator': 8}, 'text_start': 0, 'text_end': 1,
          'effort': .6, 'register': 'test', 'dynamics': .7}]},
        {'segments': [{'phone_index': 0, 'note_id': 'a', 'weight': 1}]},
        {'engineering': 'synthetic-identity', 'features': [.5, .2, .4, .1]}
    ]):
        brief = field([1, 8], [1, 105, 106+i, 2, 0, 0, 0, 0], 'int32')
        data = dict(brief_tokens=brief, **literals(canonical(observation), 256))
        rows.append(dict(stage=f'stage-{i}', evidence=[pin(canonical(data))], fields=data))

    short = wave_bytes(13)
    # 13 actual PCM samples -> 4 features (not the padded 6). Repeated
    # nonblank phones require the intervening CTC blank: [1,0,1,2].
    transcription = dict(text='ab', language='test', uncertainty=0, events=[
        dict(kind='speech', startSample=0, endSample=13, startCharacter=0, endCharacter=2, uncertainty=0)])
    rows.append(measured(proposal, binding, 'speech-transcription', short, dict(transcription=transcription)))
    rows.append(measured(proposal, binding, 'acoustic-alignment', short, dict(phones=[1, 1, 2])))
    phone = lambda values: field([1, 3], values)
    phone_features = lambda values: field([1, 3, 4], values)
    common = dict(brief_tokens=brief, phones=field([1, 3], [1, 1, 2], 'int32'))
    performance = dict(**common, acoustic=phone_features([.2, .3, -.1, .7]*3), acoustic_valid=phone_features([1]*12),
                       log_duration=phone([math.log(x) for x in (4, 5, 6)]), phone_valid=phone([1, 1, 1]),
                       log_hz=phone([math.log(220), math.log(224), 0]), voiced=phone([1, 1, 0]),
                       effort=phone([.3, .7, .4]), register=field([1, 3], [0, 2, 1], 'int32'),
                       observed_log_note_ratio=phone([0, math.log(224/220), 0]), note_valid=phone([1, 1, 0]))
    rows.append(dict(stage='stage-6', evidence=[pin(canonical(performance))], fields=performance))
    rows.append(measured(proposal, binding, 'waveform-codec', wave_bytes(24), None))
    # Detached flow coordinates and source for numerical replay only.
    latent = lambda values: field([1, 2, 12], values)
    flow = dict(**common, start=phone([0, 4, 9]), end=phone([4, 9, 15]),
                identity=phone_features([.1, .4, .3, .1]*3), time=field([1], [.25]),
                source=latent([.3, .2, -.2]*8), state=latent([-.4, .2]*12),
                target_velocity=latent([.1, -.6, .2, .3]*6))
    rows.append(dict(stage='stage-8', evidence=[pin(canonical(flow))], fields=flow))
    return dict(profile='E06', job=str(uuid4()), proposal=proposal, samples=rows,
                authority=dict(partition='construction', learningAllowed=True, sealedTruth=False,
                               originals=sorted({pin for row in rows for pin in row['evidence']})))


def projected(row):
    """Independent expected fields for the numerical comparison; no native helper."""
    if 'voice' not in row:
        return deepcopy(row)
    source = row['voice']
    with wave.open(BytesIO(bytes.fromhex(source['waveHex'])), 'rb') as f:
        count = f.getnframes()
        data = struct.unpack('<' + 'h' * count * 2, f.readframes(count))
    media = [data[t*2+c]/32768 if t < count else 0 for c in range(2) for t in range(24)]
    fields = dict(media=field([1, 2, 24], media))
    if row['stage'] == 'stage-5':
        fields['ctcLabels'] = field([1, 5], [4, 3, 1, 1, 2], 'int32')
    elif row['stage'] == 'stage-4':
        target = json.loads(source['annotationUtf8'])['transcription']
        fields.update(literals(canonical(target), 256))
        fields['speech_mask'] = field([1, 1, 1, 6], [1, 1, 1, 1, 0, 0])
    return dict(stage=row['stage'], evidence=row['evidence'], fields=fields)


def prepare(root, req):
    req = deepcopy(req)
    store = retain(root, req)
    work = store.parent
    (work / 'request.json').write_bytes(canonical(req))
    return work


def check(work, comparison):
    raw = (work / 'request.json').read_bytes()
    req = json.loads(raw)
    proof = None
    for i in range(3):
        data = (work / f'progress-{i}.json').read_bytes()
        checkpoint = json.loads(data)
        assert checkpoint['requestSha256'] == pin(raw)
        assert checkpoint['previousSha256'] == proof
        assert checkpoint['checkpoint']['step'] == 3*(i+1)
        assert checkpoint['last']['stage'] == f'stage-{3*i+2}'
        assert checkpoint['last']['sample'] == 0
        assert checkpoint['last']['evidence'] == req['samples'][3*i+2]['evidence']
        assert math.isfinite(checkpoint['last']['loss']) and checkpoint['last']['loss'] > 0
        # Independently prepared numerical pages run as a separate private
        # component study, refused registry admission even after the last step.
        study = json.loads((comparison / f'progress-{i}.json').read_bytes())
        assert not (comparison / 'registry.json').exists()
        assert study['last'] == checkpoint['last']
        assert study['tensorSha256'] == checkpoint['tensorSha256']
        for name, row in checkpoint['checkpoint']['parameters'].items():
            for kind in ('tensor', 'first', 'second'):
                reference = study['checkpoint']['parameters'][name][kind]
                assert reopen(comparison / 'spans', reference) == reopen(work / 'spans', row[kind]), (i, name, kind)
        proof = pin(data)
    assert checkpoint['checkpoint']['cursors'] == {f'stage-{i}': 1 for i in range(9)}
    assert checkpoint['complete'] and checkpoint['gradientMovement']
    registry = json.loads((work / 'registry.json').read_bytes())
    assert registry['profile'] == 'E06' and registry['checkpointSha256'] == proof
    assert registry['requestSha256'] == pin(raw) and registry['parameterCount'] == 216
    assert registry['components'] == [s['corpus'] for s in req['proposal']['acquisition']['stages']]
    assert not any(registry[k] for k in ('accepted', 'qualityVerified', 'packageCreated', 'canonicalWrite'))
    table = checkpoint['checkpoint']['parameters']
    for name, row in table.items():
        assert pin(reopen(work / 'spans', row['tensor'])) == checkpoint['tensorSha256'][name]
        for field in ('first', 'second'):
            reopen(work / 'spans', row[field])
    assert 'parameter/alignment_logits.weight' in checkpoint['movedParameters']
    assert table['parameter/alignment_features.0.weight']['acquisition']['updates'] == 2
    assert set(table['parameter/alignment_logits.weight']['acquisition']['evidence']) == set(req['samples'][5]['evidence'])
    print('Voice headers, signed checkpoints and weights verified:',
          len(table), 'slots,', len(checkpoint['movedParameters']), 'measured moves, no issuance')


def main():
    if not __debug__:
        raise RuntimeError('Assertions must be enabled')
    library = Path(sys.argv[1]).resolve(strict=True)
    with tempfile.TemporaryDirectory() as work:
        root = Path(work)
        compiler = ['javac'] if shutil.which('javac') else ['java', '-m', 'jdk.compiler/com.sun.tools.javac.Main']
        subprocess.run(compiler + ['-source', '8', '-target', '8', '-d', str(root),
                        str(NATIVE / 'android/src/org/asterion/runtime/InitialAcquisition.java'),
                        str(NATIVE / 'qa/InitialVoiceSmoke.java')], check=True)

        def invoke(path, *reason):
            subprocess.run(['java', '-Djava.library.path=' + str(library), '-cp', str(root),
                            'InitialVoiceSmoke', str(path / 'spans'), *reason], check=True)

        current = request()
        path = prepare(root / 'actual', current)
        index = json.loads((path / 'request.json').read_bytes())
        invoke(path, 'actual', index['samples'][5]['sampleSha256'])

        reference = deepcopy(current)
        reference['job'] = str(uuid4())
        reference['proposal']['architecture']['source'] = {'scope': 'engineering-study'}
        reference['samples'] = [projected(row) for row in current['samples']]
        comparison = prepare(root / 'numeric', reference)
        invoke(comparison, 'study')
        check(path, comparison)

        for i, error in enumerate(('E_INTEGRITY', 'E_EVIDENCE', 'E_EVIDENCE', 'E_EVIDENCE', 'E_TYPE',
                                   'E_EVIDENCE', 'E_EVIDENCE', 'E_EVIDENCE')):
            bad = deepcopy(current)
            row = bad['samples'][5]
            obs = row['voice']
            if i == 0:
                obs['waveHex'] = (bytes.fromhex(obs['waveHex'])[:-1] + b'\x11').hex()
            elif i in (1, 2, 3):
                label = json.loads(obs['annotationUtf8'])
                if i == 1:
                    label['phones'] = [1, 0]
                elif i == 2:
                    label['phones'] = [1, 1, 1]
                else:
                    label['waveSha256'] = '0'*64
                obs['annotationUtf8'] = canonical(label).decode()
                row['evidence'][1] = pin(canonical(label))
            elif i == 4:
                bad['samples'][5] = projected(row)
            elif i == 5:
                bad['samples'][7]['voice'] = dict(waveHex=wave_bytes(23).hex())
                bad['samples'][7]['evidence'] = [pin(wave_bytes(23))]
            elif i == 6:
                bad['samples'][7]['voice'] = dict(waveHex=wave_bytes(24, 16000).hex())
                bad['samples'][7]['evidence'] = [pin(wave_bytes(24, 16000))]
            else:
                speech = bad['samples'][4]
                message = json.loads(speech['voice']['annotationUtf8'])
                message['transcription']['events'][0]['endCharacter'] = 1
                speech['voice']['annotationUtf8'] = canonical(message).decode()
                speech['evidence'][1] = pin(canonical(message))
            bad['authority']['originals'] = sorted({h for r in bad['samples'] for h in r['evidence']})
            # Project every affected page before any optimizer step.
            bad['proposal']['acquisition']['checkpoint_every'] = 9
            invoke(prepare(root / f'negative-{i}', bad), error)
        print('PASS: E06 PCM, CTC and speech numerical equivalence, signed replay and 8 invalid source cases')


if __name__ == '__main__':
    main()
