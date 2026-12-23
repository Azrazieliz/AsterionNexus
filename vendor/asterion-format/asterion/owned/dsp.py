"""Native analytic audio construction, signal processing and exact clocks.

These operations act on actual owned/generated or authorized source signals.
They do not stand in for the acquired E05/E06 generative mechanisms.
"""
from __future__ import annotations

from collections import deque
from fractions import Fraction
import math
import numpy as np

from .contracts import OwnedFault


def exact_time(value):
    if isinstance(value, dict):
        return Fraction(value["numerator"], value["denominator"])
    return Fraction(str(value)) if isinstance(value, float) else Fraction(value)


def waveform(value):
    value = np.asarray(value, dtype=np.float64)
    if value.ndim == 1:
        value = value[:, None]
    if value.ndim != 2 or not value.shape[0] or not value.shape[1] or not np.isfinite(value).all():
        raise OwnedFault("invalid_audio", "Native signal must have actual finite frames and channels")
    return value


def resample(samples, source_rate, target_rate, budget, *, support=32):
    samples = waveform(samples)
    if type(source_rate) is not int or type(target_rate) is not int or min(source_rate, target_rate, support) <= 0:
        raise OwnedFault("invalid_clock", "Native audio sample clocks/support must be positive integers")
    if source_rate == target_rate:
        return samples.astype(np.float32)
    count = (len(samples) * target_rate + source_rate - 1) // source_rate
    cutoff = min(1.0, target_rate / source_rate)
    radius = math.ceil(support / cutoff)
    budget.charge(work=count * (2 * radius + 1) * samples.shape[1], reserve=count * samples.shape[1] * 8)
    try:
        output = np.empty((count, samples.shape[1]), dtype=np.float64)
        for start in range(0, count, 4096):
            budget.charge()
            stop = min(count, start + 4096)
            positions = np.arange(start, stop, dtype=np.float64) * source_rate / target_rate
            indices = np.floor(positions).astype(np.int64)[:, None] + np.arange(-radius, radius + 1)[None]
            distance = positions[:, None] - indices
            window = np.where(np.abs(distance) < radius, 0.5 + 0.5 * np.cos(np.pi * distance / radius), 0)
            taps = cutoff * np.sinc(distance * cutoff) * window
            taps /= taps.sum(1, keepdims=True)
            valid = (indices >= 0) & (indices < len(samples))
            source = samples[np.clip(indices, 0, len(samples) - 1)] * valid[..., None]
            output[start:stop] = np.einsum("nt,ntc->nc", taps, source)
        return output.astype(np.float32)
    finally:
        budget.release(count * samples.shape[1] * 8)


def convolve(samples, impulse, budget, *, block=8192):
    """Partitioned overlap-add convolution, retaining the actual response tail."""
    samples = waveform(samples)
    impulse = waveform(impulse)
    if impulse.shape[1] not in (1, samples.shape[1]) or block <= 0:
        raise OwnedFault("semantic_incompatibility", "Acoustic impulse channel mapping differs")
    size = 1 << (block + len(impulse) - 2).bit_length()
    channels = samples.shape[1]
    count = len(samples) + len(impulse) - 1
    storage = count * channels * 8 + size * channels * 32
    budget.charge(work=math.ceil(len(samples) / block) * size * size.bit_length() * channels, reserve=storage)
    try:
        kernel = np.fft.rfft(impulse, n=size, axis=0)
        result = np.zeros((count, channels), dtype=np.float64)
        for start in range(0, len(samples), block):
            budget.charge()
            segment = samples[start:start + block]
            transformed = np.fft.rfft(segment, n=size, axis=0)
            value = np.fft.irfft(transformed * kernel, n=size, axis=0)
            extent = min(len(segment) + len(impulse) - 1, count - start)
            result[start:start + extent] += value[:extent]
        return result.astype(np.float32)
    finally:
        budget.release(storage)


