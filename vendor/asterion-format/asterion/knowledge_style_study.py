"""Owned comparative construction from actual native Style operations.

Every image is encoded from the retained native stage that produced it.
Control variants independently rerun the same subject and recorded seed with
explicit, source-owned parameter interventions. Exact constraint observations
remain separate from independent artistic acceptance. Source works, subject
attribution and controlled conditions are retained; none are inferred from a
generated image or from the name of a style.
"""
from __future__ import annotations

from copy import deepcopy

from .knowledge_providers import (
    C,V,I,G,A,Z,Q,R,L,T,At,List,Call,Map,Filter,Fold,Len,Merge,Concat,
    Both,Either,Require,Range,Entries,Obj,Program,finite,fail,keyed,
    owned_profile_domain,
)
from .knowledge_style import compile_style_program


def _parts(path):
    if not isinstance(path,str) or not path.startswith("/") or path=="/":
        fail("invalid_style_study_selector","A study intervention needs an exact existing native parameter selector")
    return [part.replace("~1","/").replace("~0","~") for part in path[1:].split("/")]


def _pointer(value,path):
    selected=value
    try:
        for part in _parts(path):
            if isinstance(selected,list):
                if not part.isdecimal() or str(int(part))!=part:
                    raise ValueError("exact array index")
                selected=selected[int(part)]
            else:
                selected=selected[part]
    except (KeyError,IndexError,ValueError,TypeError):
        fail("unbound_style_study_parameter","A comparative intervention selects no actual owned parameter",path=path)
    return selected


def prepare_experiments(style):
    """Admit actual experiment definitions without inventing their evidence."""
    construction=style.get("studyConstruction",{})
    if not isinstance(construction,dict):
        fail("invalid_style_study_construction","Actual source-owned study construction required")
    experiments=keyed(construction.get("experiments",{}))
    for identity,experiment in experiments.items():
        if not isinstance(experiment.get("source"),str) or not experiment["source"] or not experiment.get("evidence") or not experiment.get("subject"):
            fail("unattributed_style_study","A constructed comparison needs its actual subject, source object and evidence",study=identity)
        if not isinstance(experiment.get("protectedFeatures"),list) or not isinstance(experiment.get("controlledPaths"),list):
            fail("unscoped_style_study","Actual protected features and controlled native selectors are required",study=identity)
        controls=experiment["controlledPaths"]
        if len(set(controls))!=len(controls):
            fail("duplicate_style_study_control","Controlled source selectors must be distinct",study=identity)
        for path in controls:
            _parts(path)
        constraints=keyed(experiment.get("constraints",{}))
        for name,rule in constraints.items():
            if not isinstance(rule.get("predicate"),dict) or not rule["predicate"].get("op") or not rule.get("scope") or not rule.get("authority") or not rule.get("evidence"):
                fail("unmaterialized_style_study_constraint","A boundary observation needs its actual predicate, authority and source evidence",study=identity,constraint=name)
        experiment["constraints"]=constraints
        variants=keyed(experiment.get("variants",{}))
        if not variants:
            fail("incomplete_style_study_variation","A control experiment needs actual source-owned parameter alternatives",study=identity)
        for name,variant in variants.items():
            if not isinstance(variant.get("controls"),dict) or not variant.get("evidence") or variant.get("expectedBoundary") not in ("valid","invalid","undetermined"):
                fail("unscoped_style_study_variation","Every variant needs actual controls, evidence and its separately testable boundary expectation",study=identity,variant=name)
            if variant["expectedBoundary"]!="undetermined" and not constraints:
                fail("unmaterialized_style_study_boundary","A valid/invalid boundary needs an actual independently defined constraint observation",study=identity,variant=name)
            if not isinstance(variant.get("ruleEdits"),list) or not variant["ruleEdits"]:
                fail("unmaterialized_style_study_variation","Every control variant must perform an actual owned rule intervention",study=identity,variant=name)
        registration=experiment.get("registration")
        if registration is not None:
            landmarks=registration.get("landmarks",[])
            if sum(row.get("partition")=="fit" for row in landmarks)<4 or not any(row.get("partition")=="evaluation" for row in landmarks):
                fail("unverified_style_study_registration","Actual fit and separate held-out native landmarks are required",study=identity)
            for side in ("reference","generated"):
                paths=[row.get(side+"Path") for row in landmarks]
                if len(set(paths))!=len(paths):
                    fail("duplicate_style_study_landmark","Actual landmark selectors must be distinct",study=identity,side=side)
                for path in paths:
                    _parts(path)
            if any(row.get("partition") not in ("fit","evaluation") for row in landmarks) or finite(registration["maximumErrorPixels"])<0 or not 0<finite(registration["pivotTolerance"])<1:
                fail("invalid_style_study_registration","Measured projective registration needs its actual numerical policy",study=identity)
        experiment["variants"]=variants
    return experiments


