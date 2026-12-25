"""Install exact measured Artist voice closure into E09's full-file proposal.

The proposal decoder is not the authority for vocal coefficients or sample
bytes. Actual measured fit and scoped resources survive even if the decoder
does not know the new Artist vocal role.
"""
from .resolver_native import const,var,record,array,get,at,bind,call,compare,branch,map_,filter_,concat,merge,require
from .production_native import length
from .construction_native import and_
from ..knowledge_providers import character_voice_contract

def keys(value):
    return map_({"op":"entries","value":value},"entry",at(var("entry"),const(0)))

def object_(rows,name,key,value):
    return {"op":"object","entries":map_(rows,name,array(key,value))}


def artist_voice_setup():
    proposal=var("proposal");catalog=var("fit_catalog")
    key="artist.vocalIdentity";role="creator-native-artist-voice";status_role="creator-native-artist-voice-status"
    voice=var("artistVoiceFit")
    has=var("artistHasVocalLaw")
    resources=var("artistVocalResources")
    sample_refs=map_(resources,"sample",record(nativeFitResource=concat(const(key+"/"),get(var("sample"),"/name"))))
    status=record(title=const("Artist vocal package"),schema=const("asterion.artist-vocal-availability/1"),
        canonicalIdentity=get({"op":"input","path":""},"/objective/identity"),
        state=branch(has,const("acquired-unaccepted"),branch(compare("gt",length(resources),const(0)),const("partial"),const("missing-evidence"))),
        sampleObjects=sample_refs,sampleCount=length(resources),playbackAvailable=compare("gt",length(resources),const(0)),
        identityRealizationAvailable=has,identityMechanism=branch(has,record(nativeRef=const(role)),const(None)),
        coverage=get(voice,"/value/coverage",{}),independentAcceptance=const("required"))
    voice_mechanism=record(key=const(role),kernel=const("native.program"),mode=const("deterministic"),
        program=record(nativeFitProgram=const(key)),contract=const(character_voice_contract()))
    # An independently measured fit has priority over model-proposed vocal
    # aliases. Other mechanisms and musical records are left unchanged.
    operations=merge(get(proposal,"/operations"),branch(has,record(**{"artist.voice":record(nativeRef=const(role))}),const({})))
    exports=merge(get(proposal,"/exports"),branch(has,record(**{"artist.voice":record(
        object=record(nativeRef=const(role)),contract=const(character_voice_contract()),
        policy=get({"op":"input","path":""},"/objective/export_policy"),
        closureRoots=array(record(table=const("mechanisms"),id=record(nativeRef=const(role)))))}),const({})))
    # Remove any model-proposed public vocal alias when only samples exist.
    def remove_unacquired(value):
        return branch(has,value,object_(filter_({"op":"entries","value":value},"pair",
            compare("ne",at(var("pair"),const(0)),const("artist.voice"))),"pair",at(var("pair"),const(0)),at(var("pair"),const(1))))
    voice_data=record(canonicalIdentity=get({"op":"input","path":""},"/objective/identity"),
        availability=status,identityOperation=branch(has,record(nativeRef=const(role)),const(None)),
        fittedVoice=branch(has,record(nativeFit=const(key)),const(None)))
    artist_data=merge(get(proposal,"/data/artist",{}),record(voice=voice_data))
    content=merge(get(proposal,"/content"),record(**{
        "artist.voice.status":array(record(nativeRef=const(status_role))),
        "artist.voice.samples":sample_refs,
        "artist.voice.mechanisms":branch(has,array(record(nativeRef=const(role))),const([]))}))
    update=merge(proposal,record(
        mechanisms=concat(get(proposal,"/mechanisms"),branch(has,array(voice_mechanism),const([]))),
        objects=concat(get(proposal,"/objects"),array(record(key=const(status_role),type=const("artist:vocal-package"),payload=status))),
        operations=remove_unacquired(operations),exports=remove_unacquired(exports),
        content=content,data=merge(get(proposal,"/data"),record(artist=artist_data))))
    return [("artistVoiceFit",branch(compare("in",const(key),keys(catalog)),at(catalog,const(key)),const({}))),
        ("artistVocalResources",get(voice,"/resources",[])),
        ("artistHasVocalLaw",compare("eq",get(voice,"/kind",None),const("vocal-identity"))),
        # Missing fit is an explicit absent package, not permission for a
        # decoded proposal to advertise an unacquired vocal identity.
        ("proposal",require(and_(
            compare("eq",length(filter_(get(proposal,"/mechanisms"),"row",compare("eq",get(var("row"),"/key"),const(role)))),const(0)),
            compare("eq",length(filter_(get(proposal,"/objects"),"row",compare("eq",get(var("row"),"/key"),const(status_role)))),const(0))),
            update,"reserved-native-Artist-vocal-roles"))]
