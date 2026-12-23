"""Future independent D09 original depth and active GLB counterexamples."""
from copy import deepcopy
from hashlib import sha256
import json

import pytest

from asterion.owned.contracts import Budget, OwnedFault
from asterion.owned.wp04_depth_observation import observe_depth_reconstruction


def case(defect=None):
    captures=[]
    states={}
    for index,name in enumerate(("fit","heldout")):
        fit=name=="fit"
        width,height=(373,241) if fit else (1,1)
        n=width*height
        depth=.8 if fit else 1.2
        camera=[[400,0,320,0],[0,400,240,0],[0,0,1,0]] if fit else (
            [[-1,0,0,0],[0,1,0,0],[0,0,-1,2]] if defect!="same-side" else
            [[1,0,0,0],[0,1,0,0],[0,0,1,-1.6]])
        work="same" if defect=="leakage" else "work-"+name
        record={"schema":"asterion.depth-observations/1","imageOrigin":"top-left-pixel-centers",
            "depthConvention":"projective-denominator","lengthUnit":"m","frame":"world",
            "measurementState":"source-asserted-measured","calibration":{"original":True},
            "sourceGroup":"capture-"+name,"independentPartition":{"role":name,"sourceWork":work,"captureLineage":["lineage-"+name]},
            "width":width,"height":height,"projection":camera,"depth":[depth]*n,"valid":[True]*n,"sigma":[.01]*n}
        raw=json.dumps(record,separators=(",",":")).encode()
        step=f"depth:{index}" if fit else "depth"
        states[step]={"result":{"bytes":list(raw)},"observation":{"operation":"nativeResourceRead"}}
        pin=sha256(raw).hexdigest()
        captures.append({"step":step,"pointer":"/bytes","sha256":pin,"role":name,
                         "rays":[{"pixel":[372,240] if fit else [0,0],"component":"eyelet"}]})
    mesh={"actualPositions":[[-1.,-1.,.8],[1.,-1.,.8],[0.,1.,.8]],"actualIndices":[0,1,2],"node":0,"mode":4}
    decoded={"document":{"nodes":[{"name":"eyelet"},{"name":"decoy"}]},"poses":[{"primitives":[mesh]}]}
    if defect=="occluded":
        decoy=deepcopy(mesh)
        decoy["actualPositions"]=[[-1.,-1.,1.1],[1.,-1.,1.1],[0.,1.,1.1]]
        decoy["node"]=1
        decoded["poses"][0]["primitives"].append(decoy)
    return {"steps":states},decoded,{"frame":"world","captures":captures,"maximumBytes":2<<20,
        "maximumPixels":100_000,"maximumTriangles":4,"maximumRayTests":20,"sigmaLimit":2.}


def test_d09_backprojects_real_measured_original_and_uses_opposite_first_hit():
    original,decoded,truth=case()
    result=observe_depth_reconstruction(original,decoded,truth,Budget(1<<28,12_000_000,0))
    assert result["actualWorkedBackProjectionMetres"] == pytest.approx([.104,0.,.8],abs=1e-14)
    assert result["heldoutFirstHits"] == result["fitFirstHits"] == 1


@pytest.mark.parametrize("defect",("leakage","occluded","same-side","changed-bytes"))
def test_d09_rejects_relabelled_shifted_or_unobserved_original_support(defect):
    original,decoded,truth=case(defect)
    if defect=="changed-bytes":
        original["steps"]["depth"]["result"]["bytes"][0]=0
    with pytest.raises(OwnedFault):
        observe_depth_reconstruction(original,decoded,truth,Budget(1<<28,12_000_000,0))


