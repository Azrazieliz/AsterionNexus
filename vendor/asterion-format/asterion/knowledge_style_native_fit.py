"""Phone-portable acquisition of operative Style coefficients and rule trees.

The input rows are retained native observations selected by the actual Creator
evidence phase. Independently controlled neutral/treatment correspondence is
mandatory. Their inferred provenance is preserved; names, captions and the
constructor's generated parameters are never regression targets.
"""
from __future__ import annotations

from .knowledge_providers import C,V,A,Z,Q,R,L,T,At,List,Call,Map,Filter,Fold,Len,Merge,Concat,Both,Either,Require,Range,Entries,Obj,finite,fail
from .owned.knowledge_reconstruction_native import G,All,Not,Unique,Sum,Max,regression_functions


def style_functions(policy):
    for field in ("strokeDegree","maximumTreeDepth","minimumLeafSamples"):
        if type(policy.get(field)) is not int or policy[field] < (0 if field == "strokeDegree" else 1):
            fail("invalid_style_acquisition_policy","Native stylistic fitting requires its actual polynomial/tree capacity",field=field)
    if not isinstance(policy.get("coefficientBounds"),list) or len(policy["coefficientBounds"]) != 2 or not finite(policy["coefficientBounds"][0]) < 0 < finite(policy["coefficientBounds"][1]):
        fail("invalid_style_acquisition_policy","Actual native coefficient bounds must include zero and be finite")
    if finite(policy["treeCodeCost"]) <= 0:
        fail("invalid_style_acquisition_policy","Rule induction requires its actual code-length penalty")
    f=regression_functions(policy)
    from .knowledge_style_native_palette import palette_functions
    f.update(palette_functions(policy))
    from .knowledge_style_fitted_program import style_prediction_functions,style_prediction_contract
    f.update(style_prediction_functions(policy))
    def define(name,args,body): f[name]={"parameters":args,"body":body}
    row=V("row")
    supported=["morphometry","stroke-width","material-palette","color-response","hierarchy","composition","rule-applicability"]
    controls=G(row,"/controls")
    source_binding=Both(Q("eq",G(controls,"/independent"),C(True)),Q("gt",Len(G(controls,"/evidence")),C(0)),
        All(G(controls,"/evidence"),Q("in",V("item"),G(row,"/sourceRoots"))),
        Q("eq",G(controls,"/neutral"),G(controls,"/treated")),Q("gt",Len(G(controls,"/attribution")),C(0)),
        Q("eq",G(row,"/neutralFrame"),G(row,"/targetFrame")),Q("eq",G(row,"/neutralUnits"),G(row,"/targetUnits")))
    neutral=G(row,"/neutral")
    stroke=Concat(List(C(1.0)),Map(C(list(range(1,policy["strokeDegree"]+1))),
        Fold(Range(C(0),V("power")),C(1.0),A("mul",V("acc"),G(row,"/arclength"))),"power"),
        List(G(row,"/scale"),G(row,"/curvature"),G(row,"/depth")))
    features=T(Q("eq",G(row,"/kind"),C("stroke-width")),stroke,
        T(Q("eq",G(row,"/kind"),C("material-palette")),List(C(1.0)),Concat(List(C(1.0)),neutral)))
    target=T(Q("eq",G(row,"/kind"),C("stroke-width")),List(G(row,"/target")),G(row,"/target"))
    define("style.row",["row"],Require(Both(Q("in",G(row,"/kind"),C(supported)),source_binding,
        Q("gt",G(row,"/sigma"),C(0)),Q("gt",Len(G(row,"/role")),C(0))),
        Merge(row,R(x=features,y=target)),"independent-neutral-style-observation"))
    # A rule tree learns which native operation applies. Greedy MDL structure
    # is selected on actual fit works, with untouched selection works used only
    # to reject unreliable generalization; it is not a descriptive tag table.
    define("style.entropy",["rows"],L([("n",Len(V("rows"))),("yes",Len(Filter(V("rows"),G(V("item"),"/target"))))],
        T(Either(Q("eq",V("yes"),C(0)),Q("eq",V("yes"),V("n"))),C(0.0),A("neg",A("add",
            A("mul",V("yes"),A("log",A("div",V("yes"),V("n")))),
            A("mul",Z("sub",V("n"),V("yes")),A("log",A("div",Z("sub",V("n"),V("yes")),V("n")))))))))
    define("style.leaf",["rows"],L([("yes",Len(Filter(V("rows"),G(V("item"),"/target"))))],
        R(kind=C("leaf"),included=Q("ge",Z("mul",V("yes"),C(2)),Len(V("rows"))),
            posterior=R(included=V("yes"),omitted=Z("sub",Len(V("rows")),V("yes"))),
            loss=Call("style.entropy",V("rows")),sourceWorks=Call("fit.works",V("rows")))))
    candidates=Fold(Range(C(0),Len(G(At(V("rows"),C(0)),"/neutral"))),C([]),Concat(V("acc"),Map(
        Unique(Map(V("rows"),At(G(V("item"),"/neutral"),V("axis")))),R(axis=V("axis"),threshold=V("threshold")),"threshold")),"axis")
    score=L([("left",Filter(V("rows"),Q("le",At(G(V("item"),"/neutral"),G(V("candidate"),"/axis")),G(V("candidate"),"/threshold")))),
        ("right",Filter(V("rows"),Q("gt",At(G(V("item"),"/neutral"),G(V("candidate"),"/axis")),G(V("candidate"),"/threshold"))))],
        T(Both(Q("ge",Len(V("left")),C(policy["minimumLeafSamples"])),Q("ge",Len(V("right")),C(policy["minimumLeafSamples"]))),
            L([("cost",A("add",Call("style.entropy",V("left")),Call("style.entropy",V("right")),C(policy["treeCodeCost"])))],
              T(Q("lt",V("cost"),G(V("acc"),"/loss")),Merge(V("candidate"),R(loss=V("cost"),kind=C("split"))),V("acc"))),V("acc")))
    tree=L([("leaf",Call("style.leaf",V("rows")))],T(Q("ge",V("depth"),C(policy["maximumTreeDepth"])),V("leaf"),
        L([("selected",Fold(candidates,V("leaf"),score,"candidate"))],T(Q("eq",G(V("selected"),"/kind"),C("leaf")),V("selected"),
            Merge(V("selected"),R(left=Call("style.tree",Filter(V("rows"),Q("le",At(G(V("item"),"/neutral"),G(V("selected"),"/axis")),G(V("selected"),"/threshold"))),Z("add",V("depth"),C(1))),
                right=Call("style.tree",Filter(V("rows"),Q("gt",At(G(V("item"),"/neutral"),G(V("selected"),"/axis")),G(V("selected"),"/threshold"))),Z("add",V("depth"),C(1)))))))))
    define("style.tree",["rows","depth"],tree)
    define("style.classify",["tree","features"],T(Q("eq",G(V("tree"),"/kind"),C("leaf")),G(V("tree"),"/included"),
        Call("style.classify",T(Q("le",At(V("features"),G(V("tree"),"/axis")),G(V("tree"),"/threshold")),G(V("tree"),"/left"),G(V("tree"),"/right")),V("features"))))
    rulefit=L([("tree",Call("style.tree",V("fit"),C(0))),
        ("errors",Map(V("selection"),T(Q("eq",Call("style.classify",V("tree"),G(V("item"),"/neutral")),G(V("item"),"/target")),C(0),C(1)))),
        ("rms",A("sqrt",A("div",Sum(V("errors")),Len(V("selection")))))],
        Require(Q("le",V("rms"),C(policy["maximumSelectionRms"])),R(rule=V("tree"),selectionRms=V("rms"),
            nativeSemantics=C("observed-native-role-and-feature-applicability")),"unreliable-native-style-rule-generalization"))
    residual_sum=Sum(Map(V("checks"),A("mul",G(V("item"),"/normalizedResidual"),G(V("item"),"/normalizedResidual"))))
    regression=L([("prepared",Map(V("rows"),Call("style.row",V("item")))),
        ("fit",Filter(V("prepared"),Q("eq",G(V("item"),"/partition"),C("fit")))),
        ("selection",Filter(V("prepared"),Q("eq",G(V("item"),"/partition"),C("selection")))),
        ("width",Len(G(At(V("fit"),C(0)),"/x"))),("outputs",Len(G(At(V("fit"),C(0)),"/y"))),
        ("shape",Require(Both(Q("le",V("width"),C(policy["maximumBasis"])),Q("le",V("outputs"),C(policy["maximumDimensions"])),
            Q("gt",V("width"),C(0)),Q("gt",V("outputs"),C(0)),All(V("prepared"),Both(
                Q("eq",Len(G(V("item"),"/x")),V("width")),Q("eq",Len(G(V("item"),"/y")),V("outputs"))))),C(True),"actual-native-style-basis-dimensions")),
        ("bounds",Map(Range(C(0),V("outputs")),Map(Range(C(0),V("width")),C(policy["coefficientBounds"])))),
        ("initial",Map(Range(C(0),V("outputs")),Map(Range(C(0),V("width")),C(0.0)))),
        ("fitState",Call("reg.fit",V("fit"),V("bounds"),V("initial"))),
        ("checks",Map(V("selection"),R(observation=G(V("item"),"/id"),sourceWork=G(V("item"),"/sourceWork"),
            normalizedResidual=Call("reg.distance",V("item"),G(V("fitState"),"/beta"))))),
        ("rms",A("sqrt",A("div",residual_sum,Len(V("checks")))))],
        Require(Q("le",V("rms"),C(policy["maximumSelectionRms"])),R(coefficients=G(V("fitState"),"/beta"),
            basis=R(kind=G(At(V("rows"),C(0)),"/kind"),constantFirst=C(True),strokeDegree=C(policy["strokeDegree"])),
            numericalWitness=V("fitState"),selectionChecks=V("checks"),selectionRms=V("rms")),"native-style-held-out-fit-not-supported"))
    define("style.compute",["rows"],L([("fit",Filter(V("rows"),Q("eq",G(V("item"),"/partition"),C("fit")))),
        ("selection",Filter(V("rows"),Q("eq",G(V("item"),"/partition"),C("selection")))),
        ("kind",G(At(V("rows"),C(0)),"/kind"))],Require(Both(
            Q("ge",Len(Call("fit.works",V("fit"))),C(policy["minimumFitWorks"])),
            Q("ge",Len(Call("fit.works",V("selection"))),C(policy["minimumSelectionWorks"])),
            All(V("rows"),Both(Q("eq",G(V("item"),"/kind"),V("kind")),Call("style.controls",V("item"))))),
            T(Q("eq",V("kind"),C("rule-applicability")),rulefit,
                T(Q("eq",V("kind"),C("material-palette")),Call("style.palette.fit",V("rows")),regression)),"independent-native-style-evidence-required")))
    define("style.controls",["row"],source_binding)
    fitted=L([("fitted",Call("style.compute",V("prepared"))),
        ("roles",Unique(Map(V("prepared"),G(V("item"),"/role")))),
        ("examples",Map(V("roles"),L([("observed",At(Filter(V("prepared"),Q("eq",G(V("item"),"/role"),V("role"))),C(0)))],
            R(role=V("role"),features=G(V("observed"),"/neutral",None),arclength=G(V("observed"),"/arclength",None),
                scale=G(V("observed"),"/scale",None),curvature=G(V("observed"),"/curvature",None),
                depth=G(V("observed"),"/depth",None),band=G(V("observed"),"/band",None))),"role")),
        ("value",Merge(V("fitted"),R(exampleInputs=V("examples")))),
        ("model",R(kind=G(At(V("prepared"),C(0)),"/kind"),value=V("value"),
            roles=V("roles"),scope=Call("fit.scope",V("prepared"))))],
        Merge(Call("fit.envelope",V("prepared"),G(At(V("prepared"),C(0)),"/kind"),V("value"),
            List(R(scope=C("native Style reconstruction"),status=C("independent-artistic-acceptance-required"),
                preservedSourceUncertainty=Map(V("prepared"),G(V("item"),"/uncertainty",[]))))),
            R(program=Call("style.predict.program",V("model")),contract=C(style_prediction_contract()))))
    # Only pure source admission and pure numerical fitting are recoverable
    # attempts. Native source measurement executes outside both; its real
    # resource and authority failures must propagate without reinterpretation.
    define("fit.system",["system","rows"],L([
        ("bound",{"op":"attempt","value":Call("style.source.bind",V("rows"))}),
        ("result",T(G(V("bound"),"/accepted"),
            L([("prepared",Call("style.source.measure",G(V("bound"),"/value")))],{"op":"attempt","value":fitted}),
            V("bound")))],
        T(G(V("result"),"/accepted"),R(system=V("system"),state=C("fitted"),fit=G(V("result"),"/value")),
            R(system=V("system"),state=C("unresolved"),uncertainty=Merge(Call("fit.missing",V("system"),C("Native Style fitting lacks independent support or converged admissible parameters")),
                R(predicate=G(V("result"),"/error")))))))
    return f
