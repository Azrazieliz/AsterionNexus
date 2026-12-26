"""Reproducible source-only E05 curriculum, no acquired parameters."""
import gzip,json
from pathlib import Path
from asterion.owned.contracts import Architecture
from asterion.owned.bootstrap_sound import sound_template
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
        "fidelity":{},"reference_checks":[],"applicability":"owned-independent-sound-training"}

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
        ("scope",require(and_(compare("eq",get(o,"/schema"),const("asterion.e05-native-corpus-objective/1")),compare("eq",length(keys(get(o,"/corpora"))),const(len(roles))),
            *[compare("ne",get(get(o,"/corpora"),"/"+r,None),const(None)) for r in roles],compare("gt",length(get(inputs,"/evidence")),const(0))),const(True),"actual-complete-E05-corpus-objective")),
        ("source",source),("architecture",merge(const({k:v for k,v in a.items() if k!="source"}),record(source=var("source"))))],
        record(architectureProposal=record(architecture=var("architecture"),acquisition=schedule,
            rationale=const("Acquisition from authenticated original audio windows, sample-clock supervision, acoustic observations and retained metadata"),
            uncertainty=const(["Original waveform observations do not establish a musical score, instrument identity or artistic quality; independent listening required"]),
            nativeContracts=const(a["boundaries"])),derivative=const("E05"),sourceRevision=get(inputs,"/revision"),
            state=const("unaccepted-owned-architecture"),canonicalWrite=const(False),acquisitionPerformed=const(False),
            requiredVerification=const(["actual-optimize","reopen-closure","independent-sound-quality-evaluation"])))}