def test_d09_original_depth_cannot_be_substituted_to_force_a_hidden_alternative():
    from asterion.owned.wp04_depth_observation import observe_hidden_alternatives
    data={"mode":"local-hidden-wall-offset-with-fixed-measured-faces","canonicalFact":False,
          "selectionAuthority":"unresolved","selectedOffsetMetres":None,"selectionCaptures":[],
          "compatibleCount":2,"candidateOffsets":[{"offsetMetres":.04,"state":"compatible"},{"offsetMetres":.07,"state":"compatible"}]}
    pending={"exportAvailable":False,"reconstructionStatus":"provisional-hidden-completion",
             "hiddenCompletionStudies":[{"component":"eyelet","study":data}]}
    resolved={"hiddenCompletionStudies":deepcopy(pending["hiddenCompletionStudies"])}
    study=resolved["hiddenCompletionStudies"][0]["study"]
    study.update(selectionAuthority="bounded-original-selection-comparison",selectedOffsetMetres=.04,compatibleCount=1,
                 selectionCaptures=[{"sha256":"held-out-pin","partition":"heldout"}])
    study["candidateOffsets"][1]["state"]="incompatible-selection-originals"
    native={"steps":{"reconstruct:0":{"result":{"geometry":pending}},"reconstruct":{"result":{"geometry":resolved}}}}
    reference={"provisionalStep":"reconstruct:0","provisional":"/geometry","resolved":"/geometry","component":"eyelet"}
    sources=[{"role":"heldout","sha256":"held-out-pin"}]
    result=observe_hidden_alternatives(native,reference,sources,Budget(1<<20,10_000,0))
    assert result["actualCompatibleBefore"]==2 and result["actualCompatibleAfter"]==1
    assert result["unobservedGeometryPromotedToCanonical"] is False
    study["selectionCaptures"][0]["sha256"]="unseen"
    with pytest.raises(OwnedFault):
        observe_hidden_alternatives(native,reference,sources,Budget(1<<20,10_000,0))


@pytest.mark.parametrize("defect",(None,"entered","unknown","occupied-end","duplicate","no-heldout"))
def test_d09_reopens_the_original_free_depth_channel_independently_of_return_witnesses(defect):
    original,decoded,truth=case()
    heldout=truth["captures"][1]
    row=json.loads(bytes(original["steps"]["depth"]["result"]["bytes"]))
    row.update(width=2,depth=[1.2,1.2],valid=[True,True],sigma=[.01,.01],
               freeDepth=[None,1.15])
    if defect=="unknown":
        row["freeDepth"][1]=None
    if defect=="occupied-end":
        row["freeDepth"][1]=1.20
    raw=json.dumps(row,separators=(",",":")).encode()
    original["steps"]["depth"]["result"]["bytes"]=list(raw)
    heldout["sha256"]=sha256(raw).hexdigest()
    truth["freeSpaceSigmaMargin"]=3.
    if defect!="no-heldout":
        heldout["freeSpacePixels"]=[[1,0],[1,0]] if defect=="duplicate" else [[1,0]]
    if defect=="entered":
        # Camera moves toward -z, and the certified ray at (1,0)
        # intersects this plate at t=.9 and x=-.9. The original
        # nominated (0,0) first hit remains the distinct eyelet.
        decoy={"actualPositions":[[-1.2,-.25,1.1],[-.65,-.25,1.1],[-.9,.25,1.1]],
               "actualIndices":[0,1,2],"node":1,"mode":4}
        decoded["poses"][0]["primitives"].append(decoy)
    if defect is None:
        report=observe_depth_reconstruction(original,decoded,truth,Budget(1<<28,12_000_000,0))
        assert report["originalHeldoutFreeSpaceRays"]==1
        assert report["minimumOriginalCertifiedFreeDepth"]==1.15
    else:
        with pytest.raises(OwnedFault):
            observe_depth_reconstruction(original,decoded,truth,Budget(1<<28,12_000_000,0))


