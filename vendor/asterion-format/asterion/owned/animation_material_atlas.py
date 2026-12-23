"""Reconcile independently validated E04 view paints in material coordinates.

The atlas remains inferred. It joins only views with measured two-dimensional
overlap, keeps contradictory texels unresolved, and carries actual view
membership to the runtime filter so a seam never invents an unproved tap.
"""
from __future__ import annotations

from collections import defaultdict
from hashlib import sha256
import json

from .contracts import OwnedFault


def _fail(detail):
    raise OwnedFault("invalid_inferred_material_atlas",detail)


def validate_atlas_policy(policy):
    if (not isinstance(policy,dict) or set(policy)!={"schema","maximumViewsPerMaterial","maximumAtlasSamples",
            "minimumAgreeingOverlapTexels","maximumPremultipliedDifference"}
            or policy["schema"]!="asterion.native-inferred-material-atlas-policy/1"
            or type(policy["maximumViewsPerMaterial"]) is not int or not 2<=policy["maximumViewsPerMaterial"]<=8
            or type(policy["maximumAtlasSamples"]) is not int or not 1<=policy["maximumAtlasSamples"]<=1_048_576
            or type(policy["minimumAgreeingOverlapTexels"]) is not int or not 4<=policy["minimumAgreeingOverlapTexels"]<=65536
            or type(policy["maximumPremultipliedDifference"]) not in (int,float)
            or not 0<policy["maximumPremultipliedDifference"]<=0.25):
        _fail("Material atlas needs signed related-view, sample, and overlap agreement bounds")
    return policy


def _extract(tile,x,y):
    ox,oy,width,height=tile["sourceRect"]
    if not (ox<=x<ox+width and oy<=y<oy+height):
        return None
    plane=width*height
    i=(y-oy)*width+x-ox
    if not tile["support"][i]:
        return None
    values=tile["values"]
    alpha=(values[3*plane+i]+1.)*0.5 if tile["channels"]==4 else 1.
    edge=1+min(x-ox,y-oy,ox+width-1-x,oy+height-1-y,8)
    return (values[i]*alpha,values[plane+i]*alpha,values[2*plane+i]*alpha,alpha),edge


def _close(a,b,tolerance):
    return all(abs(p-q)<=tolerance for p,q in zip(a,b,strict=True))


def _companion_overlap(first,second,policy,budget):
    left=first["pins"]["capture"]
    right=second["pins"]["capture"]
    if left["mediaSha256"]==right["mediaSha256"] or left["evidenceRoot"]==right["evidenceRoot"]:
        # Two views of one actual byte original cannot establish a second
        # independent capture's appearance or justify a seam crossing.
        return 0
    a,b,w,h=first["sourceRect"]
    c,d,i,j=second["sourceRect"]
    x0=max(a,c);x1=min(a+w,c+i);y0=max(b,d);y1=min(b+h,d+j)
    if x0>=x1 or y0>=y1:
        return 0
    count=0; origin=None; axis=None; area=False
    for y in range(y0,y1):
        budget.charge(work=32*(x1-x0))
        for x in range(x0,x1):
            A=_extract(first,x,y);B=_extract(second,x,y)
            if A is None or B is None or not _close(A[0],B[0],policy["maximumPremultipliedDifference"]):
                continue
            count+=1
            if origin is None:
                origin=x,y
            elif axis is None:
                axis=x-origin[0],y-origin[1]
            elif axis[0]*(y-origin[1])!=axis[1]*(x-origin[0]):
                area=True
    # Collinear contact, one matching landmark, or adjacency of cropped
    # rectangles does not establish a continuous shared observation.
    return count if area and count>=policy["minimumAgreeingOverlapTexels"] else 0


