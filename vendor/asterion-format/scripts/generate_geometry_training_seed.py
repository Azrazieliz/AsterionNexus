"""Build the genuine source-only E03 geometry curriculum; no trained weights."""
import gzip
import json
from pathlib import Path
from spatial_source_tiers import architecture, construction_limits, exact_tier, arguments
from asterion.owned.tokenization import ByteTokenizer
from asterion.owned.synthesis_native import geometry_corpus_template, geometry_corpus_architecture_program
from asterion.owned.preparation_native import source_program, native_record_program, preparation_contract, geometry_role_preparations
from asterion.owned.portable_acquisition import compile_architecture_acquisition
from asterion.owned.resolver_native import native_role
from asterion.owned.package import native_dispatch_relocation
from asterion.owned.closure_native import full_file_program


def contract(name, inputs, outputs):
    return {"id":name+"/1","version":1,"owner_revision":"self",
        "inputs":{p:native_role("asterion:input:"+p,"native:record") for p in inputs},
        "outputs":{p:native_role("asterion:output:"+p,"native:record") for p in outputs},
        "effects":[],"preconditions":[],"postconditions":[],"numeric_policy":"strict-reference-v1",
        "fidelity":{},"reference_checks":[],"applicability":"owned-independent-geometry-training"}


def geometry_resources(tier="legacy", **dimensions):
    # A reusable, paged acquisition topology, not a 3/8-vertex strip,
    # retained model, or a claim that one model size establishes quality.
    # Host live memory/work and the signed numerical engine still admit the
    # actual training and production computations.
    spec=architecture("E03",tier,**dimensions)
    solid={"maximumSources":4,"maximumDepthPixels":1<<20,"maximumSamples":1<<20,
        "maximumComponents":128,"maximumCells":1<<20,"maximumNodes":1<<21,"maximumTetrahedra":1<<22,
        "maximumNonzeros":1<<24,"maximumStencil":128,"maximumVertices":1<<20,"maximumFaces":1<<21,
        "maximumPairChecks":1<<24,"maximumSupportLeaves":1<<20,"maximumFreeCells":1<<20,
        "maximumDepth":16,"minimumDepth":4,"maximumBalancePasses":32,"maximumIterations":256,"maximumLevels":16,
        "smoothingSweeps":8,"coarseSweeps":16,"maximumLabelBytes":1024,"holdoutStride":5,"minimumFittingSamples":64,
        "minimumHeldoutSamples":16,"isovalue":0.5,"screeningWeight":0.01,"normalSupportScale":1.0,
        "resolutionSigmaScale":2.0,"normalFieldScale":1.0,"relativeResidualTolerance":1e-5,
        "absoluteResidualTolerance":1e-8,"maximumFitPotentialRms":0.05,"maximumHeldoutPotentialRms":0.05,
        "minimumConfidence":0.05,"minimumFacingCosine":0.05,"maximumRelativeDepthJump":0.25,
        "minimumPositiveDepth":1e-8,"minimumDoubleArea":1e-14,"cameraRankTolerance":1e-6,
        "barycentricTolerance":1e-6,"freeSpaceSigmaMargin":3.0,"maximumNormalizedSigma":0.1,
        "minimumIsovalueSeparation":1e-4,"minimumComponentVolume":1e-12,"requireExplicitDepthPartition":True}
    resources={"id":"geometry-corpus-mobile","context_capacity":128,"token_capacity":8192,
        "vertex_capacity":512,"joint_capacity":128,"construction":{"nodes":64,"label_tokens":128},
        "references":{"extent":[128,128],"maximum_views":4},"depth_conditioning":{"extent":[128,128]},
        "texture":{"height":256,"width":256,"steps":24,"maximum_steps":64},"solid_reconstruction":solid}
    return {"architecture_limits":({"maximum_nodes":20000,"maximum_parameters":12000,
                "maximum_tensor_elements":64<<20,"maximum_total_elements":512<<20} if tier=="legacy" else construction_limits()),
        "maximum_constructed_input_bytes":32<<20 if tier=="legacy" else 64<<20,"geometry_corpus_topology":{"architecture":spec.record(),
            "geometryProfile":resources,"originalPreparation":{"maximumNodes":65536,"maximumFaces":1<<20,
                "render":{"resourceBytes":512<<20,"decodedBytes":1<<30,"vertices":8_000_000,
                    "triangles":16_000_000,"texturePixels":67_108_864,"fragmentWork":1_000_000_000,"nodes":65536}}}}


