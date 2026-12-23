"""Future fixtures for the actual portable E04 inverse-source raster path."""
import unittest

from asterion.knowledge_providers import Call, I, L, Program, R, V
from asterion.knowledge_style import style_math
from asterion.owned.artwork_motion_native import _appearance_functions, _raster_functions
import test_knowledge_portable as portable_fixtures


class PlanarOcclusionFootprint(unittest.TestCase):
    _seed=portable_fixtures.PortableKnowledgeTests._seed
    _public=portable_fixtures.PortableKnowledgeTests._public
    setUp=portable_fixtures.PortableKnowledgeTests.setUp
    invoke=portable_fixtures.PortableKnowledgeTests.invoke
    write_fixture=portable_fixtures.PortableKnowledgeTests.write_fixture

    def test_original_footprint_has_its_own_occlusion_authority(self):
        functions=style_math()
        define=lambda name, args, body: functions.update({"artwork."+name:{"parameters":args,"body":body}})
        call=lambda name,*args:Call("artwork."+name,*args)
        _appearance_functions(functions,define,call)
        _raster_functions(functions,define,call,{"extent":[1,3,4],"artwork_profile":{"channels":4}},{"minimumArea":0.01})
        unused={"cells","render-frame","render-window","render-terminal","render"}
        functions={name:fn for name,fn in functions.items() if not any(name=="artwork."+key for key in unused)}
        program=Program(R(sample=call("sample-pixel",I("/cells"),I("/originalCells"),I("/source"),I("/completion"),
            I("/sampleIndex"),I("/pixel"))),functions)
        def cell(region,layer,points,original=None):
            return {"region":region,"role":region,"layer":layer,"points":points,"original":points if original is None else original,
                    "flow":[0.,0.],"pigment":[],"opacity":1.}
        ribbon=cell("ribbon",0,[[0.,0.],[3.,0.],[0.,2.]])
        hair=cell("hair",1,[[0.75,-0.25],[1.5,-0.25],[0.75,1.]])
        moving=cell("ribbon",0,[[0.,0.],[3.,0.],[0.,2.]],[[0.5,0.],[3.,0.],[0.,2.]])
        def channels(row):
            return [c for plane in zip(*row,strict=True) for c in plane]
        background=[1.,-1.,-1.,1.]
        occluder=[-1.,1.,-1.,1.]
        recovered=[-1.,-1.,1.,1.]
        raster=[background,occluder]+[background]*10
        request={"cells":[moving],"originalCells":[ribbon,hair],
                 "source":{"pixels":{"shape":[1,4,3,4],"values":channels(raster)},"locality":{"editable":[True]*12}},
                 "completion":{"shape":[1,4,1,3,4],"values":channels([recovered]*12)},"sampleIndex":0,"pixel":0}
        def inspect():
            return self.invoke(program,request,["sample"])["sample"]
        actual=inspect()
        assert actual["sourceCoordinate"]==[0.5,0.]
        assert actual["values"]==recovered
        assert actual["inferred"] and actual["inferredReason"]=="occlusion-crosses-source-filter-footprint"

        request["source"]["locality"]["editable"][0]=False
        protected=inspect()
        assert protected["values"]==background
        assert protected["protectedConflict"] and not protected["inferred"]

        request["source"]["locality"]["editable"][0]=True
        request["originalCells"]=[ribbon]
        # The hidden RGB of a genuinely transparent same-region sample may
        # not turn into a green fringe in the inverse sample.
        raster[1]=[-1.,1.,-1.,-1.]
        request["source"]["pixels"]["values"]=channels(raster)
        request["completion"]["values"]=channels([[1.,-1.,-1.,-1.]]*12)
        observed=inspect()
        assert observed["inferredReason"]=="underlying-layer-not-observed"
        assert observed["values"][0]>0.99 and observed["values"][1]<-0.99

    def test_verified_material_window_uses_actual_original_plates_before_any_inferred_candidate(self):
        functions=style_math()
        define=lambda name,args,body:functions.update({"artwork."+name:{"parameters":args,"body":body}})
        call=lambda name,*args:Call("artwork."+name,*args)
        _appearance_functions(functions,define,call)
        layouts=[{"artworkSha256":"a"*64,"sourceAuthority":{"mediaSha256":"b"*64},"observedRenderPlanes":[
            {"region":"ink","layer":1,"rect":[0,0,1,1],"rgbaHex":"0000ffff","sourceSha256":"c"*64},
            {"region":"cover","layer":2,"rect":[0,0,2,1],"rgbaHex":"ff8000ffff800080","sourceSha256":"d"*64}]}]
        _raster_functions(functions,define,call,{"extent":[1,3,4],"artwork_profile":{"channels":4},
            "animation_windows":{"revealedMaterialContinuity":{"schema":"asterion.native-revealed-material-continuity-policy/11"}},
            "observedArtworkLayers":layouts},{"minimumArea":0.01})
        for name in ("cells","render-frame","render-window","render-terminal","render"):
            del functions["artwork."+name]
        program=Program(L([("source",call("admit-original-render-planes",I("/source"),I("/artwork"),I("/originalCells")))],
            R(sample=call("sample-pixel",I("/cells"),I("/originalCells"),V("source"),I("/completion"),I("/sampleIndex"),I("/pixel")))),functions)
        def rect(layer,region,left,right,source_left=None):
            shape=lambda a,b:[[a,-.25],[b,-.25],[a,1.25]]
            old=shape(left,right) if source_left is None else shape(source_left,source_left+(right-left))
            return {"region":region,"layer":layer,"points":shape(left,right),"original":old,"flow":[0.,0.],
                    "pigment":[],"opacity":1.}
        original=[rect(1,"ink",-.25,.75),rect(2,"cover",-.25,1.75)]
        moved=[original[0],rect(2,"cover",1.75,3.75,-.25)]
        alpha=128./127.5-1.
        old=[[1.,alpha,-1.,1.],[1.,alpha,-1.,alpha]]+[[-1.]*4]*10
        values=lambda rows:[c for plane in zip(*rows,strict=True) for c in plane]
        request={"cells":moved,"originalCells":original,"artwork":{"sourceLayerObservation":{"mediaSha256":"b"*64}},
                 "source":{"sourceSha256":"a"*64,"pixels":{"shape":[1,4,3,4],"values":values(old)},
                           "locality":{"editable":[True]*12}},
                 "completion":{"shape":[1,4,1,3,4],"values":values([[.75]*4]*12)},"sampleIndex":0,"pixel":0}
        def inspect():
            return self.invoke(program,request,["sample"])["sample"]
        got=inspect()
        assert got["values"]==[-1.,-1.,1.,1.] and not got["inferred"]
        assert got["observedLayerComposition"][0]["originalPlaneSha256"]=="c"*64
        request["pixel"]=1
        got=inspect()
        assert got["values"]==[-1.]*4 and not got["inferred"]
        assert got["sourceCoordinate"] is None and got["region"] is None
        request["pixel"]=0
        request["source"]["locality"]["editable"][0]=False
        got=inspect()
        assert got["protectedConflict"] and got["values"]==old[0]
        request["cells"]=[rect(1,"ink",1.75,2.75,-.25),original[1]]
        # Codec binary32 normalization may differ from reauthoring
        # exact f64 from an observed byte. Retain the original value.
        import struct
        decoded_alpha=struct.unpack("<f",struct.pack("<f",struct.unpack("<f",struct.pack("<f",128./127.5))[0]-1.))[0]
        old[0][1]=decoded_alpha
        request["source"]["pixels"]["values"]=values(old)
        got=inspect()
        assert not got["protectedConflict"] and got["values"]==old[0]
        request["cells"]=moved
        request["source"]["locality"]["editable"][0]=True
        request["artwork"]["sourceLayerObservation"]["mediaSha256"]="e"*64
        got=inspect()
        assert got["inferred"] and got["values"]!=[-1.,-1.,1.,1.]

    def test_disjoint_original_plane_only_borrows_its_exact_source_footprint(self):
        functions=style_math()
        define=lambda name,args,body:functions.update({"artwork."+name:{"parameters":args,"body":body}})
        call=lambda name,*args:Call("artwork."+name,*args)
        _appearance_functions(functions,define,call)
        layouts=[{"artworkSha256":"a"*64,"sourceAuthority":{"mediaSha256":"b"*64},"observedRenderPlanes":[
            {"region":"ink","layer":1,"rect":[0,0,2,2],"borrowVerifiedDisjointComposite":True,"sourceSha256":"c"*64},
            {"region":"island","layer":2,"rect":[1,0,1,1],"borrowVerifiedDisjointComposite":True,"sourceSha256":"d"*64}]}]
        _raster_functions(functions,define,call,{"extent":[1,3,4],"artwork_profile":{"channels":4},
            "animation_windows":{"revealedMaterialContinuity":{"schema":"asterion.native-revealed-material-continuity-policy/11"}},
            "observedArtworkLayers":layouts},{"minimumArea":0.01})
        for name in ("cells","render-frame","render-window","render-terminal","render"):
            del functions["artwork."+name]
        program=Program(L([("source",call("admit-original-render-planes",I("/source"),I("/artwork"),I("/originalCells")))],
            R(sample=call("sample-pixel",I("/cells"),I("/originalCells"),V("source"),I("/completion"),I("/sampleIndex"),I("/pixel")))),functions)
        def cell(region,layer,points,original=None):
            return {"region":region,"layer":layer,"points":points,"original":points if original is None else original,
                    "flow":[0.,0.],"pigment":[],"opacity":1.}
        # A painted cutout has a true hole in its retention rectangle.
        # The neighbour's exposed bright red must contribute no color.
        ink=cell("ink",1,[[-.5,-.5],[.5,-.5],[-.5,.75]])
        island=cell("island",2,[[.5,-.5],[1.5,-.5],[.5,.75]])
        farther=cell("ink",1,[[.5,.5],[1.5,.5],[.5,1.75]])
        shifted=cell("ink",1,ink["points"])
        shifted["flow"]=[.25,0.]
        values=lambda rows:[c for plane in zip(*rows,strict=True) for c in plane]
        source_values=[[-1.,-1.,1.,1.],[1.,-1.,-1.,1.]]+[[-1.]*4]*10
        source_values[5]=[-1.,-1.,1.,1.]
        request={"cells":[shifted,farther,island],"originalCells":[ink,farther,island],"pixel":0,"sampleIndex":0,
            "artwork":{"sourceLayerObservation":{"mediaSha256":"b"*64}},
            "source":{"sourceSha256":"a"*64,"pixels":{"shape":[1,4,3,4],"values":values(source_values)},
                "locality":{"editable":[True]*12}},
            "completion":{"shape":[1,4,1,3,4],"values":None,"authority":"complete-original-material-no-completion"}}
        result=self.invoke(program,request,["sample"])["sample"]
        assert result["values"][:3]==[-1.,-1.,1.] and not result["inferred"]
        assert 0.<result["values"][3]<1.

    def test_partial_inverse_paint_never_turns_an_unknown_positive_tap_transparent(self):
        functions=style_math()
        define=lambda name,args,body:functions.update({"artwork."+name:{"parameters":args,"body":body}})
        call=lambda name,*args:Call("artwork."+name,*args)
        _appearance_functions(functions,define,call)
        layouts=[{"artworkSha256":"a"*64,"sourceAuthority":{"mediaSha256":"b"*64},"observedRenderPlanes":[
            {"region":"ink","layer":1,"rect":[0,0,2,1],"rgbaHex":"ff01fe000000ffff","derivedSha256":"c"*64,"partialMaterial":True},
            {"region":"cover","layer":2,"rect":[0,0,2,1],"rgbaHex":"ff0000ffff0000ff","sourceSha256":"d"*64}]}]
        _raster_functions(functions,define,call,{"extent":[1,3,4],"artwork_profile":{"channels":4},
            "animation_windows":{"revealedMaterialContinuity":{"schema":"asterion.native-revealed-material-continuity-policy/11"}},
            "observedArtworkLayers":layouts},{"minimumArea":0.01})
        for name in ("cells","render-frame","render-window","render-terminal","render"):
            del functions["artwork."+name]
        program=Program(L([("source",call("admit-original-render-planes",I("/source"),I("/artwork"),I("/originalCells")))],
            R(sample=call("sample-pixel",I("/cells"),I("/originalCells"),V("source"),I("/completion"),I("/sampleIndex"),I("/pixel")))),functions)
        def panel(region,layer,left,right):
            points=[[left,-.5],[right,-.5],[left,5.5]]
            return {"region":region,"layer":layer,"points":points,"original":points,"flow":[0.,0.],
                    "pigment":[],"opacity":1.}
        ink=panel("ink",1,-.5,1.5)
        cover=panel("cover",2,-.5,1.5)
        values=lambda rows:[c for plane in zip(*rows,strict=True) for c in plane]
        source_values=[[1.,-1.,-1.,1.]]*2+[[-1.]*4]*10
        generated=[-.25,.25,-.25,1.]
        request={"cells":[ink],"originalCells":[ink,cover],"pixel":0,"sampleIndex":0,
            "artwork":{"sourceLayerObservation":{"mediaSha256":"b"*64}},
            "source":{"sourceSha256":"a"*64,"pixels":{"shape":[1,4,3,4],"values":values(source_values)},
                "locality":{"editable":[True]*12}},
            "completion":{"shape":[1,4,1,3,4],"values":values([generated]*12)}}
        got=self.invoke(program,request,["sample"])["sample"]
        assert got["values"]==generated and got["inferred"]
        request["pixel"]=1
        got=self.invoke(program,request,["sample"])["sample"]
        assert got["values"]==[-1.,-1.,1.,1.] and not got["inferred"]
        marker=got["observedLayerComposition"][0]
        assert marker["originalPlaneSha256"] is None and marker["calibratedDerivedPlaneSha256"]=="c"*64
        request["cells"]=[{**ink,"flow":[-.25,0.]}]
        got=self.invoke(program,request,["sample"])["sample"]
        assert got["values"]==generated and got["inferred"]

    def test_registered_original_views_recover_only_a_corroborated_complete_lower_footprint(self):
        def tile(name, red, media):
            return {"backingId":name,"frontRegion":"ribbon","region":"rear","originalOccluder":"mask",
                    "artworkSha256":"a"*64,"sourceRect":[0,0,2,1],"channels":4,
                    "samples":[*red,0.,0.,0.,0.,1.,1.],
                    "sampling":{"mode":"bounded-premultiplied-bilinear/1","maximumTapPremultipliedDifference":1.},
                    "independentCalibration":{"evidenceRoot":name,"revision":"original","mediaSha256":media*64,
                                              "partition":"protected-independent"}}
        primary=tile("view-a",[0.125,0.375],"b")
        secondary=tile("view-b",[0.1328125,0.3828125],"c")
        points=[[0.,0.],[3.,0.],[0.,2.]]
        def cell(region,layer,flow):
            return {"region":region,"role":region,"layer":layer,"points":points,"original":points,
                    "flow":flow,"pigment":[],"opacity":1.}
        lower=cell("rear",1,[0.5,0.])
        request={"front":{"cell":cell("ribbon",2,[0.,0.])},"lower":{"cell":lower,"weights":[1.,0.,0.]},
                 "cells":[lower],"originalCells":[cell("rear",1,[0.,0.]),cell("mask",4,[0.,0.])],
                 "source":{"sourceSha256":"a"*64,"pixels":{"shape":[1,4,3,4],"values":[1.]*48}},"point":[0,0]}
        def read(originals):
            functions=style_math()
            define=lambda name,args,body: functions.update({"artwork."+name:{"parameters":args,"body":body}})
            call=lambda name,*args:Call("artwork."+name,*args)
            _appearance_functions(functions,define,call)
            authority={"schema":"asterion.native-revealed-material-continuity-policy/11","isolatedBackings":originals,
                "registeredBackingConsensus":{"schema":"asterion.native-registered-backing-consensus/1",
                    "minimumViews":2,"maximumViews":3,"maximumPremultipliedDisagreement":0.02},
                "maximumBackedLayersPerRay":2}
            _raster_functions(functions,define,call,{"extent":[1,3,4],"artwork_profile":{"channels":4},
                "animation_windows":{"revealedMaterialContinuity":authority}},{"minimumArea":0.01})
            for name in ("cells","render-frame","render-window","render-terminal","render"):
                del functions["artwork."+name]
            program=Program(R(sample=call("isolated-backed-layer",
                *(I("/"+key) for key in ("front","lower","cells","originalCells","source","point")))),functions)
            return self.invoke(program,request,["sample"])["sample"]
        got=read([secondary,primary])
        assert got["values"]==[0.25,0.,0.,1.]
        assert got["proof"]["registeredBackingViews"]==["view-a","view-b"]
        assert got["proof"]["sourceCoordinate"]==[0.5,0.]
        assert read([primary]) is None
        # Identical blended output would not establish per-tap agreement.
        assert read([primary,tile("view-b",[0.5,0.],"c")]) is None
        # A partial original cannot vouch for a neighbouring unseen texel.
        one_tap={**secondary,"sourceRect":[0,0,1,1],"samples":[0.125,0.,0.,1.]}
        assert read([primary,one_tap]) is None

    def test_hidden_paint_uses_verified_fractional_chart_without_overwriting_protected_source(self):
        functions=style_math()
        define=lambda name,args,body: functions.update({"artwork."+name:{"parameters":args,"body":body}})
        call=lambda name,*args:Call("artwork."+name,*args)
        _appearance_functions(functions,define,call)
        tile={"chartId":"registered-inference","region":"rear","originalOccluder":"mask",
            "artworkSha256":"a"*64,"sourceRect":[0,0,3,3],"channels":4,
            "values":[0.25]*9+[0.5]*9+[-0.5]*9+[1.]*9,
            "support":[True,True,True,True,False,True,True,True,True],
            "observedCoverage":8/9,"maximumHeldOutDifference":0.01}
        _raster_functions(functions,define,call,{"extent":[1,3,4],"artwork_profile":{"channels":4},
            "animation_windows":{"registeredInferredPaint":{"tiles":[tile]}}},{"minimumArea":0.01})
        for name in ("cells","render-frame","render-window","render-terminal","render"):
            del functions["artwork."+name]
        program=Program(R(sample=call("sample-pixel",I("/cells"),I("/originalCells"),I("/source"),I("/completion"),
            I("/sampleIndex"),I("/pixel"))),functions)
        points=[[0.,0.],[4.,0.],[0.,3.]]
        def cell(region,layer,flow):
            return {"region":region,"role":region,"layer":layer,"points":points,"original":points,
                "flow":flow,"pigment":[],"opacity":1.}
        request={"cells":[cell("rear",0,[1.,0.])],"originalCells":[cell("rear",0,[0.,0.]),cell("mask",1,[0.,0.])],
            "source":{"sourceSha256":"a"*64,"pixels":{"shape":[1,4,3,4],"values":[-1.]*36+[1.]*12},
                      "locality":{"editable":[True]*12}},
            "completion":{"shape":[1,4,1,3,4],"values":[-0.25]*36+[1.]*12},
            "sampleIndex":0,"pixel":0}
        def sample():
            return self.invoke(program,request,["sample"])["sample"]
        output=sample()
        assert output["values"]==[0.25,0.5,-0.5,1.]
        assert output["inferred"]
        assert output["inferredReason"]=="calibrated-view-fractional-material-inference"
        assert output["registeredPaintProvenance"][0]["isOriginalObservation"] is False
        request["pixel"]=4
        assert sample()["values"]==[-0.25,-0.25,-0.25,1.]
        assert sample()["registeredPaintProvenance"]==[]
        request["pixel"]=0
        request["source"]["locality"]["editable"][0]=False
        protected=sample()
        assert protected["values"]==[-1.,-1.,-1.,1.]
        assert protected["registeredPaintProvenance"]==[]

    def test_inferred_atlas_filters_only_across_genuinely_shared_view_domains(self):
        def evaluator(membership):
            functions=style_math()
            define=lambda name,args,body: functions.update({"artwork."+name:{"parameters":args,"body":body}})
            call=lambda name,*args:Call("artwork."+name,*args)
            _appearance_functions(functions,define,call)
            atlas={"chartId":"atlas-verified","sourceViewIds":["left","right"],"membership":membership*3,
                "region":"rear","originalOccluder":"mask","artworkSha256":"a"*64,
                "sourceRect":[0,0,3,3],"channels":4,"values":[0.25]*9+[0.5]*9+[-0.5]*9+[1.]*9,
                "support":[True]*9,"observedCoverage":1.,"maximumHeldOutDifference":0.01,"maximumViewDisagreement":0.03}
            _raster_functions(functions,define,call,{"extent":[1,3,4],"artwork_profile":{"channels":4},
                "animation_windows":{"registeredInferredPaint":{"tiles":[atlas]}}},{"minimumArea":0.01})
            for name in ("cells","render-frame","render-window","render-terminal","render"):
                del functions["artwork."+name]
            return Program(R(sample=call("sample-pixel",I("/cells"),I("/originalCells"),I("/source"),I("/completion"),
                I("/sampleIndex"),I("/pixel"))),functions)
        points=[[0.,0.],[4.,0.],[0.,3.]]
        def cell(region,layer,flow):
            return {"region":region,"role":region,"layer":layer,"points":points,"original":points,
                "flow":flow,"pigment":[],"opacity":1.}
        request={"cells":[cell("rear",0,[0.5,0.])],"originalCells":[cell("rear",0,[0.,0.]),cell("mask",1,[0.,0.])],
            "source":{"sourceSha256":"a"*64,"pixels":{"shape":[1,4,3,4],"values":[-1.]*36+[1.]*12},
                      "locality":{"editable":[True]*12}},
            "completion":{"shape":[1,4,1,3,4],"values":[-0.25]*36+[1.]*12},
            "sampleIndex":0,"pixel":0}
        def sample(membership):
            return self.invoke(evaluator(membership),request,["sample"])["sample"]
        crossing=sample([1,3,2])
        assert crossing["values"]==[0.25,0.5,-0.5,1.]
        assert crossing["registeredPaintProvenance"][0]["contributingViews"]==["left","right"]
        assert crossing["registeredPaintProvenance"][0]["isOriginalObservation"] is False
        disjoint=sample([1,2,2])
        assert disjoint["values"]==[-0.25,-0.25,-0.25,1.]
        assert disjoint["registeredPaintProvenance"]==[]

    def test_retained_paint_probe_is_bound_to_actual_selected_witness(self):
        from asterion.knowledge_providers import C, List

        functions=style_math()
        define=lambda name,args,body: functions.update({"artwork."+name:{"parameters":args,"body":body}})
        call=lambda name,*args:Call("artwork."+name,*args)
        _appearance_functions(functions,define,call)
        tile={"chartId":"registered-inference","region":"rear","originalOccluder":"mask",
            "artworkSha256":"a"*64,"sourceRect":[0,0,3,3],"channels":4,"pins":{"capture":{"mediaSha256":"b"*64}},
            "values":[0.25]*9+[0.5]*9+[-0.5]*9+[1.]*9,"support":[True]*9,
            "observedCoverage":1.,"maximumHeldOutDifference":0.01}
        _raster_functions(functions,define,call,{"extent":[1,3,4],"artwork_profile":{"channels":4},
            "animation_windows":{"registeredInferredPaint":{"tiles":[tile],"retainProvenancePixels":[0]}}},
            {"minimumArea":0.01})
        for name in ("cells","render-frame","render-window","render-terminal","render"):
            del functions["artwork."+name]
        sample=call("sample-pixel",I("/cells"),I("/originalCells"),I("/source"),I("/completion"),C(0),C(0))
        program=Program(R(frame=call("frame-provenance",R(pixels=List(sample),inferredPixels=C(1),protectedConflicts=C(0)),C(0),C([]))),
                        functions)
        points=[[0.,0.],[4.,0.],[0.,3.]]
        def cell(region,layer,flow):
            return {"region":region,"role":region,"layer":layer,"points":points,"original":points,
                "flow":flow,"pigment":[],"opacity":1.}
        request={"cells":[cell("rear",0,[1.,0.])],"originalCells":[cell("rear",0,[0.,0.]),cell("mask",1,[0.,0.])],
            "source":{"sourceSha256":"a"*64,"pixels":{"shape":[1,4,3,4],"values":[-1.]*36+[1.]*12},
                      "locality":{"editable":[True]*12}},
            "completion":{"shape":[1,4,1,3,4],"values":[-0.25]*36+[1.]*12}}
        observed=self.invoke(program,request,["frame"])["frame"]["registeredPaintProbes"][0]
        assert observed["values"]==[0.25,0.5,-0.5,1.]
        assert observed["evidenceSha256"]==["b"*64]
        assert observed["materials"][0]["contributingViews"]==["registered-inference"]
        assert observed["inferred"] and not observed["isOriginalObservation"]

    def test_native_local_chart_is_used_only_after_real_registered_paint_and_before_scene_fill(self):
        def evaluator(alternate):
            functions=style_math()
            define=lambda name,args,body: functions.update({"artwork."+name:{"parameters":args,"body":body}})
            call=lambda name,*args:Call("artwork."+name,*args)
            _appearance_functions(functions,define,call)
            tile={"chartId":"authenticated-alternate","region":"rear","originalOccluder":"mask",
                "artworkSha256":"a"*64,"sourceRect":[0,0,3,3],"channels":4,
                "values":[0.75]*9+[-0.5]*9+[0.5]*9+[1.]*9,"support":[True]*9,
                "observedCoverage":1.,"maximumHeldOutDifference":0.01}
            scope={"registeredInferredPaint":{"tiles":[tile]}} if alternate else {}
            _raster_functions(functions,define,call,{"extent":[1,3,4],"artwork_profile":{"channels":4},
                "animation_windows":scope},{"minimumArea":0.01},local_native=("fixture","local-chart"))
            for name in ("cells","render-frame","render-window","render-terminal","render","prepare-window-native-chart-paint"):
                del functions["artwork."+name]
            return Program(R(sample=call("sample-pixel",I("/cells"),I("/originalCells"),I("/source"),I("/completion"),
                I("/sampleIndex"),I("/pixel"))),functions)
        points=[[0.,0.],[4.,0.],[0.,3.]]
        def cell(region,layer,flow):
            return {"region":region,"role":region,"layer":layer,"points":points,"original":points,
                "flow":flow,"pigment":[],"opacity":1.}
        candidate={"pixelIndex":0,"region":"rear","layer":0,"sourceCoordinate":[1.,0.],
            "values":[0.25,0.25,-0.5,1.],"method":"noncollinear-source-chart","isOriginalObservation":False}
        request={"cells":[cell("rear",0,[1.,0.])],"originalCells":[cell("rear",0,[0.,0.]),cell("mask",1,[0.,0.])],
            "source":{"sourceSha256":"a"*64,"pixels":{"shape":[1,4,3,4],"values":[-1.]*36+[1.]*12},
                      "locality":{"editable":[True]*12},"nativeChartCandidates":{"rows":[candidate],"candidateBudgetSaturated":False}},
            "completion":{"shape":[1,4,1,3,4],"values":[-0.25]*36+[1.]*12},"sampleIndex":0,"pixel":0}
        def result(alternate=False):
            return self.invoke(evaluator(alternate),request,["sample"])["sample"]
        inferred=result()
        assert inferred["values"]==[0.25,0.25,-0.5,1.]
        assert inferred["inferredReason"]=="source-chart-material-hypothesis"
        assert inferred["nativeChartMethods"]==["noncollinear-source-chart"]
        better=result(True)
        assert better["values"]==[0.75,-0.5,0.5,1.]
        assert better["nativeChartMethods"]==[]
        candidate["sourceCoordinate"]=[1.25,0.]
        assert result()["values"]==[-0.25,-0.25,-0.25,1.]
        assert result()["nativeChartMethods"]==[]
