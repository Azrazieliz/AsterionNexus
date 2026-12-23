"""Future native-source regression for E01 vector -> actual K06 retarget sampling."""
from copy import deepcopy
import unittest

from asterion.knowledge_motion import compile_motion_mechanical_fields, mechanical_fields_contract
from asterion.knowledge_motion_retarget import compile_motion_retarget
from asterion.knowledge_motion_samples import compile_motion_samples, sample_contract
from asterion.knowledge_providers import C, Call, G, I, L, List, Program, R, V, ordinary_contract
from asterion.owned.animation_vector_motion import vector_motion_functions
import test_knowledge_portable as portable_fixtures


class VectorMotionCorrespondence(unittest.TestCase):
    def test_signed_dispatcher_reserves_actual_input_memory_not_the_maximum_envelope(self):
        from asterion.owned.package import native_dispatch_body, native_dispatch_relocation
        identity = "00000000-0000-4000-8000-000000000001:00000000-0000-4000-8000-000000000002"
        maximum = 64 << 20
        body = native_dispatch_body(identity, max_input_bytes=maximum, kernel="native.program")
        def unsigned(raw, offset):
            value, shift = 0, 0
            while True:
                byte = raw[offset]
                offset += 1
                value |= (byte & 127) << shift
                if byte < 128:
                    return value, offset
                shift += 7
        offset = 8
        memory = None
        while offset < len(body):
            section = body[offset]
            size, offset = unsigned(body, offset + 1)
            end = offset + size
            if section == 5:
                count, cursor = unsigned(body, offset)
                flags, cursor = unsigned(body, cursor)
                minimum, cursor = unsigned(body, cursor)
                limit, cursor = unsigned(body, cursor)
                self.assertEqual((count, flags, cursor), (1, 1, end))
                memory = (minimum, limit)
            offset = end
        self.assertEqual(memory, (1, 1025))
        relocated = native_dispatch_relocation(max_input_bytes=maximum, kernel="native.program")
        self.assertEqual(relocated["prefix"] + identity.encode("ascii") + relocated["suffix"], body)

    _seed=portable_fixtures.PortableKnowledgeTests._seed
    _public=portable_fixtures.PortableKnowledgeTests._public
    setUp=portable_fixtures.PortableKnowledgeTests.setUp
    invoke=portable_fixtures.PortableKnowledgeTests.invoke
    write_fixture=portable_fixtures.PortableKnowledgeTests.write_fixture

    def test_live_required_rotation_uses_real_source_and_receiver_anchors_before_sampling(self):
        prototype=self.assembly.object("source-ribbon-chart","native:illustration",{
            "role":"ribbon","frame":"prototype-plane","units":"px","points":[[0.,0.],[2.,0.]],"anchors":[0,1],
            "localFrame":{"basis":[[1.,0.],[0.,1.]],"layout":"columns"}})
        role_rules={"required":True,"dimension":2,"valueKind":"offset","scaleBehavior":"length",
            "quantityKind":"length","admittedScale":[1.,4.]}
        motion={"drivers":{"ribbon-swing":{"target":"ribbon","frame":"prototype-plane","units":"px",
            "effect":"displacement","basis":"harmonic","period":[2,1],"phase":0.,"offset":[0.,0.],
            "harmonics":[{"order":1,"sin":[2.,0.],"cos":[0.,0.]}],"weightKnots":[[0.,0.],[1.,1.]],
            "composition":"additive","retarget":role_rules}},
            "retargeting":{"schema":"asterion.motion-retargeting/1","evidence":["frozen-authored-prototype"],
            "basisTolerance":1e-12,"weightSumTolerance":1e-12,"fidelityTolerance":1e-12,"methods":["basis"],
            "applicability":C(True),"prototypes":{"ribbon-swing":prototype}}}
        logical={"frame":"canvas-plane","layers":[{"id":"selected-paint","role":"ribbon","independentPlanar":True,
            "regions":[{"id":"selected-paint","commands":[{"op":"move","point":[2.,2.]},{"op":"line","point":[2.,8.]},
                {"op":"line","point":[4.,8.]},{"op":"close"}]}],
            "motionAnchors":{"attachment":{"command":0,"coordinate":"point"},"distal":{"command":1,"coordinate":"point"}}}]}
        clock=[{"numerator":n,"denominator":d} for n,d in ((0,1),(1,2),(1,1),(3,2),(2,1))]

        def setup(assembly):
            rw=["receiver","correspondence","receiverState","correspondenceState","drivers"]
            assembly.program("motion.retarget",compile_motion_retarget(motion,self.profile_id),
                ordinary_contract("motion","retarget",rw,["state","mapped","missing","missingDependencies","source","receiver",
                    "correspondence","receiverModified","sourceAuthorityUnchanged","empiricalMorphologyAcceptance"],nullable=rw),
                dependencies=[prototype,self.profile_id])
            m_name=assembly.operation("motion.retarget")
            assembly.program("motion.mechanical-fields",compile_motion_mechanical_fields(motion,self.profile_id,m_name),
                mechanical_fields_contract(),dependencies=[self.profile_id,m_name])
            own=assembly.operation("motion.mechanical-fields")
            assembly.program("motion.sample-fields",compile_motion_samples(own),sample_contract(),dependencies=[self.profile_id,own])

        req=R(operation=C("get"),kind=C("objects"),revision=C("self"),id=C(self.profile_id),limit=C(1))
        fn=vector_motion_functions({"maximumCycles":8,"limits":{"drivers":4,"motion_sources":2}})
        p=Program(L([("page",{"op":"native.query","request":req}),
            ("pin",R(namespace=G(V("page"),"/namespace"),revision=G(V("page"),"/revision"),object=C(self.profile_id)))],
            R(fields=Call("vector.motion.fields",List(R(namespace=G(V("pin"),"/namespace"),revision=G(V("pin"),"/revision"),
                operation=C("motion.sample-fields"),periods=G(I(),"/periods",C(None)),
                intensities=G(I(),"/intensities",C(None)))),I("/drawing"),V("pin"),C(clock),C(clock[-1])))),fn)
        field,=self.invoke(p,{"drawing":logical},["fields"],setup=setup,data={"motion":motion})["fields"]
        assert field["layer"]=="selected-paint" and field["frame"]=="canvas-plane"
        assert field["period"]==[2,1] and len(field["correspondenceDigest"])==64
        assert abs(field["samples"][1]["value"][0])<1e-10 and abs(field["samples"][1]["value"][1]-6.)<1e-10
        assert abs(field["samples"][3]["value"][1]+6.)<1e-10
        assert field["samples"][0]["derivative"]==field["samples"][-1]["derivative"]
        packed=deepcopy(logical)
        layer=packed["layers"][0]
        layer["id"]="two-curve-layer"
        layer["role"]="packed"
        selected=layer["regions"][0]
        selected["feature"]="ribbon"
        selected["motionAnchors"]=deepcopy(layer["motionAnchors"])
        layer["regions"].insert(0,{"id":"unrelated-shape","feature":"untouched-mark",
            "commands":[{"op":"move","point":[12.,1.]},{"op":"line","point":[14.,1.]},
                {"op":"line","point":[14.,4.]},{"op":"close"}]})
        selected_motion,=self.invoke(p,{"drawing":packed},["fields"],setup=setup,data={"motion":motion})["fields"]
        assert selected_motion["layer"]=="two-curve-layer" and selected_motion["targetRole"]=="ribbon"
        assert selected_motion["samples"]==field["samples"]
        forgotten=deepcopy(packed);del forgotten["layers"][0]["regions"][1]["motionAnchors"]
        with self.assertRaisesRegex(Exception,"true-signed-E01-attachment-and-distal"):
            self.invoke(p,{"drawing":forgotten},["fields"],setup=setup,data={"motion":motion})

        # A same-frame appearance field has no invented K06 prototype.
        # Its signed native source clock still samples alongside the
        # differently oriented geometry field in this very same K06.
        motion["drivers"]["native-mark-coverage"]={
            "target":"untouched-mark","frame":"canvas-plane","units":"opacity",
            "effect":"opacity","basis":"harmonic","period":[2,1],"phase":0.,
            "offset":[0.7],"harmonics":[{"order":1,"sin":[0.2],"cos":[0.]}],
            "composition":"multiplicative","retarget":{"required":False,"dimension":1,
                "valueKind":"scalar","scaleBehavior":"invariant","quantityKind":"dimensionless",
                "admittedScale":[1.,1.]}}
        together=self.invoke(p,{"drawing":packed},["fields"],setup=setup,data={"motion":motion})["fields"]
        by_id={row["driver"]:row for row in together}
        assert set(by_id)=={"ribbon-swing","native-mark-coverage"}
        assert by_id["ribbon-swing"]["samples"]==selected_motion["samples"]
        coverage=by_id["native-mark-coverage"]
        assert coverage["targetRole"]=="untouched-mark" and coverage["correspondenceDigest"] is None
        assert abs(coverage["samples"][1]["value"][0]-0.9)<1e-12
        assert [row["time"] for row in coverage["samples"]]==clock
        assert coverage["continuousAppearance"]["basis"]=="harmonic"
        assert coverage["continuousAppearance"]["period"]==[2,1]
        assert coverage["continuousAppearance"]["offset"]==[0.7]
        assert coverage["continuousAppearance"]["harmonics"]==[{"order":1,"sin":[0.2],"cos":[0.]}]

        # Exact semantic membership is not ambiguous: the same K06 source
        # can act on complementary authored layers. Distinct signed charts
        # are a conflict only when that field actually needs a frame map.
        mosaic=deepcopy(packed)
        second_ribbon=deepcopy(selected)
        second_ribbon["id"]="ribbon-other-paint"
        second_ribbon["commands"][2]["point"]=[2.,7.]
        more_mark={"id":"extra-lettered-mark","feature":"untouched-mark",
            "commands":[{"op":"move","point":[18.,3.]},{"op":"line","point":[21.,3.]},
                {"op":"line","point":[21.,5.]},{"op":"close"}]}
        mosaic["layers"].append({"id":"complementary-ink","independentPlanar":True,
            "regions":[second_ribbon,more_mark]})
        shared=self.invoke(p,{"drawing":mosaic},["fields"],setup=setup,data={"motion":motion})["fields"]
        assert {(row["driver"],row["layer"]) for row in shared}=={
            (field_id,layer_id) for field_id in ("ribbon-swing","native-mark-coverage")
                for layer_id in ("two-curve-layer","complementary-ink")}
        assert all(row["samples"]==by_id[row["driver"]]["samples"] for row in shared)
        assert len({row["correspondenceDigest"] for row in shared if row["driver"]=="ribbon-swing"})==1
        divergent=deepcopy(mosaic)
        divergent["layers"][1]["regions"][0]["commands"][0]["point"]=[3.,2.]
        moved=self.invoke(p,{"drawing":divergent},["fields"],setup=setup,data={"motion":motion})["fields"]
        ribbon={row["layer"]:row for row in moved if row["driver"]=="ribbon-swing"}
        assert len({row["correspondenceDigest"] for row in ribbon.values()})==2
        assert ribbon["two-curve-layer"]["samples"]==by_id["ribbon-swing"]["samples"]
        second_value=ribbon["complementary-ink"]["samples"][1]["value"]
        assert abs(second_value[0]+1.)<1e-10 and abs(second_value[1]-6.)<1e-10

        # A selected 3/2 s period cannot close over 2 s. Preserve it in
        # both charts and keep the direct opacity baseline unchanged.
        motion["drivers"]["ribbon-swing"]["periodInterval"]=[[1,1],[2,1]]
        for item in motion["drivers"].values():
            item["intensityVariation"]={"mode":"harmonic-amplitude","interval":[0.25,1.5]}
        request={"drawing":divergent,"periods":{"ribbon-swing":[3,2]},
            "intensities":{"ribbon-swing":0.5,"native-mark-coverage":0.25}}
        varied=self.invoke(p,request,["fields"],setup=setup,data={"motion":motion})["fields"]
        assert len(varied)==4
        for row in varied:
            if row["driver"]=="ribbon-swing":
                assert row["period"]==row["continuousDisplacement"]["period"]==[3,2]
                assert row["periodChoice"]["ownerSelected"] and not row["periodChoice"]["valid"]
                assert row["periodChoice"]["originalPeriod"]==[2,1]
                assert row["intensityApplication"]["factor"]==0.5
                self.assertAlmostEqual(row["samples"][1]["value"][1],3.*3.**0.5/2.)
            else:
                assert row["driver"]=="native-mark-coverage" and row["period"]==[2,1]
                assert row["continuousAppearance"]["offset"]==[0.7]
                self.assertAlmostEqual(row["samples"][1]["value"][0],0.75)
        with self.assertRaisesRegex(Exception,"actual-owned-Motion-intensity-envelope"):
            self.invoke(p,{**request,"intensities":{"ribbon-swing":2.}},["fields"],setup=setup,data={"motion":motion})

        # Do not silently drop a source-owned dependency by partitioning.
        # The next archive cannot bind the same-frame field as part of the
        # retargeted component because it did not supply a real prototype.
        motion["drivers"]["ribbon-swing"]["dependencies"]=["native-mark-coverage"]
        with self.assertRaises(Exception):
            self.invoke(p,{"drawing":packed},["fields"],setup=setup,data={"motion":motion})