def _make_component(tiles,joins,maximum,policy,budget):
    x0=min(t["sourceRect"][0] for t in tiles)
    y0=min(t["sourceRect"][1] for t in tiles)
    x1=max(t["sourceRect"][0]+t["sourceRect"][2] for t in tiles)
    y1=max(t["sourceRect"][1]+t["sourceRect"][3] for t in tiles)
    width=x1-x0;height=y1-y0
    base=tiles[0]
    channels=base["channels"]
    plane=width*height
    count=plane*(channels+2)
    if count>maximum:
        _fail("Connected material atlas exceeds its separately signed aggregate extent")
    budget.charge(reserve=count*40)
    try:
        values=[0.]* (plane*channels)
        support=[False]*plane
        membership=[0]*plane
        worst=0.; disagreement=0; confirmed=0
        for y in range(y0,y1):
            budget.charge(work=width*(32*len(tiles)+4*len(tiles)**2))
            for x in range(x0,x1):
                at=(y-y0)*width+x-x0
                present=[(view,p) for view,tile in enumerate(tiles) if (p:=_extract(tile,x,y)) is not None]
                if not present:
                    continue
                colors=[p[0] for _,p in present]
                offset=max(max(values)-min(values) for values in zip(*colors,strict=True))
                if offset>policy["maximumPremultipliedDifference"]:
                    disagreement+=1
                    continue
                weight=sum(p[1] for _,p in present)
                observed=[sum(p[0][i]*p[1] for _,p in present)/weight for i in range(4)]
                alpha=observed[3]
                if alpha<=0.:
                    continue
                support[at]=True
                membership[at]=sum(1<<index for index,_ in present)
                confirmed+=1
                worst=max(worst,offset)
                for c in range(channels):
                    value=2.*alpha-1. if c==3 else observed[c]/alpha
                    values[c*plane+at]=max(-1.,min(1.,value))
        if not confirmed:
            _fail("No qualified source support remains after comparing the registered views")
        ids=[t["chartId"] for t in tiles]
        identity=sha256(json.dumps([base["artworkSha256"],base["region"],base["originalOccluder"],ids],
                                   separators=(",",":"),ensure_ascii=False).encode()).hexdigest()
        return {**{k:base[k] for k in ("artworkSha256","region","originalOccluder","channels")},
                "chartId":"view-atlas:"+identity,"sourceRect":[x0,y0,width,height],"values":values,"support":support,
                "pins":{f"{tile['chartId']}:{role}":pin for tile in tiles for role,pin in tile["pins"].items()},
                "membership":membership,"sourceViewIds":ids,"observedCoverage":confirmed/plane,
                "maximumHeldOutDifference":max(t["maximumHeldOutDifference"] for t in tiles),
                "maximumViewDisagreement":worst,"conflictingTexels":disagreement,
                "sourceTransform":{"method":"verified-overlap-inferred-view-atlas","acceptedOverlap":joins,
                                   "memberTransforms":[t["sourceTransform"] for t in tiles]}}
    except BaseException:
        budget.release(count*40)
        raise


def assemble_inferred_atlas(tiles,policy,budget):
    by_domain=defaultdict(list)
    for tile in tiles:
        budget.charge(work=1)
        by_domain[tuple(tile[k] for k in ("artworkSha256","region","originalOccluder","channels"))].append(tile)
    output=[]; created=[]
    remaining=policy["maximumAtlasSamples"]
    try:
        for entries in by_domain.values():
            if len(entries)>policy["maximumViewsPerMaterial"]:
                _fail("Registered view population exceeds its material-lattice scope")
            entries=sorted(entries,key=lambda r:r["chartId"])
            neighbours=[set() for _ in entries]
            measured=[]
            for i,first in enumerate(entries):
                for j,second in enumerate(entries[i+1:],start=i+1):
                    overlap=_companion_overlap(first,second,policy,budget)
                    if overlap:
                        neighbours[i].add(j);neighbours[j].add(i)
                        measured.append((i,j,overlap))
            unresolved=set(range(len(entries)))
            while unresolved:
                pending=[min(unresolved)]
                group=set()
                while pending:
                    n=pending.pop()
                    if n not in group:
                        group.add(n)
                        pending.extend(neighbours[n]-group)
                unresolved-=group
                if len(group)==1:
                    output.append(entries[next(iter(group))])
                    continue
                members=[entries[i] for i in sorted(group)]
                captures=[tile["pins"]["capture"] for tile in members]
                if any(len({v[key] for v in captures})!=len(members) for key in ("evidenceRoot","mediaSha256")):
                    _fail("A transitive atlas overlap cannot count aliases of the same captured bytes as distinct views")
                links=[{"views":[entries[i]["chartId"],entries[j]["chartId"]],"agreeingTexels":overlap}
                       for i,j,overlap in measured if i in group and j in group]
                tile=_make_component(members,links,remaining,policy,budget)
                created.append(tile)
                remaining-=len(tile["values"])+len(tile["support"])+len(tile["membership"])
                output.append(tile)
        if len({tile["chartId"] for tile in output})!=len(output):
            _fail("A derived atlas conflicts with an existing material chart identity")
        return sorted(output,key=lambda t:t["chartId"])
    except BaseException:
        for tile in created:
            budget.release((len(tile["values"])+len(tile["support"])+len(tile["membership"]))*40)
        raise
