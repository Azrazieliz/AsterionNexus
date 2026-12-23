"""Independent D11 source/propagation checks, not a renderer or a listening verdict.

The caller first hashes every sample of each exported PCM24 stem against the
actual retained signal and master gain. Here we follow that signal backwards
through the unprocessed role, finite room filter and excitation. Do not import
the producing synthesis kernels, or treat a producer receipt as a measurement.
"""
from __future__ import annotations

import math

from .conformance import reserved
from .contracts import OwnedFault
from .g11_clean_sound import _time

RATE = 48000


def fail(message):
    raise OwnedFault("invalid_d11_sound", message)


def _finite(x):
    return type(x) in (float,int) and abs(x) < 1e100 and math.isfinite(x)


def _signal(signal, frames, route):
    import numpy as np
    shape = signal.get("shape") if isinstance(signal,dict) else None
    if (not isinstance(shape,list) or len(shape) != 3 or shape[0] != 1 or type(shape[1]) is not int
            or not 1 <= shape[1] <= route["maximumChannels"] or shape[2] != frames
            or not isinstance(signal.get("values"),list) or len(signal["values"]) != frames * shape[1]
            or not all(map(_finite,signal["values"]))):
        fail("D11 physical signal escaped its independently admitted finite NCT extent")
    return np.asarray(signal["values"],dtype=float).reshape(shape[1],frames)


def _period(wave, attack, event, law, receipt):
    """Identify the loop phase by fitting its actual signal, not its stated pitch."""
    import numpy as np
    retention, amplitude = law.get("retention"), event.get("amplitude")
    pitch = event.get("frequency_hz")
    if (event.get("kind") != "note" or pitch != 440 or not _finite(amplitude) or amplitude <= 0
            or not _finite(retention) or not 0 < retention < 1):
        fail("D11 must actually perform the A4 pitched event with a passive plucked loop")
    # The symmetric two-tap loss contributes one half sample. Fit the
    # remaining all-pass transfer H(z)=(a+z^-1)/(1+a*z^-1) from the samples.
    integer = math.floor(RATE / pitch - .5)
    if (wave.shape[1] < 2*integer+2 or not np.any(wave[:,integer:])
            or not np.allclose(wave[:,:integer],amplitude*attack[:,:integer],rtol=1e-11,atol=1e-12)):
        fail("D11 A4 attack or its actual ringing period was not retained")
    delayed = wave[:,:-integer]
    low = .5 * (delayed + np.pad(delayed[:,:-1],((0,0),(1,0))))
    y = wave[:,integer:] / retention
    design = low - np.pad(y[:,:-1],((0,0),(1,0)))
    output = y - np.pad(low[:,:-1],((0,0),(1,0)))
    power = float(np.sum(design*design))
    if not math.isfinite(power) or power <= 1e-18:
        fail("D11 pluck has no identifiable delayed contribution")
    a = float(np.sum(design*output))/power
    if (not -1 < a < 1 or not np.allclose(output,a*design,rtol=1e-9,atol=1e-11)
            or receipt.get("integerDelay") != integer or receipt.get("averagingPhaseSamples") != .5
            or receipt.get("allpassBypassed") is not False or receipt.get("retention") != retention
            or not _finite(receipt.get("allpass")) or abs(a-receipt["allpass"]) > 1e-9):
        fail("D11 retained wave does not realize the reported fractional-delay phase")
    omega = math.tau * pitch / RATE
    return integer + .5 + 2*math.atan((1-a)/(1+a)*math.tan(omega/2))/omega


