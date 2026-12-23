"""Future independent worked-reference regressions; never product acceptance.

No product or test runs in the source-only phase. The arithmetic comparisons
below deliberately use separately written known answers/counterexamples rather
than a candidate's own successful status or the instrument's expected output.
"""
from copy import deepcopy
from fractions import Fraction

import pytest

from asterion.owned.checkpoint19_worked_fixtures import (REQUIRED_OBSERVATIONS, numerical_references,
    compile_worked_fixture, require_complete_worked_observations)
from asterion.owned.contracts import OwnedFault


def compile_fixture(identity, selectors=None):
    names=numerical_references(identity)
    defaults = {name:"/native_state/steps/actual/result/"+name for name in names}
    if identity == "D25":
        defaults = {name: {"population": "/native_state/steps/actual/result/population",
            "formal": {"botanical": {"identity": "leaf", "path": "/form/outline", "minimumChange": .1},
                       "celestial": {"identity": "star", "path": "/form/phases", "minimumChange": .1},
                       "ceremonial": {"identity": "rite", "path": "/form/progression", "minimumChange": .1},
                       "pngRoles": ["realization-a", "realization-b", "realization-c"]}} for name in names}
    return compile_worked_fixture(identity,selectors=selectors or defaults,
        tolerances={name:1e-10 for name in names},export_policy={},max_input_bytes=32<<20,maximum_elements=10000,maximum_checks=100)


def test_weighted_contact_cost_uses_the_declared_half_quadratic_objective():
    reference=numerical_references("D17")
    assert reference["weighted_contact_solution_metres"]==pytest.approx([.028,.018],abs=1e-15)
    assert reference["weighted_change_cost"]==pytest.approx([.00004],abs=1e-15)
    assert reference["weighted_change_cost"]!=pytest.approx([.00008],abs=1e-15)


def test_near_singular_position_truth_cannot_be_replaced_by_a_small_residual():
    actual=[0.,0.]
    reference=numerical_references("D18")["near_singular_solution_metres"]
    assert reference==[.1,.1]
    assert max(abs(value-observed) for value,observed in zip(reference,actual))>.0001
    # Exact rational subtraction proves the second equation's independent
    # displacement despite its misleadingly tiny raw residual at zero.
    assert Fraction(1,10**9)/Fraction(1,10**8)==Fraction(1,10)


def test_ferry_window_and_exact_flow_coordinate_are_independently_derived():
    assert numerical_references("D13")["engineer_timeline_minutes"]==[972,976,977,984,990]
    assert numerical_references("D13")["changed_clue_earliest_finish_minutes"]==[995]
    assert numerical_references("D26")["flow_training_coordinate_velocity"]==[.05,1.]


def test_animation_reference_does_not_duplicate_the_endpoint():
    reference=numerical_references("D24")
    assert reference["period_frame_count"]==[6,120]
    assert len(reference["frame_milliseconds"])==120
    assert sum(reference["frame_milliseconds"])==6000
    assert reference["protected_pixel_rgba"]==[28,44,72,255]


@pytest.mark.parametrize("identity",sorted(REQUIRED_OBSERVATIONS))
def test_each_worked_trace_rejects_expected_input_as_an_actual_product_observation(identity):
    names=numerical_references(identity)
    for selected in ("/truth/worked/"+identity,"/request/expected","/native_state/steps/actual/observation/workAccounting"):
        with pytest.raises(OwnedFault):compile_fixture(identity,{name:selected for name in names})
    compiled=compile_fixture(identity)
    assert compiled["fixtureExecuted"] is False
    assert set(compiled["requiredIndependentObservations"])==set(REQUIRED_OBSERVATIONS[identity])
    # Passing every scalar still supplies no actual native behavior, evidence,
    # media, authority, target device or independent human quality observation.
    review=require_complete_worked_observations(identity,{})
    assert review["exactComplete"] is False and review["missing"]


