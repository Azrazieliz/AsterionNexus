"""Fit E06's owned lexical routes from authorized, pinned original sources."""
from ..knowledge_providers import (
    Both, C, Call, Filter, Flat, G, I, L, Len, Map, Merge, Program, Q, R,
    Require, T, Unique, V,
)
from .contracts import OwnedFault
from .production_native import native_invocation, resource_functions


def policy(value, maximum_scalars):
    fields={"maximumSources","maximumSourceBytes","maximumObservations","maximumUnits","minimumDistinctFitWorks",
        "minimumSelectionWorks","minimumExactPermille","costScale","latticePolicy"}
    if not isinstance(value,dict) or set(value)!=fields:
        raise OwnedFault("invalid_profile","Pronunciation acquisition needs its exact bounded policy")
    bounds=fields-{"minimumExactPermille","latticePolicy"}
    profile=value["latticePolicy"]
    keys={"maximumAlternatives","maximumTransitions","maximumScalars","maximumEdges","ambiguityCost"}
    if (any(type(value[key]) is not int or value[key]<=0 for key in bounds) or
            type(value["minimumExactPermille"]) is not int or not 1<=value["minimumExactPermille"]<=1000 or
            not isinstance(profile,dict) or set(profile)!=keys or
            any(type(n) is not int or n<(0 if key=="ambiguityCost" else 1) for key,n in profile.items()) or
            profile["maximumScalars"]>maximum_scalars or
            value["minimumDistinctFitWorks"]+value["minimumSelectionWorks"]>value["maximumObservations"]):
        raise OwnedFault("invalid_profile","Pronunciation fit/selection or native lattice extents are incompatible")
    return value


def compile_pronunciation_acquisition(namespace,plan,operations):
    p=plan["pronunciation_fit_policy"]
    functions=resource_functions()
    def define(name,parameters,body):
        functions[name]={"parameters":parameters,"body":body}
    row,source=V("row"),V("source")
    audio=G(row,"/audioSourceSha256",C(None))
    eligible_audio=Filter(I("/evidence"),Both(Q("eq",G(V("item"),"/sha256"),audio),
        Q("in",G(row,"/sourceWork"),G(V("item"),"/groups",G(V("item"),"/provenance/groups",C([]))))))
    define("pronunciation.fit-row",["row","source","original","extractor"],Require(Both(
        Q("in",G(row,"/sourceWork"),G(source,"/groups",G(source,"/provenance/groups",C([])))),
        Q("eq",G(row,"/locale"),I("/locale")),
        Q("in",G(row,"/partition"),C(["fit","selection"])),
        Q("le",Len(G(row,"/units")),C(p["maximumUnits"])),
        T(Q("eq",audio,C(None)),C(True),Q("eq",Len(eligible_audio),C(1)))),
        Merge(row,R(surface={"op":"text.slice","value":V("original"),"start":G(row,"/sourceSpan/0"),"end":G(row,"/sourceSpan/1")},
            sourceRoot=G(source,"/root"),sourceSha256=G(source,"/sha256"),extractorRevision=V("extractor"))),
        "actual-source-bound-pronunciation-alignment"))
    observations=Filter(G(source,"/native/observations",C([])),
        Q("ne",G(V("item"),"/native/pronunciationEvidence",C(None)),C(None)))
    row_match=Require(Both(
        Q("eq",G(V("observation"),"/epistemic"),C("owned-inferred-from-observed-source")),
        Q("eq",G(V("observation"),"/claimsCanonicalTruth"),C(False)),
        Q("gt",Len(G(V("observation"),"/sourceRevision")),C(0)),
        Q("eq",G(V("alignment"),"/schema"),C("asterion.aligned-pronunciation-evidence/1")),
        Q("eq",G(V("alignment"),"/sourceSha256"),G(source,"/sha256")),
        Q("le",Len(G(V("alignment"),"/rows")),C(p["maximumObservations"]))),
        Map(Filter(G(V("alignment"),"/rows"),Q("eq",G(V("item"),"/locale"),I("/locale"))),
            Call("pronunciation.fit-row",V("item"),source,V("original"),G(V("observation"),"/sourceRevision"))),
        "versioned-pronunciation-evidence-over-exact-original-text")
    define("pronunciation.fit-source",["source"],L([("observations",observations)],T(Q("eq",Len(V("observations")),C(0)),C([]),L([
        ("descriptor",G(source,"/native/nativeResource/descriptor")),
        ("bounded",Require(Both(Q("eq",G(V("descriptor"),"/sha256"),G(source,"/sha256")),
            Q("le",G(V("descriptor"),"/size"),C(p["maximumSourceBytes"])),Q("le",Len(V("observations")),C(p["maximumObservations"]))),
            C(True),"admitted-original-lexical-source-and-observation-population")),
        ("bytes",Call("read_resource_bounded",G(source,"/native/nativeResource/source"),C(p["maximumSourceBytes"]))),
        ("verified",Require(Both(Q("eq",G(V("bytes"),"/metadata/size"),G(V("descriptor"),"/size")),
            Q("eq",{"op":"bytes.sha256","bytes":G(V("bytes"),"/bytes")},G(source,"/sha256"))),
            C(True),"unchanged-original-pronunciation-text")),
        ("original",G(native_invocation(namespace,operations[plan["entries"]["text_decode"]],
            R(bytes=G(V("bytes"),"/bytes"))),"/result/text"))],
        Flat(Map(V("observations"),L([("alignment",G(V("observation"),"/native/pronunciationEvidence"))],row_match),"observation"))))))
    model=R(schema=C("asterion.pronunciation-fit/1"),locale=I("/locale"),phones=C(plan["pronunciation_inventory"]))
    body=L([
        ("bounded",Require(Both(Q("gt",Len(I("/locale")),C(0)),Q("le",Len(I("/evidence")),C(p["maximumSources"]))),
            C(True),"bounded-multilingual-pronunciation-acquisition-source-frontier")),
        ("rows",Flat(Map(I("/evidence"),Call("pronunciation.fit-source",V("item"))))),
        ("fit",{"op":"text.acquire-pronunciation","model":model,"observations":V("rows"),"policy":C(p)}),
    ],R(state=G(V("fit"),"/state"),pronunciationLattice=G(V("fit"),"/lattice"),
        scope=R(sourceRoots=Unique(Map(V("rows"),G(V("item"),"/sourceRoot"))),
            sourceWorks=Unique(Map(V("rows"),G(V("item"),"/sourceWork")))),
        measurement=V("fit"),independentlyAccepted=C(False)))
    return Program(body,functions)