def build(tier="legacy", *, reference_surface_v1=False, **dimensions):
    context=geometry_resources(tier,**dimensions)
    if reference_surface_v1:
        if tier=="legacy":raise ValueError("Reference-conditioned surface curriculum needs a new nonlegacy tier identity")
        context["geometry_reference_surface_training"]=True
    template=geometry_corpus_template(context,ByteTokenizer([]))
    tier_record=None
    if tier!="legacy":
        context["architecture_limits"],tier_record=exact_tier(template,tier)
        if reference_surface_v1:tier_record["id"]=tier+"-reference-v1"
    source=template["architecture"]["source"]
    if tier!="legacy":
        source["geometryCorpusPreparations"]["texture"]["chartPriority"]="active-uv-first/1"
    name="construct/architecture/E03/main/geometry-corpus"
    prep="acquire/prepare/observe/geometry/main/geometry-corpus"
    decoder="decode/original-geometry"
    construction="construct/file/E03/main"
    metadata="acquire/prepare/native-record"
    plan={"kind":"native-architecture-synthesis","derivative":"E03","operation":name,
        "architecture_limits":context["architecture_limits"],"geometry_corpus_template":template}
    enrollment=compile_architecture_acquisition([plan])
    original={"modality":"geometry","maximum_source_bytes":512<<20,"entries":{"decode":decoder},
        **{f"geometry_{key}":source["geometryCorpusPreparations"][key] for key in ("events","views","surface","texture")}}
    # The native emitter relocates this reference to the actual emitted
    # decoder semantic ID, not an external pathname or a caller graph.
    production=source["geometryProduction"];label=source["geometryProfile"]["id"]
    card={"title":"Geometry","actions":{"produce":{"operation":"produce/"+label,"mode":"creative"}},
        "actionLabels":{"produce":"Build a 3D model"},"inputSlots":[],"parameterControls":[],"nativeStateRetained":True,
        "inputDefaults":{"instruction":"","nativeConstruction":None,"referenceCameras":[],"nativeInputs":{},"surfaceTexture":"auto","deterministic":False},
        "resourceProfile":{key:production[key] for key in ("surface_limits","surface_preparation","construction","texture")}}
    construct=full_file_program("@owner",{"derivative":"E03","standalone_geometry_training":True,
        "geometry_production_card":card,"construction_asset_catalog":{},"mechanism_max_input_bytes":64<<20},{})
    programs=[
        {"operation":construction,"program":construct,"kernel":"native.program",
         "contract":contract(construction,["evidence","objective","seed","revision","deterministic","mediaAssets","acquiredAssets","acquiredGraphs","fittedKnowledge","reconstruction","retainedVocalKnowledge","inductionCheckpoints"],
             ["nativeCandidate","derivative","sourceRevision","state","canonicalWrite","acquisitionPerformed"])},
        {"operation":decoder,"program":{"schema":"asterion.codec/1","format":"glb","input":"bytes"},
            "kernel":"media.decode","contract":contract(decoder,["bytes"],["parts","nodes","skins","animations","images","document","nativeBytes","sourceSha256"])},
        {"operation":name,"program":geometry_corpus_architecture_program("@owner",plan),"kernel":"native.program",
            "contract":contract(name,["evidence","objective","seed","revision","deterministic"],
            ["architectureProposal","derivative","sourceRevision","state","canonicalWrite","acquisitionPerformed","requiredVerification"])},
        {"operation":prep,"program":source_program("@owner",original,{decoder:"@geometry-decoder"}),"kernel":"native.program",
            "contract":preparation_contract(prep)},
        {"operation":metadata,"program":native_record_program(),"kernel":"native.program","contract":preparation_contract(metadata)},
        {"operation":enrollment["operation"],"program":enrollment["program"],"kernel":"tensor.acquire","contract":enrollment["contract"]}]
    profile_contract=contract("asterion.e03.profile",[],["native"])
    profile_contract["outputs"]={"native":native_role("asterion:e03/native","E03:native")}
    dispatch=native_dispatch_relocation(max_input_bytes=512<<20,kernel="media.decode")
    return {"profile":"E03","architecture":name,"construction":construction,"preparation":prep,"metadata":metadata,"decoder":decoder,
        "geometryProfile":source["geometryProfile"],"geometryCorpusPreparations":source["geometryCorpusPreparations"],
        "geometryRolePreparations":geometry_role_preparations(prep,reference_surface=reference_surface_v1),
        "programs":programs,"profileContract":profile_contract,
        "decoderDispatch":[dispatch["prefix"].hex(),dispatch["suffix"].hex()],
        **({"sourceTier":tier_record} if tier_record is not None else {})}


def write_reference_parts(output, tier, data, compressed):
    from hashlib import sha256
    destination=Path(output)
    destination.mkdir(parents=True,exist_ok=True)
    name="geometry_training_seed_"+tier+"_reference_v1"
    size=1<<20
    lines=[]
    for i,start in enumerate(range(0,len(compressed),size)):
        part=compressed[start:start+size]
        filename=f"{name}.part{i:02d}"
        (destination/filename).write_bytes(part)
        lines.append(f'    Part {{ bytes: include_bytes!("{filename}"), length: {len(part)}, sha256: "{sha256(part).hexdigest()}" }},')
    for stale in destination.glob(name+".part*"):
        if stale.name not in {f"{name}.part{i:02d}" for i in range(len(lines))}:stale.unlink()
    manifest="// Generated by generate_geometry_training_seed.py --reference-surface-v1. Exact ordered gzip pieces.\n"
    manifest+="Bundle {\n  parts: &[\n"+"\n".join(lines)+"\n  ],\n"
    manifest+=f'  compressed_length: {len(compressed)}, compressed_sha256: "{sha256(compressed).hexdigest()}",\n'
    manifest+=f'  raw_length: {len(data)}, raw_sha256: "{sha256(data).hexdigest()}"\n}}\n'
    (destination/(name+".rs")).write_text(manifest,encoding="utf-8")
    print("Source-only E03 reference tier",tier,"raw",len(data),"compressed",len(compressed),"parts",len(lines))


if __name__=="__main__":
    args=arguments("E03")
    suffix="" if args.tier=="legacy" else "_"+args.tier
    native=Path(__file__).resolve().parents[1]/"native/src"
    data=json.dumps(build(args.tier,reference_surface_v1=args.reference_surface_v1,width=args.width,depth=args.depth,heads=args.heads,codec_widths=args.codec_widths),sort_keys=True,separators=(",",":"),ensure_ascii=False).encode()
    compressed=gzip.compress(data,compresslevel=9,mtime=0)
    if args.reference_surface_v1:
        write_reference_parts(Path(args.output) if args.output else native,args.tier,data,compressed)
    else:
        out=Path(args.output) if args.output else native/("geometry_training_seed"+suffix+".json.gz")
        out.write_bytes(compressed)
        print("Source-only E03 geometry curriculum",len(data),"bytes; compressed",out.stat().st_size)
