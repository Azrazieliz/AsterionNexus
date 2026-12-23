"""Future D24 observer regressions. Analytic positive/adversarial inputs only."""
from copy import deepcopy
from fractions import Fraction
import math

import pytest

from asterion.owned.contracts import Budget, OwnedFault
from asterion.owned.wp04_flat_motion_execution_observation import observe_flat_motion_execution


def _case():
    roles = {
        "hair": {"period":2,"amplitude":6,"region":"hair region","driver":"hair-displacement",
                 "operation":"sample-hair","points":[[3.,3.],[1.,0.],[5.,0.]],"layer":3},
        "ribbon": {"period":3,"amplitude":4,"region":"ribbon region","driver":"ribbon-displacement",
                   "operation":"sample-ribbon","points":[[0.,0.],[8.,0.],[0.,6.]],"layer":2},
    }
    source_sha = "f"*64
    files = {role:{"namespace":f"actual-{role}","revision":f"{i+1:x}"*64,"profile":"K06"}
             for i,role in enumerate(roles)}
    files["animation"] = {"namespace":"actual-planar","revision":"e"*64,"profile":"E04"}
    closure = {role:{"namespace":r["namespace"],"revision":r["revision"],"closureDigest":"a"*64}
               for role,r in files.items()}
    pixel_probes = {"reveal":{"frame":10,"point":[2,1],"occludedRgba":[10,20,30,255]}}
    truth = {"motion":"/result/motion","pixelTolerance":1e-8,"velocityTolerance":1e-8,"roles":{}}
    clock = [dict(numerator=t.numerator,denominator=t.denominator) for t in (Fraction(k,20) for k in range(121))]
    artwork = {"frame":"artwork:"+source_sha,"sourceSha256":source_sha,"originalPixelsUnchanged":True,"regions":[]}
    sampled = {"times":clock,"duration":[6,1],"frameCount":120,"duplicatePlaybackEndpoint":False,"calls":[],"fields":[]}
    solved = {"frames":[],"sourceClock":clock,"converged":True,"endpointIsObservation":True}
    for i,(role,spec) in enumerate(roles.items()):
        pin = {"namespace":files[role]["namespace"],"revision":files[role]["revision"],"object":"native:"+role}
        omega=math.tau/spec["period"]
        samples=[{"time":tick,"value":[spec["amplitude"]*math.sin(omega*k/20),0.],
                  "derivative":[spec["amplitude"]*omega*math.cos(omega*k/20),0.]}
                 for k,tick in enumerate(clock)]
        field = {"id":spec["driver"],"source":pin,"effect":"displacement","units":"px","frame":artwork["frame"],"samples":samples,
                 "nativeDriver":{"retarget":{"valueKind":"offset"}}}
        sampled["calls"].append({"pin":pin,"source":{**pin,"operation":spec["operation"]},"sampleCallIndex":i,
            "invocation":{"result":{"source":pin,"state":"native-sampled-fields","clock":{"times":clock},"fields":[field]}},
            "choices":[{"driver":spec["driver"],"choice":{"period":[spec["period"],1]}}]})
        sampled["fields"].append({**deepcopy(field),"sampleCallIndex":i,"mapping":{"region":spec["region"],"targetPoints":[]}})
        artwork["regions"].append({"id":spec["region"],"frame":artwork["frame"],"layer":spec["layer"],"opacity":1.,
            "units":"px","velocityUnits":"px/s","pointOffset":3*i,"anchors":[0],
            "points":[{"position":p} for p in spec["points"]],"faces":[[0,1,2]]})
        pixel_probes[role]={"anchor":spec["points"][0],"tip":spec["points"][1],"axis":[1.,0.]}
        truth["roles"][role]={"operation":spec["operation"],"driver":spec["driver"],"region":spec["region"],
                             "anchorPoint":0,"tipPoint":1}
    for k in range(121):
        points, velocity = [],[]
        for role,spec in roles.items():
            omega=math.tau/spec["period"]
            offset=spec["amplitude"]*math.sin(omega*k/20)
            speed=spec["amplitude"]*omega*math.cos(omega*k/20)
            for i,(x,y) in enumerate(spec["points"]):
                active=i==1 or (i==2 and role=="hair")
                points.append([x+offset if active else x,y])
                velocity.extend((speed if active else 0.,0.))
        solved["frames"].append({"points":points,"velocity":velocity,"coordinates":[n for q in points for n in q]})
    motion = {"artwork":artwork,"sampled":sampled,"solved":solved}
    native = {"files":files,"steps":{"animate":{"result":{"result":{"motion":motion}}}},
              "receiversBefore":closure,"receiversAfter":deepcopy(closure),"receiverUnchanged":True}
    return native,source_sha,pixel_probes,truth,motion