def _reflection(room, impulse, support, onset, windows, budget):
    """Independently mirror the source about each of the six room planes."""
    import numpy as np
    origin, dimensions = room.get("source"), room.get("dimensions")
    receivers, walls, air = room.get("receivers"), room.get("walls"), room.get("airAbsorption")
    if (not isinstance(receivers,list) or not receivers or room.get("reflectionOrder") != 1
            or room.get("soundSpeed") != 343 or not _finite(air) or air < 0
            or not isinstance(walls,list) or len(walls) != 6 or not all(_finite(v) and abs(v)<=1 for v in walls)
            or any(not isinstance(v,list) or len(v) != 3 or not all(map(_finite,v))
                   for v in (origin,dimensions,receivers[0]))
            or any(not 0 < v[i] < dimensions[i] for v in (origin,receivers[0]) for i in range(3))
            or type(support) is not int or not 0 < support < impulse.size):
        fail("D11 requires the actual bounded first-order wall and direct receiver geometry")
    receiver = receivers[0]
    distance = math.dist(origin,receiver)
    if not distance > 0:
        fail("D11 direct source and receiver cannot coincide")
    images = [(origin,1.)]
    for i, coefficient in enumerate(walls):
        axis, side = divmod(i,2)
        image = list(origin)
        image[axis] = 2*side*dimensions[axis] - origin[axis]
        images.append((image,coefficient))
    taps = np.zeros_like(impulse)
    accepted = []
    direct_gain = math.exp(-air*distance)/(4*math.pi*distance)
    for i,(point,coefficient) in enumerate(images):
        budget.charge(work=128*(2*support+1))
        length = math.dist(point,receiver)
        amplitude = coefficient * math.exp(-air*length)/(4*math.pi*length)
        center = length * RATE / 343 + support
        if center - support >= len(taps):
            continue
        index = math.floor(center) + np.arange(-support,support+1)
        offset = index-center
        kernel = np.sinc(offset)*np.where(abs(offset)<support,.5+.5*np.cos(math.pi*offset/support),0.)
        contribution = amplitude * kernel/kernel.sum()
        valid = (index >= 0) & (index < len(taps))
        taps[index[valid]] += contribution[valid]
        if i and (abs(length-distance-3.43)>1e-8 or not 0 < abs(amplitude) < direct_gain):
            continue
        window = windows[int(i != 0)]
        if (not np.all(valid) or not window["startFrame"] <= onset+center < window["endFrame"]):
            fail("D11 calibrated windows must contain the complete direct and reflected path centers")
        accepted.append((length,index,contribution))
    if (len(accepted) != 2 or accepted[0][0] != distance
            or not np.allclose(impulse,taps,rtol=1e-9,atol=1e-11)):
        fail("D11 independent wall reconstruction does not match the retained actual response")
    # A second cancelling path must not earn credit for a missing reflection.
    centers = []
    for length,index,contribution in accepted:
        if np.linalg.norm(impulse[index]) <= 1e-12:
            fail("D11 direct or attenuated reflected response vanished")
        isolated = impulse[index] - (taps[index]-contribution)
        if not abs(isolated.sum()) > 1e-12:
            fail("D11 arrival has no independently measurable path energy")
        centers.append(float(np.dot(index,isolated)/isolated.sum()))
    # Both path centers have the same filter latency and fractional phase
    # (their separation is integral at 48 kHz), so the centroid bias cancels.
    return (centers[1]-centers[0])/RATE


def _strike(wave, rendered, first, count, event, law, receipt, construction, native, route, windows, budget):
    import numpy as np
    room = construction.get("room")
    state = native.get("physicalState")
    selected = construction.get("excitationChannel")
    retained = state.get("room") if isinstance(state,dict) else None
    if (event.get("kind") in ("note","rest") or event.get("amplitude") != .4
            or law != {"kind":"damped-strike","frequencyHz":340,"decaySeconds":.08,"phaseRadians":0}
            or receipt != {k:law[k] for k in ("frequencyHz","decaySeconds","phaseRadians")}
            or count < 2 or not isinstance(room,dict) or not isinstance(retained,dict)
            or not isinstance(retained.get("measurement"),dict)
            or type(selected) is not int or not 0 <= selected < wave.shape[0] or construction.get("modes") != []
            or not all(_finite(construction.get(k)) and construction[k] != 0 for k in ("forceScale","observationGain"))):
        fail("D11 needs a real damped knock driving the measured receiver without an intervening modal remap")
    samples, tail = room.get("samples"), construction.get("tailSamples")
    if (type(samples) is not int or type(tail) is not int or not 0 < samples <= tail+1
            or wave.shape[1]+tail != rendered.shape[1]):
        fail("D11 physical response omitted the room decay tail")
    t = np.arange(count)/RATE
    expected = .4*np.exp(-t/.08)*np.sin(math.tau*340*t)
    if not np.allclose(wave[:,first:first+count],expected,rtol=1e-9,atol=1e-11):
        fail("D11 actual pre-room strike does not realize its complete damped mode")
    impulse = _signal(retained.get("signal"),samples,route)
    if (not isinstance(room.get("receivers"),list) or len(room["receivers"]) != impulse.shape[0]
            or rendered.shape[0] != impulse.shape[0]):
        fail("D11 retained and decoded receiver allocations disagree")
    delta = _reflection(room,impulse[0],retained["measurement"].get("algorithmicLatencySamples"),first,windows,budget)
    # Compare against one independent, non-circular full-length transform.
    # Production uses a direct head and partitioned tail convolution instead.
    n = 1 << (rendered.shape[1]-1).bit_length()
    budget.charge(work=16*(1+2*len(impulse))*n*n.bit_length())
    with reserved(budget,128*n):
        spectrum = np.fft.rfft(wave[selected],n=n) * construction["forceScale"] * construction["observationGain"]
        for channel, response in zip(rendered,impulse,strict=True):
            replay = np.fft.irfft(spectrum*np.fft.rfft(response,n=n),n=n)[:len(channel)]
            if not np.allclose(channel,replay,rtol=1e-8,atol=1e-10):
                fail("D11 retained strike and actual room do not yield the independently decoded effect stem")
    return {"knock_first_sample":[float(wave[selected,first+1])],"reflection_seconds":[delta]}


