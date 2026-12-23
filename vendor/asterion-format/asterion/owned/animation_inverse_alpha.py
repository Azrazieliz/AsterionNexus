"""Exact finite-byte E04 foreground reconstruction from admitted composites.

An RGB composite against a known opaque background does not reveal the
foreground alpha or color in general. Intersect the actual quantization
preimages across distinct fit originals; reject ambiguity before consulting
the independent held-out pair. No inferred texel becomes an observation.
"""
from __future__ import annotations

from itertools import combinations
from .contracts import OwnedFault


def _fault(message):
    raise OwnedFault("unresolved_original_inverse_matte",message)


# Deliberately noncanonical RGB under zero alpha. Original plates never
# interpret this marker; only the separately typed partial inverse proof
# reads it as unknown positive support rather than transparent paint.
UNKNOWN_MATERIAL=(255,1,254,0)


def inverse_alpha_matte(fit,holdout,maximum_candidates,budget,*,minimum_known=None):
    """Return held-out verified material and signed coverage of fitted support."""

    import numpy as np
    if not 2<=len(fit)<=8 or type(maximum_candidates) is not int or not 1<=maximum_candidates<=256:
        _fault("Inverse matte needs bounded actual separately admitted fit views")
    pairs=(*fit,holdout)
    channels=fit[0][0].shape
    if len(channels)!=3 or channels[2]!=4 or any(
        c.shape!=channels or b.shape!=channels or c.dtype!=np.uint8 or b.dtype!=np.uint8 for c,b in pairs):
        _fault("Inverse matte requires all original composites/backgrounds on the same calibrated byte lattice")
    h,w,_=channels
    if min(h,w)<=0:
        _fault("Inverse matte has no actual shared projected canvas")
    # Keep one retained RGBA, and budget all simultaneously live integer
    # candidates and support predicates before opening each bounded stripe.
    rows=min(h,32,max(1,(1<<14)//w))
    result_bytes=h*w*4
    scratch=rows*w*(176+88*len(pairs))+8192
    budget.charge(reserve=result_bytes+scratch)
    ok=False
    def ceildiv(n,d):
        return -((-n)//d)
    try:
        rgba=np.empty(channels,dtype=np.uint8)
        hold_diff=[False]*len(fit)
        known_ink=unknown_ink=0
        for start in range(0,h,rows):
            stop=min(h,start+rows)
            area=(stop-start)*w
            budget.charge(work=area*(96+len(pairs)**2*44))
            if any(np.any(a[start:stop,:,3]!=255) for pair in pairs for a in pair):
                _fault("Inverse matte composites and backgrounds must prove opaque input alpha")
            measured=[(c[start:stop,:,:3].astype(np.int32),b[start:stop,:,:3].astype(np.int32)) for c,b in fit]
            low=np.zeros((stop-start,w),dtype=np.int32)
            high=np.full((stop-start,w),255,dtype=np.int32)
            contrast=np.zeros_like(low,dtype=bool)
            for (c,b),(z,e) in combinations(measured,2):
                delta=b-e
                sign=np.where(delta<0,-1,1)
                difference=(c-z)*255*sign
                width=np.abs(delta)
                supported=width>0
                contrast|=supported.any(axis=2)
                safe=np.maximum(width,1)
                # With odd denominator 255, the integer preimage radius
                # of a rounded output byte is exactly 127, never a tie.
                # Subtracting two samples gives the shared radius 254.
                lo=np.where(supported,ceildiv(difference-254,safe),0).max(axis=2)
                hi=np.where(supported,(difference+254)//safe,255).min(axis=2)
                np.maximum(low,lo,out=low);np.minimum(high,hi,out=high)
            span=high-low+1
            if np.any(~contrast) or np.any(span<=0) or np.any(span>maximum_candidates):
                _fault("Original background contrast does not admit a bounded complete foreground solution")
            choices=np.zeros_like(low,dtype=np.uint8)
            possible_ink=np.zeros_like(low,dtype=bool)
            possible_clear=np.zeros_like(low,dtype=bool)
            holdout_consistent=np.zeros_like(low,dtype=bool)
            held_composite,held_background=(im[start:stop,:,:3].astype(np.int32) for im in holdout)
            held_clear=(held_composite==held_background).all(axis=2)
            selected=rgba[start:stop]
            for offset in range(int(span.max())):
                budget.charge(work=area*(82+len(measured)*56))
                t=low+offset
                active=t<=high
                alpha=255-t
                alpha_safe=np.maximum(alpha,1)[:,:,None]
                lo=np.zeros((stop-start,w,3),dtype=np.int32)
                hi=np.full_like(lo,255)
                invisible_ok=np.ones_like(active)
                for observed,background in measured:
                    translated=255*observed-t[:,:,None]*background
                    np.maximum(lo,ceildiv(translated-127,alpha_safe),out=lo)
                    np.minimum(hi,(translated+127)//alpha_safe,out=hi)
                    invisible_ok&=(observed==background).all(axis=2)
                transparent=active&(alpha==0)&invisible_ok
                feasible=active&(alpha>0)&(lo<=hi).all(axis=2)
                possible_ink|=feasible
                possible_clear|=transparent
                # Check existential compatibility against the independent
                # experiment; keep this result OUT of the fit intervals and
                # uniqueness count. It may reject, never select a color.
                held=255*held_composite-t[:,:,None]*held_background
                held_lo=np.maximum(lo,ceildiv(held-127,alpha_safe))
                held_hi=np.minimum(hi,(held+127)//alpha_safe)
                holdout_consistent|=(transparent&held_clear)|(feasible&(held_lo<=held_hi).all(axis=2))
                singleton=feasible&(lo==hi).all(axis=2)
                unique=transparent|singleton
                first=unique&(choices==0)
                color=selected[:,:,:3]
                color[first&transparent]=0
                color[first&singleton]=lo[first&singleton]
                selected[:,:,3][first]=alpha[first]
                increment=np.where(unique,1,np.where(feasible,2,0))
                choices[:]=np.minimum(2,choices+increment)
            if np.any(choices==0) or np.any(possible_clear&possible_ink):
                _fault("Fit originals leave genuinely ambiguous or impossible foreground support")
            if minimum_known is None and np.any(choices!=1):
                _fault("Fit originals leave genuinely ambiguous or impossible foreground color/alpha")
            if np.any(~holdout_consistent):
                _fault("Reconstructed paint does not predict the exact withheld composite")
            unknown=(choices!=1)&possible_ink
            selected[unknown]=UNKNOWN_MATERIAL
            known_ink+=int((possible_ink&~unknown).sum())
            unknown_ink+=int(unknown.sum())
            for index,(_,background) in enumerate(measured):
                hold_diff[index]|=bool(np.any((background!=held_background).any(axis=2)&possible_ink))
        if not all(hold_diff):
            _fault("Held-out backdrop must independently change the foreground support relative to each fit view")
        if minimum_known is not None and (not known_ink or known_ink<minimum_known*(known_ink+unknown_ink)):
            _fault("Partial inverse layer lacks its enrolled independent paint coverage; unknown material was not promoted")
        ok=True
        return rgba,result_bytes,{"knownMaterialTexels":known_ink,"unknownMaterialTexels":unknown_ink}
    finally:
        budget.release(scratch+(0 if ok else result_bytes))
