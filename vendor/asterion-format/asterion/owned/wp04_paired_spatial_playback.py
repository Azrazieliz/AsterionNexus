"""Independent E04 source-face and optical-channel observations across real APNG/GLB."""
from fractions import Fraction
import math

from .conformance import rational
from .independent_glb import IndependentGLB, require


def observe_paired_spatial(glb,construction,decoded_frames,truth,budget):
    rows=truth["samples"]
    require(isinstance(rows,list) and 3<=len(rows)<=64,"Independently enrolled playback needs a bounded resolved phase cohort")
    journal=construction["frameJournal"]
    timeline=construction["scene"]["timeline"]
    duration=rational(timeline["duration"])
    rendering_times={rational(row["time"]) for row in journal}
    seen=set()
    reobserved=0
    offgrid=0
    tracks={}
    movement={}
    with IndependentGLB(glb,budget,**truth["glbReaderLimits"]) as independent:
        doc=independent.document
        require(len(doc["animations"])==1 and len(doc.get("skins",[]))>=1,
            "Reopened conventional film needs its actual admitted spatial carrier and animation")
        roster={node.get("name") for node in doc["nodes"] if "mesh" in node}
        require(roster==set(truth["sceneMeshNames"]),"Actual GLB changed the enrolled scene component roster")
        clip=doc["animations"][0]
        times=set()
        for track in clip["channels"]:
            clocks=independent.accessor(clip["samplers"][track["sampler"]]["input"])
            require(clocks and clocks[0]==(0.,) and Fraction(clocks[-1][0])==duration,
                "Actual carrier, optical and material clocks must retain the exact authored phase span")
            times.update(Fraction(t[0]) for t in clocks)
        for row in rows:
            when=rational(row["time"])
            require(0<=when<=duration and when not in seen,"Independent pose clocks must be distinct and within original publication")
            seen.add(when)
            offgrid+=int(when not in times and when not in rendering_times)
            decoded=independent.pose(animation=0,time=float(when),include_geometry=True)
            props=decoded.get("animatedStandardProperties",{})
            require(set(props)==set(row["standardProperties"]),"Actual independently reopened animated property roster changed")
            for path,expected in row["standardProperties"].items():
                got=props[path]
                require(len(got)==len(expected) and all(abs(x-y)<=truth["maximumFactorError"]
                        for x,y in zip(got,expected,strict=True)),"Decoded GLB timed optics or material contradict independently enrolled values")
                tracks.setdefault(path,set()).add(tuple(got))
            frame=row.get("frame")
            if frame is None:
                require(when not in rendering_times,"Unpaired phase must be an off-frame conventional observation")
                probe=None
            else:
                require(type(frame) is int and 0<=frame<len(journal) and rational(journal[frame]["time"])==when,
                    "Actual independently decoded phase is not the same native APNG journal presentation time")
                matching=[v for v in journal[frame]["sampledSurfacePointObservation"]["points"] if v["id"]==row["probe"]]
                require(len(matching)==1,"Actual native frame did not render its exact persistent source face")
                probe=matching[0]
                require(probe["component"]==row["component"] and probe["role"]==row["role"] and
                    probe["triangle"]==row["nativeFace"],"Actual renderer swapped the source component, point or oriented face")
                pixel=tuple(probe["pixel"])
                rgba=decoded_frames[frame]["selectedPixels"][pixel]
                require(pixel==tuple(row["pixel"]) and rgba==tuple(probe["actualRgba"]) and
                    all(abs(a-z)<=truth["maximumPixelChannelError"] for a,z in zip(rgba,row["calibratedRgba"],strict=True)),
                    "Actual APNG pixel differs from its native renderer and independently enrolled color witness")
            candidates=[item for item in decoded["primitives"] if doc["nodes"][item["node"]]["name"]==row["component"]
                and item["primitive"]==row["primitive"]]
            require(len(candidates)==1 and candidates[0]["mode"]==4,"Actual same GLB active primitive absent")
            item=candidates[0]
            f=row["glbFace"]
            require(type(f) is int and 0<=f<item["triangles"],"Actual conventional oriented semantic face absent")
            corners=[item["actualPositions"][i] for i in item["actualIndices"][f*3:f*3+3]]
            weights=row["barycentric"]
            require(len(weights)==3 and all(0<w<1 for w in weights) and abs(sum(weights)-1.)<=1e-12,
                "Independently authored interior material witness must use bounded barycentric coordinates")
            point=tuple(sum(w*p[axis] for w,p in zip(weights,corners,strict=True)) for axis in range(3))
            require(math.dist(point,row["calibratedWorldPointMetres"])<=truth["maximumPointErrorMetres"],
                "Reopened actual GLB animation disagrees with the independent interior material point")
            movement.setdefault(row["probe"],[]).append(point)
            if probe is not None:
                require(weights==probe["barycentric"] and math.dist(point,probe["worldPositionMetres"])<=truth["maximumPointErrorMetres"],
                    "Actual reopened GLB and decoded APNG probe disagree at the same admitted source point/time")
                reobserved+=1
            budget.charge(work=256+32*len(props))
    require(reobserved>=2 and offgrid>=1 and any(max(math.dist(p,row[0]) for p in row)>truth["minimumTravelMetres"]
        for row in movement.values()),"Qualification must contain actual moving geometry and at least one off-key phase")
    require(any(path.endswith("/perspective/yfov") and len(values)>1 for path,values in tracks.items()) and
        any(path.startswith("/materials/") and len(values)>1 for path,values in tracks.items()),
        "Qualification must exercise both actual animated perspective lens and actual animated material readback")
    return {"actualPairedFrames":reobserved,"actualOffKeyPoses":offgrid,"actualAnimatedStandardProperties":sorted(tracks)}
