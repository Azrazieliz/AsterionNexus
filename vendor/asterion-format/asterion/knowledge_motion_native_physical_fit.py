"""Phone-native physical Motion fitting on actually observed finite equations."""
from .knowledge_providers import A, At, Both, C, Call, Filter, G, L, Len, List, Map, Obj, Q, R, Range, Require, T, V
from .owned.knowledge_reconstruction_native import All, Flat, Sum, Unique
from .owned.construction_native import kind_is


def physical_fit_functions(policy):
    functions={}
    define=lambda name,args,body:functions.update({"motion.physical."+name:{"parameters":args,"body":body}})
    call=lambda name,*args:Call("motion.physical."+name,*args)
    parameter, term, observation, model=(V(k) for k in ("parameter","term","observation","model"))
    signal=V("signal")
    unit_nonempty=lambda value:T(kind_is(value,"string"),Q("gt",Len(value),C(0)),C(False))
    equation=V("equation")
    def bound(parameter,i):
        return At(G(parameter,"/bounds"),C(i))
    terms=Filter(G(parameter,"/terms"),Q("eq",G(V("item"),"/equation"),equation))
    define("coefficient",["parameter","observation","equation"],Sum(Map(terms,L([
        ("signal",At(G(observation,"/signals"),G(term,"/signal"))),
        ("component",G(term,"/component"))],
        Require(Both(Q("in",G(term,"/signal"),C(["acceleration","velocity","deformation","load"])),
            Q("eq",G(signal,"/units"),G(term,"/signalUnits")),Q("gt",Len(G(signal,"/evidence")),C(0)),
            Q("ge",V("component"),C(0)),Q("lt",V("component"),Len(G(signal,"/value")))),
            A("mul",G(term,"/factor"),At(G(signal,"/value"),V("component"))),
            "actual-observed-physical-equation-incidence-and-units")),"term")))
    equations=G(model,"/equationUnits")
    parameters=G(model,"/parameters")
    define("equation-rows",["observation","model"],Require(Both(
        Q("eq",G(observation,"/frame"),G(model,"/frame")),Q("eq",G(observation,"/equationUnits"),equations),
        Q("eq",Len(G(observation,"/right")),Len(equations)),Q("eq",Len(G(observation,"/sigma")),Len(equations)),
        unit_nonempty(G(observation,"/condition")),unit_nonempty(G(observation,"/sourceWork")),
        Q("gt",Len(G(observation,"/sourceRoots")),C(0))),
        Map(Range(C(0),Len(equations)),R(
            x=Map(parameters,call("coefficient",V("item"),observation,equation)),
            y=List(At(G(observation,"/right"),equation)),
            sigma=Require(Q("gt",At(G(observation,"/sigma"),equation),C(0.)),At(G(observation,"/sigma"),equation),
                "positive-observed-physical-residual-uncertainty"),sourceWork=G(observation,"/sourceWork"),
            condition=G(observation,"/condition"),source=G(observation,"/id"),equation=equation),"equation"),
        "actual-physical-observation-same-frame-units-and-equation-extent"))
    index=V("index")
    define("reduced",["rows","model","free"],Map(V("rows"),R(
        x=Map(V("free"),At(G(V("row"),"/x"),V("item"))),
        y=List(A("sub",At(G(V("row"),"/y"),C(0)),Sum(Map(
            Filter(Range(C(0),Len(parameters)),Q("eq",Q("in",V("item"),V("free")),C(False))),
            A("mul",At(G(V("row"),"/x"),index),bound(At(parameters,index),0)),"index")))),
        sigma=G(V("row"),"/sigma"),sourceWork=G(V("row"),"/sourceWork"),source=G(V("row"),"/source"),
        equation=G(V("row"),"/equation")),"row"))
    parameter_admitted=Both(unit_nonempty(G(parameter,"/id")),unit_nonempty(G(parameter,"/units")),
        Q("eq",Len(G(parameter,"/bounds")),C(2)),Q("le",bound(parameter,0),G(parameter,"/initial")),
        Q("le",G(parameter,"/initial"),bound(parameter,1)),
        Q("gt",Len(G(parameter,"/terms")),C(0)),Q("le",Len(G(parameter,"/terms")),C(policy["maximumBasis"])),
        All(G(parameter,"/terms"),Both(Q("ge",G(V("item"),"/equation"),C(0)),
            Q("lt",G(V("item"),"/equation"),Len(equations)),unit_nonempty(G(V("item"),"/signalUnits")))))
    observed=Filter(V("rows"),Q("eq",G(V("item"),"/observationKind",C(None)),C("observed")))
    work_isolated=Both(
        All(Call("fit.works",V("heldout")),Q("eq",Q("in",V("item"),Call("fit.works",V("fit"))),C(False))),
        All(Call("fit.roots",V("heldout")),Q("eq",Q("in",V("item"),Call("fit.roots",V("fit"))),C(False))))
    grouped_rank=Q("ge",Len(Unique(Map(V("fit"),G(V("item"),"/condition")))),G(model,"/minimumIndependentObservedConditions"))
    known_parameter=At(parameters,index)
    all_values=V("coefficients")
    define("fit",["rows"],L([
        ("observed",observed),
        ("fit",Filter(V("observed"),Q("eq",G(V("item"),"/partition"),C("fit")))),
        ("heldout",Filter(V("observed"),Q("eq",G(V("item"),"/partition"),C("selection")))),
        ("sources",Require(Both(Q("ge",Len(Call("fit.works",V("fit"))),C(policy["minimumFitWorks"])),
            Q("ge",Len(Call("fit.works",V("heldout"))),C(policy["minimumSelectionWorks"])),work_isolated),C(True),
            "actual-disjoint-observed-physical-works")),
        ("model",G(At(V("fit"),C(0)),"/physicalModel")),
        ("valid",Require(Both(Q("gt",Len(parameters),C(0)),Q("le",Len(parameters),C(policy["maximumBasis"])),
            Q("eq",Len(Unique(Map(parameters,G(V("item"),"/id")))),Len(parameters)),
            Q("gt",Len(equations),C(0)),Q("le",Len(equations),C(policy["maximumDimensions"])),
            Q("gt",G(model,"/minimumIndependentObservedConditions"),C(0)),grouped_rank,
            All(parameters,parameter_admitted,"parameter"),
            All(V("observed"),Q("eq",G(V("item"),"/physicalModel"),model))),
            C(True),"bounded-actual-physical-model-and-independent-conditions")),
        ("rows_fit",Flat(Map(V("fit"),call("equation-rows",V("item"),model)))),
        ("rows_check",Flat(Map(V("heldout"),call("equation-rows",V("item"),model)))),
        ("free",Filter(Range(C(0),Len(parameters)),Q("ne",bound(At(parameters,V("item")),0),bound(At(parameters,V("item")),1)))),
        ("witness",T(Q("eq",Len(V("free")),C(0)),R(beta=List(C([])),kind=C("authored-fixed-values-not-acquired")),
            Call("reg.fit",call("reduced",V("rows_fit"),model,V("free")),
                List(Map(V("free"),G(At(parameters,V("item")),"/bounds"))),List(Map(V("free"),G(At(parameters,V("item")),"/initial")))))),
        ("coefficients",Map(Range(C(0),Len(parameters)),T(Q("in",index,V("free")),
            At(At(G(V("witness"),"/beta"),C(0)),Len(Filter(V("free"),Q("lt",V("item"),index)))),
            bound(known_parameter,0)),"index")),
        ("checks",Map(V("rows_check"),R(source=G(V("item"),"/source"),equation=G(V("item"),"/equation"),
            errorSigma=Call("reg.distance",V("item"),List(all_values)))))],
        Require(All(V("checks"),Q("le",G(V("item"),"/errorSigma"),C(policy["maximumSelectionRms"]))),
            R(state=T(Q("eq",Len(V("free")),C(0)),C("authored-parameters-independently-checked"),C("native-physical-parameters-fitted")),
              parameters=Obj(Map(Range(C(0),Len(parameters)),List(G(known_parameter,"/id"),
                R(value=At(all_values,index),units=G(known_parameter,"/units"),bounds=G(known_parameter,"/bounds"),
                    terms=G(known_parameter,"/terms"),acquired=Q("in",index,V("free")))),"index")),
              model=model,fitWitness=V("witness"),independentObservations=V("checks"),
              simulatedEvidenceIsObservedEvidence=C(False),canonicalMutation=C(False),
              heldoutPhysicalInteractionsAndMorphology=C("required")),
            "independent-observed-force-equations-disagree")))
    return functions
