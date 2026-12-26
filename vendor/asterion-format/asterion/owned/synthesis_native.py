"""E09-owned proposals of new typed architectures and acquisition objectives.

The returned programs contain actual executable tensor graphs and explicit
parameter construction, not a description of a future network. New parameter
storage remains honestly unacquired until separately granted optimization.
Static type checking, acquisition and independent admission retain distinct
receipts; generating a proposal never authorizes host effects.
"""
from __future__ import annotations

from .contracts import OwnedFault
from .closure_native import DERIVATIVES, tree_functions
from .graph_contract import OPERATORS
from .resolver_native import const, var, record, get, bind, call, compare, merge, require, map_, at, branch
from .production_native import length, native_invocation, value_functions
from .construction_native import and_
from .identification_native import all_, keys


def artwork_corpus_template(profile, tokenizer, derivative="E01", *, maximum_template_bytes=1<<20):
    """Select an actual owned E01 topology under the signed E09 envelope.
    This is architecture lowering only, not a pretrained model, test raster,
    learned parameter bank or claim of production competence.
    """
    from .bootstrap_image import image_template, radiometric_template
    from .contracts import Architecture
    from copy import deepcopy
    roles=("codec","image-flow","analytic-drawing","native-conditioning","edit-localization") if derivative=="E01" else ("codec","realistic-image-flow","native-conditioning","edit-localization")
    if derivative not in ("E01","E02"): raise OwnedFault("invalid_derivative","Native image corpus profile")
    limits=profile["architecture_limits"]
    explicit=profile.get("artwork_corpus_topology" if derivative=="E01" else "realistic_corpus_topology")
    if explicit is not None:
        if type(explicit) is not dict or set(explicit)!={"architecture","imageProfile"}:
            raise OwnedFault("invalid_artwork_topology","Expected explicit owned Artwork architecture and image resource profile")
        spec=Architecture.from_record(explicit["architecture"])
        candidates=[(spec,deepcopy(explicit["imageProfile"]))]
    else:
        candidates=[]
        # These are genuine large, fully lowered model topologies; use one
        # only if the existing *actual* E09 enrollment fits it. Do not
        # silently substitute the historical 8/16px component curriculum.
        for extent,width,depth,heads,codec in ((512,384,12,8,(64,128,256,384)),(384,256,8,8,(64,128,256))):
            spec=Architecture(derivative,width=width,depth=depth,heads=heads,codec_widths=codec,input_channels=4,
                latent_channels=16,context_width=128,vocabulary=tokenizer.vocabulary,window=64,memory_slots=32)
            base={"id":"artwork-corpus-"+str(extent),"extent":[extent,extent],
                "context_capacity":96,"token_capacity":256,"construction":{"nodes":32,"label_tokens":256},
                "steps":24,"maximum_steps":64,"artworkGradientCurriculum":[{"distance":2,"weight":.25},{"distance":8,"weight":.15}],
                "artworkTextureCurriculum":{"scale":2,"reconstructionWeight":1.0,"residualWeight":.5,
                    "gradients":[{"distance":2,"weight":.25},{"distance":8,"weight":.15}]}}
            candidates.append((spec,{**base,"artworkDetailPacking":{"schema":"asterion.artwork-packed-detail/1", "levels":[{"factor":4,"width":64,"depth":1},{"factor":2,"width":16,"depth":1}],
                    "reconstructionWeight":1.0,"residualWeight":.5,"structureWeight":.125}}))
            # A prior signed enrollment may fit this exact global raster
            # topology but not the independent local specialist. Keep its
            # full base resolution rather than shrinking just for packing.
            candidates.append((spec,base))
    for spec,image in candidates:
        try:
            if spec.profile!=derivative or spec.vocabulary!=tokenizer.vocabulary:
                raise OwnedFault("invalid_artwork_topology","Actual E01 byte tokenizer and architecture disagree")
            image={**image,"architectureLimits":deepcopy(limits),
                "corpusFlowProjection":{"schema":f"asterion.{derivative.lower()}-native-corpus-codec-flow/1","allowUnlabeled":False,
                    "corpora":{role:role for role in roles}}}
            template=(image_template if derivative=="E01" else radiometric_template)(spec,image,maximum_template_bytes=maximum_template_bytes)
            template["architecture"]["source"]["ownedAssets"]={"tokenizer":{"merges":[list(row) for row in tokenizer.merges]}}
            return template
        except (OwnedFault,ValueError,TypeError,OverflowError):
            if explicit is not None:
                raise
    return None