@pytest.mark.parametrize("defect",(None,"same-topology","changed-recipe","awaiting","altered-signature","another-partition"))
def test_d09_reconstructs_real_signed_topology_candidate_family_without_scalar_aliases(defect):
    from asterion.owned.wp04_depth_observation import observe_hidden_alternatives
    study={"mode":"local-hidden-topology-patches-with-fixed-measured-faces","canonicalFact":False,
           "recipe":{"schema":"asterion.hidden-solid-cavity-families/1","alternatives":[
               {"id":"solid","triangles":[[0,1,2]]},{"id":"void","triangles":[[1,2,3]]}],"selectionDepthSources":[]},
           "selectionAuthority":"unresolved","selectedCandidate":None,"selectionCaptures":[],"compatibleCount":2,
           "candidateAlternatives":[{"id":"solid","state":"compatible","topology":[1,0,0],"cavityCount":0},
               {"id":"void","state":"compatible-awaiting-independent-cavity-originals","topology":[2,0,0],"cavityCount":1}]}
    if defect=="same-topology":
        study["candidateAlternatives"][0].update(topology=[2,0,0],cavityCount=1)
    pending={"exportAvailable":False,"reconstructionStatus":"provisional-hidden-completion",
             "hiddenCompletionStudies":[{"component":"eyelet","study":study}]}
    resolved={"hiddenCompletionStudies":deepcopy(pending["hiddenCompletionStudies"])}
    selected=resolved["hiddenCompletionStudies"][0]["study"]
    selected.update(selectedCandidate="void",compatibleCount=1,selectionAuthority="bounded-original-selection-comparison",
                    selectionCaptures=[{"sha256":"heldout-a","partition":"heldout"},{"sha256":"heldout-b","partition":"heldout"}])
    selected["recipe"]["selectionDepthSources"]=[2,3]
    selected["candidateAlternatives"][0]["state"]="incompatible-selection-originals"
    selected["candidateAlternatives"][1]["state"]="compatible"
    if defect=="changed-recipe":
        selected["recipe"]["alternatives"][1]["triangles"]=[[1,4,3]]
    if defect=="awaiting":
        selected["candidateAlternatives"][1]["state"]="compatible-awaiting-independent-cavity-originals"
    if defect=="altered-signature":
        selected["candidateAlternatives"][1]["topology"]=[2,1,0]
    if defect=="another-partition":
        selected["selectionCaptures"][1]["partition"]="fit"
    native={"steps":{"reconstruct:0":{"result":{"geometry":pending}},"reconstruct":{"result":{"geometry":resolved}}}}
    truth={"provisionalStep":"reconstruct:0","provisional":"/geometry","resolved":"/geometry","component":"eyelet"}
    sources=[{"role":"heldout","sha256":"heldout-a"},{"role":"heldout","sha256":"heldout-b"}]
    if defect is None:
        result=observe_hidden_alternatives(native,truth,sources,Budget(1<<20,10_000,0))
        assert result["selectedBoundedCandidate"]=="void" and result["observedCandidateCavityCount"]==1
        actual={"independentlyObservedCavityShells":[{"component":"eyelet","decodedShellId":4,"originals":["heldout-a","heldout-b"]}]}
        assert observe_hidden_alternatives(native,truth,sources,Budget(1<<20,10_000,0),depth_report=actual)==result
        actual["independentlyObservedCavityShells"][0]["originals"][1]="other-camera"
        with pytest.raises(OwnedFault):
            observe_hidden_alternatives(native,truth,sources,Budget(1<<20,10_000,0),depth_report=actual)
    else:
        with pytest.raises(OwnedFault):
            observe_hidden_alternatives(native,truth,sources,Budget(1<<20,10_000,0))


@pytest.mark.parametrize("defect",(None,"material","outside","wrong-boundary","open-void"))
def test_d09_cavity_replay_uses_actual_oriented_decoded_triangles_and_material_free_origin(defect):
    from fractions import Fraction
    from asterion.owned.wp04_depth_observation import _cavity_first_hit, _oriented_shells
    def tetra(low,length,flip):
        points=[(low,low,low),(low+length,low,low),(low,low+length,low),(low,low,low+length)]
        # Outward face order for the exterior.
        indices=[(0,2,1),(0,1,3),(0,3,2),(1,2,3)]
        return [tuple(tuple(map(Fraction,points[n])) for n in ((a,c,b) if flip else (a,b,c))) for a,b,c in indices]
    part=tetra(0,12,False)+tetra(1,3,True)
    if defect=="open-void":
        part.pop()
    elif defect=="wrong-boundary":
        part=tetra(0,12,False)+tetra(1,3,False)
    origin=tuple(map(Fraction,(1.5,1.5,1.5) if defect not in {"material","outside"} else
                            ((.5,.5,.5) if defect=="material" else (-1,-1,-1))))
    heading=(1,Fraction(1,4),Fraction(1,8))
    budget=Budget(1<<24,500_000,0)
    def verify():
        component,shells=_oriented_shells(list(enumerate(part)),budget)
        return _cavity_first_hit(origin,heading,"eyelet",[("eyelet",f) for f in part],component,shells,
                                 lambda: budget.charge(work=512))
    if defect is None:
        shell,depth=verify()
        assert shell==4 and depth==Fraction(12,11)
    else:
        with pytest.raises(OwnedFault):
            verify()


