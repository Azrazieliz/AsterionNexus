"""Exact common-cycle harmonic algebra in the native K06 closure.

This route is explicitly selected for linear, harmonic sources. It never
rounds a source mode into a raster-time DFT bin. Assembly and projection
remain in the existing portable solver and preserve source authorities.
"""
from __future__ import annotations

import math

from .knowledge_providers import (A, At, Both, C, Call, Concat, Filter, Fold, G, L, Len, List, Map, Q, R,
    Range, Require, T, V, Z)


def harmonic_response_functions():
    functions={}
    def define(name,p,body):
        functions["harmonic."+name]={"parameters":p,"body":body}
    def call(name,*args):
        return Call("harmonic."+name,*args)
    zero=R(real=C(0.),imag=C(0.))
    add=lambda a,z:R(real=A("add",G(a,"/real"),G(z,"/real")),imag=A("add",G(a,"/imag"),G(z,"/imag")))
    mul=lambda a,k:R(real=A("mul",G(a,"/real"),k),imag=A("mul",G(a,"/imag"),k))
    i_mul=lambda a,k:R(real=A("neg",A("mul",G(a,"/imag"),k)),imag=A("mul",G(a,"/real"),k))
    subtract=lambda a,z:add(a,mul(z,C(-1.)))
    mode=V("mode")
    dim=V("dimension")

    define("cycles",["period","source"],L([
        ("period",Call("motion.period",V("period"))),("native",Call("motion.period",V("source"))),
        ("numerator",Z("mul",At(V("period"),C(0)),At(V("native"),C(1)))),
        ("denominator",Z("mul",At(V("period"),C(1)),At(V("native"),C(0)))),
    ],Require(Q("eq",Z("rem",V("numerator"),V("denominator")),C(0)),
        Z("div",V("numerator"),V("denominator")),"source-harmonic-period-does-not-divide-the-exact-common-cycle")))

    driver=V("driver")
    harmonics=G(driver,"/harmonics")
    cycles=G(driver,"/responseCycles")
    order=G(V("term"),"/order")
    theta=A("mul",C(math.tau),order,G(driver,"/phase",C(0.)))
    sine=At(G(V("term"),"/sin"),V("index"))
    cosine=At(G(V("term"),"/cos"),V("index"))
    phased=R(real=A("mul",C(.5),A("add",A("mul",cosine,A("cos",theta)),A("mul",sine,A("sin",theta)))),
        imag=A("mul",C(.5),A("sub",A("mul",cosine,A("sin",theta)),A("mul",sine,A("cos",theta)))))
    define("coefficient",["driver","index","mode"],T(Q("eq",mode,C(0)),
        R(real=At(G(driver,"/offset"),V("index")),imag=C(0.)),
        Fold(Filter(harmonics,Q("eq",Z("mul",G(V("item"),"/order"),cycles),mode)),zero,add(V("acc"),phased),"term")))

    bound=Map(V("drivers"),L([
        ("channels",G(driver,"/channels",Range(C(0),V("dimensions")))),
        ("size",Len(V("channels"))),
    ],Require(Both(Q("eq",G(driver,"/basis"),C("harmonic")),
        Q("eq",G(driver,"/stateLaw",C(None)),C(None)),Q("eq",G(driver,"/frame"),G(V("system"),"/frame")),
        Q("in",G(driver,"/effect"),C(["force","soft-trajectory","hard-contact"])),
        Q("eq",G(driver,"/units"),T(Q("eq",G(driver,"/effect"),C("force")),
            G(V("system"),"/forceUnits"),G(V("system"),"/stateUnits"))),
        Q("gt",V("size"),C(0)),Q("eq",Len(G(driver,"/offset")),V("size")),
        Q("eq",Len({"op":"unique","value":V("channels")}),V("size")),
        Q("eq",Len(Filter(V("channels"),Both(Q("ge",V("item"),C(0)),Q("lt",V("item"),V("dimensions")),
            Q("eq",Z("rem",V("item"),C(1)),C(0))))),V("size")),
        Q("eq",Len(Filter(harmonics,Both(Q("gt",G(V("item"),"/order"),C(0)),
            Q("eq",Z("rem",G(V("item"),"/order"),C(1)),C(0)),Q("eq",Len(G(V("item"),"/cos")),V("size")),
            Q("eq",Len(G(V("item"),"/sin")),V("size"))))),Len(harmonics))),
        R(source=G(driver,"/source",C(None)),id=G(driver,"/id",C(None)),effect=G(driver,"/effect"),channels=V("channels"),
            offset=G(driver,"/offset"),phase=G(driver,"/phase",C(0.)),harmonics=harmonics,
            responseCycles=call("cycles",V("period"),G(driver,"/period")),
            stiffness=G(driver,"/stiffness",C(0.)),damping=G(driver,"/damping",C(0.))),
        "exact-native-harmonic-source-scope-and-physical-units")), "driver")
    modes={"op":"unique","order":"numeric","value":Fold(V("bound"),List(C(0)),
        Concat(V("acc"),Map(harmonics,Z("mul",G(V("item"),"/order"),cycles))),"driver")}
    fixed_drivers=Filter(V("bound"),Both(Q("eq",G(driver,"/effect"),C("hard-contact")),Q("in",dim,G(driver,"/channels"))),"driver")
    fixed=Map(Range(C(0),V("dimensions")),Q("gt",Len(fixed_drivers),C(0)),"dimension")
    def passive_diagonal(property_name):
        return Fold(Filter(V("bound"),Both(Q("eq",G(driver,"/effect"),C("soft-trajectory")),
            Q("in",V("row"),G(driver,"/channels"))),"driver"), C(0.),
            Require(Q("ge",G(driver,"/"+property_name),C(0.)),A("add",V("acc"),G(driver,"/"+property_name)),
                "passive-native-harmonic-trajectory-response"),"driver")
    def effective(property_name):
        return Map(Range(C(0),V("dimensions")),Map(Range(C(0),V("dimensions")),
            A("add",At(At(G(V("system"),"/"+property_name),V("row")),V("column")),
                T(Q("eq",V("row"),V("column")),passive_diagonal(property_name),C(0.))),"column"),"row")

    coeff=call("coefficient",V("source"),V("index"),mode)
    rest_coefficient=T(Q("eq",mode,C(0)),R(real=At(V("rest"),dim),imag=C(0.)),zero)
    soft_load=add(
        mul(subtract(V("signal"),rest_coefficient),G(V("source"),"/stiffness")),
        i_mul(V("signal"),A("mul",V("omega"),G(V("source"),"/damping"))),
    )
    admitted_load=L([("signal",coeff)],T(
        Q("eq",G(V("source"),"/effect"),C("force")),add(V("acc"),V("signal")),
        T(Q("eq",G(V("source"),"/effect"),C("soft-trajectory")),add(V("acc"),soft_load),V("acc")),
    ))
    loads=Fold(V("bound"),zero,L([
        ("index",Call("motion.channel",V("source"),dim)),
    ],T(Q("lt",V("index"),C(0)),V("acc"),admitted_load)),"source")
    contacts=L([("actual",fixed_drivers)],T(Q("eq",Len(V("actual")),C(0)),zero,L([
        ("all",Map(V("actual"),call("coefficient",V("source"),Call("motion.channel",V("source"),dim),mode),"source")),
        ("first",At(V("all"),C(0))),
        ("threshold",A("div",V("tolerance"),A("mul",C(4.),Len(V("modes"))))),
    ],Require(Q("eq",Len(Filter(V("all"),Both(*(Q("le",A("abs",A("sub",G(V("item"),"/"+part),
        G(V("first"),"/"+part))),V("threshold")) for part in ("real","imag"))))),Len(V("all"))),
        subtract(V("first"),T(Q("eq",mode,C(0)),R(real=At(V("rest"),dim),imag=C(0.)),zero)),
        "contradictory-exact-native-harmonic-contact-coefficients"))))
    def impedance(d,e,imag):
        return A("mul",V("omega"),At(At(V("damping"),d),e)) if imag else A("sub",At(At(V("stiffness"),d),e),
            A("mul",V("omega"),V("omega"),At(At(G(V("system"),"/mass"),d),e)))
    n=V("dimensions")
    d,e=V("d"),V("e")
    matrix=Map(Range(C(0),Z("mul",C(2),n)),L([("d",Z("rem",V("row"),n))],
        Map(Range(C(0),Z("mul",C(2),n)),L([("e",Z("rem",V("column"),n))],T(At(V("fixed"),d),
            T(Q("eq",V("row"),V("column")),C(1.),C(0.)),
            T(Q("eq",Q("lt",V("row"),n),Q("lt",V("column"),n)),impedance(d,e,False),
                T(Q("lt",V("row"),n),A("neg",impedance(d,e,True)),impedance(d,e,True))))),"column")),"row")
    right=Map(Range(C(0),Z("mul",C(2),n)),L([
        ("d",Z("rem",V("row"),n)),("actual",T(At(V("fixed"),d),At(V("contacts"),d),At(V("loads"),d))),
    ],T(Q("lt",V("row"),n),G(V("actual"),"/real"),G(V("actual"),"/imag"))),"row")
    residual=Map(Range(C(0),n),L([("d",dim)],Fold(Range(C(0),n),mul(At(V("loads"),d),C(-1.)),
        add(V("acc"),add(mul(At(V("positions"),e),impedance(d,e,False)),i_mul(At(V("positions"),e),impedance(d,e,True)))),"e")),"dimension")
    spectra=Map(V("modes"),L([
        ("omega",A("div",A("mul",C(math.tau),mode),V("duration"))),
        ("loads",Map(Range(C(0),n),loads,"dimension")),("contacts",Map(Range(C(0),n),contacts,"dimension")),
        ("solved",{"op":"linear.solve","matrix":matrix,"right":right}),
        ("positions",Map(Range(C(0),n),R(real=At(V("solved"),dim),imag=At(V("solved"),Z("add",dim,n))),"dimension")),
    ],R(mode=mode,omega=V("omega"),positions=V("positions"),residual=residual)),"mode")

    def reconstruct(which):
        entry=V("entry")
        coeff=At(G(entry,"/residual" if which=="contactReaction" else "/positions"),dim)
        phase_tick=Z("rem",Z("mul",Z("rem",G(entry,"/mode"),V("frames")),V("sample")),V("frames"))
        angle=A("mul",C(math.tau),A("div",phase_tick,V("frames")))
        x,y=G(coeff,"/real"),G(coeff,"/imag")
        w=G(entry,"/omega")
        value=A("sub",A("mul",x,A("cos",angle)),A("mul",y,A("sin",angle)))
        if which=="derivative":
            value=A("neg",A("mul",w,A("add",A("mul",x,A("sin",angle)),A("mul",y,A("cos",angle)))))
        elif which=="acceleration":
            value=A("neg",A("mul",w,w,value))
        answer=Fold(V("spectra"),At(V("rest"),dim) if which=="value" else C(0.),
            A("add",V("acc"),A("mul",T(Q("eq",G(entry,"/mode"),C(0)),C(1.),C(2.)),value)),"entry")
        return T(At(V("fixed"),dim),answer,C(0.)) if which=="contactReaction" else answer

    entry=V("entry")
    error=V("error")
    coefficient_bound=L([("error",At(G(entry,"/residual"),dim))],A("mul",
        T(Q("eq",G(entry,"/mode"),C(0)),C(1.),C(2.)),
        A("add",A("abs",G(error,"/real")),A("abs",G(error,"/imag")))))
    time_domain_bound=Fold(V("spectra"),C(0.),A("add",V("acc"),coefficient_bound),"entry")
    residual_norm=Fold(Range(C(0),n),C(0.),
        T(At(V("fixed"),dim),V("acc"),A("max",V("acc"),time_domain_bound)),"dimension")
    shape=Both(*[Both(Q("eq",Len(G(V("system"),"/"+key)),n),
        Q("eq",Len(Filter(G(V("system"),"/"+key),Q("eq",Len(V("item")),n))),n))
        for key in ("mass","damping","stiffness")])
    define("response",["system","drivers","frames","period"],L([
        ("rest",G(V("system"),"/rest")),("dimensions",Len(V("rest"))),
        ("period",Call("motion.period",V("period"))),
        ("duration",A("div",At(V("period"),C(0)),At(V("period"),C(1)))),
        ("tolerance",G(V("system"),"/residualTolerance")),
    ],Require(Both(shape,Q("gt",Len(V("drivers")),C(0)),Q("gt",n,C(0)),
        Q("gt",V("frames"),C(0)),Q("gt",V("tolerance"),C(0.))),L([
        ("bound",bound),("modes",modes),("fixed",fixed),("damping",effective("damping")),("stiffness",effective("stiffness")),
        ("spectra",spectra),("residual",residual_norm),
    ],R(trajectory=Map(Range(C(0),V("frames")),R(**{name:Map(Range(C(0),n),reconstruct(name),"dimension")
        for name in ("value","derivative","acceleration","contactReaction")}),"sample"),
        basis=C("exact-common-cycle-native-harmonics"),exactSourcePeriod=V("period"),period=V("duration"),samples=V("frames"),
        exactModeOrders=V("modes"),nativeSpectra=V("spectra"),rest=V("rest"),hardChannels=V("fixed"),
        dynamicResidual=V("residual"),state=T(Q("le",V("residual"),V("tolerance")),
            C("periodic-boundary-solved"),C("residual-outside-tolerance")),sourceAuthorityUnchanged=C(True),
        continuousAppearanceVerification=C("required"),
        scope=C("actual linear native harmonic response; no sampled Fourier alias, contact or rendered-seam acceptance"))),
        "positive-exact-harmonic-domain-and-actual-system-extent")))
    return functions
