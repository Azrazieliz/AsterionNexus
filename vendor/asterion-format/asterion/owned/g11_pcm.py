"""Independently quantize an actual waveform for full portable PCM24 comparison."""
from hashlib import sha256
from struct import pack_into

from .conformance import reserved

SCALE = 1 << 23


def pcm24_digest(frames, channels, get_sample, budget, *, native, domain, fail):
    # Compare the entire waveform in the same conventional speaker/frame
    # order, using independently derived signed PCM24 integers.
    fingerprint=sha256(domain)
    budget.charge(work=frames*channels*4)
    with reserved(budget,65536*4):
        block=bytearray(65536*4)
        width=0
        for frame in range(frames):
            for channel in range(channels):
                value=get_sample(frame,channel)
                if type(value) not in (int,float) or not -1<=value<=1:
                    fail("Actual PCM24 sample lies outside the admitted signed-unit waveform")
                scaled=value*SCALE
                sample=min(SCALE-1,max(-SCALE,round(scaled)))
                if not native and scaled!=sample:
                    fail("Decoded waveform does not represent exact signed PCM24")
                pack_into("<i",block,width,sample)
                width+=4
                if width==len(block):
                    fingerprint.update(block)
                    width=0
        if width:
            fingerprint.update(memoryview(block)[:width])
    return fingerprint.hexdigest()
