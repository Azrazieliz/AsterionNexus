"""Independent original-model production from already learned E03 heads.

The native surface construction decoder is the creator, not an external
model or a fixed mesh. This route constructs original models; independently
measured reference/depth fitting remains in the full calibrated E03 provider.
"""
from .resolver_native import const,var,record,get,array,map_,filter_,bind,call,compare,branch,concat,merge,require
from .production_native import uuid_functions,value_functions,resource_functions,native_invocation,native_result,length
from .construction_native import native_functions,condition_bindings,and_
from .geometry_native import proposal_selection_functions,_texture_steps,texture_policy
from .geometry_surface_native import surface_policy,surface_schema, surface_functions
from .geometry_poisson_native import solid_schema
from .executable_providers import spatial_schema


def production_profile(architecture,resources):
    p=architecture["source"]["geometryProfile"];spec=architecture["source"]["ownedArchitecture"]
    from .contracts import Architecture
    limits={"vertices":p["vertex_capacity"],"faces":min(resources["maximumFaces"],p["token_capacity"]),"components":p["construction"]["nodes"],
        "materials":p["construction"]["nodes"],"joints":p["joint_capacity"],"skin_influences":p["joint_capacity"],"label_bytes":128}
    v=limits["vertices"];f=limits["faces"];k=limits["components"]
    # Actual numeric geometry preparation budgets, derived from the signed
    # topology. No physical calibration, scene truth or acceptance is claimed.
    preparation=surface_policy(dict(maximumVertices=v*k,maximumFaces=f*k,maximumComponents=k,maximumOperations=f*k,
        maximumSweeps=32,maximumCharts=f*k,maximumChartFaces=f*k,maximumPairChecks=(f*k)**2,
        maximumConstraintEdges=f*k*3,maximumVertexSources=32,maximumFaceSources=32,maximumSkinInfluences=limits["skin_influences"],
        maximumSolverIterations=256,maximumOutputVertices=v*k*4,maximumLabelBytes=limits["label_bytes"],maximumEditTrials=16,
        minimumDoubleArea=1e-14,splitRatio=1.5,collapseRatio=.4,uvTolerance=1e-10,uvSolverTolerance=1e-9,
        maximumConformalStretch=10.,maximumAreaRatio=10.,exportEditRatio=.02,maximumSurfaceDeviation=.01,
        maximumSkinWeightChange=.2,minimumFlipImprovement=0.,maximumSeamLength=10.,atlasPadding=.02,
        maximumExportCoordinateError=1e-5,maximumExportNormalError=1e-5,maximumExportUVError=1e-5,
        maximumExportWeightError=1e-5,minimumFaceNormalCosine=.5,creaseCosine=.5,
        requireTargetBand=False,requireUniqueUV=True,requirePositiveUV=True,maximumSeamEdges=f*k))
    return {"surface_limits":limits,"surface_preparation":preparation,
        "construction":{**p["construction"],"maximum_depth":p["construction"]["nodes"]},
        "texture":texture_policy(p["texture"],Architecture.from_record(spec),64<<20),
        "schema":solid_schema(surface_schema(spatial_schema(limits),preparation,limits),p["solid_reconstruction"]),
        "decoderPolicy":{"beam_width":4,"max_tokens":p["token_capacity"],"max_grammar_states":max(65536,p["token_capacity"]*32),"max_interpretations":3}}


