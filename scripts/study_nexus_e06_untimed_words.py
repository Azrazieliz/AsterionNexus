#!/usr/bin/env python3
"""Optional local host study; never a production Voice model or approval.

Inputs are explicitly licensed CC BY 4.0 Kanji Alive originals and author
readings, not owner data or phone measurements. See primary documentation:
https://github.com/kanjialive/kanji-data-media (examples-audio/README.md).
Original archive: https://media.kanjialive.com/examples_audio/audio-opus.zip
Source readings: language-data/ka_data.csv in that repository.

Supply the exact two already authorised local inputs in an external scratch
folder. No download, waveform/model export, voice identity inference, or
application dependency is performed. Contributor identities are unavailable:
family/word independence is verified, speaker independence is not. Known
readings provide only sequence order, never invented internal timestamps.

    OPENBLAS_NUM_THREADS=1 OMP_NUM_THREADS=1 python \
        scripts/study_nexus_e06_untimed_words.py /external/scratch

The first held partition was explored during development. A separate fresh
partition excludes every reading and publication family seen in that study;
its results are revealed once, after fit/calibration choices have frozen.
Requires optional host numpy scipy sklearn and ffmpeg. Never use these
results to sign a recognizer, impersonate a voice, or claim synthesis.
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

import numpy as np
import scipy.fft
from sklearn.neural_network import MLPClassifier

ROOTS = {
    'audio-opus.zip': 'b3ee4c740d73fa3e97bef85fe3346b30687699e97d36868d5939b6f4ee6338ef',
    'ka_data.csv': '7b463876a0837bfb1f754a4e1bec43617b62f92b9839bbdf060d6ad0d8dbaf65',
}
STATES = 2


def select_sources(root):
    for name, digest in ROOTS.items():
        if hashlib.sha256((root / name).read_bytes()).hexdigest() != digest:
            raise ValueError(f'Exact independently inspected original required: {name}')
    with zipfile.ZipFile(root / 'audio-opus.zip') as archive:
        names = set(archive.namelist())
    entries, seen = [], set()
    with (root / 'ka_data.csv').open(encoding='utf-8-sig') as source:
        for row in csv.DictReader(source):
            try:
                examples = json.loads(row['examples'])
            except (TypeError, ValueError):
                continue
            for i, example in enumerate(examples):
                # The publisher explicitly defines the letter index as the
                # position of the example in its original CSV record.
                file = f'audio-opus/{row["kname"]}_06_{chr(97+i)}.opus'
                match = re.fullmatch(r'(.+?)（([ぁ-ゖァ-ヺー]+)）', example[0])
                if file not in names or not match:
                    continue
                word, reading = match.groups()
                reading = ''.join(chr(ord(c)-0x60) if 0x30a1 <= ord(c) <= 0x30f6 else c for c in reading)
                if reading in seen:
                    continue
                seen.add(reading)
                units = []
                for c in reading:
                    if c in 'ゃゅょぁぃぅぇぉゎ' and units:
                        units[-1] += c
                    else:
                        units.append(c)
                # Study stratum, not an ordinary engine or creative limit.
                if 2 <= len(units) <= 8:
                    entries.append((file, word, reading, units, row['kanji']))
    groups = sorted({r[-1] for r in entries})
    rng = random.Random(606012)
    rng.shuffle(groups)
    fresh_rng_state = rng.getstate()
    role = {x: ('fit' if i < len(groups)*.7 else 'calibration' if i < len(groups)*.85 else 'development')
            for i, x in enumerate(groups)}
    first = []
    for split, n in [('fit', 1000), ('calibration', 250), ('development', 250)]:
        pool = [r for r in entries if role[r[-1]] == split]
        rng.shuffle(pool)
        first.extend((split, r) for r in pool[:n])
    # Preserve the preregistered seed position before initial roster sampling.
    # Exclude every previously seen reading and publication family.
    rng.setstate(fresh_rng_state)
    exposed_groups = {r[-1] for _, r in first}
    exposed_readings = {r[2] for _, r in first}
    fresh = [r for r in entries if r[-1] not in exposed_groups and r[2] not in exposed_readings]
    rng.shuffle(fresh)
    return first, [('fresh', r) for r in fresh[:250]]


def prepare(root, samples):
    def decode(task):
        role, (file, word, reading, units, group) = task
        with zipfile.ZipFile(root / 'audio-opus.zip') as archive:
            original = archive.read(file)  # CRC checked by zipfile
        digest = hashlib.sha256(original).hexdigest()
        wav = subprocess.check_output(['ffmpeg', '-v', 'error', '-i', 'pipe:0',
                                       '-ac', '1', '-ar', '16000', '-f', 's16le', 'pipe:1'], input=original)
        x = np.frombuffer(wav, dtype='<i2').astype(np.float64)/32768.
        rate, window, hop = 16000, 400, 160
        if len(x) < window:
            raise ValueError('Study source too short; roster changed')
        frames = np.lib.stride_tricks.sliding_window_view(x, window)[::hop].copy()
        rms = np.mean(frames**2, axis=1)
        peak = np.max(rms)
        live = np.flatnonzero(rms > peak*.001)
        if peak <= 1e-10 or len(live) < max(2, len(units)*2):
            raise ValueError('Invalid source; exact roster changed')
        first, last = max(0, live[0]-1), min(len(frames), live[-1]+2)
        frames, rms = frames[first:last], rms[first:last]
        frames = (frames-frames.mean(1, keepdims=True))*np.hanning(window)
        spectral = np.abs(np.fft.rfft(frames, axis=1))**2
        hz = np.arange(spectral.shape[1])*rate/window
        mel = np.linspace(2595*np.log10(1+60/700), 2595*np.log10(1+7600/700), 34)
        edge = 700*(10**(mel/2595)-1)
        filters = np.maximum(0, np.minimum((hz-edge[:-2,None])/(edge[1:-1,None]-edge[:-2,None]),
                                           (edge[2:,None]-hz)/(edge[2:,None]-edge[1:-1,None])))
        e = spectral@filters.T
        mf = scipy.fft.dct(np.log(np.maximum(e/np.maximum(np.sum(e,1,keepdims=True),1e-12),1e-8)), axis=1, norm='ortho')[:,1:13]
        raw = np.column_stack([mf, np.log(rms/peak+1e-8)])
        delta = np.gradient(raw, axis=0)
        acoustic = np.column_stack([raw, delta, np.gradient(delta,axis=0)]).astype('float32')
        return role, units, acoustic, reading, group, digest
    with concurrent.futures.ThreadPoolExecutor(6) as pool:
        return list(pool.map(decode, samples))


def learn(fit, paths, count):
    sums = np.zeros((count,39)); sq = np.zeros_like(sums); n = np.zeros(count)
    for (s,x), path in zip(fit,paths):
        np.add.at(sums,s[path],x); np.add.at(sq,s[path],x*x); np.add.at(n,s[path],1)
    m = sums/np.maximum(n[:,None],1)
    var = np.maximum(.12,(sq-n[:,None]*m*m+12)/(n[:,None]+12))
    return m,var


def emission(x,m,v):
    return -.5*((x[:,None,:]-m[None,:,:])**2/v[None,:,:]+np.log(v)[None,:,:]).sum(2)


def ordered_alignment(x,s,m,v):
    e = emission(x,m[s],v[s]); t_count,n = e.shape
    d = np.full(n,-1e12); d[0] = e[0,0]; back = np.zeros((t_count,n),bool)
    for t in range(1,t_count):
        advance = np.r_[-1e12,d[:-1]]
        back[t] = advance>d; d = np.maximum(advance,d)+e[t]
    path = np.zeros(t_count,int); path[-1] = n-1
    for t in range(t_count-1,0,-1):
        path[t-1] = path[t]-int(back[t,path[t]])
    return path


def decode(e, classes, penalty):
    # Blind decode; no transcript, filename, dictionary or target length.
    t_count, n = e.shape
    d = np.full(n,-1e12); d[::STATES] = e[0,::STATES]
    back = np.zeros((t_count,n),np.int32)
    for t in range(1,t_count):
        advance = np.r_[-1e12,d[:-1]]; prev = np.arange(n)-1
        best = np.argmax(d[STATES-1::STATES])*STATES+STATES-1
        advance[::STATES] = d[best]-penalty; prev[::STATES] = best
        back[t] = np.where(advance>d,prev,np.arange(n)); d = np.maximum(advance,d)+e[t]
    state = np.argmax(d[STATES-1::STATES])*STATES+STATES-1; out = []
    for t in range(t_count-1,0,-1):
        prev = back[t,state]
        if state%STATES == 0 and prev%STATES == STATES-1:
            out.append(classes[state//STATES])
        state = prev
    return [classes[state//STATES]]+out[::-1]


def distance(a,b):
    d = list(range(len(b)+1))
    for i,u in enumerate(a,1):
        old = d; d = [i]+[0]*len(b)
        for j,v in enumerate(b,1):
            d[j] = min(d[j-1]+1,old[j]+1,old[j-1]+(u!=v))
    return d[-1]


def quality(roster, classes, penalty, prior=None):
    exact = err = total = 0
    for expected, scores in roster:
        observed = decode(scores if prior is None else scores-prior, classes, penalty)
        exact += observed == expected; err += distance(expected,observed); total += len(expected)
    return err/total, exact/len(roster), err, total, len(roster)


def context(x):
    at = np.arange(len(x))
    return np.concatenate([x[np.clip(at+d,0,len(x)-1)] for d in (-4,-2,0,2,4)],axis=1).astype('float32')


def study(root):
    first, fresh = select_sources(root)
    original = prepare(root,first)
    exposed = {r[5] for r in original}
    if len(exposed) != len(original):
        raise ValueError('Exact source duplicates')
    fit_only = [(s,x) for role,s,x,*_ in original if role=='fit']
    classes = sorted({t for s,_ in fit_only for t in s}); ids = {s:i for i,s in enumerate(classes)}
    allx = np.concatenate([x for _,x in fit_only]); mean = allx.mean(0); sd = allx.std(0)+1e-3
    fit = [(np.array([ids[t]*STATES+j for t in s for j in range(STATES)]),(x-mean)/sd) for s,x in fit_only]
    cal = [(s,(x-mean)/sd) for role,s,x,*_ in original if role=='calibration']
    paths = [np.minimum(np.arange(len(x))*len(s)//len(x),len(s)-1) for s,x in fit]
    models = [learn(fit,paths,len(classes)*STATES)]
    for _ in range(7):
        paths = [ordered_alignment(x,s,*models[-1]) for s,x in fit]
        models.append(learn(fit,paths,len(classes)*STATES))
    # Explicit model/decoder selection only on the calibration population.
    penalties = (10,20,30,40,50,60)
    baseline = [min((quality([(s,emission(x,*model)) for s,x in cal],classes,penalty),penalty)
                    for penalty in penalties) for model in (models[0],models[-1])]
    xx = np.concatenate([context(x) for _,x in fit]); yy = np.concatenate([s[path] for (s,_),path in zip(fit,paths)])
    prior = np.maximum(np.bincount(yy,minlength=len(classes)*STATES),1)/len(yy)
    mlp = MLPClassifier(hidden_layer_sizes=(96,),max_iter=25,batch_size=256,random_state=20270102,
                        learning_rate_init=.002,early_stopping=False)
    mlp.fit(xx,yy)
    def predict(x):
        e = np.full((len(x),len(classes)*STATES),-1e9)
        e[:,mlp.classes_] = np.log(np.maximum(mlp.predict_proba(context(x)),1e-10))
        return e
    roster = [(s,predict(x)) for s,x in cal]
    winner = min((quality(roster,classes,pen,weight*np.log(prior)),pen,weight)
                 for weight in (0,.25,.5,.75,1.) for pen in (0,2,4,6,8,10,12,16))
    # Whole final roster is opened only after the fit and selection close.
    sealed = prepare(root,fresh)
    if exposed & {r[5] for r in sealed} or {r[3] for r in original} & {r[3] for r in sealed} or {r[4] for r in original} & {r[4] for r in sealed}:
        raise ValueError('Exposed fresh source, reading, or family')
    if len({r[5] for r in sealed}) != len(sealed):
        raise ValueError('Exact source duplicates in fresh evaluation')
    final = [(s,(x-mean)/sd) for _,s,x,*_ in sealed]
    result = dict(
        sources=dict(collections.Counter(r[0] for r in original+sealed)),
        fresh_families=len({r[4] for r in sealed}),
        fresh_roster_sha256=hashlib.sha256('\n'.join(sorted(r[5] for r in sealed)).encode()).hexdigest(),
        # Tuples: edit ratio, exact word accuracy, edits, mora tokens, words.
        uniform=quality([(s,emission(x,*models[0])) for s,x in final],classes,baseline[0][1]),
        iterative=quality([(s,emission(x,*models[-1])) for s,x in final],classes,baseline[1][1]),
        discriminative=quality([(s,predict(x)) for s,x in final],classes,winner[1],winner[2]*np.log(prior)),
        selected_calibration=winner,
        independent_speakers=False, region_ground_truth=False, phone_native=False,
        new_model_admitted=False, voice_synthesis_verified=False)
    print(json.dumps(result,indent=2))


if __name__ == '__main__':
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('source_directory',type=Path)
    args = parser.parse_args()
    study(args.source_directory)