def filter_biquad(samples, sample_rate, kind, frequency, *, quality, gain_db=0.0, state=None):
    samples = waveform(samples)
    if not 0 < frequency < sample_rate / 2 or quality <= 0 or not math.isfinite(gain_db):
        raise OwnedFault("invalid_audio_control", "Native filter lies outside sample-clock domain")
    omega = 2 * math.pi * frequency / sample_rate
    alpha, cosine = math.sin(omega) / (2 * quality), math.cos(omega)
    gain = 10 ** (gain_db / 40)
    if kind == "lowpass":
        b, a = [(1 - cosine) / 2, 1 - cosine, (1 - cosine) / 2], [1 + alpha, -2 * cosine, 1 - alpha]
    elif kind == "highpass":
        b, a = [(1 + cosine) / 2, -(1 + cosine), (1 + cosine) / 2], [1 + alpha, -2 * cosine, 1 - alpha]
    elif kind == "bandpass":
        b, a = [alpha, 0, -alpha], [1 + alpha, -2 * cosine, 1 - alpha]
    elif kind == "notch":
        b, a = [1, -2 * cosine, 1], [1 + alpha, -2 * cosine, 1 - alpha]
    elif kind == "peak":
        b, a = [1 + alpha * gain, -2 * cosine, 1 - alpha * gain], [1 + alpha / gain, -2 * cosine, 1 - alpha / gain]
    else:
        raise OwnedFault("unsupported_audio_control", "Native filter type has no admitted transfer function")
    b, a = np.asarray(b) / a[0], np.asarray(a) / a[0]
    memory = np.zeros((2, samples.shape[1])) if state is None else np.asarray(state, dtype=np.float64).copy()
    if memory.shape != (2, samples.shape[1]):
        raise OwnedFault("invalid_audio_control", "Filter continuation state differs")
    output = np.empty_like(samples)
    for index, value in enumerate(samples):
        result = b[0] * value + memory[0]
        memory[0] = b[1] * value - a[1] * result + memory[1]
        memory[1] = b[2] * value - a[2] * result
        output[index] = result
    return output.astype(np.float32), memory


def gain_curve(points, count, sample_rate):
    if not points:
        raise OwnedFault("invalid_audio_control", "Gain envelope requires an actual declared control")
    positions = [exact_time(p["time"]) * sample_rate for p in points]
    if any(p.denominator != 1 for p in positions) or any(b <= a for a, b in zip(positions, positions[1:])):
        raise OwnedFault("invalid_clock", "Gain controls must use increasing exact sample positions")
    values = np.asarray([float(p["gain"]) for p in points])
    if not np.isfinite(values).all():
        raise OwnedFault("invalid_audio_control", "Gain control is nonfinite")
    return np.interp(np.arange(count), [int(p) for p in positions], values)


def filter_coefficients(samples,coefficients,*,budget,retention,state=None):
    """Execute the actual stable normalized transfer function, retaining z state."""
    samples=waveform(samples)
    b,a=np.asarray(coefficients["b"],dtype=np.float64),np.asarray(coefficients["a"],dtype=np.float64)
    if b.shape!=(3,) or a.shape!=(3,) or not np.isfinite(b).all() or not np.isfinite(a).all() or a[0]==0:
        raise OwnedFault("invalid_audio_control","Actual finite biquad numerator/denominator required")
    b,a=b/a[0],a/a[0]
    if abs(a[2])>=1 or 1+a[1]+a[2]<=0 or 1-a[1]+a[2]<=0:
        raise OwnedFault("invalid_audio_control","Actual biquad coefficients do not satisfy strict stability")
    memory=np.zeros((2,samples.shape[1])) if state is None else np.asarray(state,dtype=np.float64).copy()
    if memory.shape!=(2,samples.shape[1]) or not np.isfinite(memory).all():
        raise OwnedFault("invalid_audio_control","Actual biquad continuation has the wrong channel state")
    amount=samples.nbytes+memory.nbytes
    budget.charge(work=samples.size*5,reserve=amount)
    transferred=False
    try:
        output=np.empty_like(samples)
        for index,value in enumerate(samples):
            if index%4096==0:budget.charge()
            result=b[0]*value+memory[0]
            memory[0]=b[1]*value-a[1]*result+memory[1]
            memory[1]=b[2]*value-a[2]*result
            output[index]=result
        if not np.isfinite(output).all():
            raise OwnedFault("nonfinite_audio","Actual stable filter trajectory is nonfinite")
        retention.claim((output,memory),credit=amount);transferred=True
        return output,memory
    finally:
        if not transferred:budget.release(amount)