def test_d24_actual_native_source_regions_endpoints_and_independent_visibility_bound_to_accepted_plate():
    native,source,probes,truth,_ = _case()
    budget=Budget(1<<20,500_000,0)
    actual=observe_flat_motion_execution(native,source,probes,truth,budget)
    assert actual["actualNative2DSourceSha256"]==source
    assert actual["observedPlaybackTicks"]==120 and actual["observedSeparateSeam"]
    assert actual["actualPlanarMotionSources"]["hair"]["periodSeconds"]==2
    assert actual["actualPlanarMotionSources"]["ribbon"]["periodSeconds"]==3
    assert actual["actualOriginalAndPosedOcclusionRays"]==[
        ["ribbon region","hair region"],["ribbon region","hair region"],["ribbon region"]]
    assert budget.reservations==0


@pytest.mark.parametrize("flaw",["different-plate","source-replaced","different-field","swapped-region","same-revision-change",
                                "late-anchor","wrong-slope","in-between-motion","source-values","rerouted-values",
                                "occlusion-removed","encoded-endpoint","3d-enrolled"])
def test_d24_rejects_incorrect_native_source_motion_and_occlusion_even_with_claimed_success(flaw):
    native,source,probes,truth,motion = _case()
    if flaw=="different-plate":
        source="c"*64
    elif flaw=="source-replaced":
        motion["sampled"]["calls"][1]["invocation"]["result"]["source"] = motion["sampled"]["calls"][0]["pin"]
    elif flaw=="different-field":
        motion["sampled"]["calls"][1]["invocation"]["result"]["fields"][0]["id"] = "unused"
    elif flaw=="swapped-region":
        motion["sampled"]["fields"][1]["mapping"]["region"] = "hair region"
    elif flaw=="same-revision-change":
        native["receiversAfter"]["ribbon"]["closureDigest"]="d"*64
    elif flaw=="late-anchor":
        motion["solved"]["frames"][100]["points"][0][0]+=.5
        motion["solved"]["frames"][100]["coordinates"][0]+=.5
    elif flaw=="wrong-slope":
        motion["solved"]["frames"][-1]["velocity"][2]=0.
    elif flaw=="in-between-motion":
        motion["solved"]["frames"][8]["points"][1][0]-=1.
        motion["solved"]["frames"][8]["coordinates"][2]-=1.
    elif flaw=="source-values":
        motion["sampled"]["calls"][1]["invocation"]["result"]["fields"][0]["samples"][79]["value"][0]+=1.
        motion["sampled"]["fields"][1]["samples"][79]["value"][0]+=1.
    elif flaw=="rerouted-values":
        motion["sampled"]["fields"][1]["samples"][79]["value"][0]+=1.
    elif flaw=="occlusion-removed":
        motion["artwork"]["regions"][0]["layer"]=1
    elif flaw=="encoded-endpoint":
        motion["sampled"]["duplicatePlaybackEndpoint"]=True
    else:
        native["files"]["mesh"]={"namespace":"mesh","revision":"a"*64,"profile":"E03"}
    budget=Budget(1<<20,500_000,0)
    with pytest.raises(OwnedFault):
        observe_flat_motion_execution(native,source,probes,truth,budget)
    assert budget.reservations==0