def artwork_corpus_architecture_program(namespace,plan):
    """Signed E09 deterministic graph lowering selected by a real objective.
    Bind actual evidence roots and corpus IDs; no source bytes or weights are
    generated, and the native optimizer's independent grants still apply.
    """
    template=plan["artwork_corpus_template"]
    architecture=template["architecture"]
    derivative=plan["derivative"]
    inputs={"op":"input","path":""}
    # The ordinary native acquisition request deliberately exposes only
    # its approved objective envelope. User-selected corpus policy belongs
    # to goals, not alongside host authority or arbitrary request fields.
    envelope=get(inputs,"/objective")
    objective=get(envelope,"/goals")
    roles=("codec","image-flow","analytic-drawing","native-conditioning","edit-localization") if derivative=="E01" else ("codec","realistic-image-flow","native-conditioning","edit-localization")
    binding=merge(record(schema=const(f"asterion.{derivative.lower()}-native-corpus-codec-flow/1"),allowUnlabeled=get(objective,"/allowUnlabeled"),
        corpora=get(objective,"/corpora")),branch(compare("eq",get(objective,"/stageWeights",None),const(None)),const({}),
            record(stageWeights=get(objective,"/stageWeights"))))
    binding=merge(binding,branch(compare("eq",get(objective,"/selfSupervision",None),const(None)),const({}),
        record(selfSupervision=get(objective,"/selfSupervision"))))
    image=merge(const(architecture["source"]["imageProfile"]),record(corpusFlowProjection=binding))
    # Keep actual source roots, not an enormous duplicate of its pixels.
    evidence=map_(get(inputs,"/evidence"),"actual",record(root=get(var("actual"),"/root"),sha256=get(var("actual"),"/sha256"),
        groups=get(var("actual"),"/groups"),rightsReceipt=get(var("actual"),"/rightsReceipt")))
    source=merge(const({k:v for k,v in architecture["source"].items() if k!="imageProfile"}),record(namespace=const(namespace),revision=get(inputs,"/revision"),
        operation=const(plan["operation"]),seed=get(inputs,"/seed"),evidence=evidence,objective=envelope,imageProfile=image))
    stages=map_(const(template["stages"]),"stage",merge(var("stage"),record(
        corpus=at(get(objective,"/corpora"),get(var("stage"),"/entry")),
        weight=branch(compare("eq",get(objective,"/stageWeights",None),const(None)),get(var("stage"),"/weight"),
            at(get(objective,"/stageWeights"),get(var("stage"),"/entry"))))))
    schedule=merge(record(steps=get(objective,"/steps"),seed=get(objective,"/numericalSeed"),checkpoint_every=get(objective,"/stepsPerCheckpoint",1),
        learning_rate=get(objective,"/learningRate"),weight_decay=get(objective,"/weightDecay"),
        gradient_clip=get(objective,"/gradientClip"),maximum_sample_bytes=get(objective,"/maximumSampleBytes"),
        device=get(objective,"/device"),stages=stages),branch(compare("eq",get(objective,"/acceleration",None),const(None)),const({}),
            record(acceleration=get(objective,"/acceleration"))))
    body=bind([("scope",require(and_(compare("eq",get(objective,"/schema"),const(f"asterion.{derivative.lower()}-native-corpus-objective/1")),
        compare("eq",length(keys(get(objective,"/corpora"))),const(len(roles))),
        *[compare("ne",get(get(objective,"/corpora"),"/"+role,None),const(None)) for role in roles],
        compare("gt",length(get(inputs,"/evidence")),const(0))),const(True),"actual-E01-corpus-architecture-objective")),
        ("source",source),("architecture",merge(const({k:v for k,v in architecture.items() if k!="source"}),record(source=var("source"))))],
        record(architectureProposal=record(architecture=var("architecture"),acquisition=schedule,
            rationale=const("Owned multiscale Artwork codec, conditioned flow, drawing and correction graphs with actual same-original supervision"),
            uncertainty=const(["No parameters acquired; no artistic or operational acceptance"]),
            nativeContracts=const(architecture["boundaries"])),derivative=const(derivative),sourceRevision=get(inputs,"/revision"),
            state=const("unaccepted-owned-architecture"),canonicalWrite=const(False),acquisitionPerformed=const(False),
            requiredVerification=const(["complete-native-type-algebra","authorized-evidence-acquisition","actual-parameter-learning",
                "portable-numerical-conformance","independent-product-admission"])))
    return {"schema":"asterion.program/1","numericPolicy":"strict-reference-v1","functions":{},"body":body}