def mix_stems(stems, arrangement, sample_rate, total_samples, budget):
    """Exact shared-clock render with original stems and automation preserved."""
    if total_samples <= 0:
        raise OwnedFault("invalid_clock", "Mix requires a positive declared extent")
    budget.charge(reserve=total_samples * 2 * 8)
    try:
        output = np.zeros((total_samples, 2), dtype=np.float64)
        for item in arrangement:
            if item["stem"] not in stems:
                raise OwnedFault("unavailable_source", "Mix references an absent actual stem", stem=item["stem"])
            source = waveform(stems[item["stem"]])
            if source.shape[1] not in (1, 2):
                raise OwnedFault("semantic_incompatibility", "Multichannel stem requires an explicit channel matrix")
            start = exact_time(item["start"]) * sample_rate
            if start.denominator != 1 or start < 0:
                raise OwnedFault("invalid_clock", "Mix event is not aligned to the native sample clock")
            start = int(start)
            stop = start + len(source)
            if stop > total_samples:
                raise OwnedFault("invalid_clock", "A stem extends beyond the declared retained mix")
            pan = float(item["pan"])
            if not -1 <= pan <= 1:
                raise OwnedFault("invalid_audio_control", "Native stereo pan exceeds its declared range")
            gains = gain_curve(item["gain"], len(source), sample_rate)
            angle = (pan + 1) * math.pi / 4
            channels = np.array([math.cos(angle), math.sin(angle)])
            if source.shape[1] == 2:
                channels *= math.sqrt(2)
            budget.charge(work=len(source) * 4)
            output[start:stop] += source * gains[:, None] * channels[None]
        return output.astype(np.float32)
    finally:
        budget.release(total_samples * 2 * 8)