def measure_source(mode, score, source, stem, frames, route, windows, budget):
    """Measure the independently enrolled isolated event within a real multi-stem take."""
    import numpy as np
    native, law = stem.get("nativeSource"), source.get("excitation")
    result = native.get("excitation") if isinstance(native,dict) else None
    receipt = result.get("measurement") if isinstance(result,dict) else None
    expected = "fractional-pluck" if mode == "music" else "damped-strike"
    if (stem.get("source") != source or stem.get("effects") != [] or stem.get("originalSignal") != stem.get("signal")
            or not isinstance(law,dict) or law.get("kind") != expected or not isinstance(receipt,dict)
            or result.get("sampleRate") != RATE or receipt.get("schema") != "asterion.event-excitation/1"
            or receipt.get("kind") != expected or not isinstance(receipt.get("events"),list)
            or native.get("sourceBinding") is not None or native.get("tokens") is None or native.get("latent") is None
            or native.get("physicalConstruction") != source.get("acoustic")):
        fail("D11 requires an original, unbound, unprocessed physical source and its actual E05 excitation")
    budget.charge(work=64*len(score["events"]))
    role_index = 0
    active = None
    for event in score["events"]:
        if event["source"] != source["id"]:
            continue
        if event["kind"] != "rest":
            if active is not None:
                fail("D11 metrology role must isolate its enrolled event, not sum unrelated events")
            active = role_index,event
        role_index += 1
    if active is None or len(receipt["events"]) != 1:
        fail("D11 excitation must correspond to the independently selected non-rest event")
    index,event = active
    observed = receipt["events"][0]
    onset, duration = _time(event["start"])*RATE, _time(event["duration"])*RATE
    if (onset.denominator != 1 or duration.denominator != 1 or not 0 <= onset < onset+duration <= frames
            or not isinstance(observed,dict) or observed.get("eventIndex") != index
            or observed.get("onsetSample") != onset or observed.get("sampleCount") != duration
            or not isinstance(observed.get("law"),dict)):
        fail("D11 selected source is detached from the actual score event on its sample clock")
    first,count = int(onset),int(duration)
    construction = source.get("acoustic")
    tail = construction.get("tailSamples") if isinstance(construction,dict) else 0
    if type(tail) is not int or not 0 <= tail <= route["maximumFrames"]-frames:
        fail("D11 physical tail escaped the independent sample grant")
    extent = route["maximumChannels"]*(frames+tail)
    budget.charge(work=64*extent)
    with reserved(budget,256*extent):
        attack = _signal(native.get("signal"),frames,route)
        wave = _signal(result.get("signal"),frames,route)
        rendered = _signal(stem.get("signal"),frames+tail,route)
        if attack.shape != wave.shape or np.any(wave[:,:first]) or np.any(wave[:,first+count:]):
            fail("D11 isolated event does not correspond to the actual excitation interval")
        if mode == "music":
            if construction is not None or not np.array_equal(wave,rendered):
                fail("D11 A4 loop must directly drive the independently decoded pluck stem")
            segment = slice(first,first+count)
            period = _period(wave[:,segment],attack[:,segment],event,law,observed["law"])
            return {"pluck_period_samples":[period]}
        if not isinstance(construction,dict):
            fail("D11 nonmusical source must actually drive a physical construction")
        return _strike(wave,rendered,first,count,event,law,observed["law"],construction,native,route,windows,budget)
