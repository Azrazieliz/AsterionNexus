"""Deferred native 2D Motion composition regressions; never executed here.

Small authored mathematical cases exercise the actual portable substrate.
The separate frozen product case requires real independently acquired E04/K06
files and inspects real encoded artifacts. Neither substitutes for naturalness
or the independently governed complete-product acceptance gates.
"""
from copy import deepcopy
from fractions import Fraction
from hashlib import sha256
from pathlib import Path
import io
import json
import os
import struct
import unittest
import zlib
import zipfile

from asterion.knowledge_providers import C, I, R, Call, Program
from asterion.owned.artwork_motion_native import artwork_functions
from asterion.owned.contracts import OwnedFault
from asterion.native_host import NativeLibrary
from test_knowledge_portable import PortableKnowledgeTests


POLICY = {"pivotTolerance": 1e-12, "rankTolerance": 1e-11, "contactTolerance": 1e-8,
    "seamTolerance": 1e-7, "minimumArea": 1e-10, "goalWeight": 1.0, "maximumDisplacement": 32.,
    "maximumActiveSetSteps": 32}
LIMITS = {"label_bytes": 128, "evidence": 16, "points": 16, "total_points": 32, "triangles": 32,
    "regions": 8, "contacts": 16, "motion_sources": 4, "drivers": 16}
PLAN = {"extent": [4, 4, 4], "artwork_profile": {"limits": LIMITS, "numerics": POLICY, "frames": 4, "channels": 4, "maximumCycles": 32}}


def reachable_functions(root):
    """Keep the real copied function closure for the selected numeric entry."""
    all_functions = artwork_functions("authored-regression", PLAN, {"artwork_cycle": "authored-periodic-mechanism"})
    selected = {}
    pending = [root]
    while pending:
        name = pending.pop()
        if name in selected:
            continue
        selected[name] = all_functions[name]
        stack = [selected[name]["body"]]
        while stack:
            value = stack.pop()
            if isinstance(value, dict):
                if value.get("op") == "call":
                    pending.append(value["name"])
                stack.extend(value.values())
            elif isinstance(value, list):
                stack.extend(value)
    return selected


