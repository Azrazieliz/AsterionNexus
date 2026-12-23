"""Recover measured artwork material visibility from its admitted rest geometry.

Rasterize exact signed planar faces through a sparse row sweep, following the
actual layer order and opacity. Unknown or conflicting foreground is never
treated as direct underlying observation.
"""
from __future__ import annotations

from collections import Counter, defaultdict
from fractions import Fraction
import heapq
import math

from .contracts import OwnedFault


def _fail(detail):
    raise OwnedFault("unresolved_original_layer_visibility",detail)


def _signed_point(value):
    if (not isinstance(value,list) or len(value)!=2 or
            any(type(x) not in (int,float) or not -(2**31)<=x<2**31 for x in value)):
        _fail("Original visibility requires bounded exact numeric E04 vertex positions")
    return tuple(Fraction(v) for v in value)


def _faces(artwork,rect,budget):
    if (not isinstance(artwork,dict) or artwork.get("schema")!="asterion.artwork-motion/1"
            or not isinstance(artwork.get("regions"),list) or not 1<=len(artwork["regions"])<=4096):
        _fail("Visibility recovery must reopen an acquired authored E04 artwork")
    start=defaultdict(list);end=defaultdict(list); used_region=set();faces=[]
    x0,y0,width,height=rect
    total=0
    for region in artwork["regions"]:
        budget.charge(work=1)
        if (not isinstance(region,dict) or not isinstance(region.get("id"),str)
                or not 0<len(region["id"].encode("utf-8"))<=256 or region["id"] in used_region
                or type(region.get("layer")) is not int or not 0<=region["layer"]<2**64
                or type(region.get("opacity")) not in (int,float) or not 0<=region["opacity"]<=1
                or not isinstance(region.get("points"),list) or not isinstance(region.get("faces"),list)
                or len(region["points"])>65536 or not region["faces"]):
            _fail("Original artwork geometry is missing a native layer order, face array or opacity")
        used_region.add(region["id"])
        total+=len(region["faces"])
        if total>65536:
            _fail("Original artwork visibility exceeds the admitted face population")
        if region["opacity"]==0:
            continue
        coords=[]
        for vertex in region["points"]:
            budget.charge(work=4)
            if not isinstance(vertex,dict):
                _fail("An original layer vertex is incomplete")
            coords.append(_signed_point(vertex.get("position")))
        for indices in region["faces"]:
            budget.charge(work=32)
            if (not isinstance(indices,list) or len(indices)!=3 or any(type(i) is not int or not 0<=i<len(coords) for i in indices)
                    or len(set(indices))!=3):
                _fail("An original layer face has invalid incidence")
            triangle=[coords[i] for i in indices]
            a,b,c=triangle
            area=(b[0]-a[0])*(c[1]-a[1])-(b[1]-a[1])*(c[0]-a[0])
            if not area:
                _fail("Degenerate source artwork cannot establish an ownership mask")
            if area<0:
                triangle[1],triangle[2]=triangle[2],triangle[1]
            first=max(y0,math.ceil(min(v[1] for v in triangle)))
            last=min(y0+height-1,math.floor(max(v[1] for v in triangle)))
            if first>last or min(v[0] for v in triangle)>x0+width-1 or max(v[0] for v in triangle)<x0:
                continue
            edges=[(p[0],p[1],q[0]-p[0],q[1]-p[1]) for p,q in zip(triangle,triangle[1:]+triangle[:1],strict=True)]
            identity=len(faces)
            faces.append((edges,region["layer"],region["id"],region["opacity"]))
            start[first].append(identity)
            end[last+1].append(identity)
    return faces,start,end


def _interval(edges,y,lo,hi):
    for x0,y0,dx,dy in edges:
        if not dy:
            if dx*(y-y0)<0:
                return None
            continue
        bound=x0+dx*(y-y0)/dy
        if dy>0:
            hi=min(hi,math.floor(bound))
        else:
            lo=max(lo,math.ceil(bound))
        if hi<lo:
            return None
    return lo,hi+1


def raster_visible_ownership(artwork,owner,rect,pixels,budget):
    x0,y0,width,height=rect
    if x0+width>pixels.shape[1] or y0+height>pixels.shape[0]:
        _fail("Artwork visibility chart leaves its actual original image extent")
    regions=artwork.get("regions") if isinstance(artwork,dict) else None
    if not isinstance(regions,list) or len(regions)>4096:
        _fail("Visibility recovery lacks a bounded original geometry roster")
    count=0;vertices=0
    for region in regions:
        budget.charge(work=1)
        faces=region.get("faces") if isinstance(region,dict) else None
        points=region.get("points") if isinstance(region,dict) else None
        if not isinstance(faces,list) or not isinstance(points,list):
            _fail("Original region needs actual points and faces")
        count+=len(faces);vertices+=len(points)
        if count>65536 or vertices>262144:
            _fail("Actual original visibility geometry exceeds its admitted extent")
    setup=count*4096+vertices*256+width*64
    retained=width*height
    budget.charge(reserve=setup+retained)
    try:
        geometry,starts,stops=_faces(artwork,rect,budget)
        active=set()
        mask=bytearray(retained)
        seen=0
        for y in range(y0,y0+height):
            active.difference_update(stops.get(y,()))
            active.update(starts.get(y,()))
            if not active:
                continue
            budget.charge(work=len(active)*48)
            events=defaultdict(list)
            for identity in active:
                edges,layer,region,opacity=geometry[identity]
                bounds=_interval(edges,y,x0,x0+width-1)
                if bounds is not None:
                    left,right=bounds
                    events[left].append((layer,region,opacity,1))
                    events[right].append((layer,region,opacity,-1))
            budget.charge(work=len(events)*max(1,len(events).bit_length()))
            stack={}
            queue=[]
            previous=x0
            for x in sorted(events):
                while queue and -queue[0] not in stack:
                    heapq.heappop(queue)
                if x>previous and queue and stack[-queue[0]].keys()=={(owner,1.)}:
                    budget.charge(work=x-previous)
                    # Original alpha is an actual independent observation.
                    # Geometric support alone cannot qualify transparent paint.
                    alpha=pixels[y,previous:x,3]
                    at=(y-y0)*width+previous-x0
                    admitted=bytes(int(v)==255 for v in alpha)
                    mask[at:at+x-previous]=admitted
                    seen+=sum(admitted)
                for layer,region,opacity,delta in events[x]:
                    if layer not in stack:
                        stack[layer]=Counter()
                        heapq.heappush(queue,-layer)
                    pair=region,opacity
                    stack[layer][pair]+=delta
                    if not stack[layer][pair]:
                        del stack[layer][pair]
                    if not stack[layer]:
                        del stack[layer]
                previous=x
        if not seen:
            _fail("Authentic original geometry and opacity yield no observed material ownership")
        return mask,retained
    except BaseException:
        budget.release(retained)
        raise
    finally:
        budget.release(setup)
