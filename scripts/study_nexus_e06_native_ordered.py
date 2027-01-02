#!/usr/bin/env python3
"""Prepare exact lawful local Kanji Alive inputs for native E06 weak-order trials.

Uses the explicitly CC BY 4.0 sources and exact corpus roots documented by
study_nexus_e06_untimed_words.py. No downloads or private data. Source
readings provide whole order only; no phone times, identities or waveform
resynthesis. The raw PCM and roster stay in an explicit external directory.

  python scripts/study_nexus_e06_native_ordered.py /external/scratch
  NEXUS_ORDINARY_OPEN_VOICE_ROOT=/external/scratch cargo test --release \\
      real_open_whole_reading_training_and_blind_fresh_observation -- --ignored --nocapture

Adding --context selects a further completely unused validation group and
reading roster after earlier studies. Set NEXUS_ORDINARY_OPEN_VOICE_CONTEXT=1
for the contextual native training run. These experiments never authorize a model.
"""
import argparse
import collections
import concurrent.futures
import csv
import hashlib
import json
from pathlib import Path
import random
import re
import subprocess
import zipfile
from study_nexus_e06_untimed_words import ROOTS, select_sources

REPO = Path(__file__).resolve().parents[1]


def new_roster(root, previous, count, seed):
    seen={r[2] for _,r in previous};families={r[-1] for _,r in previous}
    archive=root/'audio-opus.zip';new=[]
    with zipfile.ZipFile(archive) as z:
        names=set(z.namelist())
    with (root/'ka_data.csv').open(encoding='utf-8-sig') as source:
        for row in csv.DictReader(source):
            if row['kanji'] in families:
                continue
            try:
                entries=json.loads(row['examples'])
            except (TypeError, ValueError):
                continue
            for i,item in enumerate(entries):
                file=f'audio-opus/{row["kname"]}_06_{chr(97+i)}.opus'
                match=re.fullmatch(r'(.+?)（([ぁ-ゖァ-ヺー]+)）',item[0])
                if file not in names or not match:
                    continue
                word,reading=match.groups()
                reading=''.join(chr(ord(c)-0x60) if 0x30a1<=ord(c)<=0x30f6 else c for c in reading)
                if reading in seen:
                    continue
                seen.add(reading)
                units=[]
                for c in reading:
                    if c in 'ゃゅょぁぃぅぇぉゎ' and units:
                        units[-1]+=c
                    else:
                        units.append(c)
                if 2<=len(units)<=8:
                    new.append(('validation',(file,word,reading,units,row['kanji'])))
    rng=random.Random(seed);rng.shuffle(new)
    if len(new)<count:
        raise ValueError(f'Only {len(new)} truly unexposed whole word recordings remain')
    return new[:count]


def prepare(root, contextual):
    if root.resolve().is_relative_to(REPO.resolve()):
        raise ValueError('Private local study sources/derivatives must remain outside source')
    initial,fresh=select_sources(root)
    original_validation=new_roster(root,initial+fresh,200,606013)
    validation=new_roster(root,initial+fresh+original_validation,100,606014) if contextual else original_validation
    chosen=[(role,r) for role,r in initial if role in ('fit','calibration')]+validation
    archive=root/'audio-opus.zip';out=root/'native';out.mkdir(exist_ok=True)
    def decode(task):
        role,(file,word,reading,units,group)=task
        with zipfile.ZipFile(archive) as z:
            data=z.read(file)
        pin=hashlib.sha256(data).hexdigest();dest=out/(pin+'.pcm')
        raw=subprocess.check_output(['ffmpeg','-v','error','-i','pipe:0','-ac','1','-ar','16000','-f','s16le','pipe:1'],input=data)
        if dest.exists() and dest.read_bytes()!=raw:
            raise ValueError('Retained exact PCM differs from newly decoded source')
        if not dest.exists():
            dest.write_bytes(raw)
        return dict(role=role,sourceRoot=pin,
                    annotationRoot=hashlib.sha256((file+'\0'+reading).encode()).hexdigest(),
                    annotationCorpusRoot=ROOTS['ka_data.csv'],familyRoot=hashlib.sha256(group.encode()).hexdigest(),
                    units=units,pcmFile=dest.name,decodedPcmSha256=hashlib.sha256(raw).hexdigest())
    with concurrent.futures.ThreadPoolExecutor(6) as pool:
        roster=list(pool.map(decode,chosen))
    if len({r['sourceRoot'] for r in roster})!=len(roster) or len({r['decodedPcmSha256'] for r in roster})!=len(roster):
        raise ValueError('Exact duplicate original or decoded recording')
    groups={role:{r['familyRoot'] for r in roster if r['role']==role} for role in ('fit','calibration','validation')}
    if any(groups[a]&groups[z] for a,z in [('fit','calibration'),('fit','validation'),('calibration','validation')]):
        raise ValueError('Publication family leakage across partitions')
    data=json.dumps(roster,ensure_ascii=False).encode()
    (root/'native-roster.json').write_bytes(data)
    print(dict(Counter=dict(collections.Counter(r['role'] for r in roster)),validation_families=len(groups['validation']),roster_sha256=hashlib.sha256(data).hexdigest()))


if __name__=='__main__':
    parser=argparse.ArgumentParser(description=__doc__)
    parser.add_argument('source_directory',type=Path)
    parser.add_argument('--context',action='store_true')
    args=parser.parse_args()
    prepare(args.source_directory,args.context)