def compile_variant(style,experiment,variant,profile_id,bindings):
    """Construct an isolated parameter intervention in the owned rule graph."""
    changed=deepcopy(style);rules=keyed(changed["rules"]);baseline=keyed(style["rules"]);seen=[];edits=[]
    for edit in variant["ruleEdits"]:
        rule,path=edit.get("rule"),edit.get("path")
        if rule not in rules or "value" not in edit:
            fail("unbound_style_study_intervention","An intervention must select an actual owned rule and parameter",rule=rule)
        parts=_parts(path)
        if parts[0] in ("id","kind","dependencies","evidence","examples","mechanism"):
            fail("invalid_style_study_intervention","Parameter experiments cannot rewrite rule identity, dependency authority, evidence or mechanism ownership",rule=rule,path=path)
        if any(other==rule and (path==prior or path.startswith(prior+"/") or prior.startswith(path+"/")) for other,prior in seen):
            fail("overlapping_style_study_intervention","A native parameter cannot receive competing experiment edits",rule=rule,path=path)
        previous=deepcopy(_pointer(rules[rule],path));parent=rules[rule]
        for part in parts[:-1]:
            parent=parent[int(part)] if isinstance(parent,list) else parent[part]
        parent[int(parts[-1]) if isinstance(parent,list) else parts[-1]]=deepcopy(edit["value"])
        seen.append((rule,path));edits.append({"rule":rule,"path":path,"before":previous,"after":deepcopy(edit["value"])})
    changed["rules"]=rules
    program=compile_style_program(changed,None,bindings,record_passes=True)
    # The experiment is tied to the same operative rule revision. A later
    # correction cannot silently run stale experimental coefficients.
    program["body"]=L([("current",owned_profile_domain(profile_id,"style"))],Require(
        Q("eq",G(V("current"),"/rules"),C(baseline)),program["body"],"actual-study-intervention-source-rule-revision"))
    return program,edits