def build(studio=True,tier=None,forecast=False,macro=False,causal_production=False,arrangement_language=False,rhythmic_clock=False,macro_language=False):
    # Fresh sources use directly authored higher-capacity specialists. The
    # historical exact seed is reproducible only on explicit request; no
    # retained approved study is silently assigned a new graph.
    if studio:
        spec=Architecture("E05",width=384,depth=12,heads=8,codec_widths=(64,96,128,192,256),input_channels=2,latent_channels=32,context_width=128,vocabulary=264,window=64,memory_slots=64,sample_rate=48000)
        specialists={"structure":{"width":512,"depth":16,"heads":8},"long_form":{"width":768,"depth":20,"heads":12}}
        limits={"maximum_nodes":50000,"maximum_parameters":50000,"maximum_tensor_elements":64<<20,"maximum_total_elements":1024<<20}
    else:
        spec=Architecture("E05",width=64,depth=4,heads=4,codec_widths=(16,32,64,96,128),input_channels=2,latent_channels=8,context_width=64,vocabulary=264,window=32,memory_slots=32,sample_rate=48000)
        specialists=None
        limits={"maximum_nodes":20000,"maximum_parameters":12000,"maximum_tensor_elements":32<<20,"maximum_total_elements":256<<20}
    if tier is not None:
        if not studio or tier not in ('concert','symphonic','orchestral'):raise ValueError("Exact direct Sound tier")
        width,depth={"concert":(1024,24),"symphonic":(1536,32),"orchestral":(3072,32)}[tier]
        specialists={r:dict(width=width,depth=depth,heads=16) for r in ("structure","long_form")}
        if tier=="orchestral":
            specialists["long_form"]=dict(width=3072,depth=36,heads=24)
        limits={"maximum_nodes":50000,"maximum_parameters":50000,"maximum_tensor_elements":64<<20,
                "maximum_total_elements":{"concert":2048<<20,"symphonic":4096<<20,"orchestral":8192<<20}[tier]}
    profile={"id":"sound-corpus-stereo-48k","extent":[16384],"context_capacity":256,"token_capacity":384,
        "construction":{"nodes":32,"label_tokens":128},"long_form":{"formTokenCapacity":512,"prefixSamples":4096},"steps":24,"maximum_steps":64}
    template=sound_template(spec,profile,architecture_limits=limits,maximum_sample_bytes=32<<20,specialist_dimensions=specialists)
    rhythmic_clock=rhythmic_clock or macro_language
    arrangement_language=arrangement_language or rhythmic_clock
    causal_production=causal_production or arrangement_language
    macro=macro or causal_production
    forecast=forecast or macro
    edition="nexus.sound."+(tier or "studio")+(".v7" if macro_language else ".v6" if rhythmic_clock else ".v5" if arrangement_language else ".v4" if causal_production else ".v3" if macro else ".v2" if forecast else ".v1") if tier or forecast else None
    if edition is not None:template["architecture"]["source"]["soundCapacityEdition"]=edition
    if forecast:template["architecture"]["source"]["soundAcousticForecast"]="asterion.sound-acoustic-forecast/1"
    if macro:template["architecture"]["source"]["soundAcousticMacroForecast"]="asterion.sound-acoustic-macro-forecast/1"
    if causal_production:template["architecture"]["source"]["soundCausalProductionCurriculum"]="asterion.sound-causal-production-curriculum/1"
    if arrangement_language:template["architecture"]["source"]["soundArrangementLanguage"]="asterion.sound-observed-arrangement-language/1"
    if rhythmic_clock:template["architecture"]["source"]["soundRhythmicClock"]="asterion.sound-accent-clock-conditioning/1"
    if macro_language:template["architecture"]["source"]["soundObservedMacroLanguage"]="asterion.sound-acoustic-macro-language/1"
    template["architecture"]["source"].update(purpose="owned-sound-corpus-acquisition",ownedAssets={"tokenizer":{"merges":[]}})
    for stage in template["stages"]:
        for objective in stage["objectives"]:
            if stage["entry"]=="audio-codec":objective["validity"]="media_valid"
            if objective["output"]=="velocity":objective["validity"]="latent_valid"
            if objective["output"]=="retained_prefix":objective["validity"]="prefix_valid"
            if objective["output"]=="splice_delta":objective["validity"]="boundary_delta_valid"
    name="construct/architecture/E05/main/sound-corpus";prep="acquire/prepare/observe/audio/main/sound-corpus"
    decoder="decode/original-sound";construct="construct/file/E05/main";metadata="acquire/prepare/native-record"
    plan={"kind":"native-architecture-synthesis","derivative":"E05","operation":name,
          "architecture_limits":limits}
    enrollment=compile_architecture_acquisition([plan])
    original={"modality":"audio","maximum_source_bytes":(1<<53)-1,"entries":{"decode":decoder},"source_extent":[2,65536],
        "sound_corpus_windows":True,"audio_source_limits":{"maximumFrames":1<<36,"maximumChannels":32,"maximumPacketFrames":1<<20,
            "maximumMetadataBytes":64<<20,"maximumPacketBytes":64<<20}}
    card={"title":"Sound","actions":{"produce":{"operation":"produce/sound","mode":"creative"}},
        "actionLabels":{"produce":"Create sound"},"inputSlots":[],"parameterControls":[],"nativeStateRetained":True,
        "contextCapacity":profile["context_capacity"],"extent":profile["extent"]}
    sequence={"schema":"asterion.sound-sequence/1","frames":profile["extent"][0],"prefix":profile["long_form"]["prefixSamples"],"rate":spec.sample_rate,"channels":spec.input_channels,
        "latentChannels":spec.latent_channels,"latentFrames":template["architecture"]["programs"]["audio-flow"]["inputs"]["state"]["shape"][2],
        "context":profile["context_capacity"]+profile["construction"]["nodes"],"width":spec.context_width,"score":profile["token_capacity"],"form":profile["long_form"]["formTokenCapacity"]}
    construction=full_file_program("@owner",{"derivative":"E05","standalone_sound_training":True,"sound_production_card":card,"sound_sequence":sequence,"sound_architecture":template["architecture"]["source"]["ownedArchitecture"],
        "construction_asset_catalog":{},"mechanism_max_input_bytes":64<<20},{})
    programs=[
        {"operation":construct,"program":construction,"kernel":"native.program","contract":contract(construct,["evidence","objective","seed","revision","deterministic","mediaAssets","acquiredAssets","acquiredGraphs","fittedKnowledge","reconstruction","retainedVocalKnowledge","inductionCheckpoints"],["nativeCandidate","derivative","sourceRevision","state","canonicalWrite","acquisitionPerformed"])},
        {"operation":decoder,"program":{"schema":"asterion.codec/1","format":"audio","input":"bytes"},"kernel":"media.decode","contract":contract(decoder,["bytes","track"],["audio","sampleRate","native","sourceSha256"])},
        {"operation":name,"program":architecture_program(template,name),"kernel":"native.program","contract":contract(name,["evidence","objective","seed","revision","deterministic"],["architectureProposal","derivative","sourceRevision","state","canonicalWrite","acquisitionPerformed","requiredVerification"])},
        {"operation":prep,"program":source_program("@owner",original,{decoder:"@sound-decoder"}),"kernel":"native.program","contract":preparation_contract(prep)},
        {"operation":metadata,"program":native_record_program(),"kernel":"native.program","contract":preparation_contract(metadata)},
        {"operation":enrollment["operation"],"program":enrollment["program"],"kernel":"tensor.acquire","contract":enrollment["contract"]}]
    profile_contract=contract("asterion.e05.profile",[],["native"])
    profile_contract["outputs"]={"native":native_role("asterion:e05/native","E05:native")}
    dispatch=native_dispatch_relocation(max_input_bytes=512<<20,kernel="media.decode")
    return {**({"capacityEdition":edition,
        "capacityLedger":template["architecture"]["source"]["specialistCapacityLedger"]} if edition else {}),
        "profile":"E05","architecture":name,"construction":construct,"preparation":prep,"metadata":metadata,"decoder":decoder,
        "soundProfile":profile,"soundSourcePolicy":{"maximumOriginalBytes":original["maximum_source_bytes"],"scope":"actual-original-audio-packet-clock-and-samples"},"programs":programs,"profileContract":profile_contract,
        "decoderDispatch":[dispatch["prefix"].hex(),dispatch["suffix"].hex()]}
