#!/usr/bin/env python3
"""Optional host evidence for native causal abstract Sound direction memory.

Uses exactly four bundled, individually documented CC0 recordings of works
with identified public-domain editions. It verifies every original/shard,
fully decodes the original media, and emits only non-invertible categorical
relative-energy form observations to an explicit external local study file.
No waveform, note, transcription, or musical composition is generated.
Requires optional host ffmpeg and numpy; no application dependency/build.

  python scripts/study_nexus_e05_acoustic_form.py /external/sound-study.json
  NEXUS_SOUND_FORM_REAL_STUDY=/external/sound-study.json cargo test \\
      actual_open_recording_acoustic_prequential_study -- --ignored --nocapture

Two original work/composer/performer families were used for method
selection; two different families are the independent final comparison.
The host clock trials observe only full intervals; the partial final
interval is excluded from this explicit study, not from ordinary creation.
"""
import argparse
import hashlib
import json
from pathlib import Path
import subprocess
import numpy as np

REPO = Path(__file__).resolve().parents[1]
ASSETS = REPO/'app/src/main/assets/asterion/neutral-sound'
MANIFEST_SHA = 'be46009b048bd94f2d08fc17839e950c57749d459d07497e72d88e51d692ca17'


def sha(data):
    return hashlib.sha256(data).hexdigest()


def acoustic_directions(pcm, seconds):
    step = round(8000*seconds)
    frames = len(pcm)//step
    out = []
    for i in range(frames):
        window = pcm[i*step:(i+1)*step]
        rms = np.sqrt(np.mean(window*window))
        level = sum(rms >= edge for edge in (.05,.2,.5))
        # Same non-invertible observed level and dynamic categories as the
        # native arrangement vocabulary, on the host's decoded sample clock.
        cell = 160
        full = window[:len(window)//cell*cell]
        cells = np.sqrt(np.mean(full.reshape(-1,cell,2)**2,axis=(1,2)))
        middle = len(cells)//2
        a = cells[:middle].mean(); z = cells[middle:].mean()
        delta = (z-a)/max(a+z,1e-10)
        dynamic = 0 if delta>.15 else 1 if delta<-.15 else 2
        out.append(int(level*3+dynamic))
    return out, len(pcm)-frames*step


def study(destination):
    raw_manifest = (ASSETS/'manifest.json').read_bytes()
    if sha(raw_manifest) != MANIFEST_SHA:
        raise ValueError('Exact independent public-source roster changed')
    files = sorted(json.loads(raw_manifest)['files'],key=lambda x:x['file'])
    if len(files)!=4 or len({f['composer'] for f in files})!=4 or len({f['performer'] for f in files})!=4:
        raise ValueError('The measured independent four-source roster changed')
    rows = []
    for i,source in enumerate(files):
        if source['recordingLicense']!='CC0-1.0' or source['scoreEditionYear']>1931:
            raise ValueError('Previously verified recording/score rights changed')
        parts = []
        for part in source['parts']:
            data = (ASSETS/part['file']).read_bytes()
            if len(data)!=part['bytes'] or sha(data)!=part['sha256']:
                raise ValueError('Exact original shard changed')
            parts.append(data)
        original = b''.join(parts)
        if len(original)!=source['bytes'] or sha(original)!=source['sha256']:
            raise ValueError('Exact original recording changed')
        raw = subprocess.check_output(['ffmpeg','-v','error','-i','pipe:0','-ar','8000','-ac','2','-f','f32le','pipe:1'],input=original)
        pcm = np.frombuffer(raw,'<f4').reshape(-1,2)
        for clock in (.333,1,2,4):
            states, tail = acoustic_directions(pcm,clock)
            rows.append(dict(id=source['file'], sourceSha256=source['sha256'],partition='development' if i<2 else 'independent',
                             clock=clock, states=states,sourceFrames=len(pcm),excludedPartialTailFrames=tail))
    destination.write_text(json.dumps(rows))
    print(f'Exact {len(files)} recordings; {len(rows)} work/clock trials; {sha(destination.read_bytes())}')


if __name__=='__main__':
    parser=argparse.ArgumentParser(description=__doc__)
    parser.add_argument('destination',type=Path)
    args=parser.parse_args()
    # Refuse to accidentally package or commit per-recording study features.
    if args.destination.resolve().is_relative_to(REPO.resolve()):
        raise ValueError('Study-only acoustic observations must remain outside source')
    study(args.destination)
