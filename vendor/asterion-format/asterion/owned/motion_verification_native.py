"""E04 execution of every selected Motion's own complete closure predicates.

Only computed receiving state enters this observation path. Source files map
their acquired meanings to these actual quantities through their immutable
observationBindings. Absent event/flux evidence stays unresolved; numerical
periodicity cannot stand in for those independent obligations.
"""
from __future__ import annotations
from .resolver_native import const,var,record,array,get,at,bind,call,compare,branch,map_,filter_,merge,require,function
from .production_native import scoped_request,arithmetic,integer,length
from .construction_native import range_,and_,flat


def verifier_contract():
    from ..knowledge_providers import ordinary_contract
    return ordinary_contract("motion","verify-cycle",["observation"],["state","complete","localCoherent","obligations","phaseClocks","source","receiver",
        "observationDigest","clock","inputAuthority","canonicalAdmission","empiricalAcceptance"])


def related_verifier():
    return {"verification":{"semanticRole":"asterion:motion/observation","operation":"motion.verify-cycle","requiredContract":verifier_contract()}}


def verification_functions():
    from ..knowledge_motion_observation import observation_collection_functions
    from ..knowledge_providers import motion_rational_phase_function
    f=observation_collection_functions()
    f["motion.phase-rational"]=motion_rational_phase_function()
    f["motion.verify.common"]=function(["values"],bind([("unique",{"op":"unique","value":var("values")})],
        branch(compare("eq",length(var("unique")),const(1)),at(var("unique"),const(0)),var("values"))))
    dot={"op":"numeric.sum","values":map_(range_(length(get(var("state"),"/coordinates"))),"axis",
        arithmetic("mul",at(get(var("constraint"),"/coefficients"),var("axis")),at(get(var("state"),"/coordinates"),var("axis"))))}
    f["motion.verify.contacts"]=function(["constraints","state","time"],map_(var("constraints"),"constraint",record(
        id=get(var("constraint"),"/id"),kind=get(var("constraint"),"/kind"),units=get(var("constraint"),"/unit","px"),
        residual=branch(compare("eq",get(var("constraint"),"/expression",None),const(None)),
            arithmetic("sub",get(dot,"/value"),get(var("constraint"),"/right")),
            call("motion.scalar",get(var("constraint"),"/expression"),get(var("state"),"/coordinates"),get(var("state"),"/velocity"),var("time"))))))
    observed=lambda value,units,frame:record(value=value,units=units,frame=frame,status=const("known"),
        observation=const("actual-native-receiving-construction"))
    fields=get(var("control"),"/result/fields")
    selected=lambda path:map_(get(var("field"),"/coordinateBinding/indices"),"index",at(get(var("state"),path),var("index")))
    unit=lambda path:call("motion.verify.common",map_(get(var("field"),"/coordinateBinding/indices"),"index",at(get(var("receiver"),path),var("index"))))
    phase_at=lambda exact_time:call("motion.phase-rational",get(var("field"),"/nativeDriver/period"),exact_time,
        get(var("field"),"/nativeDriver/phase",0.0))
    phase=phase_at(var("exactTime"))
    contact=map_(get(var("field"),"/constraints"),"constraint",record(id=get(var("constraint"),"/id"),kind=get(var("constraint"),"/kind"),
        residual=call("motion.scalar",get(var("constraint"),"/expression"),get(var("state"),"/coordinates"),get(var("state"),"/velocity"),var("time"))))
    field=record(pose=observed(selected("/coordinates"),unit("/qBinding/coordinateUnits"),get(var("field"),"/frame")),
        velocity=observed(selected("/velocity"),unit("/qBinding/velocityUnits"),get(var("field"),"/frame")),
        contact=observed(contact,const("native-constraint-residuals-with-source-units"),get(var("field"),"/frame")),
        phase=observed(phase,const("cycle"),get(var("field"),"/frame")))
    f["motion.verify.spatial-snapshot"]=function(["scene","state","control","receiver","time","exactTime","appearance"],record(
        byDriver={"op":"object","entries":map_(fields,"field",array(get(var("field"),"/id"),field))},
        coordinates=observed(get(var("state"),"/coordinates"),get(var("receiver"),"/qBinding/coordinateUnits"),get(var("receiver"),"/qBinding/frame")),
        velocity=observed(get(var("state"),"/velocity"),get(var("receiver"),"/qBinding/velocityUnits"),get(var("receiver"),"/qBinding/frame")),
        topology=observed(map_(get(var("scene"),"/components"),"component",record(id=get(var("component"),"/id"),triangles=get(var("component"),"/triangles"))),
            const("index-incidence"),get(var("scene"),"/frame")),
        material=observed(get(var("scene"),"/materials"),const("native-material-record"),get(var("scene"),"/frame")),
        opacity=observed(map_(get(var("scene"),"/materials"),"material",at(get(var("material"),"/base_color"),const(3))),const("unit"),get(var("scene"),"/frame")),
        appearance=var("appearance")))
    invocation={"op":"native.invoke","request":scoped_request(var("verifier"),operation=get(var("verifier"),"/operation"),inputs=record(observation=var("observation")))}
    f["motion.verify.source"]=function(["source","pin","observation"],bind([
        ("verifier",get(var("source"),"/verification",None)),
        ("bound",require(and_(compare("ne",var("verifier"),const(None)),compare("eq",get(var("verifier"),"/namespace"),get(var("pin"),"/namespace")),
            compare("eq",get(var("verifier"),"/revision"),get(var("pin"),"/revision"))),const(True),"each-selected-Motion-needs-its-separately-admitted-exact-revision-verifier")),
        ("called",invocation),("result",get(var("called"),"/result")),
        ("same",require(compare("eq",get(var("result"),"/source"),var("pin")),const(True),"actual-source-Motion-verification-result-scope")),
    ],record(receipt=var("called"),observation=var("observation"),source=var("pin"),complete=get(var("result"),"/complete"),coherent=get(var("result"),"/localCoherent"))))
    # The source maps the produced context to its effective native observation,
    # so its returned digest is checked by the source program and retained in
    # the invocation receipt. E04 additionally pins the exact production input.
    source=get(at(var("sources"),var("sourceIndex")),"/source")
    pin=get(at(var("sources"),var("sourceIndex")),"/pin")
    controls=lambda definition:at(get(definition,"/controlReceipts"),var("sourceIndex"))
    appearance=lambda image:branch(compare("eq",image,const(None)),const(None),observed(image,const("uint8-rgba"),const("render-pixel-grid")))
    produced=record(schema=const("asterion.motion-produced-cycle/1"),clock=record(start=const({"numerator":0,"denominator":1}),end=get(var("motion"),"/duration"),units=const("s")),
        motions=map_(var("sources"),"source",get(var("source"),"/pin")),receiver=record(kind=const("supplied-native-state"),digest={"op":"digest","domain":"motion-receiver-state/v1","value":var("receiver")}),
        constructionDigest={"op":"digest","domain":"motion-produced-spatial/v1","value":record(scene=var("scene"),motion=var("motion"),solved=var("solved"),appearance=var("appearance"))},
        provenance=record(producer=var("producer"),source=pin,fullNativePath=get(var("solved"),"/definitions"),
            eventTimelines=get(var("measured"),"/eventTimelines")),
        drivers=map_(get(controls(var("firstDefinition")),"/result/fields"),"field",get(var("field"),"/id")),
        periods=call("motion.selected-periods",var("motion"),var("sourceIndex")),intensities=get(source,"/intensities",None),
        intensityFields=record(start=get(controls(var("firstDefinition")),"/result/fields"),end=get(controls(var("lastDefinition")),"/result/fields")),
        retargetRequest=record(receiver=const(None),correspondence=const(None),receiverState=var("receiver"),
            correspondenceState=call("motion.correspondence-state",var("motion"),var("sourceIndex"),pin,var("receiver"))),
        start=call("motion.observation.attach",call("motion.verify.spatial-snapshot",var("scene"),get(var("solved"),"/initial"),controls(var("firstDefinition")),
            var("receiver"),const(0.),const({"numerator":0,"denominator":1}),appearance(get(var("appearance"),"/start",None))),get(var("measured"),"/startByDriver")),
        end=call("motion.observation.attach",call("motion.verify.spatial-snapshot",var("scene"),get(var("lastFrame"),"/state"),controls(var("lastDefinition")),
            var("receiver"),{"op":"rational","value":get(var("motion"),"/duration"),"float":True},get(var("motion"),"/duration"),
            appearance(get(var("appearance"),"/end",None))),get(var("measured"),"/endByDriver")),
        ledgers=get(var("measured"),"/ledgers"))
    produced=bind([("measured",call("motion.observation.collect",get(var("solved"),"/frames"),pin))],produced)
    f["motion.verify.spatial"]=function(["scene","motion","solved","sources","appearance","producer"],branch(compare("eq",length(var("sources")),const(0)),
        const({"complete":True,"coherent":True,"sources":[],"scope":"no-selected-Motion"}),bind([
            ("receiver",get(var("solved"),"/receiverState")),("firstDefinition",at(get(var("solved"),"/definitions"),const(0))),
            ("lastDefinition",at(get(var("solved"),"/definitions"),integer("sub",length(get(var("solved"),"/definitions")),const(1)))),
            ("lastFrame",at(get(var("solved"),"/frames"),integer("sub",length(get(var("solved"),"/frames")),const(1)))),
            ("checks",map_(range_(length(var("sources"))),"sourceIndex",call("motion.verify.source",source,pin,produced))),
        ],record(complete=compare("eq",length(filter_(var("checks"),"check",get(var("check"),"/complete"))),length(var("checks"))),
            coherent=compare("eq",length(filter_(var("checks"),"check",get(var("check"),"/coherent"))),length(var("checks"))),sources=var("checks"),
            scope=const("every-selected-independent-Motion-complete-owned-closure-obligations")))))
    placed_phase=phase_at(get(at(get(var("field"),"/samples"),var("index")),"/sourceTime"))
    artwork_effect=get(var("field"),"/effect")
    appearance_effect=compare("in",artwork_effect,const(["opacity","pigment","flow"]))
    appearance_cells=filter_(var("cells"),"cell",
        compare("eq",get(var("cell"),"/region"),get(var("field"),"/mapping/region")))
    def per_cell(path,units):
        return observed(map_(var("ownedCells"),"cell",get(var("cell"),path)),const(units),get(var("field"),"/frame"))
    static_phase=branch(compare("eq",get(var("field"),"/placement",None),const(None)),phase,placed_phase)
    f["motion.verify.artwork-appearance-state"]=function(["cells","field","phase"],bind([
        ("ownedCells",require(and_(appearance_effect,compare("gt",length(appearance_cells),const(0))),
            appearance_cells,"actual-receiving-cells-for-appearance-motion-role"))],
        merge(record(phase=observed(var("phase"),const("cycle"),get(var("field"),"/frame"))),
            branch(compare("eq",artwork_effect,const("opacity")),record(opacity=per_cell("/opacity","unit")),
                branch(compare("eq",artwork_effect,const("pigment")),record(material=per_cell("/pigment","native-pigment-laws")),
                    record(flow=per_cell("/flow","px")))))))
    kinematic_field=branch(compare("eq",get(var("field"),"/placement",None),const(None)),field,
        merge(field,record(phase=observed(placed_phase,const("cycle"),get(var("field"),"/frame")))))
    # Appearance laws own a receiving region and typed cell state, not
    # arbitrary scalar q indices from an unrelated mechanical region.
    artwork_field=branch(appearance_effect,call("motion.verify.artwork-appearance-state",var("cells"),var("field"),static_phase),
        kinematic_field)
    f["motion.verify.artwork-snapshot"]=function(["artwork","sampled","solved","index","appearance","selectedFields","receiver"],bind([
        ("frame",at(get(var("solved"),"/frames"),var("index"))),
        ("state",var("frame")),("exactTime",at(get(var("sampled"),"/times"),var("index"))),
        ("time",{"op":"rational","value":var("exactTime"),"float":True}),
        ("cells",call("artwork.cells",var("artwork"),get(var("frame"),"/points"),get(var("sampled"),"/fields"),var("index"))),
    ],record(byDriver={"op":"object","entries":map_(var("selectedFields"),"field",array(get(var("field"),"/id"),artwork_field))},
        pose=observed(get(var("frame"),"/points"),const("px"),get(var("artwork"),"/frame")),
        velocity=observed(get(var("frame"),"/velocity"),const("px/s"),get(var("artwork"),"/frame")),
        contact=observed(call("motion.verify.contacts",get(var("frame"),"/constraints"),var("frame"),var("time")),const("native-planar-contact"),get(var("artwork"),"/frame")),
        topology=observed(map_(get(var("artwork"),"/regions"),"region",record(id=get(var("region"),"/id"),faces=get(var("region"),"/faces"))),const("index-incidence"),get(var("artwork"),"/frame")),
        opacity=observed(map_(var("cells"),"cell",get(var("cell"),"/opacity")),const("unit"),get(var("artwork"),"/frame")),
        material=observed(map_(var("cells"),"cell",get(var("cell"),"/pigment")),const("native-pigment-laws"),get(var("artwork"),"/frame")),
        flow=observed(map_(var("cells"),"cell",get(var("cell"),"/flow")),const("px"),get(var("artwork"),"/frame")),appearance=var("appearance"))))
    actual=get(var("prepared"),"/sampled/calls")
    def raster(side):
        selected=get(var("raster"),"/inspection/"+side,None)
        raster_digest=get(selected,"/rasterDigest",None)
        return branch(compare("eq",selected,const(None)),const(None),
            branch(compare("ne",raster_digest,const(None)),record(
                value=record(sha256=raster_digest,codec=get(selected,"/digestCodec")),units=const("actual-full-raster-digest"),frame=const("render-pixel-grid"),
                status=branch(compare("eq",get(selected,"/inferredPixels"),const(0)),const("known"),const("unknown")),
                observation=const("complete-indexed-raster-identity; not a substitute for a raw-color or inferred-pixel measurement")),
            record(value=get(selected,"/pixels"),units=const("signed-unit-rgba"),frame=const("render-pixel-grid"),
                status=branch(compare("eq",get(selected,"/inferredPixels"),const(0)),const("known"),const("unknown")),
                observation=const("actual-raster; inferred-completion-is-not-independent-boundary-evidence"))))
    artwork_production=record(schema=const("asterion.motion-produced-cycle/1"),clock=record(start=const({"numerator":0,"denominator":1}),end=get(var("prepared"),"/sampled/duration"),units=const("s")),
        motions=map_(get(var("prepared"),"/sources"),"s",get(var("s"),"/pin")),receiver=record(kind=const("supplied-native-state"),digest={"op":"digest","domain":"motion-receiver-state/v1","value":get(var("prepared"),"/receiver")}),
        constructionDigest={"op":"digest","domain":"motion-produced-artwork/v1","value":record(prepared=var("prepared"),raster=var("raster"))},
        provenance=record(producer=var("producer"),source=get(var("selected"),"/pin"),trajectory=get(var("prepared"),"/solved"),
            placement=get(var("selected"),"/placement",None),
            eventTimelines=get(var("measured"),"/eventTimelines")),
        drivers=map_(get(var("selected"),"/fields"),"field",get(var("field"),"/id")),
        periods={"op":"object","entries":map_(get(var("selected"),"/choices"),"choice",array(get(var("choice"),"/driver"),get(var("choice"),"/choice/period")))},
        intensities=get(var("selected"),"/source/intensities",None),
        intensityFields=record(start=get(var("selected"),"/fields"),end=get(var("selected"),"/fields")),
        retargetRequest=record(receiver=const(None),correspondence=const(None),receiverState=get(var("prepared"),"/receiver"),correspondenceState=get(var("selected"),"/correspondence")),
        start=call("motion.observation.attach",call("motion.verify.artwork-snapshot",get(var("prepared"),"/artwork"),get(var("prepared"),"/sampled"),get(var("prepared"),"/solved"),const(0),raster("start"),get(var("selected"),"/fields"),get(var("prepared"),"/receiver")),get(var("measured"),"/startByDriver")),
        end=call("motion.observation.attach",call("motion.verify.artwork-snapshot",get(var("prepared"),"/artwork"),get(var("prepared"),"/sampled"),get(var("prepared"),"/solved"),
            integer("sub",length(get(var("prepared"),"/sampled/times")),const(1)),raster("end"),get(var("selected"),"/fields"),get(var("prepared"),"/receiver")),get(var("measured"),"/endByDriver")),ledgers=get(var("measured"),"/ledgers"))
    artwork_production=bind([("measured",call("motion.observation.collect",get(var("prepared"),"/solved/observationFrames",[]),get(var("selected"),"/pin")))],artwork_production)
    f["motion.verify.artwork"]=function(["prepared","raster","producer"],bind([
        ("checks",map_(actual,"selected",merge(
            call("motion.verify.source",get(var("selected"),"/source"),get(var("selected"),"/pin"),artwork_production),
            record(placementId=get(var("selected"),"/placement/clipId",None),sampleCallIndex=get(var("selected"),"/sampleCallIndex",None))))),
    ],record(complete=compare("eq",length(filter_(var("checks"),"check",get(var("check"),"/complete"))),length(var("checks"))),
        coherent=compare("eq",length(filter_(var("checks"),"check",get(var("check"),"/coherent"))),length(var("checks"))),sources=var("checks"),
        scope=const("every-selected-independent-Motion-complete-owned-closure-obligations"))))
    return f