class NativeArtworkAlgebra(unittest.TestCase):
    _seed = PortableKnowledgeTests._seed
    _public = PortableKnowledgeTests._public
    setUp = PortableKnowledgeTests.setUp
    invoke = PortableKnowledgeTests.invoke
    write_fixture = PortableKnowledgeTests.write_fixture

    def evaluate(self, name, inputs):
        body = R(result=Call(name, *(I("/" + key) for key in inputs)))
        return self.invoke(Program(body, reachable_functions(name)), inputs, ["result"])["result"]

    def test_overlapping_contact_uses_one_joint_solution_and_actual_derivative(self):
        # Two independent soft goals share a hard native contact x0 == x1.
        # The exact constrained optimum is 6.5, not either file's final write.
        objectives = [{"weight": 1., "right": 3., "velocity": 2.}, {"weight": 3., "right": 23., "velocity": 6.}]
        constraint = {"id": "actual-contact", "coefficients": [1., -1.], "right": 0., "velocity": 0., "kind": "equal", "source": {"contact": "attachment"}}
        value = self.evaluate("artwork.qp", {"objectives": objectives, "constraints": [constraint]})
        self.assertTrue(value["converged"])
        self.assertAlmostEqual(value["coordinates"][0], 6.5)
        self.assertAlmostEqual(value["coordinates"][1], 6.5)
        self.assertAlmostEqual(value["velocity"][0], 2.)
        self.assertAlmostEqual(value["velocity"][1], 2.)

    def test_two_exclusive_motion_files_share_a_point_on_proven_disjoint_coordinates(self):
        originals={"pointCount":3,"frame":"retargeted-flat-pixels","regions":[{"id":"shared-cloth",
            "pointOffset":0,"anchors":[0],"points":[{"position":[0.,0.],"coordinate":0.},
                {"position":[1.,0.],"coordinate":.5},{"position":[0.,3.],"coordinate":1.}]}],"contacts":[]}
        def drive(name,value,velocity,coefficient):
            return {"id":name,"source":{"namespace":name,"revision":"signed-original-r1","object":name+":motion"},
                "effect":"displacement","units":"px","frame":"retargeted-flat-pixels",
                "mapping":{"region":"shared-cloth","targetPoints":[1]},
                "nativeDriver":{"basis":"harmonic","composition":"exclusive","offset":value,
                    "harmonics":[{"order":1,"sin":coefficient,"cos":[0.,0.]}]},
                "samples":[{"value":value,"derivative":velocity}]}
        horizontal=drive("horizontal-sway",[1.,0.],[.5,0.],[.5,0.])
        vertical=drive("vertical-lift",[0.,2.],[0.,.75],[0.,.75])
        functions=reachable_functions("artwork.frame-with-targets")
        functions.update(reachable_functions("artwork.admit-joint-axis-fields"))
        body=R(result=Call("artwork.frame-with-targets",I("/artwork"),
            Call("artwork.admit-joint-axis-fields",I("/fields"),I("/mode")),C(0),C([])))
        def solve(fields,mode="disjoint-axes"):
            return self.invoke(Program(body,functions),{"artwork":originals,"fields":fields,"mode":mode},["result"])["result"]
        forward=solve([horizontal,vertical])
        reverse=solve([vertical,horizontal])
        self.assertEqual(forward["points"],reverse["points"])
        self.assertEqual(forward["velocity"],reverse["velocity"])
        self.assertEqual(forward["points"][1],[2.,2.])
        self.assertEqual(forward["velocity"][2:4],[.5,.75])
        with self.assertRaisesRegex(Exception,"overlapping-planar-displacements"):
            solve([horizontal,vertical],"source")
        # Sampled zero cannot prove a continuous channel idle: this axis
        # carries an actual nonzero harmonic despite the returned knot value.
        changing=deepcopy(vertical)
        changing["nativeDriver"]["harmonics"][0]["sin"][0]=.1
        with self.assertRaisesRegex(Exception,"overlapping-planar-displacements"):
            solve([horizontal,changing])
        contradicting=deepcopy(vertical)
        contradicting["samples"][0]["derivative"][0]=.1
        with self.assertRaisesRegex(Exception,"actual-signed-zero-kinematic-axis"):
            solve([horizontal,contradicting])

    def test_owner_joint_blend_of_two_actual_same_axis_drives_preserves_a_shared_native_attachment(self):
        art={"pointCount":3,"frame":"original-planar-canvas","regions":[{"id":"stitched-ink","pointOffset":0,
            "anchors":[0],"points":[{"position":[0.,0.],"coordinate":0.},
                {"position":[1.,0.],"coordinate":.5},{"position":[2.,2.],"coordinate":1.}]}],
            "contacts":[{"id":"stitched-paint-strip","kind":"attachment","offset":[-1.,-2.],
                "left":{"region":"stitched-ink","points":[{"point":1,"weight":1.}]},
                "right":{"region":"stitched-ink","points":[{"point":2,"weight":1.}]}}]}
        def source(slot,name,x,v):
            return {"id":name,"sourceIndex":slot,"source":{"namespace":name,"revision":"independent-r1","object":name+":motion"},
                "units":"px","effect":"displacement","frame":"original-planar-canvas",
                "mapping":{"region":"stitched-ink","targetPoints":[1]},
                "nativeDriver":{"basis":"harmonic","composition":"exclusive","offset":[x,0.],
                    "harmonics":[{"order":1,"sin":[v,0.],"cos":[0.,0.]}]},
                "samples":[{"value":[x,0.],"derivative":[v,0.]}]}
        hair=source(0,"hair",1.,.5);pull=source(1,"pull",3.,1.5)
        fs=reachable_functions("artwork.frame-with-targets")
        fs.update(reachable_functions("artwork.admit-ordinary-motion-overlap"))
        program=Program(R(result=Call("artwork.frame-with-targets",I("/artwork"),
            Call("artwork.admit-ordinary-motion-overlap",I("/fields"),C("joint-blend"),C(.75)),C(0),C([]))),fs)
        def run(fields):
            return self.invoke(program,{"artwork":art,"fields":fields},["result"])["result"]
        forward=run([hair,pull]);reverse=run([pull,hair])
        self.assertEqual(forward["receiverBlendedCoordinates"],[2])
        for got,want in zip(forward["points"],[[0.,0.],[1.75,0.],[2.75,2.]],strict=True):
            for x,z in zip(got,want,strict=True):
                self.assertAlmostEqual(x,z)
        self.assertAlmostEqual(forward["velocity"][2],.375)
        self.assertAlmostEqual(forward["velocity"][4],.375)
        self.assertAlmostEqual(forward["points"][2][0]-forward["points"][1][0],1.)
        self.assertEqual(forward["points"],reverse["points"])
        self.assertEqual(forward["velocity"],reverse["velocity"])
        duplicate={**pull,"sourceIndex":0}
        with self.assertRaisesRegex(Exception,"overlapping-planar-displacements"):
            run([hair,duplicate])

    def test_directed_contact_and_contradictory_hard_sources_stay_explicit(self):
        objectives = [{"weight": 1., "right": -2., "velocity": 0.}]
        wall = {"id": "wall", "coefficients": [1.], "right": 0., "velocity": 0., "kind": "halfspace", "source": {"contact": "wall"}}
        result = self.evaluate("artwork.qp", {"objectives": objectives, "constraints": [wall]})
        self.assertTrue(result["converged"])
        self.assertAlmostEqual(result["coordinates"][0], 0.)
        hard = {**wall, "kind": "equal"}
        conflict = self.evaluate("artwork.qp", {"objectives": objectives,
            "constraints": [hard, {**hard, "id": "contradiction", "right": 1.}]})
        self.assertFalse(conflict["converged"])
        self.assertTrue(any(row["failed"] for row in conflict["residuals"]))

    def test_contact_violation_between_safe_endpoints_is_not_sampled_away(self):
        wall = {"id": "wall", "coefficients": [1.], "right": 0., "velocity": 0., "kind": "halfspace", "source": {"contact": "wall"}}
        frames = [{"coordinates": [1.], "velocity": [-8.], "constraints": [wall]},
            {"coordinates": [1.], "velocity": [8.], "constraints": [wall]}]
        value = self.evaluate("artwork.continuous-contacts", {"frames": frames, "times": [0, 1]})
        self.assertFalse(value["passed"])
        self.assertLess(min(value["intervals"][0]["obligations"][0]["values"]), 0.)
        self.assertFalse(value["sampledPredicateSubstitution"])

    def test_inverse_sampling_reads_actual_original_pixel_values(self):
        pixels = {"shape": [1, 4, 4, 4], "values": [float(i % 4) / 2 - 1 for i in range(48)]+[1.]*16}
        taps = self.evaluate("artwork.bilinear-taps", {"position": [1.5, 2.]})
        self.assertEqual(taps, [{"point":[1,2],"weight":0.5},{"point":[2,2],"weight":0.5}])
        value = self.evaluate("artwork.bilinear-visible", {"source":{"pixels":pixels}, "taps":taps})
        self.assertAlmostEqual(value[0], -.25)
        self.assertEqual(value[3], 1.)

    @staticmethod
    def raster_cell(region, layer, opacity=1.):
        points = [[0., 0.], [3., 0.], [0., 3.]]
        return {"region": region, "role": region, "points": points, "original": points,
            "flow": [0., 0.], "opacity": opacity, "pigment": [], "layer": layer, "face": [0, 1, 2]}

    def test_all_intersected_layers_require_order_even_under_opaque_foreground(self):
        front = self.raster_cell("front", 3)
        lower = self.raster_cell("lower", 1)
        conflicting = self.raster_cell("conflicting", 1)
        point = [.5, .5]
        for cells in ([front, lower, conflicting], [lower, conflicting, front], [lower, front, conflicting]):
            with self.assertRaisesRegex(Exception, "explicit-order-for-overlapping-planar-regions"):
                self.evaluate("artwork.hit", {"cells": cells, "point": point})
        hits = self.evaluate("artwork.ordered-hits", {"cells": [front, lower], "point": point})
        self.assertEqual([row["cell"]["region"] for row in hits], ["lower", "front"])

    def test_unchanged_translucent_ray_retains_flattened_rgba_without_recompositing(self):
        front = self.raster_cell("front", 3, .5)
        lower = self.raster_cell("lower", 1, .6)
        source = {"pixels": {"shape": [1, 4, 4, 4],
            "values": [.25]*16 + [-.25]*16 + [.5]*16 + [.2]*16},
            "locality": {"editable": [False]*16}}
        completion = {"shape": [1, 4, 4, 4, 4], "values": [-.8]*256}
        result = self.evaluate("artwork.sample-pixel", {"cells": [front, lower],
            "originalCells": [lower, front], "source": source, "completion": completion,
            "completionIndex": 0, "pixel": 5})
        self.assertEqual(result["values"], [.25, -.25, .5, .2])
        self.assertFalse(result["inferred"])
        self.assertFalse(result["protectedConflict"])
        self.assertTrue(result["originalPixelRetained"])

    def test_changed_lower_layer_invalidates_complete_ray_identity(self):
        front = self.raster_cell("front", 3, .5)
        lower = self.raster_cell("lower", 1, .6)
        point = [1., 1.]
        ray = lambda cells: self.evaluate("artwork.ordered-hits", {"cells": cells, "point": point})
        original = ray([front, lower])
        for changed in ({**lower, "flow": [.5, 0.]}, {**lower, "opacity": .7},
            {**lower, "region": "replacement"}, {**lower, "pigment": [{"operator": "add"}]}):
            current = ray([front, changed])
            self.assertFalse(self.evaluate("artwork.ray-unchanged", {"currentRay": current,
                "originalRay": original, "point": point}))
        self.assertFalse(self.evaluate("artwork.ray-unchanged", {"currentRay": ray([front]),
            "originalRay": original, "point": point}))

    def test_flattened_translucent_source_is_not_isolated_material(self):
        lower = self.raster_cell("lower", 1)
        front = self.raster_cell("front", 3, .5)
        inputs = {"tap": {"point": [1., 1.], "weight": 1.},
            "originalCells": [lower, front], "region": "front"}
        self.assertFalse(self.evaluate("artwork.tap-observed", inputs))
        self.assertTrue(self.evaluate("artwork.tap-observed", {**inputs,
            "originalCells": [lower, {**front, "opacity": 1.}]}))

    def observed_stack_fixture(self):
        # Three disjoint original footprints become one ordered output ray.
        # Each original material is separately visible and the output pixel
        # itself contains a different original background observation.
        originals, moved = [], []
        positions = [(0.,0.), (2.,0.), (0.,2.)]
        output_triangle = [[2.,2.],[3.,2.],[2.,3.]]
        for layer, ((x,y),opacity) in enumerate(zip(positions,[1.,.5,.25])):
            points = [[x,y],[x+1.,y],[x,y+1.]]
            cell = {**self.raster_cell("layer-"+str(layer),layer), "points":points, "original":points}
            originals.append(cell)
            moved.append({**cell,"points":output_triangle,"opacity":opacity})
        rgba = [[-1.,-1.,-1.,1.] for _ in range(16)]
        rgba[0],rgba[2],rgba[8] = [1.,-1.,-1.,1.],[-1.,-1.,1.,1.],[-1.,1.,-1.,1.]
        source = {"pixels":{"shape":[1,4,4,4],"values":[pixel[ch] for ch in range(4) for pixel in rgba]},
            "locality":{"editable":[True]*16}}
        return originals,moved,source

    def test_native_raster_reconstructs_overlapping_originally_separate_layers(self):
        originals,moved,source=self.observed_stack_fixture()
        completion={"shape":[1,4,4,4,4],"values":[.9]*256}
        result=self.evaluate("artwork.sample-pixel",{"cells":list(reversed(moved)),
            "originalCells":originals,"source":source,"completion":completion,"completionIndex":0,"pixel":10})
        # Independent over equation: opaque red, 1/2 blue, then 1/4 green.
        self.assertEqual(result["values"],[-.25,-.5,-.25,1.])
        self.assertFalse(result["inferred"])
        self.assertIsNone(result["revealedMaterial"])
        self.assertEqual([layer["region"] for layer in result["observedLayerComposition"]],
            ["layer-0","layer-1","layer-2"])
        self.assertEqual([layer["coverage"] for layer in result["observedLayerComposition"]],[1.,.5,.25])

    def test_unobserved_transmitting_layer_never_becomes_source_observed(self):
        originals,moved,source=self.observed_stack_fixture()
        point=[2.,2.]
        def compose(cells,original_cells):
            current=self.evaluate("artwork.ordered-hits",{"cells":cells,"point":point})
            original=self.evaluate("artwork.ordered-hits",{"cells":original_cells,"point":point})
            return self.evaluate("artwork.compose-observed-ray",{"currentRay":current,"originalRay":original,
                "originalCells":original_cells,"source":source,"point":point,"background":[-1.,-1.,-1.,1.]})
        absent=originals[:2]
        self.assertIsNone(compose(moved,absent))
        mixed=deepcopy(originals)
        mixed[2]["opacity"]=.5
        self.assertIsNone(compose(moved,mixed))
        # A known opaque nearest layer makes unknown rear material irrelevant.
        result=compose([*moved[:2],{**moved[2],"opacity":1.}],originals[2:])
        self.assertEqual(result["values"],[-1.,1.,-1.,1.])
        self.assertEqual([layer["region"] for layer in result["layers"]],["layer-2"])

    def test_source_pigment_addition_combines_before_one_declared_clamp(self):
        law = {"value": [2.], "units": "srgb-unit", "operator": "add", "boundary": "clamp", "composition": "additive"}
        result = self.evaluate("artwork.pigment", {"pixels": [0., 0., 0., .25], "laws": [law, {**law, "value": [-2.]}]})
        self.assertEqual(result, [0., 0., 0., .25])
        with self.assertRaisesRegex(Exception, "(?i)composition"):
            self.evaluate("artwork.pigment", {"pixels": [0., 0., 0., 1.], "laws": [law, {**law, "composition": "exclusive"}]})


    def test_motion_window_uses_global_pose_and_local_completion_clock(self):
        points = [[0., 0.], [2., 0.], [0., 2.]]
        shifted = [[x + 1., y] for x, y in points]
        region = {"id": "ink", "role": "body", "pointOffset": 0, "points": [{"position": p} for p in points],
            "faces": [[0, 1, 2]], "opacity": 1., "layer": 0}
        completion = {"shape": [1, 4, 4, 4, 4],
            "values": [value for _ in range(4) for value in (-.6, -.2, .6, .9) for _pixel in range(16)]}
        result = self.evaluate("artwork.render-window", {"artwork": {"regions": [region]},
            "sampled": {"frameCount": 4, "fields": []},
            "solved": {"converged": True, "frames": [{"points": p} for p in [points, points, shifted, points, points]]},
            "source": {"pixels": {"shape": [1, 4, 4, 4], "values": [.25] * 48 + [1.] * 16},
                "locality": {"editable": [True] * 16}}, "completion": completion, "origin": 2})
        raster = result["media"]["values"]
        self.assertAlmostEqual(raster[0], -.6)  # Global frame 2 vacates the original pixel; use local frame 0.
        self.assertAlmostEqual(raster[16], .25)  # Global frame 3 leaves the source pixel untouched.
        self.assertAlmostEqual(raster[32], .6)  # Codec padding, not a purported motion observation.
        self.assertTrue(result["inspection"]["pixels"][0]["inferred"])

    def test_artwork_receiver_identity_is_exact_original_but_not_its_live_lease(self):
        from copy import deepcopy
        artwork={"frame":"original-pixels","regions":[{"id":"ink","points":[{"position":[0.,0.]}]}],
            "dynamics":None}
        pin={"namespace":"artwork-authority","revision":"exact-artwork-revision","object":"original-resource","sha256":"a"*64}
        first={"resourcePin":pin,"sourceSha256":pin["sha256"],
            "handle":{**pin,"lease":"initial-live-grant","lease_epoch":1,"generation":1}}
        renewed={**first,"handle":{**pin,"lease":"new-live-grant","lease_epoch":2,"generation":29}}
        initial=self.evaluate("artwork.receiver",{"artwork":artwork,"source":first,"sources":[]})
        actual=self.evaluate("artwork.receiver",{"artwork":artwork,"source":renewed,"sources":[]})
        self.assertEqual(initial,actual)
        self.assertEqual(actual["provenance"]["sourceImage"],pin)
        other=deepcopy(renewed)
        other["resourcePin"]["revision"]="different-artwork-revision"
        alternate=self.evaluate("artwork.receiver",{"artwork":artwork,"source":other,"sources":[]})
        self.assertNotEqual(alternate,initial)


    def test_subsequent_correction_replaces_only_the_same_native_point_and_clock(self):
        old = [{"frame": 2, "globalPoint": 0, "position": [1., 0.]},
               {"frame": 3, "globalPoint": 0, "position": [2., 0.]},
               {"frame": 2, "globalPoint": 1, "position": [0., 4.]}]
        updated = {"frame": 2, "globalPoint": 0, "position": [3., 0.]}
        result = self.evaluate("artwork.merge-targets", {"prior": old, "updates": [updated]})
        self.assertEqual(result, [old[1], old[2], updated])
        self.assertEqual(self.evaluate("artwork.merge-targets", {"prior": old, "updates": []}), old)

    def test_force_correction_derives_real_closed_commands_and_respects_enrolled_bounds(self):
        points=[[0.,0.],[2.,0.],[0.,2.]]
        actuator={"region":"ink","point":0,"coordinateUnit":"px","velocityUnit":"px/s",
            "forceUnit":"image-coordinate-load","maximumForce":0.5,"positionTolerance":1e-8,
            "velocityTolerance":1e-8,"evidence":["signed-actuator-calibration"]}
        artwork={"pointCount":3,"regions":[{"id":"ink","anchors":[],"pointOffset":0,
            "points":[{"position": p} for p in points]}],
            "contacts":[],"dynamics":{"inverseMass":[1.]*6,"damping":0.,"evidence":["signed-actuator-calibration"],
                "correctionActuators":[actuator],"initialVelocity":[0.]*6,"stateScale":[1.]*12,
                "forceScale":[1.]*6,"elasticEdges":[]}}
        baseline={"frames":[{"points":points,"velocity":[0.]*6} for _ in range(5)]}
        sampled={"times":[{"numerator":k,"denominator":1} for k in range(5)],"fields":[],"calls":[]}
        target={"region":"ink","point":0,"globalPoint":0,"frame":1,"position":[.125,0.],"velocity":[.125,0.]}
        edit={"firstFrame":0,"lastFrameExclusive":4}
        inputs={"artwork":artwork,"sampled":sampled,"targets":[target],"edit":edit,"priorSolved":baseline}
        loads=self.evaluate("artwork.correction-loads",inputs)
        self.assertEqual(loads["values"],[[.125,0.,0.,0.,0.,0.],[-.25,0.,0.,0.,0.,0.],
            [.125,0.,0.,0.,0.,0.],[0.,0.,0.,0.,0.,0.]])
        self.assertFalse(loads["continuousLoadTransferProved"])
        prepared=self.evaluate("artwork.dynamic-plan-with-loads",{"artwork":artwork,"sampled":sampled,
            "receiver":{"qBinding":{"coordinateUnits":["px"]*6}},"loads":loads})
        for step,law in zip(prepared["cycleInput"]["steps"],loads["values"]):
            self.assertEqual(step["forces"],law)
            self.assertEqual(step["forceExpressions"][0],{"op":"add","args":[{"op":"constant","value":0.0}]})
        # Independently integrate the authored unit metric and exact clock:
        # commands really move the point and return both cut derivatives.
        position=velocity=0.
        observed=[]
        for step in prepared["cycleInput"]["steps"]:
            velocity+=step["forces"][0]*step["dt"]
            position+=velocity*step["dt"]
            observed.append((position,velocity))
        self.assertEqual(observed,[(.125,.125),(0.,-.125),(0.,0.),(0.,0.)])
        proposed={"converged":True,"frames":deepcopy(baseline["frames"])}
        for index,(position,velocity) in enumerate(observed,1):
            proposed["frames"][index]["points"]=[[position,0.],*points[1:]]
            proposed["frames"][index]["velocity"][0]=velocity
        self.assertTrue(self.evaluate("artwork.verify-physical-correction",{"artwork":artwork,
            "targets":[target],"solved":proposed,"loads":loads})["physicalCorrection"]["targetChecks"][0]["passed"])
        invalid=deepcopy(inputs)
        invalid["artwork"]["dynamics"]["correctionActuators"][0]["maximumForce"]=.2
        with self.assertRaisesRegex(Exception,"within-enrolled-load-limit"):
            self.evaluate("artwork.correction-loads",invalid)
        candidate=lambda gain: self.evaluate("artwork.propose-correction-direction",{**invalid,"gain":gain})
        raw=candidate(1.0)
        backed_off=candidate(0.5)
        assert raw["compatible"] and backed_off["compatible"]
        def enroll(update):
            return self.evaluate("artwork.combined-physical-correction-candidate",{"artwork":invalid["artwork"],
                "sampled":sampled,"targets":[target],"prior":None,"update":update})
        assert enroll(raw["loads"])["admitted"] is False
        allowed=enroll(backed_off["loads"])
        assert allowed["admitted"] is True
        assert allowed["loads"]["values"][1][0]==-.125
        invalid=deepcopy(inputs)
        invalid["targets"][0]["velocity"]=[.25,0.]
        with self.assertRaisesRegex(Exception,"closed-planar-actuator-cuts"):
            self.evaluate("artwork.correction-loads",invalid)
        assert candidate(0.5)=={"compatible":False,"loads":None}

    def test_repeated_physical_correction_keeps_first_command_and_checks_summed_resultant(self):
        def actuator(point):
            return {"region":"ink","point":point,"coordinateUnit":"px","velocityUnit":"px/s",
                "forceUnit":"image-coordinate-load","maximumForce":.5,"positionTolerance":1e-8,
                "velocityTolerance":1e-8,"evidence":["enrolled-actuation"]}
        artwork={"pointCount":2,"regions":[{"id":"ink","anchors":[]}],
            "dynamics":{"evidence":["enrolled-actuation"],"correctionActuators":[actuator(0),actuator(1)]}}
        def command(first,values):
            return {"firstStep":first,"lastStep":first+len(values)-1,"values":values,
                "authority":"bounded-enrolled-actuators-not-original-Motion-law","forceUnit":"image-coordinate-load"}
        prior=command(1,[[.125,0.,0.,0.],[-.25,0.,0.,0.],[.125,0.,0.,0.]])
        update=command(2,[[0.,0.,.125,0.],[0.,0.,-.25,0.],[0.,0.,.125,0.]])
        inputs={"artwork":artwork,"sampled":{"times":[{"numerator":k,"denominator":1} for k in range(5)]},
            "targets":[{"region":"ink","point":index,"globalPoint":index} for index in range(2)],
            "prior":prior,"update":update}
        actual=self.evaluate("artwork.merge-physical-correction-loads",inputs)
        self.assertEqual(actual["values"],[[.125,0.,0.,0.],[-.25,0.,.125,0.],[.125,0.,-.25,0.],[0.,0.,.125,0.]])
        self.assertTrue(actual["priorCommandDigest"])
        bad=deepcopy(inputs)
        bad["update"]["values"][0]=[0.,0.,.45,.45]  # Each axis alone is under the limit.
        with self.assertRaisesRegex(Exception,"combined-planar-actuator-loads"):
            self.evaluate("artwork.merge-physical-correction-loads",bad)

    def test_native_kinematic_cut_locks_adjacent_derivatives_and_nonselected_regions(self):
        from asterion.owned.animation_correction_native import animation_correction_functions
        functions = animation_correction_functions("authored-regression", {"operation": "produce/planar", "extent": [4,1,1]})
        program = Program(R(result=Call("animation.check-kinematic", I("/boundary"), I("/old"), I("/edit"))),
                          {"animation.check-kinematic": functions["animation.check-kinematic"]})
        frame = {"points": [[0., 0.], [1., 1.]], "velocity": [0., 0., 0., 0.], "constraintDigest": "unchanged"}
        old = {"authority": "same-source-authority", "pointRegions": ["cloth", "face"],
            "frames": [deepcopy(frame) for _ in range(5)]}
        candidate = deepcopy(old)
        candidate["frames"][2]["points"][0] = [.5, 0.]
        edit = {"firstFrame": 1, "lastFrameExclusive": 3, "kinematicTargets": [{"region": "cloth"}]}
        def observe(proposal):
            return self.invoke(program, {"boundary": proposal, "old": old, "edit": edit}, ["result"])["result"]
        self.assertTrue(observe(candidate))
        adjacent = deepcopy(candidate)
        adjacent["frames"][1]["velocity"][0] = .125
        unrelated = deepcopy(candidate)
        unrelated["frames"][2]["points"][1] = [1., .9]
        for invalid in (old, adjacent, unrelated):
            with self.assertRaisesRegex(Exception, "actual-nonempty-planar-kinematic-change"):
                observe(invalid)


