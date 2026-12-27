"""Direct source-only high-capacity E06. No weights, media or training."""
import json
from pathlib import Path
from asterion.owned.contracts import Architecture
from asterion.owned.bootstrap_voice import voice_template

def build(tier=None,deployable_suffix=False,expressive_pitch=False,relative_pitch=False,spectral_envelope=False,causal_tail=False,singing_planner=False,score_conditioning=False,lexical_continuity=False,delivery_control=False,mixed_codec=False):
    # Physical waveform and independently owned lexical/performance networks
    # grow along distinct axes while sharing a stable acquired context clock.
    spec=Architecture("E06",width=384,depth=12,heads=8,codec_widths=(32,64,96,128,192),
        input_channels=1,latent_channels=16,context_width=128,vocabulary=264,window=128,memory_slots=64,sample_rate=48000,region_classes=256)
    limits={"maximum_nodes":50000,"maximum_parameters":50000,"maximum_tensor_elements":64<<20,"maximum_total_elements":2048<<20}
    profile={"id":"nexus.voice.library48k.v2","extent":[48000],"phone_capacity":32,"token_capacity":1024,
        "context_capacity":2048,"maximum_source_bytes":96044,"steps":24,"maximum_steps":1048576,"graph_limits":limits}
    roots={
        "frontend":{"width":384,"depth":10,"heads":8},
        "voice_score":{"width":512,"depth":12,"heads":8},
        "singing_alignment":{"width":384,"depth":10,"heads":8},
        "identity_structure":{"width":384,"depth":10,"heads":8},
        "transcription":{"width":512,"depth":16,"heads":8},
        "linguistic":{"width":768,"depth":20,"heads":12},
    }
    edition="nexus.voice.studio48k.v3"
    if tier is not None:
        if tier not in ("concert","symphonic","orchestral"):raise ValueError("Exact direct Voice tier")
        width,depth={"concert":(768,20),"symphonic":(1024,24),"orchestral":(2048,24)}[tier]
        roots={r:dict(width=width,depth=depth,heads=8) for r in roots}
        if tier=="orchestral":
            roots["voice_score"]=dict(width=2048,depth=28,heads=16)
            roots["singing_alignment"]=dict(width=1536,depth=24,heads=12)
            roots["linguistic"]=dict(width=2048,depth=32,heads=16)
            roots["transcription"]=dict(width=2048,depth=28,heads=16)
        limits={**limits,"maximum_total_elements":{"concert":2048<<20,"symphonic":4096<<20,"orchestral":8192<<20}[tier]}
        profile={**profile,"graph_limits":limits}
        edition="nexus.voice."+tier+"48k.v1"
    lexical_continuity=lexical_continuity or delivery_control
    score_conditioning=score_conditioning or lexical_continuity
    singing_planner=singing_planner or score_conditioning
    causal_tail=causal_tail or singing_planner
    spectral_envelope=spectral_envelope or causal_tail
    relative_pitch=relative_pitch or spectral_envelope
    expressive_pitch=expressive_pitch or relative_pitch
    deployable_suffix=deployable_suffix or expressive_pitch
    if deployable_suffix:edition="nexus.voice.studio48k.v4" if tier is None else "nexus.voice."+tier+"48k.v2"
    if expressive_pitch:edition="nexus.voice.studio48k.v5" if tier is None else "nexus.voice."+tier+"48k.v3"
    if relative_pitch:edition="nexus.voice.studio48k.v6" if tier is None else "nexus.voice."+tier+"48k.v4"
    if spectral_envelope:edition="nexus.voice.studio48k.v7" if tier is None else "nexus.voice."+tier+"48k.v5"
    if causal_tail:edition="nexus.voice.studio48k.v8" if tier is None else "nexus.voice."+tier+"48k.v6"
    if singing_planner:edition="nexus.voice.studio48k.v9" if tier is None else "nexus.voice."+tier+"48k.v7"
    if score_conditioning:edition="nexus.voice.studio48k.v10" if tier is None else "nexus.voice."+tier+"48k.v8"
    if tier=="orchestral":
        if not score_conditioning:raise ValueError("Orchestral Voice uses the complete signed scored curriculum")
        edition="nexus.voice.orchestral48k.v1"
    if lexical_continuity:edition="nexus.voice.studio48k.v11" if tier is None else "nexus.voice."+tier+"48k."+("v2" if tier=="orchestral" else "v9")
    template=voice_template(spec,profile,limits=limits,specialist_dimensions=roots,capacity_edition=edition)
    if deployable_suffix:
        template["architecture"]["source"]["voiceDeployableContinuation"]="asterion.voice-observed-suffix-continuation/1"
        stage=next(s for s in template["stages"] if s["entry"]=="waveform-flow")
        objective=next(o for o in stage["objectives"] if o["output"]=="velocity")
        objective["validity"]="latent_valid"
    if expressive_pitch:template["architecture"]["source"]["voicePitchContour"]="asterion.voice-observed-pitch-contour/1"
    if relative_pitch:template["architecture"]["source"]["voicePitchContour"]="asterion.voice-observed-relative-pitch-contour/1"
    if spectral_envelope:template["architecture"]["source"]["voiceSpectralEnvelope"]="asterion.voice-observed-spectral-envelope/1"
    if causal_tail:template["architecture"]["source"]["voiceCausalTail"]="asterion.voice-acoustic-short-tail/1"
    if singing_planner:template["architecture"]["source"]["voiceSingingPlanner"]="asterion.voice-acquired-original-singing-plan/1"
    if score_conditioning:template["architecture"]["source"]["voiceScoreConditioning"]="asterion.voice-source-score-conditioned-performance/1"
    if lexical_continuity:template["architecture"]["source"]["voiceLexicalContinuation"]="asterion.voice-acquired-lexical-continuation/1"
    if delivery_control:template["architecture"]["source"]["voiceDeliveryControl"]="asterion.voice-learned-delivery-control/1"
    if mixed_codec:
        if not delivery_control:raise ValueError("Mixed codec uses the exact lexical delivery base")
        template["architecture"]["source"]["voiceMixedCodec"]="asterion.voice-observed-speech-and-song-codec/1"
        stage=next(s for s in template["stages"] if s["entry"]=="waveform-codec")
        next(o for o in stage["objectives"] if o["output"]=="reconstruction")["validity"]="media_valid"
    return template