def test_candidate_success_metadata_cannot_satisfy_a_worked_trace():
    rows={name:{"complete":True,"passed":True,"quality":1.0,"verdict":"true"} for name in REQUIRED_OBSERVATIONS["D01"]}
    review=require_complete_worked_observations("D01",rows)
    assert set(review["missing"])==set(REQUIRED_OBSERVATIONS["D01"])
    assert review["exactComplete"] is False


def test_exact_false_and_unknown_do_not_become_empirical_success():
    # Authored receipt-shaped values test reducer semantics only. An actual
    # release run separately verifies exact owned instrument pins and invokes
    # them through NativeIndependentInstrument; these are not execution proof.
    rows={name:{"kind":"exact","verdict":"true","receipt":{"scope":"unit-counterexample"},"inputDigest":"unit-input",
        "instrumentOwner":"unit-independent-owner","instrumentRevision":"unit-independent-revision"}
        for name in REQUIRED_OBSERVATIONS["D18"]}
    rows["rank_drop_rejection"]["verdict"]="unknown"
    rows["guarded_fallback"]["verdict"]="false"
    review=require_complete_worked_observations("D18",rows)
    assert review["exactComplete"] is False
    assert {row["verdict"] for row in review["rejected"]}=={"false","unknown"}


def test_d25_requires_actual_blind_review_of_the_three_exact_png_roles():
    # Reducer wiring only. Signed review and actual artifact checks belong
    # to the independently pinned native instrument, not these fixture rows.
    rows = {name: {"kind":"exact","verdict":"true","receipt":{"scope":"unit-counterexample"},
        "inputDigest":"unit-input","instrumentOwner":"independent-owner","instrumentRevision":"independent-revision"}
        for name in REQUIRED_OBSERVATIONS["D25"]}
    bindings = [{"role":f"realization-{i}","sha256":str(i)*64} for i in range(3)]
    rows["all_subsets_same_seed"].update(measurement="d25-intervention-lattice",measurementDetail={
        "d25SameSeedLattice":True,"d25FormalRemovals":9,"d25DistinctNativeCarriers":3,"d25PngBindings":bindings})
    outcome = require_complete_worked_observations("D25", rows)
    assert not outcome["exactComplete"]
    assert outcome["rejected"] == [{"observation":"blinded_integration",
        "verdict":"missing-exact-three-blinded-png-observations"}]
    rows["blinded_integration"]["measurement"] = "owner-review"
    rows["blinded_integration"]["measurementDetail"] = {
        "blinded":True,"d25DistinctExactPngRoles":3,"d25DistinctDecodedPngRoles":3,
        "d25PngBindings":deepcopy(bindings),"judgmentDigest":"unit-signed-envelope"}
    assert require_complete_worked_observations("D25", rows)["exactComplete"]
    switched = deepcopy(rows)
    switched["blinded_integration"]["measurementDetail"]["d25PngBindings"].reverse()
    assert not require_complete_worked_observations("D25", switched)["exactComplete"]
    rows["all_subsets_same_seed"].pop("measurement")
    assert require_complete_worked_observations("D25", rows)["rejected"] == [
        {"observation":"all_subsets_same_seed","verdict":"missing-exact-native-same-seed-role-interventions"}]


def _d10_paint_observation_fixture():
    names = ("apng", "ugoira", "video")
    highlight, cover = [172, 190, 210], [34, 52, 72]
    bands = lambda rgb: [[value-2, value+2] for value in rgb]
    records, tracks = {}, {}
    # Independent decoder observations at three exact clock positions. The
    # tracked ray moves, is occluded once and reappears at a different pixel.
    for name, durations in zip(names, ([[1, 3], [2, 3], [1, 3]],
                                       [[333, 1000], [667, 1000], [333, 1000]],
                                       [[1, 30], [1, 30], [1, 30]]), strict=True):
        frames, probes, time = [], [], Fraction(0)
        for index, (x, visible) in enumerate(((0, True), (1, False), (1, True))):
            selected, rejected = (highlight, cover) if visible else (cover, highlight)
            pixels = bytearray([2, 3, 5, 255]*2)
            pixels[x*4:x*4+4] = bytes([*selected, 255])
            frames.append({"width": 2, "height": 1, "rgba": bytes(pixels), "duration": durations[index]})
            probes.append({"frame": index, "time": [time.numerator, time.denominator],
                           "point": [x, 0], "visible": visible,
                           "expectedRgb": bands(selected), "excludedRgb": bands(rejected)})
            time += Fraction(*durations[index])
        records[name] = {"decoded": {"frames": frames}}
        tracks[name] = probes
    return records, {"surfaceRole": "garment", "track": "painted-hem", "exports": tracks}