def read_apng_clock(data):
    """Independent container timing observer, not the product's encoder."""
    if data[:8] != b"\x89PNG\r\n\x1a\n":
        raise AssertionError("Actual artifact is not a PNG stream")
    offset, frames, declared = 8, [], None
    while offset < len(data):
        size = struct.unpack_from(">I", data, offset)[0]
        kind = data[offset + 4:offset + 8]
        payload = data[offset + 8:offset + 8 + size]
        if len(payload) != size or zlib.crc32(kind + payload) & 0xffffffff != struct.unpack_from(">I", data, offset + 8 + size)[0]:
            raise AssertionError("Actual APNG chunk extent or CRC differs")
        if kind == b"acTL":
            declared = struct.unpack_from(">I", payload)[0]
        elif kind == b"fcTL":
            numerator, denominator = struct.unpack_from(">HH", payload, 20)
            frames.append(Fraction(numerator, denominator or 100))
        offset += size + 12
    if declared != len(frames) or not frames or any(duration <= 0 for duration in frames):
        raise AssertionError("Actual APNG frame clock is incomplete")
    return frames


def observe_d24_independent_playback(apng, ugoira, original, admitted_editable, mark_pixels):
    """Observe actual D24 artifact pixels without retaining decoded sequences."""
    from PIL import Image, ImageChops, ImageSequence

    assert original.size == (1600, 2400)
    assert admitted_editable.size == original.size and admitted_editable.mode == "L"
    counts = admitted_editable.histogram()
    assert counts[0] > 0 and counts[255] > 0 and not any(counts[1:255])
    protected = ImageChops.invert(admitted_editable)
    assert protected.getpixel((400,600)) == 255
    assert mark_pixels and all(protected.getpixel(tuple(point)) == 255 for point in mark_pixels)
    apng_clock = read_apng_clock(apng)
    assert apng_clock == [Fraction(1, 20)]*120
    max_expanded_member = original.width*original.height*5 + (1<<20)
    with Image.open(io.BytesIO(apng)) as video, zipfile.ZipFile(io.BytesIO(ugoira)) as archive:
        entries = archive.infolist()
        assert video.n_frames == 120 and len(entries) == 121
        assert len({member.filename for member in entries}) == 121
        schedule_row = archive.getinfo("animation.json")
        assert 0 < schedule_row.file_size <= 1<<16
        with archive.open(schedule_row) as stream:
            schedule=json.load(stream)
        assert set(schedule)=={"frames"} and isinstance(schedule["frames"],list) and len(schedule["frames"])==120
        names=[]
        for key in schedule["frames"]:
            assert set(key)=={"file","delay"} and type(key["delay"]) is int and key["delay"]==50
            name=key["file"]
            assert isinstance(name,str) and name.endswith(".png") and "/" not in name and "\\" not in name and name not in names
            names.append(name)
        assert {member.filename for member in entries}=={"animation.json",*names}
        first=None
        motion=False
        for i,apng_frame in enumerate(ImageSequence.Iterator(video)):
            assert i < len(names) and apng_frame.size==original.size
            apng_frame=apng_frame.convert("RGBA")
            entry=archive.getinfo(names[i])
            assert 0 < entry.file_size <= max_expanded_member
            with archive.open(entry) as stream, Image.open(stream) as png:
                assert png.format=="PNG" and png.size==original.size and png.n_frames==1
                final=png.convert("RGBA")
            # Compare every decoded byte across independent containers,
            # including RGB stored under alpha and all protected pixels.
            assert all(band.getbbox() is None for band in ImageChops.difference(apng_frame,final).split())
            delta=ImageChops.difference(original,final).split()
            assert all(ImageChops.multiply(band,protected).getbbox() is None for band in delta)
            assert all(final.getpixel(tuple(point))==original.getpixel(tuple(point)) for point in mark_pixels)
            fingerprint=sha256(final.tobytes()).digest()
            if first is None:
                first=fingerprint
            else:
                motion|=first!=fingerprint
        assert motion