def _functions():
    functions={}
    def define(name,parameters,body):
        functions["study."+name]={"parameters":parameters,"body":body}
    call=lambda name,*args:Call("study."+name,*args)
    sum_=lambda value:G({"op":"numeric.sum","values":value},"/value")
    # Only actual raster/vector paint counts as an image. Spatial parts remain
    # construction objects until a real operator generates depicted content.
    drawable=Either(*[Q("gt",Len(G(V("native"),"/"+field,C([]))),C(0)) for field in ("paths","regions")],
        Q("ne",G(V("native"),"/resource",C(None)),C(None)),Q("ne",G(V("native"),"/source/resource",C(None)),C(None)),
        Q("gt",Len(Filter(G(V("native"),"/layers",C([])),call("drawable",V("item")))),C(0)))
    define("drawable",["native"],drawable)
    define("strip",["value","fields"],Obj(Filter(Entries(V("value")),{"op":"not","value":Q("in",At(V("item"),C(0)),V("fields"))})))
    define("matrix",["left","right"],Map(V("left"),Map(C([0,1,2]),sum_(Map(C([0,1,2]),A("mul",At(V("row"),V("k")),At(At(V("right"),V("k")),V("j"))),"k")),"j"),"row"))
    point=G(V("native"),V("path"))
    define("point",["native","path"],Require(Q("eq",Len(point),C(2)),point,"actual-two-dimensional-study-landmark"))
    center=Map(C([0,1]),A("div",sum_(Map(V("points"),At(V("item"),V("axis")))),Len(V("points"))),"axis")
    normalization=L([("center",center),("rms",A("sqrt",A("div",sum_(Map(V("points"),sum_(Map(C([0,1]),
        A("pow",A("sub",At(V("point"),V("axis")),At(V("center"),V("axis"))),C(2.)),"axis")),"point")),Len(V("points"))))),
        ("scale",Require(Q("gt",V("rms"),C(0.)),A("div",C(2.**.5),V("rms")),"noncoincident-native-registration-landmarks"))],
        R(points=Map(V("points"),Map(C([0,1]),A("mul",V("scale"),A("sub",At(V("point"),V("axis")),At(V("center"),V("axis")))),"axis"),"point"),
            transform=List(List(V("scale"),C(0.),A("neg",A("mul",V("scale"),At(V("center"),C(0))))),List(C(0.),V("scale"),A("neg",A("mul",V("scale"),At(V("center"),C(1))))),C([0.,0.,1.])),
            inverse=List(List(A("div",C(1.),V("scale")),C(0.),At(V("center"),C(0))),List(C(0.),A("div",C(1.),V("scale")),At(V("center"),C(1))),C([0.,0.,1.]))))
    define("normalize",["points"],normalization)
    row=L([("point",At(G(V("source"),"/points"),V("index"))),("target",At(G(V("target"),"/points"),V("index"))),
        ("x",At(V("point"),C(0))),("y",At(V("point"),C(1))),("u",At(V("target"),C(0))),("v",At(V("target"),C(1)))],
        List(R(x=List(V("x"),V("y"),C(1.),C(0.),C(0.),C(0.),A("neg",A("mul",V("u"),V("x"))),A("neg",A("mul",V("u"),V("y")))),y=V("u")),
            R(x=List(C(0.),C(0.),C(0.),V("x"),V("y"),C(1.),A("neg",A("mul",V("v"),V("x"))),A("neg",A("mul",V("v"),V("y")))),y=V("v"))))
    matrix=Map(Range(C(0),C(8)),Map(Range(C(0),C(8)),sum_(Map(V("rows"),A("mul",At(G(V("item"),"/x"),V("i")),At(G(V("item"),"/x"),V("j"))))),"j"),"i")
    right=Map(Range(C(0),C(8)),sum_(Map(V("rows"),A("mul",At(G(V("item"),"/x"),V("i")),G(V("item"),"/y")))),"i")
    fit=L([("fit",Filter(G(V("policy"),"/landmarks"),Q("eq",G(V("item"),"/partition"),C("fit")))),
        ("source",call("normalize",Map(V("fit"),call("point",V("reference"),G(V("item"),"/referencePath"))))),
        ("target",call("normalize",Map(V("fit"),call("point",V("generated"),G(V("item"),"/generatedPath"))))),
        ("rows",Fold(Range(C(0),Len(V("fit"))),C([]),Concat(V("acc"),row),"index")),
        ("coefficients",{"op":"linear.solve","matrix":matrix,"right":right,"pivotTolerance":G(V("policy"),"/pivotTolerance")}),
        ("normalized",List(*[List(*[At(V("coefficients"),C(i*3+j)) if i*3+j<8 else C(1.) for j in range(3)]) for i in range(3)])),
        ("matrix",call("matrix",G(V("target"),"/inverse"),call("matrix",V("normalized"),G(V("source"),"/transform"))))],V("matrix"))
    define("homography",["reference","generated","policy"],fit)
    projected=Map(C([0,1,2]),sum_(Map(C([0,1,2]),A("mul",At(At(V("matrix"),V("row")),V("column")),
        T(Q("eq",V("column"),C(2)),C(1.),At(V("point"),V("column")))),"column")),"row")
    define("project",["matrix","point"],L([("projected",projected)],Require(Q("ne",At(V("projected"),C(2)),C(0.)),
        Map(C([0,1]),A("div",At(V("projected"),V("item")),At(V("projected"),C(2)))),"no-projective-pole-at-actual-study-landmark")))
    coefficient=lambda row,column:At(At(V("matrix"),C(row)),C(column))
    determinant_terms=[A("mul",*[coefficient(row,column) for row,column in enumerate(permutation)]) for permutation in
        ((0,1,2),(1,2,0),(2,0,1),(2,1,0),(1,0,2),(0,2,1))]
    determinant=A("sub",sum_(List(*determinant_terms[:3])),sum_(List(*determinant_terms[3:])))
    denominators=Fold(List(C(0.),A("sub",At(V("extent"),C(0)),C(1.))),C([]),Concat(V("acc"),
        Map(List(C(0.),A("sub",At(V("extent"),C(1)),C(1.))),A("add",A("mul",coefficient(2,0),V("x")),
            A("mul",coefficient(2,1),V("item")),coefficient(2,2)))),"x")
    image_domain=Both(Q("gt",A("abs",determinant),A("mul",G(V("policy"),"/pivotTolerance"),sum_(Map(List(*determinant_terms),A("abs",V("item")))))),
        Q("eq",Len(Filter(V("denominators"),Q("gt",A("mul",V("item"),At(V("denominators"),C(0))),C(0.)))),C(4)))
    error=L([("a",call("point",V("reference"),G(V("landmark"),"/referencePath"))),
        ("b",call("point",V("generated"),G(V("landmark"),"/generatedPath"))),
        ("mapped",call("project",V("matrix"),V("a")))],
        Merge(V("landmark"),R(reference=V("a"),generated=V("b"),projected=V("mapped"),errorPixels=A("sqrt",sum_(Map(C([0,1]),
            A("pow",A("sub",At(V("mapped"),V("item")),At(V("b"),V("item"))),C(2.))))))))
    define("registration",["reference","generated","referenceID","generatedID","policy"],L([
        ("matrix",call("homography",V("reference"),V("generated"),V("policy"))),
        ("observations",Map(G(V("policy"),"/landmarks"),error,"landmark")),
        ("maximum",Fold(V("observations"),C(0.),A("max",V("acc"),G(V("item"),"/errorPixels")))),
        ("extent",List(G(V("reference"),"/width"),G(V("reference"),"/height"))),
        ("denominators",denominators)],
        Require(Both(image_domain,Q("le",V("maximum"),G(V("policy"),"/maximumErrorPixels"))),R(imageRegistration=R(schema=C("asterion.study-image-registration/1"),coordinateSpace=C("pixel-centers"),
            reference=R(object=V("referenceID")),generated=R(object=V("generatedID")),referenceExtent=V("extent"),
            generatedExtent=List(G(V("generated"),"/width"),G(V("generated"),"/height")),homography=V("matrix"),
            landmarks=G(V("policy"),"/landmarks"),maximumErrorPixels=G(V("policy"),"/maximumErrorPixels")),observations=V("observations"),
            maximumObservedErrorPixels=V("maximum"),fitting=C("normalized-native-correspondence-least-squares")),"actual-fit-and-withheld-study-landmark-accuracy")))
    return functions