GEOMETRY_ROLES=("geometry","reference-reconstruction","native-surface","solid-depth-construction",
                "reference-correspondence","native-conditioning","surface-codec","surface-flow")


def geometry_corpus_template(profile,tokenizer):
    """Lower the explicitly enrolled full E03 graph, not the legacy strip.
    Actual resource/optimizer grants, not an arbitrary demo tensor size, own
    the architecture. A proposal remains untrained and independently unaccepted.
    """
    from .bootstrap_geometry import geometry_template
    from .contracts import Architecture
    explicit=profile.get("geometry_corpus_topology")
    if explicit is None:
        return None
    if not isinstance(explicit,dict) or set(explicit)!={"architecture","geometryProfile","originalPreparation"}:
        raise OwnedFault("invalid_geometry_topology","Exact owned E03 architecture, geometry resources and original preparation are required")
    spec=Architecture.from_record(explicit["architecture"])
    if spec.profile!="E03" or spec.vocabulary!=tokenizer.vocabulary:
        raise OwnedFault("invalid_geometry_topology","Geometry topology and actual byte vocabulary disagree")
    template=geometry_template(spec,explicit["geometryProfile"],
        architecture_limits=profile["architecture_limits"],maximum_proposal_bytes=profile["maximum_constructed_input_bytes"],
        reference_surface=profile.get("geometry_reference_surface_training",False))
    source=template["architecture"]["source"]
    if profile.get("geometry_reference_surface_training",False):
        source["nativeReferenceSurfaceTraining"]="actual-image-conditioned-native-surface/1"
    source["purpose"]="owned-geometry-corpus-acquisition"
    source["ownedAssets"]={"tokenizer":{"merges":[list(row) for row in tokenizer.merges]}}
    from .preparation_native import geometry_event_policy,geometry_view_policy,geometry_surface_policy,geometry_texture_policy
    p=source["geometryProfile"]; original=explicit["originalPreparation"]
    if not isinstance(original,dict) or set(original)!={"maximumNodes","maximumFaces","render"}:
        raise OwnedFault("invalid_geometry_topology","Original geometry corpus requires exact renderer and source incidence budgets")
    events=geometry_event_policy({"maximumVertices":p["vertex_capacity"],"maximumFaces":original["maximumFaces"],
        "maximumNodes":original["maximumNodes"],"tokenCapacity":p["token_capacity"],"jointCapacity":p["joint_capacity"],"briefCapacity":p["context_capacity"]})
    views=geometry_view_policy({"events":events,"reference":{"height":p["references"]["extent"][0],"width":p["references"]["extent"][1],
        "views":p["references"]["maximum_views"],"channels":spec.input_channels},
        "depth":{"height":p["depth_conditioning"]["extent"][0],"width":p["depth_conditioning"]["extent"][1],
            "views":p["solid_reconstruction"]["maximumSources"]},"render":original["render"]})
    texture=geometry_texture_policy({"width":p["texture"]["width"],"height":p["texture"]["height"],
        "briefCapacity":p["context_capacity"],"maximumOriginalBytes":original["render"]["resourceBytes"],
        "maximumOriginalPixels":original["render"].get("texturePixels",33_554_432)})
    surface=geometry_surface_policy({"events":events,"construction":{
        **p["construction"],"maximum_depth":p["construction"]["nodes"]},"merges":[list(row) for row in tokenizer.merges]})
    views=geometry_view_policy({**views,"surface":surface,"solidPolicy":p["solid_reconstruction"]})
    source["geometryCorpusPreparations"]={"events":events,"views":views,"surface":surface,"texture":texture}
    from .geometry_independent_native import production_profile,direct_program
    production=production_profile(template["architecture"],original)
    # Bind only source-owned symbolic handles. Actual parameter/operation IDs
    # are resolved by the full acquired file materializer.
    labels=("context","construction-labels","native-construction","surface","glb","inspect-glb",
        "texture-material","texture-flow","texture-decode")
    production["program"]=direct_program({"nativeOwner":True},template["architecture"],production,
        {key:{"nativeRef":"geometry-acquired:geometry-production/"+key} for key in labels})
    source["geometryProduction"]=production
    return template