def test_frozen_two_file_motion_consumption_and_actual_independent_output():
    """Later execution requires a frozen real E04/K06 acquisition case.

    The manifest supplies trusted source files, exact SHA pins, separately
    issued temporary query/invoke leases and the real ordinary production
    request. It cannot replace those sources with precomputed field arrays.
    """
    from PIL import Image, ImageSequence
    location = os.environ.get("ASTERION_ARTWORK_MOTION_ACCEPTANCE_CASE")
    if not location:
        raise OwnedFault("unacquired_acceptance_case", "Real acquired E04 and two independent K06 files are required in the authorized execution phase")
    case = json.loads(Path(location).read_text("utf-8"))
    if case.get("schema") != "asterion.artwork-motion-acceptance/1" or case.get("executionAuthorized") is not True:
        raise OwnedFault("permission_denied", "Actual native artwork execution requires its explicit phase grant")
    for source in case["sourceFiles"]:
        assert sha256(Path(source["path"]).read_bytes()).hexdigest() == source["sha256"]
    library = NativeLibrary(case["nativeLibrary"])
    with library.open(case["executable"], **case["openOptions"]) as session:
        for request in case["clipRequests"]:
            assert request["method"] == "clipAttach"
            assert session.request(request)["receiverUnchanged"] is True
        request = deepcopy(case["productionRequest"])
        assert request["method"] == "nativeInvoke" and request["inputs"]["nativeArtwork"] is None
        imported = session.request({**case["imageImportGrant"], "method": "nativeImport", "path": case["originalImage"],
            "mime": "image/png", "filename": "original.png"})
        assert imported["receiverUnchanged"] is True
        assert imported["sha256"] == sha256(Path(case["originalImage"]).read_bytes()).hexdigest()
        request["inputs"]["nativeInputs"] = {"source": [imported]}
        form = session.request({"method": "derivativeAction", "operation": "prepare", "object": case["productionObject"], "action": "produce"})
        slot = next(row for row in form["actionPrompt"]["cooperationSlots"] if row["id"] == "motionSources")
        selected = []
        for expected in case["motionPins"]:
            matches = [offer for offer in slot["offers"] if all(offer[key] == expected[key] for key in ("namespace", "revision", "operation"))]
            assert len(matches) == 1
            selected.append({key: matches[0][key] for key in ("namespace", "revision", "operation", "lease", "lease_epoch", "generation", "binding")})
        request["inputs"]["motionSources"] = selected
        assert len(selected) >= 2 and len({row["namespace"] for row in selected}) == len(selected)
        d24 = case.get("controllingFixture") == "D24"
        if d24:
            request["inputs"].update({"deterministic":True,"outputFormat":"apng"})
            assert len(selected)==2 and request["inputs"].get("nativeScene") is None
            assert "geometry" not in request["inputs"]["nativeInputs"]
        result = session.request(request)["result"]
        other_result = None
        if d24:
            request["inputs"]["outputFormat"]="ugoira"
            other_result = session.request(request)["result"]
    construction = next(row["payload"] for row in result["objects"] if row["id"] == result["construction"])
    motion = construction["motionConstruction"]
    assert len(motion["sampled"]["calls"]) == len(selected)
    assert all(call["invocation"]["result"]["source"]["namespace"] == selected[i]["namespace"]
        for i, call in enumerate(motion["sampled"]["calls"]))
    assert motion["solved"]["converged"] is True and motion["sourceAuthorityUnchanged"] is True
    artifact = next(row for row in result["artifacts"] if row["filename"].endswith(".apng"))
    data = bytes(artifact["bytes"]["nativeBytes"])
    assert sha256(data).hexdigest() == artifact["sha256"]
    clock = read_apng_clock(data)
    assert len(clock) == case["expectedFrameCount"] and sum(clock) == Fraction(*case["expectedDuration"])
    original = Image.open(case["originalImage"]).convert("RGBA")
    if d24:
        alternate = next(row for row in other_result["artifacts"] if row["filename"].endswith((".ugoira",".zip")))
        archive = bytes(alternate["bytes"]["nativeBytes"])
        assert sha256(archive).hexdigest() == alternate["sha256"]
        mask_case = case["independentEditableRegionWithTransitionBand"]
        mask_bytes = Path(mask_case["path"]).read_bytes()
        assert sha256(mask_bytes).hexdigest() == mask_case["sha256"]
        with Image.open(io.BytesIO(mask_bytes)) as mask:
            assert mask.format == "PNG"
            observe_d24_independent_playback(data,archive,original,mask,case["independentLeftEyeMarkPixels"])
        assert original.getpixel((400,600)) == (28,44,72,255)
    else:
        first, motion_observed, count = None, False, 0
        with Image.open(io.BytesIO(data)) as image:
            for frame in ImageSequence.Iterator(image):
                rgba = frame.convert("RGBA")
                for point in case["protectedPixels"]:
                    assert rgba.getpixel(tuple(point)) == original.getpixel(tuple(point))
                fingerprint=sha256(rgba.tobytes()).digest()
                if first is None:
                    first=fingerprint
                else:
                    motion_observed|=first!=fingerprint
                count+=1
        assert count == len(clock) and motion_observed
    assert construction["empiricalAcceptance"] == "pending"
    assert result["state"] == "unaccepted-candidate"