def compile_study(namespace,operation,encoder,*,experiment=None):
    """Emit actual independent comparisons, construction passes and boundaries."""
    experiment=deepcopy(experiment) if experiment else None
    functions=_functions();call=lambda name,*args:Call("study."+name,*args)
    protected=C(experiment["protectedFeatures"]) if experiment else I("/protectedFeatures")
    source=C(experiment["source"]) if experiment else I("/source")
    controls=C(experiment["controlledPaths"]) if experiment else C([])
    registration=C(experiment.get("registration")) if experiment else C(None)
    subject=C(experiment.get("subject")) if experiment else C(None)
    constraints=experiment.get("constraints",{}) if experiment else {}
    rows=[]
    for identity,rule in constraints.items():
        rows.append(R(id=C(identity),satisfied=deepcopy(rule["predicate"]),authority=C(rule["authority"]),scope=C(rule["scope"]),evidence=C(rule["evidence"])))
    functions["study.assess"]={"parameters":["native","source","controls"],"body":L([("observations",List(*rows))],
        R(observations=V("observations"),allSatisfied=Q("eq",Len(Filter(V("observations"),G(V("item"),"/satisfied"))),Len(V("observations"))),
            exactConstraintScope=C(list(constraints)),independentArtisticAcceptance=C("pending")))}
    variants=[{"id":"baseline","baseline":True,"operation":operation,"controls":{},"expectedBoundary":"undetermined","edits":[],"evidence":experiment["evidence"] if experiment else []}]
    if experiment:
        variants.extend({**value,"id":identity,"baseline":False} for identity,value in experiment["variants"].items())
    source_query={"op":"native.query","request":R(operation=C("get"),kind=C("objects"),revision=C("self"),id=source,limit=C(1))}
    identity=lambda stream,value:{"op":"identity","namespace":C(namespace),"seed":R(scope=V("scope"),value=value),"stream":stream}
    invoke=lambda actual,inputs:{"op":"native.invoke","request":R(operation=actual,revision=C("self"),inputs=inputs)}
    rendering=L([("drawable",call("drawable",V("native"))),("id",identity("style-comparison-native",R(variant=V("variant"),stage=V("stage"),native=V("native")))),
        ("encodedCall",T(V("drawable"),invoke(C(encoder),R(media=V("native"))),C(None))),
        ("encoded",T(V("drawable"),G(V("encodedCall"),"/result"),C(None))),
        ("resource",T(V("drawable"),identity("style-comparison-image",R(native=V("id"),sha256=G(V("encoded"),"/sha256"))),C(None))),
        ("payload",Merge(call("strip",V("native"),C(["resource","mime","exports"])),R(title=V("label"),
            studyConstruction=R(source=V("sourceHandle"),variant=V("variant"),stage=V("stage"),seed=I("/seed"),
                nativeDigest={"op":"digest","domain":"actual-style-stage/v1","value":V("native")},scope=V("scope"),empiricalAcceptance=C("pending"))),
            T(V("drawable"),R(resource=V("resource"),mime=G(V("encoded"),"/mime"),
                exports=List(R(format=C("png"),resource=V("resource"),filename=C("style-study.png")))),C({}))))],
        R(id=V("id"),native=V("native"),drawable=V("drawable"),object=R(id=V("id"),kind=C("Object"),type=T(V("drawable"),C("style:constructed-study"),C("style:native-construction-stage")),
            authority=C(namespace),payload=V("payload")),
            artifacts=T(V("drawable"),List(R(id=V("resource"),bytes=G(V("encoded"),"/bytes"),mime=G(V("encoded"),"/mime"),sha256=G(V("encoded"),"/sha256"),filename=C("style-study.png"),
                construction=G(V("payload"),"/studyConstruction"))),C([])),encodingReceipt=T(V("drawable"),call("strip",V("encodedCall"),C(["result"])),C(None))))
    functions["study.render"]={"parameters":["native","variant","stage","label","scope","sourceHandle"],"body":rendering}
    attempt=L([("reply",invoke(G(V("variant"),"/operation"),R(native=V("sourceNative"),protectedFeatures=protected,seed=I("/seed")))),
        ("native",G(V("reply"),"/result/native")),
        ("controlled",Map(controls,R(path=V("path"),source=G(V("sourceNative"),V("path")),generated=G(V("native"),V("path")),
            preserved=Q("eq",G(V("sourceNative"),V("path")),G(V("native"),V("path")))),"path")),
        ("controlled",Require(Q("eq",Len(Filter(V("controlled"),G(V("item"),"/preserved"))),Len(V("controlled"))),V("controlled"),"actual-standardized-subject-conditions-remain-controlled")),
        ("assessment",call("assess",V("native"),V("sourceNative"),G(V("variant"),"/controls"))),
        ("stages",Map(G(V("reply"),"/result/passes"),L([("rendered",call("render",G(V("pass"),"/native"),R(id=G(V("variant"),"/id"),baseline=G(V("variant"),"/baseline")),G(V("pass"),"/rule"),
            Concat(G(V("variant"),"/id"),C(" · "),G(V("pass"),"/rule")),V("scope"),V("sourceHandle")))],
            Merge(V("rendered"),R(operator=call("strip",V("pass"),C(["native"]))))),"pass")),
        ("final",At(Require(Q("gt",Len(V("stages")),C(0)),V("stages"),"actual-constructed-style-rule-stages"),Z("sub",Len(V("stages")),C(1)))),
        ("alignment",T(Either(Q("eq",registration,C(None)),{"op":"not","value":Both(G(V("sourceRendered"),"/drawable"),G(V("final"),"/drawable"))}),C(None),
            {"op":"attempt","value":call("registration",V("sourceNative"),V("native"),G(V("sourceRendered"),"/id"),G(V("final"),"/id"),registration)}))],
        R(id=G(V("variant"),"/id"),baseline=G(V("variant"),"/baseline"),variant=V("variant"),native=V("native"),stages=V("stages"),final=V("final"),controlled=V("controlled"),assessment=V("assessment"),
            expectedBoundaryObserved=T(Q("eq",G(V("variant"),"/expectedBoundary"),C("undetermined")),C(None),
                Q("eq",G(V("assessment"),"/allSatisfied"),Q("eq",G(V("variant"),"/expectedBoundary"),C("valid")))),
            alignment=V("alignment"),receipt=call("strip",V("reply"),C(["result"]))))
    comparison=L([("final",G(V("variant"),"/final")),("registration",G(V("variant"),"/alignment"))],
        Merge(R(label=G(V("variant"),"/id"),reference=G(V("sourceRendered"),"/id"),generated=G(V("final"),"/id"),
            controls=G(V("variant"),"/variant/controls"),controlledConditions=G(V("variant"),"/controlled"),constraintAssessment=G(V("variant"),"/assessment")),
            T(Both(Q("ne",V("registration"),C(None)),G(V("registration"),"/accepted",C(False))),
                R(alignment=G(V("registration"),"/value")),R(registration=V("registration")))))
    passes=Fold(V("accepted"),C([]),Concat(V("acc"),Map(Filter(G(V("variant"),"/stages"),G(V("item"),"/drawable")),
        R(label=Concat(G(V("variant"),"/id"),C(" · "),G(V("stage"),"/operator/rule")),reference=G(V("stage"),"/id"),
            operator=G(V("stage"),"/operator"),actualConstructionStage=C(True)),"stage")),"variant")
    evidence=L([("accepted",G(V("attempt"),"/outcome/accepted"))],R(variant=G(V("attempt"),"/variant"),constructed=V("accepted"),
        failure=G(V("attempt"),"/outcome/error",C(None)),result=T(V("accepted"),L([("value",G(V("attempt"),"/outcome/value"))],
            Merge(call("strip",V("value"),C(["native","stages","final"])),R(final=G(V("value"),"/final/id"),
                stages=Map(G(V("value"),"/stages"),R(object=G(V("item"),"/id"),drawable=G(V("item"),"/drawable"),operator=G(V("item"),"/operator"),encodingReceipt=G(V("item"),"/encodingReceipt")))))),C(None))))
    construction=R(source=V("sourceHandle"),subject=subject,scope=V("scope"),variants=Map(V("attempts"),evidence,"attempt"),seed=I("/seed"),
        protectedFeatures=protected,controlledPaths=controls,allRequestedVariantsConstructed=Q("eq",Len(V("accepted")),C(len(variants))),
        independentArtisticAcceptance=C("pending"))
    body=L([("page",source_query),("record",At(Require(Q("eq",Len(G(V("page"),"/records")),C(1)),G(V("page"),"/records"),"actual-owned-comparative-subject-source"),C(0))),
        ("sourceNative",G(V("record"),"/payload")),("sourceHandle",R(namespace=C(namespace),revision=G(V("page"),"/revision"),object=source)),
        ("scope",{"op":"digest","domain":"owned-style-controlled-comparison/v1","value":R(source=V("sourceHandle"),seed=I("/seed"),protectedFeatures=protected,
            variants=C(variants),experiment=C(experiment),sourceNative=V("sourceNative"))}),
        ("sourceRendered",call("render",V("sourceNative"),C("source"),C("source"),C("Actual retained subject"),V("scope"),V("sourceHandle"))),
        ("attempts",Map(C(variants),R(variant=V("variant"),outcome=R(accepted=C(True),value=attempt)),"variant")),
        ("accepted",Map(Filter(V("attempts"),G(V("item"),"/outcome/accepted")),G(V("item"),"/outcome/value"))),
        ("baseline",At(Require(Q("eq",Len(Filter(V("accepted"),G(V("item"),"/baseline"))),C(1)),
            Filter(V("accepted"),G(V("item"),"/baseline")),"actual-baseline-style-construction-required"),C(0))),
        ("visual",Filter(V("accepted"),Both(G(V("sourceRendered"),"/drawable"),G(V("item"),"/final/drawable")))),
        ("stages",Concat(List(V("sourceRendered")),Fold(V("accepted"),C([]),Concat(V("acc"),G(V("item"),"/stages"))))),
        ("studyID",identity("style-constructed-comparison",V("scope"))),
        ("study",R(title=C(experiment.get("title","Controlled Style construction") if experiment else "Native Style construction"),
            comparisons=Map(V("visual"),comparison,"variant"),renderPasses=passes,
            boundaryComparisons=Map(Filter(V("visual"),Both({"op":"not","value":G(V("item"),"/baseline")},G(V("baseline"),"/final/drawable"))),
                R(label=G(V("item"),"/id"),reference=G(V("baseline"),"/final/id"),generated=G(V("item"),"/final/id"),
                    controls=G(V("item"),"/variant/controls"),expectedBoundary=G(V("item"),"/variant/expectedBoundary"),
                    expectedBoundaryObserved=G(V("item"),"/expectedBoundaryObserved"),constraintAssessment=G(V("item"),"/assessment"))),
            construction=construction,evidence=Concat(C(experiment["evidence"] if experiment else []),List(V("sourceHandle"))),
            mechanism=Concat(Map(C(variants),G(V("item"),"/operation")),List(C(encoder))),
            status=T(Q("eq",Len(V("accepted")),C(len(variants))),C("constructed-unaccepted"),C("incomplete-study-construction")),role=C("style.studies")))],
        Require(Q("gt",Len(Filter(V("stages"),G(V("item"),"/drawable"))),C(0)),R(artifacts=Fold(V("stages"),C([]),Concat(V("acc"),G(V("item"),"/artifacts"))),
            objects=Concat(Map(V("stages"),G(V("item"),"/object")),List(R(id=V("studyID"),kind=C("Object"),type=C("style:study"),authority=C(namespace),payload=V("study")))),
            outputs=List(V("studyID")),source=V("sourceHandle"),protectedFeatures=protected,scope=C("task-state"),receiverModified=C(False)),"actual-visual-style-study-required"))
    return Program(body,functions)