def geometry_corpus_architecture_program(namespace,plan):
    """Actual deterministic provider for all eight enrolled E03 roles.
    It cannot manufacture a signed original, calibrated view, data partition,
    fitted parameter, qualified artifact, or release approval."""
    template=plan["geometry_corpus_template"];architecture=template["architecture"];inputs={"op":"input","path":""}
    envelope=get(inputs,"/objective");objective=get(envelope,"/goals")
    evidence=map_(get(inputs,"/evidence"),"actual",record(root=get(var("actual"),"/root"),sha256=get(var("actual"),"/sha256"),
        groups=get(var("actual"),"/groups"),rightsReceipt=get(var("actual"),"/rightsReceipt")))
    source=merge(const(architecture["source"]),record(namespace=const(namespace),revision=get(inputs,"/revision"),
        operation=const(plan["operation"]),seed=get(inputs,"/seed"),evidence=evidence,objective=envelope))
    stages=map_(const(template["stages"]),"stage",merge(var("stage"),record(
        corpus=at(get(objective,"/corpora"),get(var("stage"),"/entry")))))
    schedule=record(steps=get(objective,"/steps"),seed=get(objective,"/numericalSeed"),checkpoint_every=get(objective,"/stepsPerCheckpoint",1),
        learning_rate=get(objective,"/learningRate"),weight_decay=get(objective,"/weightDecay"),gradient_clip=get(objective,"/gradientClip"),
        maximum_sample_bytes=get(objective,"/maximumSampleBytes"),device=get(objective,"/device"),stages=stages)
    body=bind([("scope",require(and_(compare("eq",get(objective,"/schema"),const("asterion.e03-native-corpus-objective/1")),
        compare("eq",length(keys(get(objective,"/corpora"))),const(len(GEOMETRY_ROLES))),
        *[compare("ne",get(get(objective,"/corpora"),"/"+role,None),const(None)) for role in GEOMETRY_ROLES],
        compare("gt",length(get(inputs,"/evidence")),const(0))),const(True),"actual-complete-E03-corpus-objective")),
        ("source",source),("architecture",merge(const({k:v for k,v in architecture.items() if k!="source"}),record(source=var("source"))))],
        record(architectureProposal=record(architecture=var("architecture"),acquisition=schedule,
            rationale=const("Full native geometry, surface, depth, reference, material, and conditioned construction curriculum"),
            uncertainty=const(["No parameters acquired; original supervision and independent output qualification remain required"]),
            nativeContracts=const(architecture["boundaries"])),derivative=const("E03"),sourceRevision=get(inputs,"/revision"),
            state=const("unaccepted-owned-architecture"),canonicalWrite=const(False),acquisitionPerformed=const(False),
            requiredVerification=const(["actual-optimize","reopen-closure","independent-geometry-and-output-evaluation"])))
    return {"schema":"asterion.program/1","numericPolicy":"strict-reference-v1","functions":{},"body":body}