def signal_graph(stems, graph, *, sample_rate, minimum_samples, maximum_samples, maximum_nodes, maximum_edges, budget, retention):
    """Evaluate the same finite, authored causal graph as the native kernel.

    Sources remain separately retained. Matrices, delays, nonlinear effects,
    and explicit finite filter tails belong to the score, not a host preset.
    """
    from .sound import CHANNEL_LAYOUTS
    def fail(message):
        raise OwnedFault("invalid_signal_graph",message)
    def record(value, fields):
        if not isinstance(value,dict) or set(value)!=set(fields):
            fail("Graph record does not match its exact typed fields")
    def count(value,minimum=0,maximum=None):
        if type(value) is not int or value<minimum or maximum is not None and value>maximum:
            fail("Graph extent is outside its admitted integer domain")
        return value
    def number(value,minimum=None,strict=False):
        if type(value) not in (int,float) or not math.isfinite(value) or minimum is not None and (value<minimum or strict and value==minimum):
            fail("Graph scalar is outside its finite admitted domain")
        return float(value)
    def identity(value):
        if not isinstance(value,str) or not value or len(value.encode("utf-8"))>4096:
            fail("Invalid source or graph identity")
        return value
    record(graph,("schema","sampleRate","channelLayout","nodes","output"))
    if graph["schema"]!="asterion.signal-graph/1" or graph["sampleRate"]!=sample_rate or tuple(graph["channelLayout"]) not in CHANNEL_LAYOUTS:
        fail("Exact sample clock and conventional channel order required")
    count(minimum_samples,1,maximum_samples)
    nodes=graph["nodes"]
    if not isinstance(nodes,list) or not 0<len(nodes)<=maximum_nodes or not 0<len(stems)<=maximum_nodes:
        fail("Graph node/source count exceeds its bound")
    output=identity(graph["output"])
    if nodes[-1].get("id")!=output:
        fail("Graph output must be the final topological node")
    uses={}
    for stem in stems:
        record(stem,("id","signal","gain"))
        key=identity(stem["id"])
        if key in uses:fail("Duplicate graph source")
        uses[key]=0
    edge_count=0
    for node in nodes:
        record(node,("id","channels","inputs","tailSamples","effect"))
        key=identity(node["id"])
        if key in uses:fail("Duplicate graph node")
        count(node["channels"],1,8)
        tail=count(node["tailSamples"],0,maximum_samples)
        if tail and node["effect"].get("kind")!="biquad":
            fail("Only declared filter tails extend a graph node")
        edges=node["inputs"]
        if not isinstance(edges,list) or not edges:fail("Graph node has no actual inputs")
        edge_count+=len(edges)
        if edge_count>maximum_edges:fail("Graph edge population exceeds its grant")
        for edge in edges:
            budget.charge(work=1)
            record(edge,("from","delaySamples","matrix","gain"))
            source=identity(edge["from"])
            if source not in uses:fail("Graph edge is not causal")
            uses[source]+=1
        uses[key]=0
    if uses[output] or any(not n for key,n in uses.items() if key!=output):
        fail("Graph has disconnected sources or nodes")
    from .ownership import MemoryOwner
    live, owners, trace = {}, {}, []
    metadata=(len(nodes)+len(stems))*2048
    budget.charge(reserve=metadata)
    def retain(key,signal,credit):
        owner=MemoryOwner(budget)
        try:owner.claim(signal,credit=credit)
        except BaseException:owner.close();raise
        owners[key]=owner;live[key]=signal
    try:
        for stem in stems:
            source=np.asarray(stem["signal"])
            if source.ndim!=2 or not 1<=source.shape[1]<=8 or not 0<len(source)<=maximum_samples:
                fail("Graph source extent is outside its declared clock")
            extent=source.size*8
            budget.charge(work=source.size,reserve=extent*2+len(source)*8)
            reserved=extent*2+len(source)*8
            try:
                envelope=gain_curve(stem["gain"],len(source),sample_rate)
                if (envelope<0).any():fail("Source gain must be nonnegative")
                signal=np.asarray(source,dtype=np.float64)*envelope[:,None]
                if not np.isfinite(signal).all():fail("Nonfinite source automation")
                retain(stem["id"],signal,extent)
                reserved-=extent
            finally:budget.release(reserved)
        for node in nodes:
            key=node["id"];channels=node["channels"]
            samples=max(count(edge["delaySamples"],0,maximum_samples)+len(live[edge["from"]]) for edge in node["inputs"])+node["tailSamples"]
            if key==output:
                samples=max(samples,minimum_samples)
                if channels!=len(graph["channelLayout"]):fail("Graph output channel order mismatch")
            count(samples,1,maximum_samples)
            extent=samples*channels*8
            budget.charge(reserve=extent)
            reserved=extent
            try:
                signal=np.zeros((samples,channels),dtype=np.float64)
                for edge in node["inputs"]:
                    source=live[edge["from"]]
                    gain=number(edge["gain"],0)
                    matrix=edge["matrix"]
                    if not isinstance(matrix,list) or len(matrix)!=channels or any(not isinstance(row,list) or len(row)!=source.shape[1] for row in matrix):
                        fail("Explicit graph channel matrix differs from the actual source")
                    coefficients=np.asarray([[number(v) for v in row] for row in matrix],dtype=np.float64)
                    offset=edge["delaySamples"]
                    # Only a small bounded working tile is allocated.
                    work=len(source)*channels*(2*source.shape[1]+2)
                    tile=min(4096,len(source))*channels*16+coefficients.nbytes
                    budget.charge(work=work,reserve=tile)
                    try:
                        for start in range(0,len(source),4096):
                            budget.charge()
                            end=min(start+4096,len(source))
                            signal[offset+start:offset+end]+=source[start:end]@coefficients.T*gain
                    finally:budget.release(tile)
                    uses[edge["from"]]-=1
                    if uses[edge["from"]]==0:
                        del live[edge["from"]];owners.pop(edge["from"]).close()
                    del source
                effect=node["effect"];kind=effect["kind"];memory=None
                if kind=="sum":record(effect,("kind",))
                elif kind=="biquad":
                    record(effect,("kind","coefficients"))
                    record(effect["coefficients"],("a","b"))
                    a,b=(np.asarray([number(v) for v in effect["coefficients"][role]],dtype=np.float64) for role in ("a","b"))
                    if a.shape!=(3,) or b.shape!=(3,) or a[0]==0:fail("Invalid graph transfer function")
                    b,a=b/a[0],a/a[0]
                    if abs(a[2])>=1 or 1+a[1]+a[2]<=0 or 1-a[1]+a[2]<=0:fail("Unstable graph transfer function")
                    z=np.zeros((2,channels),dtype=np.float64)
                    budget.charge(work=signal.size*5,reserve=channels*64)
                    try:
                        for i in range(samples):
                            if i%4096==0:budget.charge()
                            value=signal[i].copy()
                            result=b[0]*value+z[0]
                            z[0]=b[1]*value-a[1]*result+z[1]
                            z[1]=b[2]*value-a[2]*result
                            signal[i]=result
                        memory=z.tolist()
                    finally:budget.release(channels*64)
                elif kind=="tanh":
                    record(effect,("kind","drive","ceiling"))
                    drive=number(effect["drive"],0,strict=True);ceiling=number(effect["ceiling"],0,strict=True)
                    budget.charge(work=signal.size)
                    signal*=drive
                    if not np.isfinite(signal).all():fail("Nonlinear drive overflow")
                    np.tanh(signal,out=signal);signal*=ceiling
                elif kind=="compressor":
                    record(effect,("kind","threshold","ratio","attackSeconds","releaseSeconds","makeupGain"))
                    threshold=number(effect["threshold"],0,strict=True);ratio=number(effect["ratio"],1)
                    attack=math.exp(-1/(number(effect["attackSeconds"],0,strict=True)*sample_rate))
                    release=math.exp(-1/(number(effect["releaseSeconds"],0,strict=True)*sample_rate))
                    makeup=number(effect["makeupGain"],0)
                    if not 0<=attack<1 or not 0<=release<1:fail("Unrepresentable compressor response")
                    envelope=0.;minimum=1.
                    budget.charge(work=samples*(channels*3+12))
                    for i in range(samples):
                        if i%4096==0:budget.charge()
                        peak=max(abs(float(v)) for v in signal[i])
                        coefficient=attack if peak>envelope else release
                        envelope=coefficient*envelope+(1-coefficient)*peak
                        gain=math.exp(math.log(envelope/threshold)*(1/ratio-1)) if envelope>threshold else 1.
                        minimum=min(minimum,gain);signal[i]*=gain*makeup
                    memory={"detector":"linked-channel-peak","envelope":envelope,"minimumGain":minimum}
                else:fail("Unsupported declared signal operator")
                if not np.isfinite(signal).all():fail("Nonfinite graph trajectory")
                trace.append({"id":key,"channels":channels,"samples":samples,"effect":kind,"finalState":memory})
                retain(key,signal,extent);reserved=0
            finally:budget.release(reserved)
        signal=live[output]
        receipt={"schema":"asterion.signal-graph-receipt/1","output":output,"channelLayout":graph["channelLayout"],
                 "nodes":trace,"sourceGainAppliedOnce":True,"panAuthority":"explicit-matrix","completeDeclaredTail":True,
                 "filterTailPolicy":"authored-finite-support; no infinite-response claim"}
        retention.claim((signal,receipt))
        return signal,receipt
    finally:
        for owner in owners.values():owner.close()
        budget.release(metadata)