if __name__=="__main__":
    import argparse
    parser=argparse.ArgumentParser()
    parser.add_argument("--legacy",action="store_true",help="Reproduce the older small, already-issued source exactly.")
    parser.add_argument("--output",type=Path)
    parser.add_argument("--tier",choices=("concert","symphonic","orchestral"))
    parser.add_argument("--forecast",action="store_true")
    parser.add_argument("--macro",action="store_true")
    parser.add_argument("--causal-production",action="store_true")
    parser.add_argument("--arrangement-language",action="store_true")
    parser.add_argument("--rhythmic-clock",action="store_true")
    parser.add_argument("--macro-language",action="store_true")
    args=parser.parse_args()
    if (args.tier or args.forecast or args.macro or args.causal_production or args.arrangement_language or args.rhythmic_clock or args.macro_language) and (args.legacy or args.output is None):parser.error("Direct tiers require explicit output and cannot replace a historical seed")
    if args.legacy and args.output is None:parser.error("--legacy requires an explicit --output path; do not overwrite the studio seed")
    out=args.output or Path(__file__).resolve().parents[1]/"native/src/sound_training_seed.json.gz"
    if args.legacy:
        # Exact historical bytes matter more than rebuilding under newer
        # shared construction helpers, which may have changed since issue.
        archived=Path(__file__).resolve().parents[1]/"native/src/sound_training_seed_library_v1.json.gz"
        raw=archived.read_bytes();data=gzip.decompress(raw);out.write_bytes(raw)
    else:
        data=json.dumps(build(tier=args.tier,forecast=args.forecast,macro=args.macro,causal_production=args.causal_production,arrangement_language=args.arrangement_language,rhythmic_clock=args.rhythmic_clock,macro_language=args.macro_language),sort_keys=True,separators=(",",":"),ensure_ascii=False).encode()
        out.write_bytes(gzip.compress(data,compresslevel=9,mtime=0))
    print("Source-only E05 curriculum",len(data),"bytes; compressed",out.stat().st_size)