def architecture_program(namespace, plan, operations):
    if plan.get("geometry_corpus_template") is not None:
        return geometry_corpus_architecture_program(namespace,plan)
    if plan.get("artwork_corpus_template") is not None:
        if plan["derivative"] not in ("E01","E02"):
            raise OwnedFault("invalid_derivative","Artwork corpus topology belongs to E01")
        return artwork_corpus_architecture_program(namespace,plan)
    derivative = plan["derivative"]
    if derivative not in DERIVATIVES:
        raise OwnedFault("invalid_derivative", "Owned architecture synthesis targets an actual established derivative")
    limits = plan["architecture_limits"]
    fields = {"maximum_nodes", "maximum_parameters", "maximum_tensor_elements", "maximum_total_elements"}
    if set(limits) != fields or any(type(value) is not int or value <= 0 for value in limits.values()):
        raise OwnedFault("invalid_synthesis_scope", "Owned graph synthesis requires its exact resource bounds")
    decoder = operations[plan["entries"]["architecture"]]
    inputs = {"op":"input", "path":""}
    graph, row = var("graph"), var("row")
    # Only the actual requested E01 architecture objective can select the
    # source-derived corpus contract. The sequence decoder cannot fabricate
    # learning rights, a source image, or a claim that a codec was acquired.
    source=record(namespace=const(namespace), revision=get(inputs, "/revision"), operation=const(plan["operation"]),
        seed=get(inputs, "/seed"), evidence=get(inputs, "/evidence"), objective=get(inputs, "/objective"))
    if derivative=="E01":
        from .resolver_native import branch
        image_profile=get(inputs,"/objective/artworkCorpusFlow",None)
        source=branch(compare("eq",image_profile,const(None)),source,merge(source,record(imageProfile=image_profile)))
    body = bind([
        ("decoded", get(native_invocation(namespace, decoder, record(captured_context=record(task=inputs,
            nativeOperators=const(sorted(OPERATORS)), architectureLimits=const(limits),
            representation=const("actual-native-graph-with-owned-parameter-initialization-and-evidence-bound-objectives")))), "/result")),
        ("selected", call("choose", var("decoded"), get(inputs, "/seed"), get(inputs, "/deterministic", True))),
        ("proposal", call("tree.decode", get(var("selected"), "/value"))),
        ("architecture", get(var("proposal"), "/architecture")),
        ("identity", require(and_(compare("eq", get(var("architecture"), "/profile"), const(derivative)),
            compare("eq", get(var("architecture"), "/version"), const(1)), compare("eq", get(var("architecture"), "/kind"), const("native-graph")),
            compare("eq", get(var("architecture"), "/limits"), const(limits)),
            compare("gt", length(keys(get(var("architecture"), "/programs"))), const(0)),
            compare("gt", length(keys(get(var("architecture"), "/parameters"))), const(0)),
            compare("le", length(keys(get(var("architecture"), "/parameters"))), const(limits["maximum_parameters"]))), const(True), "owned-proposed-architecture-scope")),
        ("operators", require(all_(map_({"op":"entries", "value":get(var("architecture"), "/programs")}, "pair", at(var("pair"), const(1))), "graph", and_(
            compare("eq", get(graph, "/version"), const(1)), compare("eq", get(graph, "/origin"), const("asterion-developed")),
            compare("le", length(get(graph, "/nodes")), const(limits["maximum_nodes"])),
            all_(get(graph, "/nodes"), "row", compare("in", get(row, "/op"), const(sorted(OPERATORS)))))), const(True), "actual-native-operator-algebra")),
        ("source", source),
        ("architecture", merge(var("architecture"), record(source=var("source")))),
    ], record(architectureProposal=record(architecture=var("architecture"), acquisition=get(var("proposal"), "/acquisition"),
        rationale=get(var("proposal"), "/rationale"), uncertainty=get(var("proposal"), "/uncertainty"),
        nativeContracts=get(var("proposal"), "/nativeContracts")), derivative=const(derivative), sourceRevision=get(inputs, "/revision"),
        state=const("unaccepted-owned-architecture"), canonicalWrite=const(False), acquisitionPerformed=const(False),
        requiredVerification=const(["complete-native-type-algebra", "authorized-evidence-acquisition", "actual-parameter-learning", "portable-numerical-conformance", "independent-product-admission"])))
    return {"schema":"asterion.program/1", "numericPolicy":"strict-reference-v1",
        "functions":{**value_functions(), **tree_functions()}, "body":body}
