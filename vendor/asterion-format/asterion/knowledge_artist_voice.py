"""Artist-owned, independently playable and executable vocal knowledge.

Musical grammar, voice identity and mixing are different authorities. This
uses the shared measured acoustic fitter; it never creates another character
file or introduces a speaker inferred from musical timbre alone.
"""
from copy import deepcopy
from .knowledge_voice import vocal_plan, attributed_sample, vocal_availability, compile_vocal_status
from .knowledge_vocal_construction import acquire_character_voice


def materialize_artist_voice(provider, assembly, artist, descriptors, item, evidence, context, budget):
    from .knowledge_providers import fail, character_voice_contract, compile_character_voice, ordinary_contract
    roots=set(item.evidence_roots)
    if assembly.retained is not None:
        roots.update(assembly.retained.manifest["evidenceRoots"])
    voice=acquire_character_voice(provider,assembly,artist.get("voice",{}),descriptors,item,evidence,
        context,budget,domain="artist")
    voice=vocal_plan(voice,item.identity,roots,domain="artist")
    if assembly.has_operation("artist.voice") or assembly.has_operation("artist.voice.status"):
        fail("unbound_vocal_identity","Public Artist voice is bound only to the actual retained identity mechanism")
    samples=[]; mechanisms=[]
    for name in voice["samples"]:
        descriptor=provider._represent("voice/"+name,descriptors,item,artist,context,budget,retained=assembly.retained)
        sample=assembly.asset("artist/voice/"+name,descriptor,role="artist.voice.samples")
        attributed_sample(assembly.records["objects"][sample]["payload"],item.identity,
            roots if "retainedObject" in descriptor else item.evidence_roots)
        samples.append(sample)
    for name in voice["mechanisms"]:
        if not assembly.has_operation(name):
            fail("unacquired_voice","Artist voice must name an actual owned realization",operation=name)
        mechanisms.append(assembly.operation(name))
        assembly.content.setdefault("artist.voice.mechanisms",[]).append(mechanisms[-1])
    public=None
    operation=voice.get("identityOperation")
    if operation is not None:
        expected=character_voice_contract()
        contract=assembly.operation_contract(operation)
        for direction in ("inputs","outputs"):
            if set(contract[direction])!=set(expected[direction]):
                fail("incompatible_vocal_contract","Artist voice uses the shared native performance-to-vocal-state boundary")
            for role in expected[direction]:
                for field in ("semantic_id","native_type","schema_revision","shape","unit","frame","orientation"):
                    if contract[direction][role].get(field)!=expected[direction][role].get(field):
                        fail("incompatible_vocal_contract","Artist vocal realization must preserve actual performance semantics",role=role)
        public=assembly.program("artist.voice",compile_character_voice(assembly.operation(operation)),
            expected,dependencies=[assembly.operation(operation)])
        voice["publicOperation"]=public
        mechanisms.append(public)
        assembly.content.setdefault("artist.voice.mechanisms",[]).append(public)
    voice["availability"]=vocal_availability(voice,sample_objects=samples,mechanism_objects=mechanisms,
        public_operation=public,evidence_roots=sorted(roots),domain="artist")
    profile=assembly.identity("asterion.profile")
    voice["statusOperation"]=assembly.program("artist.voice.status",compile_vocal_status(profile,domain="artist"),
        ordinary_contract("artist","voice-status",[],["availability"]),dependencies=[profile])
    artist["voice"]=voice
    assembly.object("artist/voice/availability","artist:vocal-package",{
        "title":"Artist vocal package",**deepcopy(voice["availability"]),
        "representations":samples},role="artist.voice.status")
    if public is not None:
        from .knowledge_artist_study import compile_artist_task, compile_artist_voice_audition
        from .knowledge_providers import keyed
        for name,study in keyed(voice.get("studies",{})).items():
            performance=study.get("performance")
            if not isinstance(performance,dict) or not study.get("evidence"):
                continue
            rate=performance.get("sampleRate");samples_count=performance.get("sampleCount")
            if type(rate) is not int or rate<=0 or type(samples_count) is not int or samples_count<=0:
                continue
            codec="artist.voice.encode/"+name
            assembly.program(codec,{"schema":"asterion.codec/1","format":"wav","input":"media","layout":"NCT",
                "sampleRate":rate,"bitDepth":24,"sampleDomain":"signed-unit"},
                ordinary_contract("artist","voice-encode",["media"],["bytes","mime","sha256","format"]))
            op="artist.voice.audition/"+name
            contract=ordinary_contract("artist","voice-audition",["producer","seed"],["artifacts","objects","outputs","scope","receiverModified"])
            assembly.program(op,compile_artist_voice_audition(assembly.namespace,profile,performance,assembly.operation(codec)),
                contract,dependencies=[profile,public,assembly.operation(codec)],creative=True)
            task=op+"-task";task_id=assembly.identity("mechanism/"+task)
            assembly.program(task,compile_artist_task(assembly.namespace,assembly.operation(op),task_id),
                ordinary_contract("artist",task,["protocol","request","context","task","nativeState","continuation","streams","artifacts","operationSeed"],
                    ["protocol","status","phase","nativeState","continuation","retainedArtifacts"],nullable=["nativeState","continuation"]),
                dependencies=[assembly.operation(op)])
            assembly.records["mechanisms"][task_id]["payload"].update(continuationProtocol="asterion.continuation/1",requestContract=contract)
            assembly.object("artist/voice/study/"+name,"artist:vocal-study-workspace",{
                "title":study.get("title","Native vocal performance"),"evidence":study["evidence"],"producerRole":"asterion:sound/source-performance",
                "hideInstruction":True,"inputDefaults":{"seed":0},"actions":{"Audition vocal identity":{"operation":op,
                    "taskOperation":task,"continuationProtocol":"asterion.continuation/1","mode":"creative"}}},role="artist.voice.studies")
    if voice["availability"]["missingObligations"]:
        assembly.uncertainty.append({"scope":"artist.voice","canonicalIdentity":item.identity,
            "state":voice["availability"]["state"],"missingObligations":deepcopy(voice["availability"]["missingObligations"]),
            "independentVocalAcceptance":"incomplete"})
    return voice
