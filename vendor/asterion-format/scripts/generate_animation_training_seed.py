"""Reproducible source-only E04 curriculum, no acquired parameters."""
import gzip,json
from pathlib import Path
from spatial_source_tiers import architecture, construction_limits, exact_tier, arguments
from asterion.owned.bootstrap_animation import animation_template
from asterion.owned.preparation_native import source_program,preparation_contract,native_record_program
from asterion.owned.portable_acquisition import compile_architecture_acquisition
from asterion.owned.resolver_native import native_role,const,var,record,get,at,bind,compare,require,map_,merge
from asterion.owned.production_native import length
from asterion.owned.construction_native import and_
from asterion.owned.identification_native import keys
from asterion.owned.package import native_dispatch_relocation
from asterion.owned.closure_native import full_file_program

def contract(name,inputs,outputs):
    return {"id":name+"/1","version":1,"owner_revision":"self",
        "inputs":{p:native_role("asterion:input:"+p,"native:record") for p in inputs},
        "outputs":{p:native_role("asterion:output:"+p,"native:record") for p in outputs},
        "effects":[],"preconditions":[],"postconditions":[],"numeric_policy":"strict-reference-v1",
        "fidelity":{},"reference_checks":[],"applicability":"owned-independent-animation-training"}

def architecture_program(template,name):
    a=template["architecture"];inputs={"op":"input","path":""}
    envelope=get(inputs,"/objective");o=get(envelope,"/goals")
    evidence=map_(get(inputs,"/evidence"),"actual",record(root=get(var("actual"),"/root"),sha256=get(var("actual"),"/sha256"),groups=get(var("actual"),"/groups"),rightsReceipt=get(var("actual"),"/rightsReceipt")))
    source=merge(const(a["source"]),record(namespace=const("@owner"),revision=get(inputs,"/revision"),operation=const(name),seed=get(inputs,"/seed"),evidence=evidence,objective=envelope))
    stages=map_(const(template["stages"]),"stage",merge(var("stage"),record(corpus=at(get(o,"/corpora"),get(var("stage"),"/entry")))))
    schedule=record(steps=get(o,"/steps"),seed=get(o,"/numericalSeed"),checkpoint_every=get(o,"/stepsPerCheckpoint",1),
        learning_rate=get(o,"/learningRate"),weight_decay=get(o,"/weightDecay"),gradient_clip=get(o,"/gradientClip"),
        maximum_sample_bytes=get(o,"/maximumSampleBytes"),device=get(o,"/device"),stages=stages)
    roles=[r["entry"] for r in template["stages"]]
    return {"schema":"asterion.program/1","numericPolicy":"strict-reference-v1","functions":{},"body":bind([
        ("scope",require(and_(compare("eq",get(o,"/schema"),const("asterion.e04-native-corpus-objective/1")),compare("eq",length(keys(get(o,"/corpora"))),const(len(roles))),
            *[compare("ne",get(get(o,"/corpora"),"/"+r,None),const(None)) for r in roles],compare("gt",length(get(inputs,"/evidence")),const(0))),const(True),"actual-complete-E04-corpus-objective")),
        ("source",source),("architecture",merge(const({k:v for k,v in a.items() if k!="source"}),record(source=var("source"))))],
        record(architectureProposal=record(architecture=var("architecture"),acquisition=schedule,
            rationale=const("Acquisition from original temporal presentation windows, frame deltas, source conditioning and observed motion evidence"),
            uncertainty=const(["Original raster changes do not establish semantic scenes or physical 3D motion; independent quality review required"]),
            nativeContracts=const(a["boundaries"])),derivative=const("E04"),sourceRevision=get(inputs,"/revision"),
            state=const("unaccepted-owned-architecture"),canonicalWrite=const(False),acquisitionPerformed=const(False),
            requiredVerification=const(["actual-optimize","reopen-closure","independent-animation-quality-evaluation"])))}