def test_d10_exact_clock_painted_track_observes_each_decoded_export():
    from asterion.owned.checkpoint19_wp04_scenarios import _d10_observe_highlight
    from asterion.owned.contracts import Budget
    records, truth = _d10_paint_observation_fixture()
    result = _d10_observe_highlight(records, truth, Budget(1 << 20, 1000, 0))
    assert result["samples"] == {key: {"visible": 2, "occluded": 1} for key in records}


@pytest.mark.parametrize("substitution", ("paint_through", "clock", "ambiguous_calibration", "static_frame"))
def test_d10_painted_track_rejects_bad_actual_bytes_or_indeterminate_truth(substitution):
    from asterion.owned.checkpoint19_wp04_scenarios import _d10_observe_highlight
    from asterion.owned.contracts import Budget
    records, truth = _d10_paint_observation_fixture()
    rows = records["video"]["decoded"]["frames"]
    probe = truth["exports"]["video"][1]
    if substitution == "paint_through":
        rows[1]["rgba"] = rows[2]["rgba"]
    elif substitution == "clock":
        probe["time"] = [333, 1000]
    elif substitution == "ambiguous_calibration":
        probe["excludedRgb"] = probe["expectedRgb"]
    else:
        rows[2]["rgba"] = rows[0]["rgba"]
    with pytest.raises(OwnedFault):
        _d10_observe_highlight(records, truth, Budget(1 << 20, 1000, 0))


def _d24_flat_motion_observation_fixture():
    width, height = 15, 3
    blank, anchor, hair, ribbon, cover, uncovered = (bytes(color) for color in (
        [2,3,5,255], [6,7,9,255], [176,151,87,255], [32,85,195,255], [65,38,201,255], [32,15,170,255]))

    def frame(hair_x, ribbon_x, reveal=False):
        data = bytearray(blank*(width*height))
        def put(x, y, color):
            start = 4*(y*width+x)
            data[start:start+4] = color
        put(0,0,anchor)
        put(0,1,anchor)
        put(hair_x,0,hair)
        put(ribbon_x,1,ribbon)
        put(5,2,uncovered if reveal else cover)
        return {"width": width, "height": height, "rgba": bytes(data)}

    plate = frame(7,7)
    frames = [frame({10:13,30:1}.get(k,7), {15:11,45:3}.get(k,7), k==15) for k in range(120)]
    mask = bytearray([255]*(width*height))
    truth = {"nativeWindowsPointer":"/construction/nativeWindows", "hair":{"anchor":[0,0], "tip":[7,0], "axis":[1,0], "anchorRgba":list(anchor), "tipRgba":list(hair)},
             "ribbon":{"anchor":[0,1], "tip":[7,1], "axis":[1,0], "anchorRgba":list(anchor), "tipRgba":list(ribbon)},
             "reveal":{"frame":15, "point":[5,2], "occludedRgba":list(cover)}}
    return plate,frames,mask,truth


def test_d24_actual_export_distinguishes_both_motion_files_and_disocclusion():
    from asterion.owned.checkpoint19_wp04_scenarios import _d24_observe_motion_probes
    from asterion.owned.contracts import Budget
    plate,frames,mask,truth = _d24_flat_motion_observation_fixture()
    seen = _d24_observe_motion_probes(plate,frames,mask,truth,Budget(1<<20,1000,0))
    assert seen["hair"]["sampledTipExcursionsPixels"] == [[10,6],[30,-6]]
    assert seen["ribbon"]["sampledTipExcursionsPixels"] == [[15,4],[45,-4]]
    assert seen["reveal"]["actualFrame"] == 15