def compile_cross_style_study(namespace, operation, encoder, experiment, profile_id, experiment_name):
    """Render one retained subject with two independently owned Style files."""
    from .owned.production_native import scoped_request
    from .knowledge_providers import pointer_segment
    # Reuse the same native renderer, source identity and conventional
    # encoder as within-style rule and boundary studies.
    functions=compile_study(namespace,operation,encoder)["functions"]
    source=C(experiment["source"])
    protected=C(experiment["protectedFeatures"])
    controls=C(experiment["controlledPaths"])
    peer=I("/otherStyle")
    scope=V("scope")
    subject=V("subject")
    source_handle=V("sourceHandle")
    style_inputs=R(native=subject,protectedFeatures=protected,seed=I("/seed"))
    own={"op":"native.invoke","request":R(namespace=C(namespace),revision=C("self"),
        operation=C(operation),inputs=style_inputs)}
    other={"op":"native.invoke","request":scoped_request(peer,operation=G(peer,"/operation"),
        expectedContract=C("asterion.style.apply/1"),inputs=style_inputs)}
    reply=V("reply")
    native=G(reply,"/result/native")
    control_rows=Map(controls,R(path=V("path"),source=G(subject,V("path")),result=G(native,V("path")),
        preserved=Q("eq",G(subject,V("path")),G(native,V("path")))),"path")
    render=L([("native",native),("controls",control_rows),
        ("admission",Require(Both(Q("eq",G(reply,"/result/receiverModified"),C(False)),
            Q("eq",G(reply,"/result/protectedFeatures"),protected),
            Q("eq",Len(Filter(V("controls"),G(V("item"),"/preserved"))),Len(V("controls")))),
            C(True),"cross-Style-standardized-subject-and-identity-preservation")),
        ("rendered",Call("study.render",V("native"),V("variant"),C("final"),V("label"),scope,source_handle))],
        Require(G(V("rendered"),"/drawable"),Merge(V("rendered"),R(controls=V("controls"),
            source=V("variant"),invocation=Call("study.strip",reply,C(["result"])))),
            "actual-cross-Style-illustration-required"))
    functions["study.crossRender"]={"parameters":["reply","variant","label","scope","sourceHandle","subject"],"body":render}
    query={"op":"native.query","request":R(operation=C("get"),kind=C("objects"),revision=C("self"),id=source,limit=C(1))}
    own_variant=R(namespace=C(namespace),revision=G(V("page"),"/revision"),operation=C(operation))
    peer_variant=R(namespace=G(peer,"/namespace"),revision=G(peer,"/revision"),operation=G(peer,"/operation"))
    identity=lambda value:{"op":"identity","namespace":C(namespace),"seed":value,"stream":"matched-neutral-cross-style-study"}
    first=V("first")
    second=V("second")
    body=L([
        ("current",owned_profile_domain(profile_id,"style")),
        ("experiment",Require(Q("eq",G(V("current"),"/studyConstruction/experiments/"+pointer_segment(experiment_name)),C(experiment)),
            C(experiment),"actual-current-standardized-study-subject-and-controls")),
        ("peerAdmission",Require(Q("ne",G(peer,"/namespace"),C(namespace)),C(True),"independently-owned-second-Art-Style")),
        ("page",query),
        ("record",At(Require(Q("eq",Len(G(V("page"),"/records")),C(1)),G(V("page"),"/records"),"actual-retained-standardized-study-subject"),C(0))),
        ("subject",G(V("record"),"/payload")),
        ("sourceHandle",R(namespace=C(namespace),revision=G(V("page"),"/revision"),object=source)),
        ("scope",{"op":"digest","domain":"actual-neutral-cross-style-study/v1","value":R(subject=subject,source=source_handle,
            peer=peer,experiment=C(experiment),seed=I("/seed"))}),
        ("neutral",Call("study.render",subject,C("neutral"),C("source"),C("Matched retained subject"),scope,source_handle)),
        ("first",Call("study.crossRender",own,own_variant,C("Current Art Style"),scope,source_handle,subject)),
        ("second",Call("study.crossRender",other,peer_variant,C("Selected independent Art Style"),scope,source_handle,subject)),
        ("id",identity(scope)),
        ("study",R(title=C("Matched subject across independently owned Art Styles"),role=C("style.studies"),
            subject=C(experiment["subject"]),source=source_handle,evidence=C(experiment["evidence"]),
            comparisons=List(R(label=C("Same subject, independent styles"),reference=G(first,"/id"),generated=G(second,"/id"),
                controlledPaths=controls,protectedFeatures=protected)),
            renderPasses=List(R(label=C("Actual retained subject"),reference=G(V("neutral"),"/id")),
                R(label=C("Current style"),reference=G(first,"/id")),R(label=C("Selected style"),reference=G(second,"/id"))),
            construction=R(source=source_handle,seed=I("/seed"),styles=List(G(first,"/source"),G(second,"/source")),
                controls=List(G(first,"/controls"),G(second,"/controls")),
                invocations=List(G(first,"/invocation"),G(second,"/invocation"))),
            status=C("constructed-unaccepted"),independentArtisticAcceptance=C("pending")))],
        Require(G(V("neutral"),"/drawable"),R(artifacts=Concat(G(V("neutral"),"/artifacts"),G(first,"/artifacts"),G(second,"/artifacts")),
            objects=List(G(V("neutral"),"/object"),G(first,"/object"),G(second,"/object"),
                R(id=V("id"),kind=C("Object"),type=C("style:study"),authority=C(namespace),payload=V("study"))),
            outputs=List(V("id")),source=source_handle,scope=C("task-state"),receiverModified=C(False)),
            "actual-standardized-source-illustration-required"))
    return Program(body,functions)