def test_d09_laminar_material_island_observes_adjacent_void_and_exact_reopened_forest():
    from fractions import Fraction
    from asterion.owned.wp04_depth_observation import _cavity_first_hit,_laminar_shell_forest,_oriented_shells
    def tetra(low,length,flip):
        points=[(low,low,low),(low+length,low,low),(low,low+length,low),(low,low,low+length)]
        indices=[(0,2,1),(0,1,3),(0,3,2),(1,2,3)]
        return [tuple(tuple(map(Fraction,points[n])) for n in ((a,c,b) if flip else (a,b,c))) for a,b,c in indices]
    faces=tetra(0,12,False)+tetra(1,3,True)+tetra(Fraction(9,5),Fraction(7,20),False)
    budget=Budget(1<<24,800_000,0)
    charge=lambda:budget.charge(work=512)
    component,shells=_oriented_shells(list(enumerate(faces)),budget)
    parents,original=_laminar_shell_forest(shells,charge,budget)
    assert parents=={0:None,4:0,8:4}
    void=(Fraction(8,5),Fraction(19,10),Fraction(19,10))
    found=_cavity_first_hit(void,(1,0,0),"eyelet",[("eyelet",f) for f in faces],component,shells,charge,
                            role="positive-material-island",parents=parents)
    assert found==(8,Fraction(1,5))
    _,reordered=_oriented_shells(list(enumerate(reversed(faces))),budget)
    assert _laminar_shell_forest(reordered,charge,budget)[1]==original
    _,without_island=_oriented_shells(list(enumerate(faces[:8])),budget)
    assert _laminar_shell_forest(without_island,charge,budget)[1]!=original
    with pytest.raises(OwnedFault):
        _cavity_first_hit(void,(1,0,0),"eyelet",[("eyelet",f) for f in faces],component,shells,charge,
                          role="negative-cavity",parents=parents)


def test_d09_original_free_depth_detects_closed_coplanar_overlap_and_filled_origin():
    from fractions import Fraction
    from asterion.owned.wp04_depth_observation import (
        _free_segment_enters_triangle,_original_free_space_origin,_oriented_shells,
    )
    triangle=tuple(tuple(map(Fraction,p)) for p in ((0,0,0),(2,0,0),(0,2,0)))
    camera=tuple(map(Fraction,(-1,.5,0)))
    heading=(1,0,0)
    assert not _free_segment_enters_triangle(camera,heading,Fraction(1,2),triangle)
    assert _free_segment_enters_triangle(camera,heading,Fraction(1),triangle)
    assert not _free_segment_enters_triangle((-1,3,0),heading,Fraction(4),triangle)
    points=tuple(tuple(map(Fraction,p)) for p in ((0,0,0),(4,0,0),(0,4,0),(0,0,4)))
    faces=[tuple(points[i] for i in ids) for ids in ((0,2,1),(0,1,3),(0,3,2),(1,2,3))]
    budget=Budget(1<<24,800_000,0)
    _,shells=_oriented_shells(list(enumerate(faces)),budget)
    inside=tuple(map(Fraction,(1,1,1)))
    assert not any(_free_segment_enters_triangle(inside,heading,Fraction(1,4),face) for face in faces)
    assert not _original_free_space_origin(inside,shells,lambda:budget.charge(work=512))
    assert _original_free_space_origin((-1,-1,-1),shells,lambda:budget.charge(work=512))