@pytest.mark.parametrize("substitution", ("missing_hair", "missing_ribbon", "missing_reveal", "unaffected_mask"))
def test_d24_any_animation_is_not_evidence_for_both_motions_and_revealed_paint(substitution):
    from asterion.owned.checkpoint19_wp04_scenarios import _d24_observe_motion_probes
    from asterion.owned.contracts import Budget
    plate,frames,mask,truth = _d24_flat_motion_observation_fixture()
    if substitution == "missing_hair":
        frames[10] = frames[0]
    elif substitution == "missing_ribbon":
        frames[45] = frames[0]
    elif substitution == "missing_reveal":
        pixels = bytearray(frames[15]["rgba"])
        x,y = truth["reveal"]["point"]
        offset = 4*(y*frames[15]["width"] + x)
        pixels[offset:offset+4] = bytes(truth["reveal"]["occludedRgba"])
        frames[15] = {**frames[15], "rgba":bytes(pixels)}
    else:
        mask[13] = 0
    with pytest.raises(OwnedFault):
        _d24_observe_motion_probes(plate,frames,mask,truth,Budget(1<<20,1000,0))


def test_d24_reveal_must_be_observed_at_the_same_native_pixel_and_not_canonical():
    from asterion.owned.checkpoint19_wp04_scenarios import _d24_observe_motion_probes, _d24_observe_native_reveal
    from asterion.owned.contracts import Budget
    plate,frames,mask,truth = _d24_flat_motion_observation_fixture()
    budget = Budget(1<<20,5000,0)
    reveal = _d24_observe_motion_probes(plate,frames,mask,truth,budget)["reveal"]
    rows = [{"schema":"asterion.native-artwork-frame-provenance/1", "frame":i,
             "completionIsCanonicalObservation":False, "firstNewlyUncovered":None,
             "newlyUncoveredPixels":0, "revealedMaterialWitnesses":[]} for i in range(len(frames))]
    row = rows[reveal["actualFrame"]]
    row.update(firstNewlyUncovered=35,newlyUncoveredPixels=1)
    windows = [{"firstFrame":0,"frameCount":80,"artworkFrameProvenance":rows[:80]},
               {"firstFrame":80,"frameCount":40,"artworkFrameProvenance":rows[80:]}]
    state = {"steps":{"animate":{"result":{"construction":{"nativeWindows":windows}}}}}
    pointer = truth["nativeWindowsPointer"]
    seen = _d24_observe_native_reveal(state,frames,reveal,pointer,budget)
    assert seen == {"actualRetainedArtworkFrames":120,"revealMatchedNativeInferredWitness":True}
    row["firstNewlyUncovered"] = 34
    with pytest.raises(OwnedFault):
        _d24_observe_native_reveal(state,frames,reveal,pointer,budget)
    row["firstNewlyUncovered"] = 35
    row["completionIsCanonicalObservation"] = True
    with pytest.raises(OwnedFault):
        _d24_observe_native_reveal(state,frames,reveal,pointer,budget)


def test_d09_requires_independently_decoded_noncollapsed_editable_uv():
    from asterion.owned.checkpoint19_wp04_scenarios import _d09_editable_uv
    from asterion.owned.contracts import Budget
    row = {"actualIndices":[0,1,2], "attributes":["POSITION","TEXCOORD_0"]}
    budget = Budget(1<<20,1000,0)
    with pytest.raises(OwnedFault):
        _d09_editable_uv([row],budget)
    row["actualTextureCoordinates"] = {"TEXCOORD_0":{"wireSha256":"a"*64,"actualTriangles":1,"collapsedTriangles":1}}
    with pytest.raises(OwnedFault):
        _d09_editable_uv([row],budget)
    row["actualTextureCoordinates"]["TEXCOORD_0"]["collapsedTriangles"] = 0
    _d09_editable_uv([row],budget)