def true_peak(samples, sample_rate, budget, *, oversampling=4):
    if oversampling < 2:
        raise OwnedFault("invalid_audio_policy", "True-peak estimate requires declared oversampling")
    interpolated = resample(samples, sample_rate, sample_rate * oversampling, budget)
    return float(np.max(np.abs(interpolated))), {"method": "windowed-sinc", "oversampling": oversampling,
        "support": 32, "boundary": "zero", "independent_standard_validation": "pending"}


def limit_true_peak(samples, sample_rate, budget, *, ceiling, lookahead_seconds, release_seconds, oversampling=4):
    samples = waveform(samples)
    if not 0 < ceiling <= 1 or lookahead_seconds < 0 or release_seconds <= 0:
        raise OwnedFault("invalid_audio_policy", "Limiter controls violate their native range")
    high = resample(samples, sample_rate, sample_rate * oversampling, budget).astype(np.float64)
    lookahead = math.ceil(lookahead_seconds * sample_rate * oversampling)
    release = math.exp(-1 / (release_seconds * sample_rate * oversampling))
    magnitudes = np.max(np.abs(high), axis=1)
    future = np.empty(len(high))
    queue = deque()
    for index in range(len(high) - 1, -1, -1):
        while queue and queue[0] > index + lookahead:
            queue.popleft()
        while queue and magnitudes[queue[-1]] <= magnitudes[index]:
            queue.pop()
        queue.append(index)
        future[index] = magnitudes[queue[0]]
    gain = 1.0
    gains = np.empty(len(high))
    for index, peak in enumerate(future):
        desired = min(1.0, ceiling / max(peak, 1e-30))
        gain = min(desired, release * gain + (1 - release))
        gains[index] = gain
    processed = resample(high * gains[:, None], sample_rate * oversampling, sample_rate, budget)[:len(samples)]
    actual, method = true_peak(processed, sample_rate, budget, oversampling=oversampling)
    if actual > ceiling:
        # A global native gain corrects reconstruction overshoot. The measured
        # operator is linear, so this preserves the declared signal relationship.
        processed *= ceiling / actual
    return {"samples": processed, "gain": gains, "peak": min(actual, ceiling), "measurement": method,
            "source_preserved": samples.astype(np.float32)}