def compile_style_task(namespace, operation, task_operation):
    """Run an exact owned Style action through the durable task journal.

    The native study may retain drawings, per-rule passes and comparison
    objects. The journal stores those actual results, not a second rendering.
    """
    context={"op":"native.query","request":C({"operation":"taskContext"})}
    invoke={"op":"native.invoke","request":R(namespace=C(namespace),revision=C("self"),
        operation=C(operation),inputs=I("/request"))}
    return Program(L([("context",context)],Require(Both(
        Q("eq",G(V("context"),"/protocol"),C("asterion.task-context/1")),
        Q("eq",G(V("context"),"/authenticated"),C(True)),
        Q("eq",G(V("context"),"/entry/mechanism"),C(task_operation)),
        Q("eq",G(V("context"),"/request"),I("/request"))),
        L([("actual",invoke)],R(protocol=C("asterion.continuation/1"),status=C("completed"),
            phase=C("actual-Style-study-retained"),nativeState=G(V("actual"),"/result"),
            continuation=C(None),retainedArtifacts=C([]))),
        "authenticated-Style-construction-task")))


def compile_style_production(namespace, operation):
    """Apply the exact owned grammar to a retained subject before producing."""
    from .knowledge_providers import native_request_scope
    source=I("/source")
    producer=I("/producer")
    protected=I("/protectedFeatures")
    query={"op":"native.query","request":R(operation=C("get"),kind=C("objects"),revision=C("self"),id=source,limit=C(1))}
    native=G(V("record"),"/payload")
    style_call={"op":"native.invoke","request":R(namespace=C(namespace),revision=C("self"),
        operation=C(operation),inputs=R(native=native,protectedFeatures=protected,seed=I("/seed")))}
    actual=G(V("style"),"/result")
    source_pin=R(namespace=C(namespace),revision=G(V("page"),"/revision"),object=source)
    inputs=Merge(G(producer,"/inputs"),R(instruction=I("/instruction"),seed=I("/seed")),
        Obj(List(List(G(producer,"/constructionRole"),R(native=G(actual,"/native"),
            source=source_pin,protectedFeatures=protected,styleReceipt=G(V("style"),"/receipt"))))))
    production={"op":"native.invoke","request":Merge(native_request_scope(producer),R(inputs=inputs))}
    return Program(L([("page",query),("record",At(Require(Q("eq",Len(G(V("page"),"/records")),C(1)),
        G(V("page"),"/records"),"actual-retained-style-production-subject"),C(0))),
        ("style",style_call),("admitted",Require(Both(Q("eq",G(actual,"/receiverModified"),C(False)),
            Q("eq",G(actual,"/protectedFeatures"),protected),Q("ne",G(actual,"/native"),C(None))),
            C(True),"actual-Style-construction-preserves-subject-authority")),
        ("production",production)],R(outputs=List(V("production")),source=source_pin,
            construction=G(actual,"/native"),styleReceipt=G(V("style"),"/receipt"),
            scope=C("task-state"),receiverModified=C(False))))