def direct_program(namespace,architecture,production,operations):
    source=architecture["source"];p=source["geometryProfile"];width=source["ownedArchitecture"]["context_width"]
    base=p["context_capacity"]+p["construction"]["nodes"]
    import math
    factor=2**len(source["ownedArchitecture"]["codec_widths"])
    # The exact position-stable reserved reference and depth slots use the
    # same geometry topology formula as the full acquired surface head.
    extra=p["references"]["maximum_views"]*math.prod(math.ceil(n/factor) for n in p["references"]["extent"])+p["solid_reconstruction"]["maximumSources"]*math.prod(math.ceil(n/factor) for n in p["depth_conditioning"]["extent"])
    total=base+extra
    entries={key:operations[name] for key,name in {
        "context":"context","construction_labels":"construction-labels","construction_fields":"native-construction",
        "structure":"surface","export":"glb","export_decode":"inspect-glb",
        "texture_material":"texture-material","texture_flow":"texture-flow","texture_codec":"texture-decode"}.items()}
    plan={"operation":"produce/"+p["id"],"kind":"native-editable-surface","output_title":"Geometry","filename":"Asterion-model.glb",
        "context_shape":[1,p["context_capacity"],width],"context_width":width,
        "construction_profile":production["construction"],"surface_texture":production["texture"]}
    functions={**uuid_functions(),**value_functions(),**resource_functions(),**native_functions(namespace,plan,entries),
        **proposal_selection_functions(),**surface_functions()}
    inputs={"op":"input","path":""};preparation=production["surface_preparation"]
    values=[
        ("original_route",require(and_(compare("eq",get(inputs,"/referenceCameras",[]),const([])),
            compare("eq",get(inputs,"/nativeInputs",{}),const({}))),const(True),
            "this-original-model-operation-does-not-claim-measured-reference-calibration")),
        ("encoded",get(native_invocation(namespace,entries["context"],record(text=get(inputs,"/instruction",""))),"/result")),
        *condition_bindings(inputs),
        ("surface_context",record(shape=const([1,total,width]),values=concat(get(var("encoded"),"/context/values"),{"op":"numeric.repeat","value":const(0.),"count":const(extra*width)}))),
        ("surface_mask",record(
            shape=const([1,1,1,total]),
            values=concat(get(var("encoded"),"/mask/values"),{"op":"numeric.repeat","value":const(0.),"count":const(extra)}))),
        ("decoded",get(native_invocation(namespace,entries["structure"],record(context_tensor=var("surface_context"),context_mask=var("surface_mask"))),"/result")),
        ("decoded",merge(var("decoded"),record(values=filter_(
            get(var("decoded"),"/values"),"candidate",
            compare("eq",get(var("candidate"),"/value/solidReconstruction",None),const(None)))))),
        ("selected",call("geometry.select-proposal",var("decoded"),get(inputs,"/seed"),get(inputs,"/deterministic",False))),
        ("proposed_asset",get(var("selected"),"/value")),
        ("surface_requirements",get(var("proposed_asset"),"/surfaceConstruction")),
        ("surface_preparation",{"op":"geometry.prepare-surface","asset":var("proposed_asset"),"requirements":var("surface_requirements"),"policy":const(preparation)}),
        ("asset",require(compare("eq",get(var("surface_preparation"),"/state"),const("prepared")),get(var("surface_preparation"),"/asset"),
            "actual-native-editable-topology-and-UV-required")),
        ("view_count",const(0)),("solid_reconstruction",const(None)),("depth_sources",const([])),("fit_requested",const(False)),
        *_texture_steps(namespace,plan,entries,functions,inputs,const(False),const(False)),
        ("encoded_output",get(native_invocation(namespace,entries["export"],record(media=var("asset"))),"/result")),
        ("decoded_output",get(native_invocation(namespace,entries["export_decode"],record(bytes=get(var("encoded_output"),"/bytes"))),"/result")),
        ("output_binding",require(compare("eq",get(var("decoded_output"),"/sourceSha256"),get(var("encoded_output"),"/sha256")),
            const(True),"actual-conventional-byte-digest-required")),
        ("export_verification",{"op":"geometry.verify-export","asset":var("asset"),"decoded":var("decoded_output"),
            "requirements":var("surface_requirements"),"policy":const(preparation),"openDepthEvidence":const(None),
            "closedDepthEvidence":const(None),"directionalAppearanceWitness":const(None),"renderedRefinement":const(None),
            "decodedCapPoseScope":const(None),"trimPlane":const(None)}),
        ("verified",require(compare("eq",get(var("export_verification"),"/state"),const("verified-structure")),const(True),
            "actual-GLB-reimport-and-local-edit-witness-required")),
    ]
    construction=record(asset=var("asset"),tokens=get(var("selected"),"/tokens"),seed=get(inputs,"/seed"),
        nativeConstruction=get(var("construction_context"),"/retained"),surfaceProducer=const(plan["operation"]),
        surfacePreparation=var("surface_preparation"),surfaceRequirements=var("surface_requirements"),exportVerification=var("export_verification"),
        autonomousProposalReview=get(var("selected"),"/proposalReview",None),learnedSurfaceTextures=var("generated_surfaces"),
        learnedProposalUsed=const(True),empiricalAcceptance=const("pending"),independentGeometryVerification=const("pending"))
    body=bind(values,native_result("E03",namespace,plan,payload=merge(var("asset"),record(nativeStateRetained=const(True),
        independentGeometryVerification=const("pending"))),construction=construction,encoded=var("encoded_output"),format_="glb",medium="media:mesh"))
    return {"schema":"asterion.program/1","numericPolicy":"strict-reference-v1","functions":functions,"body":body}