def build(tier="legacy", **dimensions):
    spec=architecture("E04",tier,**dimensions)
    profile={"id":"animation-corpus-motion-prefix-mobile","extent":[8,128,128],"temporal_downsample_levels":1,"motion_prefix_frames":2,"context_capacity":256,"token_capacity":512,
        "construction":{"nodes":32,"label_tokens":128},"steps":24,"maximum_steps":64}
    limits={"maximum_nodes":20000,"maximum_parameters":12000,"maximum_tensor_elements":32<<20,"maximum_total_elements":256<<20} if tier=="legacy" else construction_limits()
    template=animation_template(spec,profile,architecture_limits=limits,maximum_proposal_bytes=8<<20 if tier=="legacy" else 64<<20)
    tier_record=None
    if tier!="legacy":
        limits,tier_record=exact_tier(template,tier)
    template["architecture"]["source"].update(purpose="owned-animation-corpus-acquisition",ownedAssets={"tokenizer":{"merges":[]}})
    for stage in template["stages"]:
        for objective in stage["objectives"]:
            if stage["entry"]=="temporal-codec":objective["validity"]=objective["target"]+"_valid"
            if stage["entry"] in ("temporal-flow","native-conditioning"):objective["validity"]="latent_valid"
    name="construct/architecture/E04/main/animation-corpus";prep="acquire/prepare/observe/video/main/animation-corpus"
    decoder="decode/original-animation";construct="construct/file/E04/main";metadata="acquire/prepare/native-record"
    plan={"kind":"native-architecture-synthesis","derivative":"E04","operation":name,
          "architecture_limits":limits}
    enrollment=compile_architecture_acquisition([plan])
    original={"modality":"video","maximum_source_bytes":(1<<53)-1,"entries":{"decode":decoder},"source_extent":[4,*profile["extent"]],
        "animation_corpus_windows":True,"video_source_limits":{"maximumFrames":200000,"maximumPixels":1<<40,"maximumFramePixels":1<<26,
            "maximumMetadataBytes":64<<20,"maximumEncodedFrameBytes":64<<20}}
    card={"title":"Animation","actions":{"produce":{"operation":"produce/animation","mode":"creative"}},
        "actionLabels":{"produce":"Create animation"},"inputSlots":[],"parameterControls":[],"nativeStateRetained":True,
        "contextCapacity":profile["context_capacity"],"extent":profile["extent"]}
    construction=full_file_program("@owner",{"derivative":"E04","standalone_animation_training":True,"animation_production_card":card,
        "construction_asset_catalog":{},"mechanism_max_input_bytes":64<<20},{})
    programs=[
        {"operation":construct,"program":construction,"kernel":"native.program","contract":contract(construct,["evidence","objective","seed","revision","deterministic","mediaAssets","acquiredAssets","acquiredGraphs","fittedKnowledge","reconstruction","retainedVocalKnowledge","inductionCheckpoints"],["nativeCandidate","derivative","sourceRevision","state","canonicalWrite","acquisitionPerformed"])},
        {"operation":decoder,"program":{"schema":"asterion.codec/1","format":"video","input":"bytes"},"kernel":"media.decode","contract":contract(decoder,["bytes","track","schedule"],["frames","positions","durations","native","sourceSha256"])},
        {"operation":name,"program":architecture_program(template,name),"kernel":"native.program","contract":contract(name,["evidence","objective","seed","revision","deterministic"],["architectureProposal","derivative","sourceRevision","state","canonicalWrite","acquisitionPerformed","requiredVerification"])},
        {"operation":prep,"program":source_program("@owner",original,{decoder:"@animation-decoder"}),"kernel":"native.program","contract":preparation_contract(prep)},
        {"operation":metadata,"program":native_record_program(),"kernel":"native.program","contract":preparation_contract(metadata)},
        {"operation":enrollment["operation"],"program":enrollment["program"],"kernel":"tensor.acquire","contract":enrollment["contract"]}]
    profile_contract=contract("asterion.e04.profile",[],["native"])
    profile_contract["outputs"]={"native":native_role("asterion:e04/native","E04:native")}
    dispatch=native_dispatch_relocation(max_input_bytes=512<<20,kernel="media.decode")
    return {"profile":"E04","architecture":name,"construction":construct,"preparation":prep,"metadata":metadata,"decoder":decoder,
        "animationProfile":profile,"animationSourcePolicy":{"maximumOriginalBytes":original["maximum_source_bytes"],"scope":"actual-original-presentation-clock-and-raster"},"programs":programs,"profileContract":profile_contract,
        "decoderDispatch":[dispatch["prefix"].hex(),dispatch["suffix"].hex()],
        **({"sourceTier":tier_record} if tier_record is not None else {})}
if __name__=="__main__":
    args=arguments("E04")
    suffix="" if args.tier=="legacy" else "_"+args.tier
    out=Path(args.output) if args.output else Path(__file__).resolve().parents[1]/("native/src/animation_training_seed"+suffix+".json.gz")
    data=json.dumps(build(args.tier,width=args.width,depth=args.depth,heads=args.heads,codec_widths=args.codec_widths),sort_keys=True,separators=(",",":"),ensure_ascii=False).encode()
    out.write_bytes(gzip.compress(data,compresslevel=9,mtime=0))
    print("Source-only E04 curriculum",len(data),"bytes; compressed",out.stat().st_size)
