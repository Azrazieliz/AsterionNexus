"""Future actual native Knowledge reconstruction and transfer fixtures.

These are source fixtures only. A separately authorized run must provide the
real native library. Synthetic numerical observations are created inside the
tests; they are neither acquired artistic knowledge nor acceptance evidence.
"""
from copy import deepcopy
import math
import os
from pathlib import Path
import tempfile
import unittest
import uuid

from asterion.knowledge_providers import Assembly,C,I,R,Call,Program,ordinary_contract
from asterion.native_host import NativeLibrary
from asterion.store import Fault
from asterion.owned.contracts import Budget
from asterion.owned.creator import WorkItem
from asterion.owned.closure_native import closure_functions
from asterion.owned.knowledge_reconstruction_native import compile_reconstruction,reconstruction_contract,common_functions
from asterion.knowledge_motion_native_fit import motion_functions
from asterion.owned.character_reconstruction_profile import character_profile_functions


def policy():
    return {"maximumSources":32,"maximumObservations":256,"maximumSystems":16,"maximumDimensions":4,"maximumBasis":16,
        "maximumIterations":16,"maximumCoordinateSweeps":128,"minimumFitWorks":1,"minimumSelectionWorks":1,
        "huberThreshold":3.0,"pivotTolerance":1e-12,"coefficientTolerance":1e-8,"kktTolerance":1e-8,"lossTolerance":1e-9,
        "maximumSelectionRms":.05,"strokeDegree":2,"maximumTreeDepth":3,"minimumLeafSamples":1,"treeCodeCost":.1,
        "coefficientBounds":[-100.0,100.0],"periodGrid":3,"harmonics":1,"minimumTrackSamples":5,"maximumWarpCells":81,
        "maximumWarpBand":2,"minimumPeriod":.5,"maximumPeriod":1.5,"phaseSamples":9,"periodClock":100,
        "minimumCompleteCycles":2,"minimumPeriodSeparation":.001,"maximumAlignmentCost":1.0,"coefficientBound":100.0,
        "maximumInterpolationGap":.13,"maximumNativeSourceBytes":1<<20,"maximumPixelsPerObservation":64,
        "observationNumerics":{"maximumExpressionNodes":4096,"maximumExpressionDepth":64,
            "continuous":{"maximumIntervals":4096,"maximumDepth":24,"minimumParameterWidth":1e-8,"scaledTolerance":1e-8}},
        "closureCalibration":{category:{"absoluteTolerance":1e-7,"relativeTolerance":0.0} for category in
            ("phase","pose","velocity","contact","topology","opacity","material","events","conservation")},
        "calibration":{"independent":True,"revision":"authored-equations-only","evidence":["equations"]}}


def source(root,work,derivative,rows):
    return {"root":root,"sha256":root,"groups":[work],"epistemic":"retained-signed-native-source",
        "source":{"revision":"actual-fixture-source-revision"},"native":{"reconstructionEvidence":{
            "schema":"asterion.native-reconstruction-evidence/1","derivative":derivative,
            "observations":[{**row,"id":root+"/"+str(index),"sourceWork":work,"sourceRoots":[root],"uncertainty":[]}
                for index,row in enumerate(rows)]}}}


def native_fixture_budget():
    # Match the existing authored acquisition assembly grant, without modifying
    # native metering or production admission defaults.
    return {"work": 10_000_000_000, "read_bytes": 1 << 30,
            "output_bytes": 1 << 30, "memory_bytes": 1 << 30,
            "depth": 128, "branches": 1_000_000}