@pytest.mark.parametrize("defect",(None,"wrong-schedule","unresolved","selection-fit","moved-collar","no-contradiction"))
def test_d09_reopens_the_same_generated_harmonic_family_after_original_selection(defect):
    from asterion.owned.wp04_depth_observation import observe_hidden_alternatives

    old={"mode":"generated-harmonic-hidden-continuation","canonicalFact":False,
         "recipe":{"schema":"asterion.hidden-solid-harmonic-families/1","maximumIterations":1,
                   "centreMetres":[.5,.5,.75],"selectionDepthSources":[]},
         "producer":{"method":"fixed-collar-underrelaxed-discrete-harmonic-continuation",
                     "completedIterations":1,"activeUnobservedVertices":4,
                     "retainedMeasuredNeighbourVertices":4,"topologyChange":False,
                     "selectionOriginalsUsedForProposal":False},
         "selectionAuthority":"unresolved","selectedCandidate":None,"selectionCaptures":[],
         "unresolvedOriginalComparisons":0,"compatibleCount":2,"originallyContradictedAlternatives":0,
         "candidateAlternatives":[{"id":f"harmonic:{i}","iterations":i,"state":"compatible"} for i in range(2)]}
    new=deepcopy(old)
    new["recipe"]["selectionDepthSources"]=[2]
    new.update(selectionAuthority="bounded-original-selection-comparison",selectedCandidate="harmonic:1",
               selectionCaptures=[{"sha256":"held-out-pin","partition":"heldout"}],compatibleCount=1,
               originallyContradictedAlternatives=1)
    new["candidateAlternatives"][0]["state"]="incompatible-selection-originals"
    if defect=="wrong-schedule":
        new["candidateAlternatives"][1]["iterations"]=2
    elif defect=="unresolved":
        new["unresolvedOriginalComparisons"]=1
    elif defect=="selection-fit":
        old["producer"]["selectionOriginalsUsedForProposal"]=new["producer"]["selectionOriginalsUsedForProposal"]=True
    elif defect=="moved-collar":
        new["recipe"]["centreMetres"][0]=.6
    elif defect=="no-contradiction":
        new["originallyContradictedAlternatives"]=0

    def result(study):
        return {"geometry":{"hiddenCompletionStudies":[{"component":"registered","study":study}]}}
    provisional=result(old)
    provisional["geometry"].update(exportAvailable=False,reconstructionStatus="provisional-hidden-completion")
    native={"steps":{"reconstruct:0":{"result":provisional},"reconstruct":{"result":result(new)}}}
    truth={"provisionalStep":"reconstruct:0","provisional":"/geometry","resolved":"/geometry","component":"registered"}
    args=(native,truth,[{"role":"heldout","sha256":"held-out-pin"}],Budget(1<<20,10_000,0))
    if defect:
        with pytest.raises(OwnedFault):
            observe_hidden_alternatives(*args)
    else:
        assert observe_hidden_alternatives(*args)["selectedBoundedCandidate"]=="harmonic:1"


def test_d09_free_only_original_is_observed_but_cannot_replace_the_worked_heldout_hit():
    original,decoded,truth=case()
    raw_capture=json.loads(bytes(original["steps"]["depth"]["result"]["bytes"]))
    raw_capture["sourceGroup"]="free-only-view"
    raw_capture["independentPartition"].update(sourceWork="free-only-work",captureLineage=["free-only-lineage"])
    raw_capture.update(depth=[1.2],sigma=[.01],valid=[True],freeDepth=[1.0])
    raw=json.dumps(raw_capture,separators=(",",":")).encode()
    original["steps"]["depth:2"]={"result":{"bytes":list(raw)},"observation":{"operation":"nativeResourceRead"}}
    observation={"step":"depth:2","pointer":"/bytes","sha256":sha256(raw).hexdigest(),
                 "role":"heldout","rays":[],"freeSpacePixels":[[0,0]]}
    truth["captures"].insert(0,observation)
    truth["freeSpaceSigmaMargin"]=3.
    result=observe_depth_reconstruction(original,decoded,truth,Budget(1<<28,12_000_000,0))
    assert result["heldoutFirstHits"]==1 and result["originalHeldoutFreeSpaceRays"]==1
    assert observation["sha256"] in result["independentlyVerifiedHeldoutOriginals"]
    truth["captures"].pop()
    with pytest.raises(OwnedFault):
        observe_depth_reconstruction(original,decoded,truth,Budget(1<<28,12_000_000,0))