def _d08_actual_character_fixture():
    controls = [{"op":"M","point":[100.,20.]},
                {"op":"C","control1":[103.,20.],"control2":[107.,20.],"point":[112.,20.]}]
    original = {
        "featureId":"left-shoulder-mark","coordinate":.20,"uncertainty":.03,
        "side":"left","orientation":"outward","chartFrame":"left-anatomy",
        "mesh":{"frame":"world","units":"m","faces":[[0,1,2]],"vertices":[[0,0,0],[1,0,0],[0,1,0]]},
        "attachment":{"kind":"triangle-barycentric","triangle":0,"barycentric":[.75,.25,0.]},
        "attachmentPolicy":{"feature":"left-shoulder-mark","frame":"world","triangle":0,"triangleVertices":[0,1,2],
                            "orderedEdgeCorners":[0,1],"endpointChartCoordinates":[.1,.5]},
        "clinical":{"paths":[{"id":"clinical-mark","commands":controls},{"id":"unaffected","stroke":"black"}]},
        "clothed":{"width":160,"height":60,"paths":[{"id":"underlying"},{"id":"garment"}]},
    }
    altered=deepcopy(original)
    altered["coordinate"]=.32
    altered["attachment"]["barycentric"]=[.45,.55,0.]
    altered["clinical"]["paths"][0]["commands"][1]["point"]=[119.2,20.]
    altered["occlusion"]={"feature":"left-shoulder-mark","visible":False,"side":"left","orientation":"outward",
        "proof":{"complete":True,"state":"occluded-under-actual-opaque-study-paint","projectedNativePoint":[119.2,22],
                 "coveredNativePixelPatch":[[116,122],[20,24]],"underlying":{"index":0,"id":"underlying"},
                 "foreground":{"index":1,"id":"garment"},"studyPixelsEdited":False,"visibleMarkInferred":False}}
    truth={"pointers":{key:"/records/0/"+key for key in altered},
           "clinicalPath":0,"clinicalCommand":1,"clinicalParameter":1.,"tolerance":1e-8,"clinicalTolerancePixels":1e-8}
    return {"records":[original]},{"records":[altered]},truth


def test_d08_independent_character_edit_observes_native_mesh_and_original_media():
    from asterion.owned.checkpoint19_wp04_scenarios import _d08_observe_media
    from asterion.owned.contracts import Budget
    before,after,truth=_d08_actual_character_fixture()
    seen=_d08_observe_media(before,after,truth,Budget(1<<20,1000,0))
    assert seen["actualClinicalAnchorPixels"] == [112.,119.2]
    assert seen["actualAttachmentWeights"] == [.25,.55]
    assert seen["actualClothedMediaUnchanged"] is True


@pytest.mark.parametrize("defect",("mirror","relocated_triangle","forged_clinical","modified_clothed","wrong_garment"))
def test_d08_correct_canonical_value_does_not_replace_cross_media_evidence(defect):
    from asterion.owned.checkpoint19_wp04_scenarios import _d08_observe_media
    from asterion.owned.contracts import Budget
    before,after,truth=_d08_actual_character_fixture()
    record=after["records"][0]
    if defect=="mirror":
        record["side"]="right"
    elif defect=="relocated_triangle":
        record["mesh"]["faces"][0]=[0,2,1]
    elif defect=="forged_clinical":
        record["clinical"]["paths"][1]["stroke"]="red"
    elif defect=="modified_clothed":
        record["clothed"]["paths"][1]["opacity"]=.5
    else:
        record["occlusion"]["proof"]["foreground"]["id"]="made-up"
    with pytest.raises(OwnedFault):
        _d08_observe_media(before,after,truth,Budget(1<<20,1000,0))


