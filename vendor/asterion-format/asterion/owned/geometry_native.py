"""E03-owned actual multiview conditioning and editable native construction."""
from __future__ import annotations

import math
from .contracts import OwnedFault
from .resolver_native import const,var,record,array,get,at,bind,call,compare,branch,map_,filter_,concat,merge,require,function
from .production_native import arithmetic,integer,length,native_invocation,native_result,uuid_functions,value_functions,resource_functions
from .construction_native import native_functions,range_,flat,and_,or_


def texture_policy(texture,spec,maximum_input):
    """Signed surface-flow limits, not a user-provided tensor or a paint preset."""
    if (not isinstance(texture,dict) or set(texture)!={"height","width","steps","maximum_steps"} or
        any(type(n) is not int or n<=0 for n in texture.values()) or texture["steps"]>texture["maximum_steps"]):
        raise OwnedFault("invalid_resource_profile","Surface texture extent and bounded integration schedule required")
    height,width=texture["height"],texture["width"]
    factor=2**len(spec.codec_widths)
    latent=[1,spec.latent_channels,(height+factor-1)//factor,(width+factor-1)//factor]
    # Even the bare RGBA image and noise state must fit. Actual envelopes,
    # intermediates, per-material aggregate and work remain runtime-metered.
    if max(height*width*4,math.prod(latent))>maximum_input:
        raise OwnedFault("invalid_resource_profile","Surface texture cannot fit the signed byte grant")
    return {**texture,"latent_shape":latent}


def _texture_steps(namespace,plan,entries,functions,inputs,edited,direct_active):
    mode=get(inputs,"/surfaceTexture","auto")
    texture=plan.get("surface_texture")
    if texture is None:
        return [("generated_surfaces",require(compare("in",mode,const(["auto","off"])),const([]),
            "this-resource-profile-has-no-owned-surface-texture-schedule"))]
    if not {"texture_material","texture_flow","texture_codec"}<=entries.keys():
        raise OwnedFault("incomplete_plan","Surface texture requires its owned material projection, flow and decoder")
    height,width=texture["height"],texture["width"]
    native_count=plan["context_shape"][1]+plan["construction_profile"]["nodes"]
    mat=var("material");index=var("index")
    # Same 12 trained fields as the acquisition and owned tensor reference.
    # The scene context includes direct typed construction, not an export or
    # a post-hoc illustration. The added material token must not be masked.
    functions["surface.texture"]=function(["material","index","context","mask","seed"],bind([
        ("parameters",record(shape=const([1,1,12]),values=concat(get(mat,"/base_color"),
            array(get(mat,"/metallic"),get(mat,"/roughness")),get(mat,"/native_controls")))),
        ("condition",get(native_invocation(namespace,entries["texture_material"],
            record(native=var("context"),material=var("parameters"))),"/result/outputs/context")),
        ("expanded_mask",record(shape=const([1,1,1,native_count+1]),values=concat(get(var("mask"),"/values"),const([1.])))),
        ("sample_key",record(seed=var("seed"),material=get(mat,"/id"))),
        ("noise",{"op":"random","seed":var("sample_key"),"stream":"owned-e03-surface-texture",
            "shape":const(texture["latent_shape"]),"distribution":"normal"}),
        ("latent",get(native_invocation(namespace,entries["texture_flow"],record(state=var("noise"),
            time=const({"shape":[1],"values":[0]}),native=var("condition"),native_mask=var("expanded_mask"))),"/result/outputs/state")),
        ("decoded",get(native_invocation(namespace,entries["texture_codec"],record(latent=var("latent"))),"/result/outputs/media")),
        ("rgba",require(compare("eq",get(var("decoded"),"/shape"),const([1,4,height,width])),
            {"op":"image.rgba8","tensor":var("decoded")},"exact-owned-surface-RGBA-extent-required")),
    ],record(material=merge(mat,record(texture_rgba=var("rgba"))),
        construction=record(index=index,id=get(mat,"/id"),seed=var("sample_key"),latent=var("latent"),
            profile=const(texture),channel=const("baseColorTexture"),uvSet=const(0),
            scope=const("generated-UV-appearance-not-a-measurement"),independentEvidence=const(False)))))
    materials=get(var("asset"),"/materials")
    # Never repaint captured/inherited surfaces, fit evidence, imports, or
    # corrected regions. A required request is not silently downgraded.
    eligible=and_(compare("eq",edited,const(False)),compare("eq",direct_active,const(False)),
        compare("eq",var("view_count"),const(0)),compare("eq",var("solid_reconstruction"),const(None)),
        compare("eq",length(get(inputs,"/nativeInputs/geometry",[])),const(0)),
        compare("eq",length(var("depth_sources")),const(0)),compare("eq",var("fit_requested"),const(False)),
        compare("gt",length(materials),const(0)),
        compare("eq",length(filter_(materials,"m",or_(*[
            compare("ne",get(var("m"),"/"+key,None),const(None)) for key in
            ("gltf","texture_rgba","baseTexture","baseColorTexture","nativeTexture")]))),const(0)))
    return [
        ("texture_mode",require(compare("in",mode,const(["auto","off","learned"])),mode,"unknown-surface-texture-mode")),
        ("texture_active",and_(compare("ne",var("texture_mode"),const("off")),eligible)),
        ("texture_authority",require(or_(compare("ne",var("texture_mode"),const("learned")),var("texture_active")),
            const(True),"learned-surface-textures-require-new-unpainted-work")),
        ("generated_surfaces",branch(var("texture_active"),bind([
            ("material_ids",map_(materials,"m",get(var("m"),"/id"))),
            ("used_indices",map_(get(var("asset"),"/components"),"part",get(var("part"),"/material"))),
            ("distinct_materials",require(and_(
                compare("eq",length({"op":"unique","value":var("material_ids")}),length(materials)),
                compare("eq",length(filter_(range_(length(materials)),"i",
                    compare("in",var("i"),var("used_indices")))),length(materials))),
                const(True),"learned-surface-textures-must-bind-distinct-real-UV-materials")),
        ],map_(range_(length(materials)),"i",call("surface.texture",at(materials,var("i")),var("i"),
            get(var("construction_context"),"/context"),get(var("construction_context"),"/mask"),get(inputs,"/seed")))),const([]))),
        ("asset",branch(var("texture_active"),merge(var("asset"),
            record(materials=map_(var("generated_surfaces"),"entry",get(var("entry"),"/material")))),var("asset"))),
    ]



def proposal_selection_functions():
    """Evaluate every real decoded alternative, then repair only the selected
    new proposal. Never score open boundaries as defects or mutate a source."""
    d=var("decoded");index=var("index")
    candidates=map_(range_(length(get(d,"/values"))),"index",
        record(index=index,diagnosis={"op":"geometry.diagnose-proposal",
            "asset":get(at(get(d,"/values"),index),"/value"),"repair":const(False)}))
    fields=("hardDefects","unusedVertices","orientationRepairs")
    bindings=[
        ("decoded",require(get(d,"/complete"),d,"decode-frontier-incomplete")),
        ("candidates",require(compare("gt",length(get(d,"/values")),const(0)),
            candidates,"no-valid-owned-construction")),
        ("best",var("candidates")),
    ]
    for field in fields:
        path="/diagnosis/"+field
        bindings.extend([
            ("best",{"op":"sort","order":"numeric","value":var("best"),
                "key":get(var("item"),path)}),
            ("best_score",get(at(var("best"),const(0)),path)),
            ("best",filter_(var("best"),"entry",compare("eq",
                get(var("entry"),path),var("best_score")))),
        ])
    # Preserve the decoder's existing deterministic/seeded choice among
    # equally good candidates. Only the selected complete mesh is copied.
    bindings.extend([
        ("chosen",get(call("choose",record(complete=const(True),
            values=map_(var("best"),"entry",record(value=get(var("entry"),"/index")))),
            var("seed"),var("deterministic")),"/value")),
        ("proposal",at(get(d,"/values"),var("chosen"))),
        ("repair",{"op":"geometry.diagnose-proposal","asset":get(var("proposal"),"/value"),
            "repair":const(True)}),
        ("verified",{"op":"geometry.diagnose-proposal","asset":get(var("repair"),"/asset"),
            "repair":const(False)}),
        ("verified",require(and_(compare("eq",get(var("verified"),"/hardDefects"),get(var("repair"),"/hardDefects")),
            compare("eq",get(var("verified"),"/orientationRepairs"),const(0))),var("verified"),
            "automatic-winding-repair-must-preserve-topology-and-resolve-selected-orientation")),
    ])
    report=record(schema=const("asterion.e03-autonomous-proposal-review/1"),
        candidates=map_(var("candidates"),"entry",record(index=get(var("entry"),"/index"),
            hardDefects=get(var("entry"),"/diagnosis/hardDefects"),
            unusedVertices=get(var("entry"),"/diagnosis/unusedVertices"),
            orientationRepairs=get(var("entry"),"/diagnosis/orientationRepairs"))),
        selected=var("chosen"),before=get(var("repair"),"/components"),
        after=get(var("verified"),"/components"),
        repairedTriangles=get(var("repair"),"/orientationRepairs"),
        independentQualityVerified=const(False))
    return {"geometry.select-proposal":function(["decoded","seed","deterministic"],
        bind(bindings,merge(var("proposal"),record(value=get(var("repair"),"/asset"),proposalReview=report))))}


def surface_program(namespace,plan,operations):
    from .geometry_import import imported_geometry_functions
    from .geometry_reference_native import functions as reference_functions,reference_policy
    from .geometry_surface_native import surface_functions,surface_policy
    from .geometry_poisson_native import poisson_functions,poisson_policy
    from .geometry_skin_native import skin_functions,skin_policy,articulation_functions
    entries={name:operations[operation] for name,operation in plan["entries"].items()}
    if not {"context","construction_labels","construction_fields","reference_decode","reference_fields","reference_observation","rig_construction","structure","export","export_decode"}<=entries.keys():
        raise OwnedFault("incomplete_plan","Spatial construction lacks independent acquired visual reconstruction and native structure mechanisms")
    functions={**uuid_functions(),**value_functions(),**resource_functions(),**native_functions(namespace,plan,entries),
        **imported_geometry_functions(namespace,plan,entries),**reference_functions(plan["reference_acquisition"]),**surface_functions(),**poisson_functions(namespace,plan,entries),
        **skin_functions(plan["rig_acquisition"],plan["surface_limits"]),**proposal_selection_functions()}
    from .geometry_correction_native import edit_source_functions,inherited_character_rig_functions
    # The same immutable owned E03 file can also produce a staged measured
    # scene. Admit its exact signed sibling operation as an editable source.
    staged="produce/recoverable-measured-scene/"+plan["operation"].rsplit("/",1)[-1]
    enabled=plan["solid_reconstruction"].get("requireExplicitDepthPartition") and plan["solid_reconstruction"].get("maximumClosedHeldoutFirstHitSigma") is not None
    stereo="produce/calibrated-stereo/"+plan["operation"].rsplit("/",1)[-1] if plan.get("stereo_reconstruction_enabled") else None
    inherited="produce/from-character/"+plan["operation"].rsplit("/",1)[-1]
    assembly="produce/axis-assembly/"+plan["operation"].rsplit("/",1)[-1]
    functions.update(edit_source_functions(namespace,plan["operation"],staged_depth=staged if enabled else None,stereo=stereo,
        character=inherited,assembly=plan.get("axis_assembly_producers",[assembly])))
    functions.update(inherited_character_rig_functions(inherited))
    from .visual_knowledge_native import production_theme_functions
    functions.update(production_theme_functions())
    acquisition=reference_policy(plan["reference_acquisition"])
    bundle_policy=acquisition.get("bundle_adjustment")
    if bundle_policy is not None:
        bundle_policy={**bundle_policy,"cameraPolicy":acquisition["camera"]}
    preparation=surface_policy(plan["surface_preparation"])
    from .geometry_style_native import style_functions
    functions.update(style_functions(namespace,preparation))
    solid_policy=poisson_policy(plan["solid_reconstruction"])
    rig_policy=skin_policy(plan["rig_acquisition"])
    functions.update(articulation_functions(namespace,rig_policy))
    inputs={"op":"input","path":""}
    profile=plan["reference_profile"]
    views,count,width=profile["maximum_views"],plan["reference_context_count"],plan["context_width"]
    depth_count=solid_policy["maximumSources"]*plan["depth_context_count"]
    positions=[]
    for view in range(views):
        positions.append([(math.sin if channel%2==0 else math.cos)(view*math.exp(-math.log(10000.)*(channel//2*2)/width)) for channel in range(width)])
    conditioned=bind([
        ("handle",at(var("handles"),var("view"))),
        ("raw",call("read_bounded_animation_original",var("handle"),
            const(plan.get("maximum_original_geometry_bytes",plan["max_input_bytes"])))),
        ("decoded",get(native_invocation(namespace,entries["reference_decode"],record(bytes=get(var("raw"),"/bytes"))),"/result")),
        ("original",require(compare("eq",get(var("decoded"),"/sourceSha256"),get(var("raw"),"/resourcePin/sha256")),
            const(True),"documented native reference must match signed original and actual decoded material")),
        ("fields",get(native_invocation(namespace,entries["reference_fields"],record(media=get(var("decoded"),"/pixels"))),"/result/outputs/context")),
    ],record(values=map_(range_(const(count*width)),"element",arithmetic("add",at(get(var("fields"),"/values"),var("element")),
        at(at(const(positions),var("view")),integer("rem",var("element"),const(width))))),
        mask=const([1.0]*count),pixels=get(var("decoded"),"/pixels"),reference=record(handle=var("handle"),resourcePin=get(var("raw"),"/resourcePin"),sha256=get(var("decoded"),"/sourceSha256"),native=get(var("decoded"),"/native"))))
    absent=record(values=const([0.0]*(count*width)),mask=const([0.0]*count),reference=const(None))
    native_count=plan["context_shape"][1]+plan["construction_profile"]["nodes"]
    prior=var("prior_surface")
    edited=compare("ne",prior,const(None))
    scope=var("edit_scope")
    scope_operation=lambda proposal, point_support=None: {"op":"geometry.scope-surface-edit","request":record(source=get(prior,"/asset"),
        scope=scope,proposal=proposal,ownedRigFitPolicy=const(rig_policy),surfaceRequirements=branch(compare("in",get(scope,"/mode",None),const(["retriangulate","simplify-patch","split-edge","weld-boundaries","trim-halfspace","trim-convex-solid","subtract-contained-solid","boolean-rectilinear-solid","boolean-planar-solid"])),get(prior,"/surfaceRequirements",None),const(None)),
        rigRequirements=branch(compare("in",get(scope,"/mode",None),const(["trim-halfspace","trim-convex-solid","subtract-contained-solid","boolean-rectilinear-solid","boolean-planar-solid"])),get(prior,"/rigRequirements",None),const(None)),pointSupport=const([]) if point_support is None else point_support)}
    direct=var("direct_depth_scope")
    direct_active=compare("ne",direct,const(None))
    skip_proposal=or_(var("non_position_edit"),direct_active)
    diagnostic_color=get(direct,"/diagnosticLinearRgb",[.5,.5,.5])
    explicit_depth_request=var("explicit_depth_request")
    # A depth reconstruction has a named material slot for the real atlas
    # and renderer, but never pretends a neutral diagnostic is acquired appearance.
    depth_seed=function(["scope","components"],record(frame=get(var("scope"),"/frame"),lengthUnit=const("m"),
        joints=const([]),materials=array(record(id=const("unmeasured-diagnostic-surface"),
            base_color=concat(get(var("scope"),"/diagnosticLinearRgb",[.5,.5,.5]),const([1.])),
            metallic=const(0.),roughness=const(1.))),
        components=map_(var("components"),"row",record(id=get(var("row"),"/component"),material=const(0),
            joint_indices=const([]),weights=const([]))),
        surfaceConstruction=record(components=map_(var("components"),"row",record(component=get(var("row"),"/component"),
            protectedVertices=const([]),featureEdges=const([])))),
        extras=const({"appearanceProvenance":"neutral diagnostic, not acquired reflectance"})))
    functions["solid.direct-depth-seed"]=depth_seed
    values=[
        ("depth_preset_id",get(inputs,"/directDepthPreset",None)),
        ("automatic_depth_selected",compare("eq",var("depth_preset_id"),const("selected-depth"))),
        ("depth_preset",branch(compare("in",var("depth_preset_id"),const([None,"auto","selected-depth"])),const(None),
            at(const(plan.get("direct_depth_presets",{})),var("depth_preset_id")))),
        ("automatic_depth_originals",branch(var("automatic_depth_selected"),
            require(and_(compare("eq",get(inputs,"/solidReconstruction",None),const(None)),
                compare("eq",get(inputs,"/directDepthConstruction",None),const(None)),
                compare("eq",get(inputs,"/nativeSurfaceCorrection",None),const(None))),
                call("solid.depth-sources",get(inputs,"/nativeInputs/depth",[])),
                "automatic-measured-depth-cannot-substitute-independent-geometry-authority"),const(None))),
        ("automatic_depth_plan",branch(var("automatic_depth_selected"),
            {"op":"geometry.plan-depth-surface","sources":var("automatic_depth_originals"),"policy":const(solid_policy)},const(None))),
        ("explicit_depth_request",branch(var("automatic_depth_selected"),get(var("automatic_depth_plan"),"/solidReconstruction"),
            branch(compare("eq",var("depth_preset"),const(None)),get(inputs,"/solidReconstruction",None),
                get(var("depth_preset"),"/solidReconstruction")))),
        ("direct_depth_scope",branch(var("automatic_depth_selected"),get(var("automatic_depth_plan"),"/scope"),
            branch(compare("eq",var("depth_preset"),const(None)),get(inputs,"/directDepthConstruction",None),
                get(var("depth_preset"),"/scope")))),
        ("edit_scope",get(inputs,"/nativeSurfaceCorrection",None)),
        ("prior_surface",branch(compare("eq",scope,const(None)),const(None),call("surface.edit.source",scope))),
        ("direct_depth_admission",require(branch(direct_active,and_(
            const(solid_policy.get("requireExplicitDepthPartition") is True and solid_policy["minimumHeldoutSamples"]>0
                and solid_policy.get("maximumClosedHeldoutFirstHitSigma") is not None),
            compare("eq",get(direct,"/schema"),const("asterion.direct-original-depth-construction/1")),
            compare("ne",explicit_depth_request,const(None)),
            compare("gt",length(get(explicit_depth_request,"/components",[])),const(0)),
            branch(compare("ne",var("depth_preset"),const(None)),and_(
                compare("eq",get(inputs,"/directDepthConstruction",None),const(None)),
                compare("eq",get(inputs,"/solidReconstruction",None),const(None))),const(True)),
            compare("gt",length(get(inputs,"/nativeInputs/depth",[])),const(0)),
            compare("eq",length(get(inputs,"/nativeInputs/source",[])),const(0)),
            compare("eq",length(get(inputs,"/nativeInputs/geometry",[])),const(0)),
            compare("eq",length(get(inputs,"/referenceCameras",[])),const(0)),
            compare("eq",scope,const(None)),compare("eq",get(inputs,"/nativeConstruction",None),const(None)),
            compare("eq",get(inputs,"/surfaceFit",None),const(None)),compare("eq",get(inputs,"/surfaceConstruction",None),const(None)),
            compare("eq",get(inputs,"/rigAcquisition",None),const(None)),
            compare("eq",length(diagnostic_color),const(3)),
            compare("eq",length(filter_(diagnostic_color,"channel",and_(
                compare("ge",var("channel"),const(0.)),compare("le",var("channel"),const(1.))))),const(3))),
            const(True)),const(True),"direct-depth-needs-exact-registered-originals-without-competing-surface-authorities")),
        ("non_position_edit",and_(edited,compare("in",get(scope,"/mode",None),const(["material","refine","retriangulate","simplify-patch","split-edge","weld-boundaries","trim-halfspace","trim-convex-solid","subtract-contained-solid","boolean-rectilinear-solid","boolean-planar-solid"])))),
        ("geometric_edit",and_(edited,compare("eq",var("non_position_edit"),const(False)))),
        ("non_position_source_scope",require(branch(var("non_position_edit"),
            and_(compare("eq",length(get(inputs,"/nativeInputs/source",[])),const(0)),compare("eq",get(inputs,"/surfaceFit",None),const(None)),
                 compare("eq",length(get(inputs,"/referenceCameras",[])),const(0))),const(True)),const(True),
            "material-and-topology-only-corrections-do-not-import-a-position-fit")),
        ("edit_inputs",require(branch(edited,and_(compare("eq",length(get(inputs,"/nativeInputs/geometry",[])),const(0)),
            compare("eq",length(get(inputs,"/nativeInputs/depth",[])),const(0)),compare("eq",get(inputs,"/solidReconstruction",None),const(None)),
            compare("eq",get(inputs,"/surfaceConstruction",None),const(None)),compare("eq",get(inputs,"/rigAcquisition",None),const(None))),const(True)),
            const(True),"surface-fit-correction-cannot-replace-topology-rig-or-source-geometry")),
        ("encoded",branch(skip_proposal,const(None),
            get(native_invocation(namespace,entries["context"],record(text=get(inputs,"/instruction"))),"/result"))),
        ("imported_geometry",branch(skip_proposal,const(None),
            call("geometry.import",get(inputs,"/nativeInputs/geometry",[]),get(inputs,"/sourcePose")))),
        ("depth_originals",branch(var("non_position_edit"),const([]),branch(var("automatic_depth_selected"),
            var("automatic_depth_originals"),call("solid.depth-sources",get(inputs,"/nativeInputs/depth",[]))))),
        ("depth_frame_scope",get(var("depth_preset"),"/scope/frameRegistrations",None)),
        ("depth_sources",branch(compare("eq",var("depth_frame_scope"),const(None)),var("depth_originals"),
            call("solid.register-direct-depth-frames",var("depth_originals"),var("depth_frame_scope")))),
        ("depth_features",branch(skip_proposal,const(None),
            {"op":"geometry.depth-features","sources":var("depth_sources"),"profile":const(plan["depth_conditioning"]),"policy":const(solid_policy)})),
        ("depth_context",branch(skip_proposal,const(None),call("solid.encode-depth",var("depth_features")))),
        ("handles",get(inputs,"/nativeInputs/source",[])),
        ("view_count",require(compare("le",length(var("handles")),const(views)),length(var("handles")),"complete-multiview-resource-profile-required")),
        ("calibration_count",require(and_(compare("le",length(get(inputs,"/referenceCameras",[])),var("view_count")),
            {"op":"or","items":[compare("eq",length(get(inputs,"/referenceCameras",[])),const(0)),compare("eq",length(get(inputs,"/referenceCameras",[])),var("view_count"))]}),const(True),"every-calibrated-source-has-one-actual-camera")),
        ("theme_binding",call("construction.resolve-theme",inputs,
            and_(compare("eq",edited,const(False)),compare("eq",direct_active,const(False))),
            get(prior,"/themeBinding",None))),
        ("design_request",call("construction.themed-input",inputs,var("theme_binding"))),
        ("construction_context",branch(direct_active,record(retained=direct),
            branch(var("non_position_edit"),record(retained=get(prior,"/nativeConstruction",None)),
            call("construction.context",record(nativeConstruction=get(var("design_request"),"/nativeConstruction",None),referenceCameras=get(inputs,"/referenceCameras",[]),
                sourcePins=var("handles"),sourceGeometry=var("imported_geometry"),sourceDepth=get(var("depth_features"),"/metadata")),get(var("encoded"),"/context"),get(var("encoded"),"/mask"))))),
        ("references",branch(skip_proposal,const([]),
            map_(range_(const(views)),"view",branch(compare("lt",var("view"),var("view_count")),conditioned,absent)))),
        ("context",branch(skip_proposal,const(None),
            record(shape=const([1,native_count+views*count+depth_count,width]),values=concat(get(var("construction_context"),"/context/values"),
                flat(map_(var("references"),"reference",get(var("reference"),"/values"))),get(var("depth_context"),"/values"))))),
        ("mask",branch(skip_proposal,const(None),
            record(shape=const([1,1,1,native_count+views*count+depth_count]),values=concat(get(var("construction_context"),"/mask/values"),
                flat(map_(var("references"),"reference",get(var("reference"),"/mask"))),get(var("depth_context"),"/mask"))))),
        ("selected",branch(edited,record(value=get(prior,"/asset"),tokens=const([])),
            branch(direct_active,record(value=call("solid.direct-depth-seed",direct,get(explicit_depth_request,"/components")),tokens=const([])),bind([
            ("decoded",get(native_invocation(namespace,entries["structure"],record(context_tensor=var("context"),context_mask=var("mask"))),"/result")),
        ],call("geometry.select-proposal",var("decoded"),get(inputs,"/seed"),get(inputs,"/deterministic")))))),
        ("proposed_asset",get(var("selected"),"/value")),
        ("solid_request",branch(edited,const(None),branch(compare("eq",explicit_depth_request,const(None)),
            get(var("proposed_asset"),"/solidReconstruction",None),explicit_depth_request))),
        ("solid_scope",require(branch(compare("gt",length(var("depth_sources")),const(0)),compare("ne",var("solid_request"),const(None)),const(True)),const(True),"selected-depth-requires-an-actual-supported-solid-reconstruction-scope")),
        ("solid_reconstruction",branch(compare("eq",var("solid_request"),const(None)),const(None),
            {"op":"geometry.reconstruct-solid","asset":var("proposed_asset"),"request":var("solid_request"),"sources":var("depth_sources"),"policy":const(solid_policy)})),
        ("direct_depth_complete",require(branch(direct_active,compare("eq",length(get(var("solid_reconstruction"),"/unconsumedDepthSources")),const(0)),
            const(True)),const(True),"direct-depth-reconstruction-must-consume-every-selected-original")),
    ]
    preparation_values=[
        ("proposed_asset",branch(compare("eq",var("solid_reconstruction"),const(None)),var("proposed_asset"),require(compare("eq",get(var("solid_reconstruction"),"/state"),const("reconstructed")),get(var("solid_reconstruction"),"/asset"),"actual-explicit-screened-poisson-surface-required"))),
        ("reference_acquisition",branch(compare("eq",var("view_count"),const(0)),const(None),bind([
            ("asset_context",call("construction.context",record(nativeConstruction=var("proposed_asset"),sourcePins=var("handles")),get(var("encoded"),"/context"),get(var("encoded"),"/mask"))),
            ("reference_context",record(shape=const([1,native_count+views*count,width]),values=concat(get(var("asset_context"),"/context/values"),flat(map_(var("references"),"reference",get(var("reference"),"/values")))))),
            ("reference_mask",record(shape=const([1,1,1,native_count+views*count]),values=concat(get(var("asset_context"),"/mask/values"),flat(map_(var("references"),"reference",get(var("reference"),"/mask")))))),
            ("schema",call("reference.schema",var("proposed_asset"),var("view_count"))),
            ("observation",get(native_invocation(namespace,entries["reference_observation"],record(context_tensor=var("reference_context"),context_mask=var("reference_mask"),value_schema=var("schema"))),"/result")),
            ("observation",get(call("choose",var("observation"),get(inputs,"/seed"),get(inputs,"/deterministic")),"/value")),
        ],call("reference.acquire",var("proposed_asset"),map_(range_(var("view_count")),"i",at(var("references"),var("i"))),var("observation"),get(inputs,"/referenceCameras",[]))))),
        ("cameras",branch(compare("eq",var("reference_acquisition"),const(None)),get(inputs,"/referenceCameras",[]),get(var("reference_acquisition"),"/cameras"))),
        ("fit_requested",compare("ne",get(inputs,"/surfaceFit",None),const(None))),
        ("fit_identity_scope",require(branch({"op":"and","items":[var("fit_requested"),
            {"op":"or","items":[edited,compare("ne",var("solid_reconstruction"),const(None))]}]},
            compare("eq",get(inputs,"/surfaceFit/assetDigest",None),{"op":"digest","value":var("proposed_asset")}),const(True)),const(True),"explicit-vertex-fit-must-bind-the-actual-reconstructed-surface-digest")),
        ("automatic_fit",compare("eq",get(var("reference_acquisition"),"/state",None),const("ready-for-independent-surface-fit"))),
        ("native_fit_request",merge(branch(var("fit_requested"),get(inputs,"/surfaceFit"),merge(const(acquisition["surface"]),
            record(observations=get(var("reference_acquisition"),"/observations",[])))),
            record(bundleAdjustment=branch(var("fit_requested"),const(None),const(bundle_policy))))),
        ("surface_edit_scope",branch(var("geometric_edit"),scope_operation(const(None)),const(None))),
        ("fit_request",branch(var("geometric_edit"),merge(var("native_fit_request"),record(protected=concat(get(var("native_fit_request"),"/protected",[]),
            get(var("surface_edit_scope"),"/protected")),seams=require({"op":"or","items":[
                compare("eq",length(get(var("native_fit_request"),"/seams",[])),const(0)),
                compare("eq",get(var("native_fit_request"),"/seams",[]),get(var("surface_edit_scope"),"/seams"))]},
                get(var("surface_edit_scope"),"/seams"),"local-correction-retains-actual-native-UV-seams"))),var("native_fit_request"))),
        ("surface_fit",branch({"op":"or","items":[var("fit_requested"),var("automatic_fit")]},
            {"op":"geometry.fit-surface","asset":var("proposed_asset"),"cameras":var("cameras"),
             "sources":map_(range_(var("view_count")),"i",get(at(var("references"),var("i")),"/reference")),"request":var("fit_request")},
            record(state=branch(var("non_position_edit"),const("exact-pinned-native-correction"),
                branch(compare("eq",var("view_count"),const(0)),branch(compare("eq",var("solid_reconstruction"),const(None)),const("original-construction"),const("depth-reconstructed")),get(var("reference_acquisition"),"/state")))))),
        ("cameras",branch(compare("eq",get(var("surface_fit"),"/effectiveCameras",None),const(None)),var("cameras"),
            get(var("surface_fit"),"/effectiveCameras"))),
        ("explicit_fit",require(branch({"op":"or","items":[var("fit_requested"),var("geometric_edit")]},compare("eq",get(var("surface_fit"),"/state"),const("fitted")),
            const(True)),const(True),"requested-independent-reprojection-fit-required-before-export")),
        ("native_edit",branch(edited,scope_operation(branch(var("non_position_edit"),const(None),get(var("surface_fit"),"/asset")),
            get(var("surface_fit"),"/pointSupport",[])),const(None))),
        ("fitted_asset",branch(edited,get(var("native_edit"),"/asset"),
            branch(compare("eq",get(var("surface_fit"),"/state"),const("fitted")),get(var("surface_fit"),"/asset"),var("proposed_asset")))),
        ("explicit_rig",get(inputs,"/rigAcquisition",None)),
        ("rig_scope",require(branch(compare("ne",var("explicit_rig"),const(None)),and_(
            compare("eq",edited,const(False)),compare("gt",length(get(var("fitted_asset"),"/joints")),const(0)),
            compare("eq",get(var("explicit_rig"),"/motionProbes",None),const(None)),
            compare("eq",length(filter_(get(var("explicit_rig"),"/poses"),"pose",
                compare("ne",get(var("pose"),"/partition"),const("heldout")))),const(0))),
            const(True)),const(True),"explicit-rig-needs-applicable-original-poses-not-an-injected-Motion-probe")),
        ("rig_requirements",branch(edited,
            branch(compare("in",get(scope,"/mode",None),const(["trim-halfspace","trim-convex-solid","subtract-contained-solid","boolean-rectilinear-solid","boolean-planar-solid"])),get(var("native_edit"),"/rigRequirements"),get(prior,"/rigRequirements")),
            branch(compare("eq",length(get(var("fitted_asset"),"/joints")),const(0)),const({"components":[],"jointAnchors":[],"poses":[]}),
            branch(compare("ne",get(inputs,"/rigAcquisition",None),const(None)),
                require(compare("eq",get(inputs,"/rigAcquisition/assetDigest"),{"op":"digest","value":var("fitted_asset")}),get(inputs,"/rigAcquisition"),"explicit-skin-support-must-bind-the-actual-fitted-surface"),bind([
                    ("rig_context",call("construction.context",record(nativeConstruction=var("fitted_asset"),sourcePins=var("handles"),sourceGeometry=var("imported_geometry")),get(var("encoded"),"/context"),get(var("encoded"),"/mask"))),
                    ("proposal",get(native_invocation(namespace,entries["rig_construction"],record(context_tensor=get(var("rig_context"),"/context"),context_mask=get(var("rig_context"),"/mask"),value_schema=call("skin.schema",var("fitted_asset")))),"/result")),
                ],get(call("choose",var("proposal"),get(inputs,"/seed"),get(inputs,"/deterministic")),"/value")))))),
        ("rig_acquisition",branch(edited,record(state=const("retained-native-rig"),asset=var("fitted_asset")),
            {"op":"geometry.fit-skin","asset":var("fitted_asset"),"requirements":var("rig_requirements"),"policy":const(rig_policy)})),
        ("rigged_asset",get(var("rig_acquisition"),"/asset")),
        ("surface_requirements",branch(edited,
            merge(branch(compare("in",get(scope,"/mode",None),const(["weld-boundaries","trim-halfspace","trim-convex-solid","subtract-contained-solid","boolean-rectilinear-solid","boolean-planar-solid"])),
                get(var("native_edit"),"/surfaceRequirements"),get(prior,"/surfaceRequirements")),
                record(radialInterfaces=get(prior,"/surfaceRequirements/radialInterfaces",[]))),
            call("skin.protect",call("surface.requirements",var("rigged_asset"),get(inputs,"/surfaceConstruction",None),var("fit_request")),var("rig_requirements")))),
        ("style_source",get(inputs,"/styleSource",None)),
        ("style_construction",branch(compare("eq",var("style_source"),const(None)),const(None),
            require(and_(compare("eq",edited,const(False)),compare("eq",var("solid_reconstruction"),const(None)),
                compare("eq",var("automatic_fit"),const(False)),compare("eq",var("fit_requested"),const(False))),
                call("geometry.style.construct",var("style_source"),var("rigged_asset"),var("surface_requirements"),get(inputs,"/seed")),
                "a style variant must not overwrite a verified metric reconstruction or canonical revision"))),
        ("rigged_asset",branch(compare("eq",var("style_construction"),const(None)),var("rigged_asset"),
            get(var("style_construction"),"/asset"))),
        ("surface_preparation",branch(edited,record(state=const("scoped-surface-with-retained-topology"),asset=var("rigged_asset")),
            {"op":"geometry.prepare-surface","asset":var("rigged_asset"),"requirements":var("surface_requirements"),"policy":const(preparation)})),
        ("asset",require(compare("in",get(var("surface_preparation"),"/state"),const(["prepared","scoped-surface-with-retained-topology"])),
            get(var("surface_preparation"),"/asset"),"actual-editable-topology-and-UV-construction-required")),
        ("open_depth_evidence",branch(edited,get(prior,"/openDepthEvidence",None),
            get(var("solid_reconstruction"),"/openDepthEvidence",None))),
        ("open_depth_required",branch(edited,{"op":"or","items":[
                compare("in",get(prior,"/solidReconstruction/method",None),const(["registered-open-depth-patches","per-component-closed-solid-or-open-depth-patch"])),
                compare("in",get(prior,"/surfaceCorrection/priorEvidence/depthReconstructionMethod",None),
                    const(["registered-open-depth-patches","per-component-closed-solid-or-open-depth-patch"]))]},
            compare("gt",length(filter_(get(var("solid_request"),"/components",[]),"surface",
                compare("eq",get(var("surface"),"/mode",None),const("open-depth-patch")))),const(0)))),
        ("required_open_depth_evidence",require(branch(var("open_depth_required"),
            compare("ne",var("open_depth_evidence"),const(None)),const(True)),const(True),
            "actual-open-depth-export-requires-the-exact-original-heldout-depth-witness")),
        ("prior_closed_original",branch(edited,branch(compare("ne",get(prior,"/surfaceCorrection",None),const(None)),
            get(prior,"/closedDepthEvidence",None),get(prior,"/solidReconstruction/closedDepthEvidence",None)),const(None))),
        ("closed_design_departure",branch(edited,get(scope,"/closedOriginalDesignDeparture",None),const(None))),
        ("closed_depth_evidence",branch(edited,
            call("surface.closed-original-replay",var("prior_closed_original"),var("closed_design_departure"),get(scope,"/regions")),
            get(var("solid_reconstruction"),"/closedDepthEvidence",None))),
        ("require_closed_depth_evidence",require(branch(and_(
            const(solid_policy.get("maximumClosedHeldoutFirstHitSigma") is not None),
            compare("gt",length(filter_(get(var("solid_request"),"/components",[]),"surface",
                compare("ne",get(var("surface"),"/mode",None),const("open-depth-patch")))),const(0))),
            compare("ne",var("closed_depth_evidence"),const(None)),const(True)),const(True),
            "actual-closed-depth-export-requires-the-exact-original-heldout-depth-witness")),
        ("depth_bearing_scope",get(var("depth_preset"),"/scope/measuredBearing",None)),
        ("measured_bearing",branch(compare("ne",var("depth_bearing_scope"),const(None)),require(and_(direct_active,
            compare("eq",var("open_depth_required"),const(False)),compare("ne",var("closed_depth_evidence"),const(None))),
            {"op":"geometry.recover-depth-bearing","asset":var("asset"),"surfaceRequirements":var("surface_requirements"),
                "rest":var("depth_sources"),"moved":call("solid.depth-sources",get(var("depth_bearing_scope"),"/alternatePose/originals")),
                "request":var("depth_bearing_scope"),"depthPolicy":const(solid_policy),"surfacePolicy":const(preparation),"rigPolicy":const(rig_policy)},
            "measured-bearing-accepts-only-closed-independent-original-rest-reconstruction"),const(None))),
        ("measured_hinges",branch(compare("ne",var("measured_bearing"),const(None)),var("measured_bearing"),
            branch(compare("gt",length(filter_(get(var("surface_requirements"),"/radialInterfaces",[]),"interface",
            compare("ne",get(var("interface"),"/bindHinge",None),const(None)))),const(0)),
            {"op":"geometry.bind-radial-hinges","asset":var("asset"),"rigRequirements":var("rig_requirements"),
                "surfaceRequirements":var("surface_requirements"),"surfacePolicy":const(preparation),"rigPolicy":const(rig_policy)},const(None)))),
        ("surface_requirements",branch(compare("ne",var("measured_bearing"),const(None)),get(var("measured_bearing"),"/surfaceRequirements"),var("surface_requirements"))),
        ("radial_interface_verification",branch(compare("ne",var("measured_hinges"),const(None)),
            get(var("measured_hinges"),"/radialInterfaceVerification"),
            branch(compare("eq",length(get(var("surface_requirements"),"/radialInterfaces",[])),const(0)),
                const(None),{"op":"geometry.verify-radial-interfaces","asset":var("asset"),
                    "requirements":var("surface_requirements"),"policy":const(preparation)}))),
        ("asset",branch(compare("eq",var("measured_hinges"),const(None)),var("asset"),get(var("measured_hinges"),"/asset"))),
        ("rig_requirements",branch(compare("eq",var("measured_hinges"),const(None)),var("rig_requirements"),
            get(var("measured_hinges"),"/rigRequirements"))),
        ("asset",branch(and_(direct_active,compare("gt",length(filter_(var("depth_sources"),"source",
            compare("ne",get(var("source"),"/value/registeredLinearRgb",None),const(None)))),const(0))),
            get({"op":"geometry.recover-depth-color","asset":var("asset"),"reconstruction":var("solid_reconstruction"),
                "sources":var("depth_sources"),"policy":const(solid_policy)},"/asset"),var("asset"))),
        *_texture_steps(namespace,plan,entries,functions,inputs,edited,direct_active),
        ("retains_inherited_rig_material",branch(edited,call("surface.inherited-character-rig-material-applies",
            prior,var("asset"),var("native_edit"),scope),const(False))),
        ("articulation_source",get(inputs,"/articulationMotion",None)),
        ("articulation",branch(compare("eq",var("articulation_source"),const(None)),const(None),
            require(compare("eq",var("retains_inherited_rig_material"),const(False)),
                call("skin.articulation",var("articulation_source"),var("asset")),
                "material-only-inherited-source-has-no-registered-E03-deformation-bank"))),
        ("verification_requirements",merge(var("rig_requirements"),
            record(motionProbes=get(var("articulation"),"/probes",[])))),
        ("rig_verification",branch(var("retains_inherited_rig_material"),
            call("surface.verify-unchanged-character-rig-material",prior,var("asset"),var("native_edit"),scope),
            {"op":"geometry.verify-skin","asset":var("asset"),"requirements":var("verification_requirements"),"policy":const(rig_policy)})),
        ("encoded_output",get(native_invocation(namespace,entries["export"],record(media=var("asset"))),"/result")),
        ("decoded_output",get(native_invocation(namespace,entries["export_decode"],record(bytes=get(var("encoded_output"),"/bytes"))),"/result")),
        ("output_binding",require(compare("eq",get(var("decoded_output"),"/sourceSha256"),get(var("encoded_output"),"/sha256")),const(True),"actual-conventional-byte-digest-required")),
        ("export_verification",{"op":"geometry.verify-export","asset":var("asset"),"decoded":var("decoded_output"),"requirements":var("surface_requirements"),"policy":const(preparation),"openDepthEvidence":var("open_depth_evidence"),
            "closedDepthEvidence":var("closed_depth_evidence"),
            "directionalAppearanceWitness":branch(and_(direct_active,
                or_(const(solid_policy.get("directionalGloss") is not None or solid_policy.get("originalUvTexture") is not None),
                    compare("gt",length(filter_(get(var("asset"),"/extras/asterionCapturedAppearance",[]),"observed",
                        compare("gt",length(get(var("observed"),"/environmentViews",[])),const(0)))),const(0))),
                compare("gt",length(filter_(var("depth_sources"),"source",compare("ne",
                    get(var("source"),"/value/registeredLinearRgb",None),const(None)))),const(0))),
                record(sources=var("depth_sources"),policy=const(solid_policy),receipts=map_(
                    get(var("solid_reconstruction"),"/components",[]),"region",
                    record(component=get(var("region"),"/component"),sources=get(var("region"),"/sources")))),const(None)),
            "renderedRefinement":branch(and_(compare("eq",get(inputs,"/protectedSurfaceRaster",None),const(None)),
                compare("eq",get(inputs,"/protectedSurfaceRasterReplay",None),const(None))),const(None),
                require(and_(edited,compare("eq",get(scope,"/mode",None),const("refine"))),
                    record(original=get(prior,"/asset"),request=get(inputs,"/protectedSurfaceRaster",None),
                        archive=get(inputs,"/protectedSurfaceRasterReplay",None)),
                    "sampled-lit-readback-requires-the-actual-pinned-interior-refinement-source")),
            "decodedCapPoseScope":branch(compare("in",get(scope,"/mode",None),const(["trim-halfspace","trim-convex-solid"])),
                record(policy=const(rig_policy),poses=get(prior,"/rigRequirements/poses",[])),const(None)),
            "trimPlane":branch(compare("eq",get(scope,"/mode",None),const("trim-halfspace")),
                branch(compare("eq",get(var("native_edit"),"/normalPreservationWitness",None),const(None)),get(scope,"/halfspace"),
                    merge(get(scope,"/halfspace"),record(normalWitness=get(var("native_edit"),"/normalPreservationWitness"),
                        originalSurface=at(filter_(get(prior,"/asset/components"),"part",
                            compare("eq",get(var("part"),"/id"),get(scope,"/halfspace/component"))),const(0))))),
                branch(compare("eq",get(scope,"/mode",None),const("trim-convex-solid")),get(scope,"/convex"),
                    branch(compare("eq",get(scope,"/mode",None),const("subtract-contained-solid")),
                        get(var("native_edit"),"/solidDifferenceWitness"),
                        branch(compare("in",get(scope,"/mode",None),const(["boolean-rectilinear-solid","boolean-planar-solid"])),
                            merge(get(var("native_edit"),"/solidBooleanWitness"),
                                branch(compare("ne",get(var("native_edit"),"/solidBooleanWitness/protectedTargetAuthority",None),const(None)),
                                    record(original=get(prior,"/asset"),originalRequirements=get(prior,"/surfaceRequirements")),
                                    record(original=get(prior,"/asset")))),const(None)))))}),
        ("actual_export",require(compare("eq",get(var("export_verification"),"/state"),const("verified-structure")),const(True),"actual-conventional-geometry-reimport-and-local-edit-required")),
        ("learned_appearance",map_(var("generated_surfaces"),"row",bind([
            ("binding",get(var("row"),"/construction")),
            ("decoded_sha",at(get(var("export_verification"),"/materialObservation/decodedNativeRgbaSha256ByMaterial"),
                get(var("binding"),"/index"))),
        ],require(compare("ne",var("decoded_sha"),const(None)),merge(var("binding"),
            record(reopenedRgbaSha256=var("decoded_sha"))),"actual-generated-material-texels-must-survive-reopening")))),
    ]
    # Prior observations remain tied to their originating immutable surface.
    # Editing a current topology must not silently relabel them as new,
    # independent verification of the new geometry.
    earlier=get(prior,"/surfaceCorrection/priorEvidence",None)
    prior_evidence=branch(compare("eq",earlier,const(None)),record(
        originatingSurface=get(scope,"/source"),
        referenceObservations=filter_(get(prior,"/referenceObservations",[]),"reference",compare("ne",var("reference"),const(None))),
        depthSourcePins=map_(get(prior,"/depthSources",[]),"depth",record(handle=get(var("depth"),"/handle",None),
            resourcePin=get(var("depth"),"/resourcePin",None),sha256=get(var("depth"),"/sha256",None))),
        depthReconstructionMethod=get(prior,"/solidReconstruction/method",None),
        stereoEvidence=get(prior,"/stereoEvidence",None),
        stereoHeldoutMeasurement=get(prior,"/independentlyMeasuredDepth",None),
        inheritedCharacter=get(prior,"/nativeCharacterSource",None),
        inheritedCharacterElements=get(prior,"/nativeCharacterSupplements",[]),
        hiddenCompletionStudyAuthority=map_(get(prior,"/solidReconstruction/hiddenCompletionStudies",[]),"study",record(
            component=get(var("study"),"/component"),selectionAuthority=get(var("study"),"/study/selectionAuthority"),
            selectedOffsetMetres=get(var("study"),"/study/selectedOffsetMetres",None),
            selectionCaptures=map_(get(var("study"),"/study/selectionCaptures",[]),"capture",record(
                sha256=get(var("capture"),"/sha256"),resourcePin=get(var("capture"),"/resourcePin")))))),
        earlier)
    construction=record(asset=var("asset"),tokens=get(var("selected"),"/tokens"),seed=get(inputs,"/seed"),
        learnedSurfaceTextures=var("learned_appearance"),
        surfaceProducer=const(plan["operation"]),surfaceCorrection=branch(edited,record(source=get(scope,"/source"),
            priorEvidence=prior_evidence,priorEvidenceUsedAsNewIndependentObservation=const(False),
            retainedOpenDepthEvidenceRecheckedForCurrentExport=compare("ne",var("open_depth_evidence"),const(None)),
            retainedClosedDepthEvidenceRecheckedForCurrentExport=compare("ne",var("closed_depth_evidence"),const(None)),
            closedOriginalDesignDeparture=var("closed_design_departure"),
            regions=get(scope,"/regions"),changedVertices=get(var("native_edit"),"/changedVertices"),
            materialChanges=get(var("native_edit"),"/materialChanges",[]),topologyChanges=get(var("native_edit"),"/topologyChanges",[]),
            insertedVertices=get(var("native_edit"),"/insertedVertices",0),
            retiredAnalyticSurfaceCount=get(var("native_edit"),"/retiredAnalyticSurfaceCount",0),
            maximumCumulativeSurfaceDisplacementMetres=get(var("native_edit"),"/maximumCumulativeSurfaceDisplacementMetres",None),
            maximumCumulativeNormalFieldDifference=get(var("native_edit"),"/maximumCumulativeNormalFieldDifference",None),
            maximumCumulativeUVFieldDifference=get(var("native_edit"),"/maximumCumulativeUVFieldDifference",None),untargetedState=get(var("native_edit"),"/untargetedState")),const(None)),
        referenceObservations=map_(var("references"),"reference",get(var("reference"),"/reference")),referenceCameras=var("cameras"),referenceAcquisition=var("reference_acquisition"),
        epistemic=branch(edited,const("scoped-revision-of-an-exact-pinned-surface"),
            branch(and_(compare("eq",var("view_count"),const(0)),compare("eq",var("solid_reconstruction"),const(None))),
                const("original-construction"),const("derived-reconstruction-with-unobserved-inference"))),
        surfaceFit=record(state=get(var("surface_fit"),"/state"),bundleAdjustment=get(var("surface_fit"),"/bundleAdjustment",None),
            fitRmsSigma=get(var("surface_fit"),"/fitRmsSigma",None),
            heldoutRmsSigma=get(var("surface_fit"),"/heldoutRmsSigma",None),fitViews=get(var("surface_fit"),"/fitViews",[]),
            heldoutViews=get(var("surface_fit"),"/heldoutViews",[]),termination=get(var("surface_fit"),"/termination",None),
            acceptedIterations=get(var("surface_fit"),"/acceptedIterations",0),pointSupport=get(var("surface_fit"),"/pointSupport",[]),
            request=get(inputs,"/surfaceFit",None)),
        styleConstruction=branch(compare("eq",var("style_construction"),const(None)),const(None),record(
            source=get(var("style_construction"),"/source"),changes=get(var("style_construction"),"/changes"),
            derivedVertexNormals=get(var("style_construction"),"/derivedVertexNormals"),canonicalWrite=const(False))),
        surfaceSourceAsset=var("rigged_asset"),surfacePreparation=var("surface_preparation"),surfaceRequirements=var("surface_requirements"),exportVerification=var("export_verification"),
        radialInterfaceVerification=var("radial_interface_verification"),
        measuredHingeBinding=get(var("measured_hinges"),"/hinges",None),
        rigAcquisition=var("rig_acquisition"),rigRequirements=var("rig_requirements"),postRetopologyRigVerification=var("rig_verification"),
        articulationCompatibility=branch(compare("eq",var("articulation"),const(None)),const(None),merge(var("articulation"),
            record(observations=get(var("rig_verification"),"/witness/motionProbeChecks")))),
        solidReconstruction=var("solid_reconstruction"),depthSources=var("depth_sources"),
        capturedAppearance=get(var("asset"),"/extras/asterionCapturedAppearance",None),
        automaticDepthSourcePlan=get(var("automatic_depth_plan"),"/sourcePlan",None),
        directOriginalDepthConstruction=direct_active,learnedProposalUsed=compare("eq",or_(edited,direct_active),const(False)),
        autonomousProposalReview=get(var("selected"),"/proposalReview",None),
        openDepthEvidence=var("open_depth_evidence"),closedDepthEvidence=var("closed_depth_evidence"),
        themeBinding=var("theme_binding"),importedGeometry=var("imported_geometry"),nativeConstruction=get(var("construction_context"),"/retained"),ownedOperations=const(entries),empiricalAcceptance=const("pending"))
    final=bind(preparation_values,native_result("E03",namespace,plan,payload=merge(var("asset"),record(nativeStateRetained=const(True),reconstructionStatus=get(var("surface_fit"),"/state"),
        independentGeometryVerification=const("pending"))),
        construction=construction,encoded=var("encoded_output"),format_="glb",medium="media:mesh",
        acquisition_state=branch(direct_active,const("original_depth_reconstructed_candidate"),const("trained_candidate"))))
    provisional=native_result("E03",namespace,plan,
        payload=record(nativeStateRetained=const(True),reconstructionStatus=const("provisional-hidden-completion"),
            hiddenCompletionStudies=get(var("solid_reconstruction"),"/hiddenCompletionStudies"),
            independentGeometryVerification=const("pending"),exportAvailable=const(False)),
        construction=record(solidReconstruction=var("solid_reconstruction"),depthSources=var("depth_sources"),
            seed=get(inputs,"/seed"),epistemic=const("unresolved-hidden-original"),empiricalAcceptance=const("pending")),
        acquisition_state=const("provisional-hidden-completion"))
    body=bind(values,branch(compare("eq",get(var("solid_reconstruction"),"/state",None),const("provisional-hidden-completion")),provisional,final))
    return {"schema":"asterion.program/1","numericPolicy":"strict-reference-v1","functions":functions,"body":body}
