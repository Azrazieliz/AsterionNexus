"""E09-generated playable K06 studies of an exact acquired periodic law."""
from ..knowledge_motion import _rational, _constructed_fraction
from ..knowledge_motion_variation import phase_functions
from ..knowledge_providers import A,At,Both,C,Call,Filter,G,I,L,Len,List,Map,Merge,Q,R,Range,Require,T,V
from .production_native import native_invocation


def functions(namespace,operation,limits):
    spec,motion,fits=map(V,("spec","motion","fits"))
    fit=V("fit")
    law=G(fit,"/value")
    driver=V("driver")
    period=V("period")
    n=G(spec,"/frameCount")
    time=lambda ordinal:_rational(period,scale=_constructed_fraction(ordinal,n))
    duration=time(C(1))
    scope=G(fit,"/sourceScope")
    roots=G(scope,"/sourceRoots")
    data=G(spec,"/view")
    timed=Map(Range(C(0),n),At(G(Call("motion.field-rational",driver,time(V("item"))),"/value"),C(0)))
    pinned=G(V("encoded"),"/bytes")
    law_basis=G(law,"/basis")
    original=G(law,"/knownObservedArticulation",C(None))
    original_lengths=G(original,"/armLengthsMetres")
    link_lengths=Map(G(data,"/links"),G(V("item"),"/lengthMetres"))
    match_original=T(Q("eq",original,C(None)),C(True),
        Q("eq",link_lengths,original_lengths))
    pair=List(G(law,"/period/numerator"),G(law,"/period/denominator"))
    exact_basis=T(Q("eq",law_basis,C("harmonic")),Both(
        Q("eq",Len(G(law,"/offset")),C(1)),
        Q("eq",G(law,"/offset"),G(driver,"/offset")),Q("eq",G(law,"/harmonics"),G(driver,"/harmonics"))),
        Both(Q("eq",law_basis,C("periodic-cubic")),Q("eq",G(law,"/controls"),G(driver,"/controls")),
            Q("eq",Len(At(G(law,"/controls"),C(0))),C(1))))
    trace=L([
        ("fit",At(fits,G(spec,"/fitSystem"))),
        ("driver",At(G(motion,"/drivers"),G(spec,"/driver"))),
        ("period",_rational(G(law,"/period"))),
        ("authority",Require(Both(Q("eq",G(spec,"/schema"),C("asterion.native-motion-planar-study-request/1")),
            Q("eq",G(fit,"/derivative"),C("K06")),Q("eq",G(fit,"/kind"),C("periodic-field")),
            Q("eq",G(law,"/schema"),C("asterion.fitted-native-periodic-field/1")),
            Q("eq",G(law,"/basis"),G(driver,"/basis")),Q("eq",Call("motion.period",G(driver,"/period")),Call("motion.period",pair)),
            Q("eq",G(driver,"/phase",C(0.)),G(law,"/phase")),Q("in",G(driver,"/units"),C(["rad",["rad"]])),exact_basis,
            Q("ge",Len(roots),C(2)),match_original,Q("ge",n,C(2)),Q("le",n,C(limits["maximumStudyFrames"])),
            Q("eq",{"op":"integer","operator":"rem","args":[n,C(1)]},C(0))),
            C(True),"generated study must use the exact adopted fitted cyclical Motion, not another candidate law")),
        ("encoded",G(native_invocation(namespace,operation,R(media=Merge(data,
            R(schema=C("asterion.native-motion-planar-study/1"),angles=timed)),
            durations=Map(Range(C(0),n),duration))),"/result")),
        ("live",Require(Both(Q("eq",G(V("encoded"),"/mime"),C("image/apng")),
            Q("eq",{"op":"bytes.sha256","bytes":pinned},G(V("encoded"),"/sha256")),
            Q("le",{"op":"bytes.length","bytes":pinned},C(limits["maximumStudyEncodedBytes"]))),
            C(True),"independently reopened actual bounded generated loop bytes")),
    ],R(bytes=pinned,mime=C("image/apng"),sha256=G(V("encoded"),"/sha256"),name=G(spec,"/name"),
        attribution=C("Asterion native acquired-motion study"),source=R(kind=C("actual-owned-periodic-fit"),
            fitSystem=G(spec,"/fitSystem"),driver=G(spec,"/driver")),
        evidence=roots,derivation=R(kind=C("generated-native-motion"),driver=G(spec,"/driver"),
            sourceRoots=roots,claimsCanonicalTruth=C(False),sourceFittedProgramUnchanged=C(True),
            practicalScope=C("registered planar native articulated geometry"),
            measuredArticulation=original,exactFrameDelay=duration,frames=n,period=period,plays=C(0))))
    return {**phase_functions(),"closure.generate-motion-study":{"parameters":["spec","motion","fits"],"body":trace}}