def test_d24_readback_projection_keeps_only_frozen_probes_and_protected_receipt():
    from asterion.owned.checkpoint19_wp04_scenarios import d24_frame_projection
    from asterion.owned.conformance import DecodedFrames
    from asterion.owned.contracts import Budget
    _,_,_,truth = _d24_flat_motion_observation_fixture()
    budget=Budget(96<<20,64_000_000,0)
    width,height=1600,2400
    plate={"width":width,"height":height,"rgba":bytes([5,6,7,255])*(width*height)}
    mask={"width":width,"height":height,"rgba":bytes([0,0,0,255])*(width*height)}
    sources={name:{"decoded":{"frames":[frame]}} for name,frame in (("edited-plate",plate),("motion-mask",mask))}
    requests={name:{"retainFrames":"d24-protected-and-sampled/1"} for name in ("apng","ugoira")}
    project=d24_frame_projection(requests,{"wp04FlatMotionProbes":truth},budget)
    with project("apng",sources) as capture, DecodedFrames(budget,capture) as frames:
        frames.retain(plate)
        assert frames[0]["wp04ProtectedPreserved"] is True
        assert frames[0]["wp04SampledRgba"]["0"] == [5,6,7,255]
        assert "rgba" not in frames[0]
        assert frames.retained == 1024
        corrupted={**plate,"rgba":bytes([8])+plate["rgba"][1:]}
        with pytest.raises(OwnedFault,match="protected plate"):
            frames.retain(corrupted)
        assert len(frames)==1
    assert budget.reservations==0
    with pytest.raises(OwnedFault):
        d24_frame_projection({**requests,"ugoira":{}},{"wp04FlatMotionProbes":truth},budget)


def _d10_native_dynamics_fixture():
    # Separately generated analytic solution, not copied from the verifier.
    import cmath
    import math
    omega=math.pi
    steady=2/complex(40-omega*omega,.7*omega)
    linear_clock=[[0,1],[1,2],[2,1]]
    linear_states=[]
    for time in map(lambda t:Fraction(*t),linear_clock):
        z=cmath.exp(1j*omega*float(time))
        linear_states.append({"coordinates":[(steady*z).real,.008*z.imag],
                              "velocity":[(1j*omega*steady*z).real,.008*omega*z.real]})
    def timeline(times,states):
        return {"periodic":True,"times":times,"coordinatePath":{"interpolation":"cubic-hermite",
            "bindings":[{"unit":"m"},{"unit":"m"}],"states":states,
            "segments":[{"sourceClock":{"start":times[i],"end":times[i+1]}} for i in range(len(times)-1)]}}
    start={"coordinates":[.16,.22],"velocity":[-.02,.03]}
    middle={"coordinates":[.33,.27],"velocity":[.03,-.01]}
    coupled=timeline([[0,1],[3,1],[6,1]],[start,middle,deepcopy(start)])
    state={"steps":{"solve:0":{"result":{"tl":timeline(linear_clock,linear_states)}},
                    "solve":{"result":{"tl":coupled}}}}
    truth={"linearStep":"solve:0","linearTimeline":"/tl","nonlinearTimeline":"/tl","modeIndex":0,"breathIndex":1,
           "maximumPositionError":1e-8,"maximumVelocityError":1e-8,"maximumScaledSeam":1e-8,"scale":[[1.,2.],[1.,2.]]}
    return state,truth


@pytest.mark.parametrize("defect",(None,"zero_start","velocity_discontinuity","broken_clock"))
def test_d10_observes_periodic_native_motion_independently_of_export_clocks(defect):
    from asterion.owned.checkpoint19_wp04_scenarios import _d10_observe_dynamics
    from asterion.owned.contracts import Budget
    state,truth=_d10_native_dynamics_fixture()
    budget=Budget(1<<20,5000,0)
    if defect is None:
        assert _d10_observe_dynamics(state,truth,budget)["actualCoupledMaximumScaledSeam"]==0.
        return
    if defect=="zero_start":
        state["steps"]["solve:0"]["result"]["tl"]["coordinatePath"]["states"][0]["coordinates"][0]=0.
    elif defect=="velocity_discontinuity":
        state["steps"]["solve"]["result"]["tl"]["coordinatePath"]["states"][-1]["velocity"][0]=.05
    else:
        state["steps"]["solve"]["result"]["tl"]["coordinatePath"]["segments"][1]["sourceClock"]["end"]=[5,1]
    with pytest.raises(OwnedFault):
        _d10_observe_dynamics(state,truth,budget)