if __name__=="__main__":
    import argparse
    parser=argparse.ArgumentParser()
    parser.add_argument("--tier",choices=("concert","symphonic","orchestral"))
    parser.add_argument("--deployable-suffix",action="store_true")
    parser.add_argument("--expressive-pitch",action="store_true")
    parser.add_argument("--relative-pitch",action="store_true")
    parser.add_argument("--spectral-envelope",action="store_true")
    parser.add_argument("--causal-tail",action="store_true")
    parser.add_argument("--singing-planner",action="store_true")
    parser.add_argument("--score-conditioning",action="store_true")
    parser.add_argument("--lexical-continuity",action="store_true")
    parser.add_argument("--delivery-control",action="store_true")
    parser.add_argument("--mixed-codec",action="store_true")
    args=parser.parse_args()
    file="voice-graphs-studio48k-v3.json" if args.tier is None else "voice-graphs-"+args.tier+"48k-v1.json"
    if args.deployable_suffix:file="voice-graphs-studio48k-v4.json.gz" if args.tier is None else "voice-graphs-"+args.tier+"48k-v2.json.gz"
    if args.expressive_pitch:file="voice-graphs-studio48k-v5.json.gz" if args.tier is None else "voice-graphs-"+args.tier+"48k-v3.json.gz"
    if args.relative_pitch:file="voice-graphs-studio48k-v6.json.gz" if args.tier is None else "voice-graphs-"+args.tier+"48k-v4.json.gz"
    if args.spectral_envelope:file="voice-graphs-studio48k-v7.json.gz" if args.tier is None else "voice-graphs-"+args.tier+"48k-v5.json.gz"
    if args.causal_tail:file="voice-graphs-studio48k-v8.json.gz" if args.tier is None else "voice-graphs-"+args.tier+"48k-v6.json.gz"
    if args.singing_planner:file="voice-graphs-studio48k-v9.json.gz" if args.tier is None else "voice-graphs-"+args.tier+"48k-v7.json.gz"
    if args.score_conditioning:file="voice-graphs-studio48k-v10.json.gz" if args.tier is None else "voice-graphs-"+args.tier+"48k-v8.json.gz"
    if args.tier=="orchestral":file="voice-graphs-orchestral48k-v1.json.gz"
    if args.lexical_continuity:file="voice-graphs-studio48k-v11.json.gz" if args.tier is None else "voice-graphs-"+args.tier+"48k-"+("v2" if args.tier=="orchestral" else "v9")+".json.gz"
    if args.delivery_control:file="voice-graphs-studio48k-v11-delivery.json.gz" if args.tier is None else "voice-graphs-"+args.tier+"48k-"+("v2" if args.tier=="orchestral" else "v9")+"-delivery.json.gz"
    if args.mixed_codec:file=file.replace("-delivery.json.gz","-mixed-codec.json.gz")
    out=Path(__file__).resolve().parents[3]/"app/src/main/assets/asterion"/file
    data=json.dumps(build(args.tier,args.deployable_suffix,args.expressive_pitch,args.relative_pitch,args.spectral_envelope,args.causal_tail,args.singing_planner,args.score_conditioning,args.lexical_continuity,args.delivery_control,args.mixed_codec),sort_keys=True,separators=(",",":"),ensure_ascii=False).encode()
    if args.deployable_suffix or args.expressive_pitch or args.relative_pitch or args.spectral_envelope or args.causal_tail or args.singing_planner or args.score_conditioning or args.lexical_continuity or args.delivery_control:
        import gzip
        out.write_bytes(gzip.compress(data,compresslevel=9,mtime=0))
    else:out.write_bytes(data)
    import hashlib
    print("Source-only E06 studio:",len(data),"bytes",hashlib.sha256(data).hexdigest())