def score_timeline(score, *, sample_rate, maximum_samples):
    """Compile music/nonmusic events from owned reasoning into an exact clock."""
    tempo = exact_time(score["tempo"])
    if tempo <= 0:
        raise OwnedFault("invalid_structure", "Native musical tempo is nonpositive")
    duration = exact_time(score["duration"])
    samples = duration * sample_rate
    if samples.denominator != 1 or not 0 < samples <= maximum_samples:
        raise OwnedFault("invalid_clock", "Sound duration is outside declared exact sample extent")
    identities, events = set(), []
    for event in score["events"]:
        if event["id"] in identities:
            raise OwnedFault("conflicting_structure", "Sound event identity is duplicated")
        identities.add(event["id"])
        start, extent = exact_time(event["start"]), exact_time(event["duration"])
        if event.get("clock", "seconds") == "beats":
            start, extent = start * 60 / tempo, extent * 60 / tempo
        if start < 0 or extent <= 0 or start + extent > duration:
            raise OwnedFault("invalid_structure", "Sound event interval is outside the actual timeline")
        pitch = event.get("pitch_hz")
        if pitch is not None and not 0 < pitch < sample_rate / 2:
            raise OwnedFault("invalid_structure", "Sound pitch exceeds the native sample-clock domain")
        if not 0 <= event["intensity"] <= 1:
            raise OwnedFault("invalid_structure", "Sound event intensity outside native range")
        events.append({**event, "start_time": start, "duration_time": extent,
                       "start_sample": round(start * sample_rate), "end_sample": round((start + extent) * sample_rate)})
    by_id = {event["id"]: event for event in events}
    for event in events:
        for cause in event.get("causes", []):
            if cause not in by_id or by_id[cause]["start_time"] > event["start_time"]:
                raise OwnedFault("invalid_structure", "Sound causal dependency is absent or points backward")
    return {"events": events, "tempo": tempo, "duration": duration, "sample_rate": sample_rate, "samples": int(samples),
            "sections": score.get("sections", []), "arrangement": score.get("arrangement", [])}