class NativeKnowledgeReconstruction(unittest.TestCase):
    def setUp(self):
        self.assertIn("ASTERION_NATIVE_LIBRARY",os.environ,"Authorized execution requires the actual separately built native library")
        self.library=NativeLibrary(os.environ["ASTERION_NATIVE_LIBRARY"])
        self.directory=tempfile.TemporaryDirectory();self.addCleanup(self.directory.cleanup)
        self.root=Path(self.directory.name);self.namespace=str(uuid.uuid4());self.key=self.root/"authored-key"
        self.key.write_bytes(bytes.fromhex("9d61b19deffd5a60ba844af492ec2cc44449c5697b326919703bac031cae7f60"))
        self.trust={self.namespace:["d75a980182b10ab7d54bfed3c964073a0ee172f3daa62325af021a68f707511a"]}

    def invoke(self,program,inputs,contract):
        # Exercise the actual compiled reconstruction operator in an isolated
        # signed mathematical carrier, not a purported complete E09 product.
        item=WorkItem("authored-native-equations","K07","original",None,(),self.namespace,"authored-synthetic-regression",("native-reconstruction-equations",),
            {"export_policy":{},"maximum_input_bytes":64<<20},7)
        assembly=Assembly(item,Budget(1<<30,10_000_000_000,1<<30),self.namespace)
        assembly.program("fit",program,contract)
        profile=assembly.object("asterion.profile","asterion:profile",{"content":{},
            "data":{"taxonomy":{"families":{},"terms":{},"candidates":{}}},"operations":assembly.operations})
        native=assembly.finish();path=self.root/(str(uuid.uuid4())+".asterion")
        exports={**native["exports"],"asterion.profile":{"object":profile,
            "contract":ordinary_contract("regression","profile",[],["native"]),"policy":{},
            "closureRoots":[{"table":"objects","id":profile}]}}
        self.library.construct({"construct":True,"edit":True,"budget":native_fixture_budget(),"path":str(path),"namespace":self.namespace,"profile":"K07",
            "signingKeyFile":str(self.key),"trustedKeys":self.trust,"records":native["records"],"chunks":native["chunks"],
            "exports":exports,"ownedRoots":native["ownedRoots"],"evidenceRoots":[],"validationReceipts":[]})
        with self.library.open(path,trustedKeys=self.trust,compute=True,budget=native_fixture_budget()) as session:
            return session.request({"method":"nativeInvoke","operation":"fit","inputs":inputs})["result"]

    def test_native_period_selection_scores_actual_originals_without_retuning_the_candidate(self):
        p=policy()
        f={**common_functions(p,"K06"),**motion_functions(p)}
        program=Program(R(
            correct=Call("motion.compare-original-track",I("/original"),C(1.0),I("/coefficients")),
            wrong=Call("motion.compare-original-track",I("/original"),C(0.5),I("/coefficients"))),f)
        original={"id":"independent","sourceWork":"untouched-selection","phaseOrigin":0.,"samples":[
            {"time":frame/4,"value":[value,99.],"visible":[True,False],"sigma":1.}
            for frame,value in enumerate([0.,1.,0.,-1.,0.])]}
        contract=ordinary_contract("motion","independent-original-period-score",["original","coefficients"],["correct","wrong"])
        measured=self.invoke(program,{"original":original,"coefficients":[[0.,1.,0.],[0.,0.,0.]]},contract)
        self.assertAlmostEqual(measured["correct"]["meanSquare"],0.,places=10)
        self.assertAlmostEqual(measured["wrong"]["meanSquare"],0.4,places=12)
        self.assertEqual([row["observedCoordinates"] for row in measured["correct"]["checks"]],[[0]]*5)

    def reconstruct(self,derivative,evidence):
        program=compile_reconstruction(self.namespace,{"derivative":derivative,"reconstruction_policy":policy()}, {})
        return self.invoke(program,{"evidence":evidence,"objective":{"identity":"authored"},"seed":7,"revision":"actual-fitter-revision"},reconstruction_contract(derivative))

    def style_sources(self):
        def rows(root,partition,points):
            return [{"system":"shape","kind":"morphometry","partition":partition,"neutral":[x,y],"target":[1+2*x,3-y],"sigma":1.0,"role":"authored-role",
                "controls":{"independent":True,"evidence":[root],"neutral":{"pose":"neutral"},"treated":{"pose":"neutral"},"attribution":"authored-equation"},
                "neutralFrame":"test-frame","targetFrame":"test-frame","neutralUnits":"1","targetUnits":"1"} for x,y in points]
        return [source("fit-source","work-A","K04",rows("fit-source","fit",[(-1,-1),(-1,1),(1,-1),(1,1)])),
            source("selection-source","work-B","K04",rows("selection-source","selection",[(.2,.3),(-.5,.4)]))]

    def test_period_aliases_require_complete_independent_selection_evidence(self):
        p=policy()
        functions={**common_functions(p,"K06"),**motion_functions(p)}
        program=Program(R(ranking=Call("motion.select-period",I("/fit"),I("/candidates"),I("/selection"))),functions)

        def original(work,steps,duration):
            return {"id":work,"sourceWork":work,"phaseOrigin":0,
                "samples":[{"time":i/steps,"value":[math.sin(2*math.pi*i/steps)],"visible":[True],"sigma":0.1}
                    for i in range(duration*steps+1)]}

        def candidate(numerator,denominator=1):
            return {"clock":{"numerator":numerator,"denominator":denominator},
                "period":numerator/denominator,"score":0.0}

        tracks={"fit":[original("fit-period-observation",8,2)],"selection":[original("independent-period-observation",16,4)]}
        contract=ordinary_contract("regression","period-selection",["fit","candidates","selection"],["ranking"])
        chosen=self.invoke(program,{**tracks,"candidates":[candidate(1,2),candidate(1)]},contract)["ranking"]
        self.assertEqual(chosen["chosen"]["candidate"]["period"],1.0)
        self.assertEqual(len(chosen["evaluations"]),2)
        self.assertFalse(chosen["independentProducedCycleAcceptance"])
        with self.assertRaisesRegex(Exception,"ambiguous-period-alternative-lacks-independent-visible-support"):
            self.invoke(program,{**tracks,"candidates":[candidate(1),candidate(3)]},contract)

    def test_known_character_metric_root_does_not_authorize_an_invented_boundary_position(self):
        from asterion.knowledge_character_surface_completion import completion_program
        functions=completion_program({"maximumVertices":8,"maximumFaces":8}, {})["functions"]
        args={"source":{"schema":"asterion.character-metric-observations/1","evidenceRoot":"approved-root",
            "sourceWork":"fit-work","captureLineage":["camera-a"],"acquisitionRevision":"metric-v1",
            "epistemic":"triangulated-from-pinned-observations","frame":"part","units":"m",
            "observations":{"vertex-a":{"vertex":"vertex-a","visibility":"observed","position":[1,2,3]}}},
            "request":{"frame":"part","units":"m"},
            "vertex":{"id":"vertex-a","evidence":"approved-root","visibility":"boundary","position":None}}
        body=Program(R(bound=Call("completion.validate",I("/vertex"),I("/source"),I("/request"))),functions)
        contract=ordinary_contract("regression","binding-character-metric-witness",["source","request","vertex"],["bound"])
        self.assertEqual(self.invoke(body,args,contract)["bound"]["position"],[1,2,3])
        observation=args["source"]["observations"]["vertex-a"]
        # Older position-only observations preserve an explicit authored chart.
        args["vertex"]["chart"]=[0.25,0.75]
        self.assertEqual(self.invoke(body,args,contract)["bound"]["chart"],[0.25,0.75])
        # Ordinary selections need only the ID once the registry has a chart.
        observation["chart"]=[0.125,0.875]
        del args["vertex"]["chart"]
        self.assertEqual(self.invoke(body,args,contract)["bound"]["chart"],[0.125,0.875])
        args["vertex"]["chart"]=[0.125,0.875]
        self.assertEqual(self.invoke(body,args,contract)["bound"]["chart"],observation["chart"])
        args["vertex"]["chart"]=[0.875,0.125]
        with self.assertRaisesRegex(Exception,"caller-chart-is-not-the-actual-authorized-metric-chart"):
            self.invoke(body,args,contract)
        del args["vertex"]["chart"]
        args["vertex"]["position"]=[1,2,4]
        with self.assertRaisesRegex(Exception,"caller-position-is-not-the-actual-authorized-metric-observation"):
            self.invoke(body,args,contract)

    def test_contact_binding_lowers_real_face_anchors_and_thickness_not_arbitrary_contact_scalars(self):
        from asterion.owned.mechanical_contact_binding import binding_functions
        operation=Program(R(contact=Call("contact.geometry",I("/geometry"),I("/anchors"))),binding_functions())
        points=[[0,0,1],[1,0,1],[0,1,1],[0,0,0],[1,0,0],[0,1,0]]
        inputs={"geometry":{"vertices":[{"position":p} for p in points],
            "triangles":[{"source":{"component":"first","triangle":0},"vertices":[0,1,2],"thickness":0.125},
                         {"source":{"component":"second","triangle":0},"vertices":[3,4,5],"thickness":0.125}]},
            "anchors":{"first":{"component":"first","triangle":0,"barycentric":[1,0,0]},
                       "second":{"component":"second","triangle":0,"barycentric":[1,0,0]}}}
        contract=ordinary_contract("regression","native-contact-geometry",["geometry","anchors"],["contact"])
        captured=self.invoke(operation,inputs,contract)["contact"]
        self.assertEqual(captured["offset"],{"op":"constant","value":-0.25})
        self.assertEqual(captured["scope"]["second"],{"component":"second","triangle":0})
        inputs["anchors"]["second"]["triangle"]=1
        with self.assertRaisesRegex(Exception,"actual-independent-contact-face-incidence"):
            self.invoke(operation,inputs,contract)

    def test_discovery_catalog_excludes_unselected_transient_rows_not_other_actual_constraints(self):
        from asterion.owned.mechanical_contact_binding import binding_functions
        body=Program(R(rows=Call("contact.scope-discovery-catalog",I("/catalog"),I("/discovery"))),binding_functions())
        contract=ordinary_contract("regression","native-contact-discovery-catalog",["catalog","discovery"],["rows"],nullable=("discovery",))
        def template(name, frame):
            return {"id":name,"friction":{"frame":{"schema":frame}}}
        rows=[template("ordinary","asterion.native-co-rotating-deforming-bearing/1"),
              template("first","asterion.native-proper-carrier-finite-impact/1"),
              template("second","asterion.native-independent-axial-finite-impact/1"),
              template("unrelated","asterion.native-proper-carrier-finite-impact/1")]
        cases=[({"contacts":[{"constraint":"first"},{"constraint":"second"}]},rows[:3]),
               ({"constraint":"second"},[rows[0],rows[2]]),(None,rows)]
        for discovery,expected in cases:
            self.assertEqual(self.invoke(body,{"catalog":rows,"discovery":discovery},contract)["rows"],expected)

    def test_native_style_recovers_actual_controlled_affine_parameters(self):
        actual=self.reconstruct("K04",self.style_sources())
        self.assertEqual(actual["state"],"fitted-unaccepted-native-knowledge")
        fit=actual["fittedKnowledge"]["shape"]
        for observed,expected in zip(fit["value"]["coefficients"],[[1,2,0],[3,0,-1]]):
            for a,b in zip(observed,expected):self.assertAlmostEqual(a,b,places=7)
        self.assertFalse(fit["independentlyAccepted"])
        self.assertEqual(set(fit["sourceScope"]["sourceWorks"]),{"work-A","work-B"})

    def test_unenrolled_palette_and_unbound_raw_style_sources_do_not_block_independent_morphometry(self):
        evidence=self.style_sources()
        # The existing morphometry cohort has its own independent controls.
        # A separate palette cohort has real numeric observations but no
        # enrolled per-system luminance law; it must stay unresolved.
        for package in evidence:
            rows=package["native"]["reconstructionEvidence"]["observations"]
            extra={**deepcopy(rows[0]),"system":"material-without-law",
                   "kind":"material-palette","band":"authored-band","colorSpace":"linear-srgb",
                   "target":[.2,.3,.4],"id":rows[0]["id"]+"/palette"}
            rows.append(extra)
        result=self.reconstruct("K04",evidence)
        self.assertIn("shape",result["fittedKnowledge"])
        self.assertNotIn("material-without-law",result["fittedKnowledge"])
        self.assertTrue(result["uncertainty"])
        # A raw paired observation cannot fall back to caller-provided
        # coefficients when its actual extraction grant is absent.
        for package in evidence:
            rows=package["native"]["reconstructionEvidence"]["observations"]
            for row in rows:
                if row["system"]=="shape":
                    row["pairedNative"]={"neutral":{"sourceRoot":"not-enrolled"}}
        result=self.reconstruct("K04",evidence)
        self.assertNotIn("shape",result["fittedKnowledge"])

    def test_native_style_does_not_claim_underdetermined_or_confounded_parameters(self):
        evidence=self.style_sources()
        for row in evidence[0]["native"]["reconstructionEvidence"]["observations"]:row["neutral"]=[0,0]
        result=self.reconstruct("K04",evidence)
        self.assertEqual(result["fittedKnowledge"],{})
        self.assertTrue(result["uncertainty"][0]["missingObligations"])
        evidence=self.style_sources()
        evidence[0]["native"]["reconstructionEvidence"]["observations"][0]["controls"]["treated"]={"pose":"different"}
        result=self.reconstruct("K04",evidence)
        self.assertEqual(result["fittedKnowledge"],{})

    def test_work_partition_or_observation_scope_forgery_is_rejected(self):
        evidence=self.style_sources();evidence[1]["groups"]=["work-A"]
        for row in evidence[1]["native"]["reconstructionEvidence"]["observations"]:row["sourceWork"]="work-A"
        with self.assertRaises(Fault):self.reconstruct("K04",evidence)
        evidence=self.style_sources();evidence[0]["native"]["reconstructionEvidence"]["observations"][0]["sourceRoots"]=["not-granted"]
        with self.assertRaises(Fault):self.reconstruct("K04",evidence)

    def test_actual_musical_counts_keep_exact_clock_and_unknown_functions(self):
        sequence=[{"function":"A","startTick":0,"durationTicks":4},{"function":"B","startTick":4,"durationTicks":8}]
        row={"system":"form","kind":"form","era":"observed-era","role":"whole","ticksPerBeat":4,"posteriorWeight":2,"sequence":sequence}
        evidence=[source("a","work-a","K05",[{**row,"partition":"fit"}]),source("b","work-b","K05",[{**row,"partition":"selection"}])]
        result=self.reconstruct("K05",evidence)["fittedKnowledge"]["form"]["value"]
        self.assertEqual(result["states"]["A"]["next"],[{"value":"B","weight":2}])
        self.assertIs(type(result["states"]["A"]["next"][0]["weight"]),int)
        self.assertEqual(result["states"]["B"]["durations"],[{"value":8,"weight":2}])
        evidence[1]["native"]["reconstructionEvidence"]["observations"][0]["sequence"]=deepcopy(sequence)
        evidence[1]["native"]["reconstructionEvidence"]["observations"][0]["sequence"][1]["function"]="unobserved"
        result=self.reconstruct("K05",evidence)
        self.assertEqual(result["fittedKnowledge"],{})
        self.assertEqual(result["state"],"missing-independent-native-evidence")

    def test_finite_observed_motion_preserves_joins_gaps_and_outside_without_wrap(self):
        from asterion.knowledge_motion_native_finite import contract as sample_contract,program as sample_program
        p={**policy(),"maximumInterpolationGap":1.01}
        functions={**common_functions(p,"K06"),**motion_functions(p)}
        def track(partition,root,clock,measurements,visible):
            return {"partition":partition,"sourceWork":root,"sourceRoots":[root],
                    "domain":{"quantity":"offset"},"frame":"observed-rail","units":"m","representation":"native-3d",
                    "samples":[{"time":t,"value":[y],"visible":[v],"sigma":.01}
                        for t,y,v in zip(clock,measurements,visible,strict=True)]}
        evidence=[
            track("fit","original-rail-a",[0,1,2,3,4,5],[0,1,3,99,7,9],[True,True,True,False,True,True]),
            track("selection","original-rail-b",[.5,1.5,2.5,3.5,4.5],[.5,2,4,6,8],[True]*5),
        ]
        fitted=self.invoke(Program(R(finite=Call("motion.finite.reconstruct",I("/tracks"))),functions),{"tracks":evidence},
            ordinary_contract("fixture","finite-original-Motion",["tracks"],["finite"]))["finite"]
        self.assertFalse(fitted["wrap"])
        self.assertIsNone(fitted["period"])
        self.assertEqual([(piece["start"],piece["end"]) for piece in fitted["segments"]],[(0,1),(1,2),(4,5)])
        times=[[0,1],[1,2],[1,1],[3,1],[9,2],[5,1],[6,1]]
        sample=self.invoke(sample_program(C({"rail":fitted})),{"system":"rail","times":times},sample_contract())
        rows=sample["samples"]
        self.assertEqual([row["value"] for row in rows],[[0],[.5],[1],None,[8],[9],None])
        self.assertEqual((rows[2]["derivativeFromLeft"],rows[2]["derivativeFromRight"]),([1],[2]))
        self.assertIsNone(rows[-2]["derivativeFromRight"])
        self.assertEqual(rows[-1]["state"],"out-of-observation-support")
        evidence[1]["sourceRoots"]=["original-rail-a"]
        with self.assertRaisesRegex(Fault,"finite-Motion-needs-separate"):
            self.invoke(Program(R(finite=Call("motion.finite.reconstruct",I("/tracks"))),functions),{"tracks":evidence},
                ordinary_contract("fixture","finite-original-Motion",["tracks"],["finite"]))

    def test_actual_cycle_alignment_matches_independent_dynamic_program(self):
        p=policy();functions={**common_functions(p,"K06"),**motion_functions(p)}
        a=[{"value":[x],"sigma":1.0} for x in [0,1,2,1,0]]
        b=[{"value":[x],"sigma":1.0} for x in [0,.5,2,1,0]]
        independent=[[math.inf]*len(b) for _ in a]
        for i in range(len(a)):
            for j in range(len(b)):
                if abs(i-j)>p["maximumWarpBand"]:continue
                candidates=[independent[x][y] for x,y in [(i-1,j-1),(i-1,j),(i,j-1)] if x>=0 and y>=0]
                previous=0 if i==j==0 else min(candidates,default=math.inf)
                independent[i][j]=previous+(a[i]["value"][0]-b[j]["value"][0])**2
        result=self.invoke(Program(R(alignment=Call("motion.align",I("/a"),I("/b"))),functions),{"a":a,"b":b},
            ordinary_contract("fixture","actual-cycle-alignment",["a","b"],["alignment"]))["alignment"]
        self.assertAlmostEqual(result["cost"],independent[-1][-1])
        self.assertEqual(result["pairs"][0],[0,0]);self.assertEqual(result["pairs"][-1],[4,4]);self.assertTrue(result["complete"])

    def test_obscured_first_cycle_uses_a_later_observed_cycle_without_filling_it(self):
        p=policy()
        functions={**common_functions(p,"K06"),**motion_functions(p)}
        track={"representation":"native-2d","phaseOrigin":0.0,"samples":[
            {"time":j/8,"value":[math.sin(2*math.pi*j/8)],"visible":[j!=4],"sigma":.1}
            for j in range(17)]}
        program=Program(R(cycle=Call("motion.cycle",Call("motion.track",I("/track")),C(1.0))),functions)
        result=self.invoke(program,{"track":track},ordinary_contract("fixture","visible-cycle",["track"],["cycle"]))
        self.assertEqual(len(result["cycle"]),9)
        self.assertEqual(result["cycle"][0]["time"],1.0)
        self.assertEqual(result["cycle"][-1]["time"],2.0)
        for sample in result["cycle"]:
            self.assertTrue(all(time>=1.0 for time in sample["support"]))

    def test_original_cubic_and_step_controls_are_not_reinterpreted_as_linear_motion(self):
        p={**policy(),"maximumInterpolationGap":2.}
        functions={**common_functions(p,"K06"),**motion_functions(p)}
        program=Program(R(sample=Call("motion.interpolate",I("/track"),I("/time"))),functions)
        contract=ordinary_contract("fixture","exact-original-motion-curve",["track","time"],["sample"])
        def sample(track,time):
            return self.invoke(program,{"track":track,"time":time},contract)["sample"]
        track={"originalInterpolation":"CUBICSPLINE","samples":[
            {"time":0.,"value":[0.],"visible":[True],"sigma":.1,"incoming":[0.],"outgoing":[4.]},
            {"time":1.,"value":[0.],"visible":[True],"sigma":.1,"incoming":[-4.],"outgoing":[0.]}]}
        result=sample(track,.5)
        self.assertAlmostEqual(result["value"][0],1.)
        self.assertEqual(result["sourceInterpolation"],"CUBICSPLINE")
        track["originalInterpolation"]="STEP"
        track["samples"][1]["value"]=[2.]
        self.assertEqual(sample(track,.5)["value"],[0.])
        self.assertEqual(sample(track,1.)["value"],[2.])
        rotation={"originalInterpolation":"LINEAR","sourceChannelPath":"rotation","samples":[
            {"time":0.,"value":[0.,0.,0.,1.],"visible":[True]*4,"sigma":.1},
            {"time":1.,"value":[0.,0.,1.,0.],"visible":[True]*4,"sigma":.1}]}
        observed=sample(rotation,.25)["value"]
        self.assertAlmostEqual(observed[2],math.sin(math.pi/8))
        self.assertAlmostEqual(observed[3],math.cos(math.pi/8))

    def test_owned_periodic_cubic_fitting_basis_preserves_exact_wrapped_local_support(self):
        p={**policy(),"periodicBasis":"periodic-cubic","cyclicCubicControls":4}
        functions={**common_functions(p,"K06"),**motion_functions(p)}
        program=Program(R(at=Call("motion.basis",I("/phase"))),functions)
        contract=ordinary_contract("fixture","actual-periodic-cubic-basis",["phase"],["at"])
        self.assertEqual(self.invoke(program,{"phase":0.},contract)["at"],[1.,0.,0.,0.])
        expected=[.5625,.5625,-.0625,-.0625]
        for phase in (.125,1.125,-.875):
            self.assertEqual(self.invoke(program,{"phase":phase},contract)["at"],expected)

    def test_phone_native_physical_fit_distinguishes_acquired_fixed_and_simulated_inputs(self):
        p=policy()
        functions={**common_functions(p,"K06"),**motion_functions(p)}
        model={"frame":"world","equationUnits":["N"],"minimumIndependentObservedConditions":2,"parameters":[
            {"id":"mass","units":"kg","initial":1.,"bounds":[.1,10.],
             "terms":[{"equation":0,"signal":"acceleration","component":0,"signalUnits":"m/s2","factor":1.}]},
            {"id":"damping","units":"N s/m","initial":1.,"bounds":[1.,1.],
             "terms":[{"equation":0,"signal":"velocity","component":0,"signalUnits":"m/s","factor":1.}]}]}
        def row(name,partition,acceleration,velocity,kind="observed",force=None):
            return {"id":name,"sourceWork":name,"condition":name,"partition":partition,"observationKind":kind,
                "sourceRoots":[name],"frame":"world","equationUnits":["N"],"physicalModel":model,"sigma":[1.],
                "right":[2*acceleration+velocity if force is None else force],
                "signals":{"acceleration":{"value":[acceleration],"units":"m/s2","evidence":[name]},
                           "velocity":{"value":[velocity],"units":"m/s","evidence":[name]}}}
        rows=[row("fit-a","fit",1.,.25),row("fit-b","fit",2.,.5),
              row("real-heldout","selection",3.,.75),row("simulation","selection",1.,2.,"simulated",100.)]
        program=Program(R(result=Call("motion.physical.fit",I("/rows"))),functions)
        result=self.invoke(program,{"rows":rows},ordinary_contract("fixture","actual-physical-Motion-fit",["rows"],["result"]))["result"]
        self.assertAlmostEqual(result["parameters"]["mass"]["value"],2.)
        self.assertTrue(result["parameters"]["mass"]["acquired"])
        self.assertFalse(result["parameters"]["damping"]["acquired"])
        self.assertEqual([row["source"] for row in result["independentObservations"]],["real-heldout"])
        self.assertFalse(result["simulatedEvidenceIsObservedEvidence"])
        rows[2]["sourceRoots"] = rows[0]["sourceRoots"]
        with self.assertRaises(Exception):
            self.invoke(program,{"rows":rows},ordinary_contract("fixture","actual-physical-Motion-fit",["rows"],["result"]))

    def test_exact_grid_ticks_cannot_hide_intertick_occlusion_or_missing_support(self):
        p={**policy(),"maximumInterpolationGap":.2}
        def window_source(times,visible):
            return {"representation":"native-2d","phaseOrigin":0.0,"samples":[
                {"time":t,"value":[t],"visible":[visible(t)],"sigma":.1} for t in sorted(times)]}
        def cycle(p, track):
            functions={**common_functions(p,"K06"),**motion_functions(p)}
            program=Program(R(cycle=Call("motion.cycle",Call("motion.track",I("/track")),C(1.0))),functions)
            return self.invoke(program,{"track":track},ordinary_contract("fixture","visible-cycle",["track"],["cycle"]))["cycle"]
        grid=[j/8 for j in range(17)]
        hidden=cycle(p,window_source(grid+[.0625],lambda t:t!=.0625))
        self.assertEqual(hidden[0]["time"],1.0)
        # Exact .125s phase-tick measurements still do not support the
        # first cycle when the raw maximum-gap grant is shorter than that.
        dense_later=grid+[1+j/16 for j in range(1,16,2)]
        gap=cycle({**p,"maximumInterpolationGap":.1},window_source(dense_later,lambda t:True))
        self.assertEqual(gap[0]["time"],1.0)

    def test_finite_motion_uses_multiple_actual_fit_works_and_never_averages_a_conflicting_knot(self):
        # This cohort's explicit +/-0.02 measurements permit a one-sigma
        # normalized residual. The conflict at .3 still has disjoint boxes.
        p={**policy(),"minimumFitWorks":2,"maximumSelectionRms":1.0}
        def observations(partition,work,fixture_root,times,measured):
            return {"partition":partition,"sourceWork":work,"sourceRoots":[fixture_root],
                "representation":"native-3d","domain":"evidence-controlled-translation","frame":"metered","units":"m",
                "phaseOrigin":0.0,"samples":[{"time":t,"value":[measured(t)],"visible":[True],"sigma":0.02} for t in times]}
        keys=[0.,.1,.2,.3,.4,.5]
        selection=[.05,.15,.25,.35,.45]
        evidence=[
            observations("fit","actual-fit-a","fit-a-original",keys,lambda t:t+0.01),
            observations("fit","actual-fit-b","fit-b-original",keys,lambda t:t-0.01 if t!=.3 else t+0.12),
            observations("selection","actual-independent","selection-original",selection,lambda t:t),
        ]
        functions={**common_functions(p,"K06"),**motion_functions(p)}
        program=Program(R(finite=Call("motion.finite.reconstruct",I("/tracks"))),functions)
        contract=ordinary_contract("fixture","joint-native-finite-Motion",["tracks"],["finite"])
        fitted=self.invoke(program,{"tracks":evidence},contract)["finite"]
        self.assertEqual([(piece["start"],piece["end"]) for piece in fitted["segments"]],[(0.,.1),(.1,.2),(.4,.5)])
        self.assertAlmostEqual(fitted["segments"][0]["first"][0],0.)
        self.assertIsNone(fitted["period"])
        evidence[1]["sourceRoots"]=["fit-a-original"]
        with self.assertRaisesRegex(Fault,"finite-Motion-needs-separate"):
            self.invoke(program,{"tracks":evidence},contract)

    def test_fitted_binding_reads_actual_values_and_excludes_unused_functions(self):
        functions=closure_functions(self.namespace,asset_catalog={},maximum_input_bytes=1<<20,derivative="K04")
        native_program={"schema":"asterion.program/1","numericPolicy":"strict-reference-v1","body":{"op":"call","name":"actual","args":[]},
            "functions":{"actual":{"parameters":[],"body":{"op":"const","value":{"nativeFit":"shape"}}},
                "unused":{"parameters":[],"body":{"op":"const","value":{"nativeFit":"never-used"}}}}}
        fit={"value":{"coefficients":[[1,2,0],[3,0,-1]]}}
        result=self.invoke(Program(R(bound=Call("closure.bind-value",C({"nativeFit":"shape"}),C({})),
            used=Call("closure.reachable-fits",C(native_program),C(native_program["body"]),C([]))),functions),
            {"fittedKnowledge":{"shape":fit}},ordinary_contract("fixture","exact-fitted-state",["fittedKnowledge"],["bound","used"]))
        self.assertEqual(result["bound"],fit["value"]);self.assertEqual(result["used"],["shape"])

    def test_missing_voice_is_retained_in_actual_identity_and_cannot_erase_prior_claims(self):
        identity=self.namespace+":"+str(uuid.uuid4())
        functions={**closure_functions(self.namespace,asset_catalog={},maximum_input_bytes=1<<20,derivative="K01"),**character_profile_functions()}
        inputs={"objects":[{"id":identity,"kind":"Object","type":"character:identity","payload":{"canonicalForm":"CH000001"}}],
            "content":{"character.identity":[identity]},"operations":{},"data":{"character":{"identity":{"canonicalForm":"CH000001"}}},
            "objective":{"identity":"CH000001"},"reconstruction":{"evidence":[]},"fits":{},"sourceMechanisms":[],"ids":{},"retained":{}}
        names=["objects","content","operations","data","fits","sourceMechanisms","ids","retained"]
        program=Program(R(character=Call("closure.character-voice",*(I("/"+name) for name in names))),functions)
        contract=ordinary_contract("fixture","truthful-character-vocal-state",list(inputs),["character"])
        actual=self.invoke(program,inputs,contract)["character"]
        voice=actual["objects"][0]["payload"]["voice"]
        self.assertEqual(voice["availability"]["state"],"missing-evidence")
        self.assertFalse(voice["availability"]["constructionComplete"])
        self.assertEqual(len(voice["availability"]["missingObligations"]),2)
        self.assertEqual(actual["data"]["character"]["voice"],voice)
        self.assertEqual(actual["content"]["character.voice.samples"],[])
        self.assertTrue(actual["uncertainty"][0]["missingObligations"])
        inputs["content"]["character.voice.samples"]=[self.namespace+":"+str(uuid.uuid4())]
        with self.assertRaises(Fault):self.invoke(program,inputs,contract)


    def test_native_initial_character_plate_selects_only_exact_granted_raster_sources(self):
        from asterion.knowledge_character_plate_fit import plate_assembly_functions
        root="1"*64
        companion="2"*64
        def admitted(pin,size):
            handle={"namespace":"admitted-original","revision":"3"*64,"object":"image-"+pin[0]}
            return {"root":pin,"sha256":pin,"mime":"image/png","bytes":size,"source":handle,
                "native":{"nativeResource":{"source":handle,
                    "descriptor":{"sha256":pin,"mime":"image/png","size":size}}}}
        policy={"evidence":[root,companion],"maximumRasterSources":2,"maximumRasterBytes":1024}
        program=Program(R(plan=Call("plate.raster-evidence-plan",I("/request"),C(policy),I("/evidence"))),
            plate_assembly_functions())
        contract=ordinary_contract("fixture","initial-character-plate-raster-admission",["request","evidence"],["plan"])
        assets=[admitted(root,512),admitted(companion,500)]
        def plan(request,rows=assets):
            return self.invoke(program,{"request":request,"evidence":rows},contract)["plan"]
        self.assertEqual(plan({"rasterEvidenceRoots":[companion,root]}),
            [{"root":companion,"handle":assets[1]["source"],"size":500},
             {"root":root,"handle":assets[0]["source"],"size":512}])
        with self.assertRaises(Fault):
            plan({"rasterEvidenceRoots":[root],"rasterEvidence":{root:{"nativeBytes":[0]}}})
        for keys in ([root,root],["4"*64],["not-a-source"]):
            with self.assertRaises(Fault):
                plan({"rasterEvidenceRoots":keys})
        with self.assertRaises(Fault):
            plan({"rasterEvidenceRoots":[root]},[assets[0],assets[0]])
        with self.assertRaises(Fault):
            plan({"rasterEvidenceRoots":[root,companion]},[assets[0],admitted(companion,513)])
        corrupt=deepcopy(assets)
        corrupt[0]["native"]["nativeResource"]["source"]={**assets[0]["source"],"object":"substituted"}
        with self.assertRaises(Fault):
            plan({"rasterEvidenceRoots":[root]},corrupt)

    def test_native_clinical_guide_uses_original_sensor_cell_and_separate_heldout_body_evidence(self):
        from asterion.knowledge_character_plate_fit import plate_assembly_functions
        raw,other="1"*64,"2"*64
        pin={"namespace":"camera-file","revision":"3"*64,"object":"photo","sha256":raw}
        spec={"feature":"scapular-landmark","originalSha256":raw,"originalEvidenceRoot":"fit-calibrated"}
        anchor={"feature":spec["feature"],"state":"source-localized-feature-anchor-with-independent-heldout-containment",
            "canonicalMutation":False,"nominalPointSubstituted":False,
            "fitOriginals":[{"evidenceRoot":"fit-calibrated","sourceMediaSha256":raw,"ray":{"pixel":[17,25]}}],
            "heldoutOriginals":[{"evidenceRoot":"heldout-calibrated","sourceMediaSha256":other,"ray":{"pixel":[10,20]}}],
            "nativeBodyLocator":{"component":"actual-rest-body","triangle":8},
            "barycentricEnclosure":[[.4,.6],[.1,.3],[.2,.4]]}
        measured={"state":"retained-original-bound-correspondence","canonicalMutation":False,"receiverTrainingRequired":False,
            "source":{"digest":"4"*64},"matches":[{"feature":spec["feature"],"independent2DTo3DAnchor":anchor}]}
        program=Program(R(mark=Call("plate.clinical-landmark-observation",I("/semantic"),C(spec),I("/sources"))),
            plate_assembly_functions())
        contract=ordinary_contract("fixture","clinical-original-landmark-guide",["semantic","sources"],["mark"])
        def check(value,sources=None):
            return self.invoke(program,{"semantic":value,"sources":[pin] if sources is None else sources},contract)["mark"]
        result=check(measured)
        self.assertEqual(result["sensorCell"],[17,25])
        self.assertEqual(result["nativeBodyLocator"],anchor["nativeBodyLocator"])
        self.assertTrue(result["originalSensorObservationNotBodyProjection"])
        with self.assertRaises(Fault):
            check(measured,[pin,{**pin,"sha256":other}])
        for condition in ("reused","nominal","substituted","missing"):
            edited=deepcopy(measured)
            held=edited["matches"][0]["independent2DTo3DAnchor"]
            if condition=="reused": held["heldoutOriginals"][0]["sourceMediaSha256"]=raw
            if condition=="nominal": held["nominalPointSubstituted"]=True
            if condition=="substituted": held["fitOriginals"][0]["sourceMediaSha256"]=other
            if condition=="missing": held["nativeBodyLocator"]=None
            with self.assertRaises(Fault):
                check(edited)

    def test_native_finite_affine_independent_original_clocks_and_full_source_curve(self):
        from fractions import Fraction
        from asterion.knowledge_motion_native_finite import contract as sample_contract,program as sample_program
        p={**policy(),"minimumTrackSamples":3,"minimumFitWorks":2,"maximumInterpolationGap":1.01}
        functions={**common_functions(p,"K06"),**motion_functions(p)}
        def track(work,partition,keys,*,raw=True,changed=None,hidden=None):
            rows=[{"time":{"numerator":Fraction(t).numerator,"denominator":Fraction(t).denominator},
                   "value":[float(t)+(1. if t==changed else 0.),2.*float(t),-float(t)],
                   "visible":[t!=hidden]*3,"sigma":.01} for t in keys]
            result={"sourceWork":work,"sourceRoots":[work],"partition":partition,"frame":"world",
                "representation":"native-3d","units":["m","m","m"],"domain":{"quantity":"translation-displacement"},"samples":rows}
            if raw:
                result.update(originalInterpolation="LINEAR",sourceChannelPath="translation",
                    extraction={"kind":"actual-original-native-animation-accessors",
                        "sourceValuesRecomputed":True,"target":{"path":"translation"}})
            return result
        reconstruction=Program(R(finite=Call("motion.finite.reconstruct",I("/tracks"))),functions)
        contract=ordinary_contract("fixture","joint-native-asynchronous-affine-Motion",["tracks"],["finite"])
        def fit(rows):
            return self.invoke(reconstruction,{"tracks":rows},contract)["finite"]
        a=track("fit-a","fit",[0,1,2,3])
        b=track("fit-b","fit",[0,.5,1.5,2.5,3])
        z=track("independent-selection","selection",[0,.75,1.5,2.25,3])
        law=fit([a,b,z])
        self.assertEqual([(x["start"],x["end"]) for x in law["segments"]],
            [(0,.5),(.5,1),(1,1.5),(1.5,2),(2,2.5),(2.5,3)])
        self.assertTrue(any(x["kind"]=="authored-linear-interval" for s in law["segments"] for x in s["selectionObservations"]))
        self.assertTrue(any(x["constrainedBetweenVisibleWorks"]>0 for s in law["segments"] for x in s["originalFitSupport"]))
        received=self.invoke(sample_program(C({"track":law})),{"system":"track","times":[[0,1],[7,4],[3,1]]},sample_contract())
        self.assertEqual(received["samples"][1]["value"],[1.75,3.5,-1.75])
        self.assertFalse(received["receiverModified"])
        self.assertFalse(received["wrap"])
        a=track("fit-a","fit",[0,1,2,3],raw=False)
        b=track("fit-b","fit",[0,.5,1,1.5,2,2.5,3],changed=1.5)
        law=fit([a,b,z])
        self.assertEqual([(x["start"],x["end"]) for x in law["segments"]],[(0,1),(2,3)])
        received=self.invoke(sample_program(C({"track":law})),{"system":"track","times":[[3,2]]},sample_contract())
        self.assertIsNone(received["samples"][0]["value"])
        b=track("fit-b","fit",[0,.5,1,1.5,2,2.5,3],hidden=1.5)
        self.assertEqual([(x["start"],x["end"]) for x in fit([a,b,z])["segments"]],[(0,1),(2,3)])
        z["sourceRoots"]=["fit-a"]
        with self.assertRaisesRegex(Fault,"finite-Motion-needs-separate"):
            fit([a,b,z])

    def test_native_finite_motion_checks_shared_clock_observations_without_counting_them_as_interior(self):
        from fractions import Fraction
        p={**policy(),"minimumTrackSamples":3,"minimumFitWorks":2,"maximumInterpolationGap":1.01}
        functions={**common_functions(p,"K06"),**motion_functions(p)}
        def track(work,partition,keys,changed=None):
            return {"sourceWork":work,"sourceRoots":[work],"partition":partition,"frame":"world",
                "representation":"native-3d","units":["m"],"domain":{"quantity":"translation-displacement"},
                "samples":[{"time":[Fraction(t).numerator,Fraction(t).denominator],
                    "value":[float(t)+(1. if t==changed else 0.)],"visible":[True],"sigma":.01} for t in keys]}
        a=track("fit-a","fit",[0,1,2])
        b=track("fit-b","fit",[0,1,2])
        program=Program(R(finite=Call("motion.finite.reconstruct",I("/tracks"))),functions)
        contract=ordinary_contract("fixture","finite-source-motion-shared-clock-observations",["tracks"],["finite"])
        def fit(selection):
            return self.invoke(program,{"tracks":[a,b,selection]},contract)["finite"]["segments"]
        selection=[0,.5,1,1.5,2]
        accepted=fit(track("independent-selection","selection",selection))
        self.assertEqual([(x["start"],x["end"]) for x in accepted],[(0,1),(1,2)])
        self.assertEqual([x["time"] for x in accepted[0]["selectionObservations"]],[0,.5,1])
        contradicted=fit(track("independent-selection","selection",selection,changed=0))
        self.assertEqual([(x["start"],x["end"]) for x in contradicted],[(1,2)])
        with self.assertRaises(Fault):
            fit(track("independent-selection","selection",[0,1,2]))

    def test_native_finite_step_sources_verify_both_sides_without_turning_into_linear_fit_knots(self):
        p={**policy(),"minimumTrackSamples":3,"minimumFitWorks":1,"maximumInterpolationGap":1.01}
        functions={**common_functions(p,"K06"),**motion_functions(p)}
        def track(work,partition,values,step=False):
            row={"sourceWork":work,"sourceRoots":[work],"partition":partition,"frame":"world",
                "representation":"native-3d","units":["m"],"domain":{"quantity":"translation-displacement"},
                "samples":[{"time":[t,1],"value":[value],"visible":[True],"sigma":.01}
                           for t,value in enumerate(values)]}
            if step:
                row.update(originalInterpolation="STEP",sourceChannelPath="translation",
                    extraction={"kind":"actual-original-native-animation-accessors",
                        "sourceValuesRecomputed":True,"target":{"path":"translation"}})
            return row
        program=Program(R(finite=Call("motion.finite.reconstruct",I("/tracks"))),functions)
        contract=ordinary_contract("fixture","finite-authored-step-original-observation",["tracks"],["finite"])
        def fit(a,b):
            return self.invoke(program,{"tracks":[a,b]},contract)["finite"]["segments"]
        candidate=track("fit","fit",[0.,0.,0.])
        step=track("selection","selection",[0.,0.,0.],True)
        actual=fit(candidate,step)
        self.assertEqual(len(actual),2)
        self.assertEqual(actual[0]["selectionSourceSpans"][0]["scope"],"complete-authored-step-source-curve")
        self.assertEqual([x["kind"] for x in actual[0]["selectionObservations"]],
            ["authored-step-hold-first","authored-step-hold-limit","authored-step-post-jump"])
        with self.assertRaises(Fault):  # matching endpoint keys do not turn a jump into interpolation
            fit(track("fit","fit",[0.,1.,0.]),track("selection","selection",[0.,1.,0.],True))
        step["samples"][1]["visible"]=[False]
        with self.assertRaises(Fault):
            fit(candidate,step)

    def test_native_finite_cubic_observation_encloses_between_key_tangent_disagreement(self):
        p={**policy(),"minimumTrackSamples":3,"minimumFitWorks":1,"maximumInterpolationGap":1.01}
        functions={**common_functions(p,"K06"),**motion_functions(p)}
        def track(work,partition):
            return {"sourceWork":work,"sourceRoots":[work],"partition":partition,"frame":"world",
                "representation":"native-3d","units":["m"],"domain":{"quantity":"translation-displacement"},
                "samples":[{"time":[t,1],"value":[float(t)],"incoming":[1.],"outgoing":[1.],
                            "visible":[True],"sigma":.01} for t in (0,1,2)]}
        candidate=track("fit","fit")
        observed=track("selection","selection")
        observed.update(originalInterpolation="CUBICSPLINE",sourceChannelPath="translation",
            extraction={"kind":"actual-original-native-animation-accessors",
                "sourceValuesRecomputed":True,"target":{"path":"translation"}})
        program=Program(R(finite=Call("motion.finite.reconstruct",I("/tracks"))),functions)
        contract=ordinary_contract("fixture","finite-authored-cubic-original-observation",["tracks"],["finite"])
        def fit():
            return self.invoke(program,{"tracks":[candidate,observed]},contract)["finite"]["segments"]
        actual=fit()
        self.assertEqual(len(actual),2)
        self.assertEqual(actual[0]["selectionObservations"][0]["kind"],"authored-cubic-Hermite-interval")
        observed["samples"][0]["outgoing"]=[2.]
        actual=fit()  # all value keys still agree; an interior excursion does not
        self.assertEqual([x["start"] for x in actual],[1])
        observed["samples"][2]["incoming"]=[0.]
        with self.assertRaises(Fault):
            fit()

    def test_native_finite_original_curve_cannot_be_substituted_by_a_sampled_or_nonlinear_track(self):
        p={**policy(),"maximumInterpolationGap":1.01}
        functions={**common_functions(p,"K06"),**motion_functions(p)}
        body=Program(R(support=Call("motion.finite.affine.support",I("/track"),I("/clock"))),functions)
        contract=ordinary_contract("fixture","finite-source-curve-authority",["track","clock"],["support"])
        rows=[{"exactTime":{"numerator":i,"denominator":1},"value":[float(i)],"sigma":.01,"visible":[True]} for i in range(3)]
        source={"representation":"native-3d","originalInterpolation":"LINEAR","sourceChannelPath":"translation",
            "extraction":{"kind":"actual-original-native-animation-accessors","sourceValuesRecomputed":True,"target":{"path":"translation"}},
            "samples":rows}
        clock={"numerator":1,"denominator":2}
        def measure(track):
            return self.invoke(body,{"track":track,"clock":clock},contract)["support"]
        self.assertEqual(measure(source)["kind"],"authored-linear-interval")
        for mode in ("STEP","CUBICSPLINE"):
            changed=deepcopy(source);changed["originalInterpolation"]=mode
            self.assertIsNone(measure(changed))
        changed=deepcopy(source);changed["extraction"]["kind"]="actual-calibrated-original-stereo-world-point"
        self.assertIsNone(measure(changed))
        changed=deepcopy(source);changed["extraction"]["target"]["path"]="rotation"
        self.assertIsNone(measure(changed))
        changed=deepcopy(source);changed["samples"][1]["visible"]=[False]
        self.assertIsNone(measure(changed))

    def test_native_finite_sampler_uses_exact_local_clock_and_empty_authority_query(self):
        from fractions import Fraction
        from asterion.knowledge_motion_native_finite import contract as sample_contract,program as sample_program
        def clock(value):
            v=Fraction(value)
            return {"numerator":v.numerator,"denominator":v.denominator}
        start=Fraction(10**12);end=start+Fraction(1,10**6)
        law={"schema":"asterion.fitted-native-finite-motion/1","domain":{"quantity":"translation-displacement"},
            "frame":"world","units":"m","starts":float(start),"ends":float(end),"segments":[
                {"startClock":clock(start),"endClock":clock(end),"start":float(start),"end":float(end),
                 "first":[0.],"last":[2.],"sigma":.01}]}
        program=sample_program(C({"track":law}))
        result=self.invoke(program,{"system":"track","times":[clock(start-Fraction(1,10**6)),
            clock(start),clock(start+Fraction(1,2*10**6)),clock(end),clock(end+Fraction(1,10**6))]},sample_contract())
        self.assertEqual([x["value"] for x in result["samples"]],[None,[0.],[1.],[2.],None])
        self.assertEqual(result["samples"][2]["derivativeFromLeft"],[2000000.])
        self.assertEqual(result["samples"][2]["derivativeFromRight"],[2000000.])
        authority=self.invoke(program,{"system":"track","times":[]},sample_contract())
        self.assertEqual(authority["samples"],[])
        self.assertEqual(authority["supportedSegments"],[])
        self.assertEqual(authority["system"],"track")

    def test_native_finite_orientation_uses_same_exact_clock_search_and_retains_holes(self):
        p={**policy(),"maximumInterpolationGap":1.01}
        functions={**common_functions(p,"K06"),**motion_functions(p)}
        body=Program(R(support=Call("motion.finite.orientation.support",I("/track"),I("/clock"))),functions)
        contract=ordinary_contract("fixture","finite-orientation-source-clock",["track","clock"],["support"])
        track={"domain":{"maximumAngularSpeedRadiansPerSecond":1.},"samples":[
            {"exactTime":{"numerator":i,"denominator":1},"time":float(i),"value":[0.,0.,0.,1.],
             "sigma":.01,"visible":[True]*4} for i in range(3)]}
        def measure(n,d):
            return self.invoke(body,{"track":track,"clock":{"numerator":n,"denominator":d}},contract)["support"]
        self.assertEqual(measure(1,2)["kind"],"between-visible-originals")
        self.assertEqual(measure(1,1)["kind"],"exact-original")
        track["samples"][1]["visible"]=[False]*4
        self.assertIsNone(measure(1,2))


    def test_native_finite_original_rotation_admits_same_clock_and_checks_complete_curve(self):
        from asterion.knowledge_motion_native_finite import contract as sample_contract,program as sample_program
        p={**policy(),"minimumTrackSamples":3,"minimumFitWorks":2,"maximumInterpolationGap":1.01}
        functions={**common_functions(p,"K06"),**motion_functions(p)}
        domain={"quantity":"joint-local-quaternion","joint":"wrist","parent":"forearm",
            "restQuaternion":[0.,0.,0.,1.],"maximumRestDeviationRadians":.8,
            "maximumAngularSpeedRadiansPerSecond":1.}
        def q(angle):
            return [0.,0.,math.sin(angle/2),math.cos(angle/2)]
        def track(work,partition):
            return {"sourceWork":work,"sourceRoots":[work],"partition":partition,"frame":"body",
                "representation":"native-3d","units":"unit-quaternion-xyzw","domain":domain,
                "originalInterpolation":"LINEAR","sourceChannelPath":"rotation",
                "extraction":{"kind":"actual-original-native-animation-accessors",
                    "state":"actual-original-local-skeleton-orientation-reopened",
                    "signedLocalOrientationDomain":domain,"sourceRoot":work,"sourceSha256":work,
                    "sourceValuesRecomputed":True,"target":{"node":1,"path":"rotation"}},
                "samples":[{"time":[t,1],"value":q(t*.1),"visible":[True]*4,"sigma":.001} for t in (0,1,2)]}
        a,b,held=track("fit-a","fit"),track("fit-b","fit"),track("held","selection")
        program=Program(R(finite=Call("motion.finite.reconstruct",I("/tracks"))),functions)
        contract=ordinary_contract("fixture","finite-source-rotation-admission",["tracks"],["finite"])
        def fit(selection):
            return self.invoke(program,{"tracks":[a,b,selection]},contract)["finite"]
        law=fit(held)
        self.assertEqual(len(law["segments"]),2)
        for piece in law["segments"]:
            self.assertEqual(piece["selectionSourceSpans"][0]["scope"],"complete-authored-shortest-arc-source-curve")
            self.assertEqual(piece["selectionObservations"][0]["kind"],"authored-shortest-arc-interval")
        result=self.invoke(sample_program(C({"wrist":law})),{"system":"wrist","times":[[1,2]]},sample_contract())
        self.assertTrue(all(abs(x-y)<1e-10 for x,y in zip(result["samples"][0]["value"],q(.05),strict=True)))
        # A same-envelope endpoint fit must still notice a contradictory
        # intermediate key on the actually authored selection curve.
        bad=deepcopy(held)
        bad["samples"].insert(1,{"time":[1,2],"value":q(.12),"visible":[True]*4,"sigma":.001})
        self.assertEqual(len(fit(bad)["segments"]),1)
        hidden=deepcopy(held)
        hidden["samples"][1]["visible"]=[False]*4
        with self.assertRaises(Fault):
            fit(hidden)
        sampled=deepcopy(held)
        sampled["extraction"]["kind"]="actual-calibrated-original-stereo-local-orientation"
        with self.assertRaises(Fault):
            fit(sampled)

    def test_native_finite_acquisition_preserves_exact_clocks_with_same_absolute_projection(self):
        from fractions import Fraction
        from asterion.knowledge_motion_native_finite import contract as sample_contract,program as sample_program
        p={**policy(),"minimumTrackSamples":3,"minimumFitWorks":2,"maximumInterpolationGap":.001}
        functions={**common_functions(p,"K06"),**motion_functions(p)}
        base=Fraction(10**12);tick=Fraction(1,10**6)
        def clock(t):
            t=Fraction(t)
            return {"numerator":t.numerator,"denominator":t.denominator}
        def track(work,partition,keys):
            return {"sourceWork":work,"sourceRoots":[work],"partition":partition,"frame":"world",
                "representation":"native-3d","units":["m"],"domain":{"quantity":"translation-displacement"},
                "originalInterpolation":"LINEAR","sourceChannelPath":"translation",
                "extraction":{"kind":"actual-original-native-animation-accessors",
                    "sourceValuesRecomputed":True,"target":{"path":"translation"}},
                "samples":[{"time":clock(base+tick*Fraction(t)),"value":[float(t)],
                    "visible":[True],"sigma":.01} for t in keys]}
        a=track("fit-a","fit",[0,1,2])
        b=track("fit-b","fit",[0,.5,1.5,2])
        z=track("selection","selection",[0,.75,2])
        program=Program(R(finite=Call("motion.finite.reconstruct",I("/tracks"))),functions)
        contract=ordinary_contract("fixture","finite-source-exact-clock-admission",["tracks"],["finite"])
        def fit(rows):
            return self.invoke(program,{"tracks":rows},contract)["finite"]
        law=fit([a,b,z])
        self.assertEqual(len(law["segments"]),4)
        self.assertEqual(law["starts"],law["ends"])
        output=self.invoke(sample_program(C({"track":law})),{"system":"track",
            "times":[clock(base+tick/4)]},sample_contract())
        self.assertEqual(output["samples"][0]["value"],[.25])
        for bad in ([0,0,2],[0,2,1]):
            with self.assertRaises(Fault):
                fit([track("fit-a","fit",bad),b,z])



if __name__ == "__main__":unittest.main()
