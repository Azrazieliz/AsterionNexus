"""Durable structural revision of actual retained long documents.

The source is an exact native capability, including its literal passages and
semantic memory. The owned planner may retain, reorder, remove, insert or revise
units. Only affected passages enter the existing prose/causal/duplex path;
actual semantic contradictions and declared dependencies requeue further work.
All original protected text is reconciled across moves and local revisions.
"""
from __future__ import annotations

from .resolver_native import const,var,record,array,get,at,bind,call,compare,branch,map_,concat,merge,require,function
from .production_native import length,integer,native_invocation,scoped_request
from .identification_native import filter_,all_,keys
from .narrative_native import both,any_,negate
from .document_revision_native import text_slice


def structural_functions(namespace,plan,entries):
    from .document_continuation_native import document_limits,_unique,_refs,_bytes,_hash
    limits=document_limits(plan["document_continuation"])
    f={}
    state,source,request=var("state"),var("source"),var("request")
    unit,passage=var("unit"),var("passage")
    def rows(value,name,body):return {"op":"fold","value":value,"itemName":name,"initial":const([]),"body":concat(var("acc"),body)}
    def selected(values,identity):return filter_(values,"passage",compare("eq",get(passage,"/id"),identity))
    def one(values,reason):return at(require(compare("eq",length(values),const(1)),values,reason),const(0))
    def current(identity):return one(selected(get(state,"/passages"),identity),"actual-unique-retained-document-unit")

    f["structure.source"] = function(["request"],bind([
        ("handle",get(request,"/documentSource")),
        ("loaded",{"op":"native.query","request":scoped_request(var("handle"),operation=const("get"),kind=const("objects"),
            id=get(var("handle"),"/object"),pointer=get(request,"/documentSourcePointer"))}),
        ("source",get(one(require(get(var("loaded"),"/complete"),get(var("loaded"),"/records"),"complete-pinned-document-source"),
            "single-pinned-document-source"),"/value")),
        ("scope",require(both(get(source,"/complete"),compare("eq",get(source,"/coordinateSystem"),const("unicode-scalar")),
            compare("gt",length(get(source,"/passages")),const(0)),compare("le",length(get(source,"/passages")),const(limits["maximum_units"])),
            compare("le",_bytes(get(source,"/text")),const(limits["maximum_document_bytes"]))),const(True),"complete-native-document-revision-source")),
        ("outline",call("document.validate-outline",get(source,"/documentPlan"),get(source,"/narrativeMemory"))),
        ("identity",require(compare("eq",map_(get(source,"/passages"),"passage",get(passage,"/id")),
            map_(get(var("outline"),"/units"),"unit",get(unit,"/id"))),const(True),"actual-source-document-unit-order")),
        ("literal",{"op":"fold","value":get(source,"/passages"),"itemName":"passage","initial":record(cursor=const(0),text=const("")),"body":bind([
            ("gap",branch(compare("eq",get(var("acc"),"/cursor"),const(0)),const(""),const("\n\n"))),
            ("start",integer("add",get(var("acc"),"/cursor"),length(var("gap"))))],
            require(both(compare("eq",get(passage,"/start"),var("start")),compare("eq",get(passage,"/end"),integer("add",var("start"),length(get(passage,"/text")))),
                compare("eq",get(passage,"/text"),text_slice(get(source,"/text"),get(passage,"/start"),get(passage,"/end")))),
                record(cursor=get(passage,"/end"),text=concat(get(var("acc"),"/text"),var("gap"),get(passage,"/text"))),"exact-source-passage-and-separator-correspondence"))}),
        ("whole",require(compare("eq",get(var("literal"),"/text"),get(source,"/text")),const(True),"entire-source-document-literal-coverage")),
    ],merge(source,record(sourceHandle=var("handle"),documentPlan=var("outline")))))

    # Split an owner's protected interval into exact original passage pieces.
    # Each piece retains its original global coordinates through every local
    # rewrite, because semantic.rebase preserves the extra provenance fields.
    guard=var("guard")
    intersect=both(compare("lt",get(guard,"/start"),get(passage,"/end")),compare("gt",get(guard,"/end"),get(passage,"/start")))
    point=both(compare("eq",get(guard,"/start"),get(guard,"/end")),compare("ge",get(guard,"/start"),get(passage,"/start")),
        any_(compare("lt",get(guard,"/start"),get(passage,"/end")),both(compare("eq",get(guard,"/start"),length(get(source,"/text"))),compare("eq",get(passage,"/end"),length(get(source,"/text"))))))
    f["structure.local-guards"]=function(["source","passage","guards"],map_(filter_(var("guards"),"guard",any_(intersect,point)),"guard",bind([
        ("a",branch(compare("gt",get(guard,"/start"),get(passage,"/start")),get(guard,"/start"),get(passage,"/start"))),
        ("b",branch(compare("lt",get(guard,"/end"),get(passage,"/end")),get(guard,"/end"),get(passage,"/end")))],
        record(start=integer("sub",var("a"),get(passage,"/start")),end=integer("sub",var("b"),get(passage,"/start")),
            source=text_slice(get(source,"/text"),var("a"),var("b")),originalStart=var("a"),originalEnd=var("b"),guardId=get(guard,"/guardId")))))
    # An insertion point at either real passage edge belongs to that passage;
    # a point wholly inside a generated separator does not.
    selected_point=both(compare("eq",get(guard,"/start"),get(guard,"/end")),
        compare("ge",get(guard,"/start"),get(passage,"/start")),compare("le",get(guard,"/start"),get(passage,"/end")))
    f["structure.local-selection"]=function(["source","passage","selected"],map_(
        filter_(var("selected"),"guard",any_(intersect,selected_point)),"guard",bind([
            ("a",branch(compare("gt",get(guard,"/start"),get(passage,"/start")),get(guard,"/start"),get(passage,"/start"))),
            ("z",branch(compare("lt",get(guard,"/end"),get(passage,"/end")),get(guard,"/end"),get(passage,"/end"))),
        ],record(start=integer("sub",var("a"),get(passage,"/start")),end=integer("sub",var("z"),get(passage,"/start")),
            source=text_slice(get(source,"/text"),var("a"),var("z"))))))
    f["structure.initialize"]=function(["request"],bind([
        ("plan_choice",require(compare("eq",get(request,"/writingPlanChoice",None),const(None)),const(True),
            "a-single-passage-plan-choice-cannot-bind-an-entire-structural-revision")),
        ("source",call("structure.source",request)),
        ("edit_scope",call("revision.selection",get(source,"/text"),get(request,"/revisionEditSpans",[]))),
        ("scoped",compare("gt",length(get(var("edit_scope"),"/selected")),const(0))),
        ("editable_passages",map_(filter_(get(source,"/passages"),"passage",compare("gt",length(call(
            "structure.local-selection",source,passage,get(var("edit_scope"),"/selected"))),const(0))),"passage",get(passage,"/id"))),
        ("guards",map_(concat(call("revision.guards",get(source,"/text"),get(request,"/protectedSpans",[])),get(var("edit_scope"),"/guards")),
            "guard",merge(guard,record(guardId=var("index"))))),
        ("memory",get(source,"/narrativeMemory")),
        ("writing_locale",call("writing.locale",get(request,"/writingLocale",None))),
        ("factual",call("writing.factual-context",get(request,"/factualSources",None))),
        ("outline",branch(var("scoped"),require(both(compare("gt",length(var("editable_passages")),const(0)),
            any_(compare("eq",get(request,"/documentPlan",None),const(None)),compare("eq",get(request,"/documentPlan"),get(source,"/documentPlan")))),
            get(source,"/documentPlan"),"selected-text-edit-cannot-change-document-structure-or-separator"),
            branch(compare("eq",get(request,"/documentPlan",None),const(None)),bind([
            ("decoded",get(native_invocation(namespace,entries["document_outline"],record(captured_context=record(instruction=get(request,"/instruction"),
                writingLocale=get(var("writing_locale"),"/locale"),
                nativeCatalog=call("document.catalog",var("memory")),sourceOutline=get(source,"/documentPlan"),factualContext=var("factual"),
                sourceUnits=map_(get(source,"/passages"),"passage",record(id=get(passage,"/id"),characters=length(get(passage,"/text")),references=get(passage,"/references"))),
                protected=get(request,"/protectedAssertions",[]),revisionUnits=get(request,"/documentRevisionUnits",[]),
                semantics=const("retain-existing-unit-identities; change-unit-instruction-for-local-revision; new-id-inserts; omitted-id-removes")))),"/result"))],
            get(call("choose",var("decoded"),get(request,"/seed"),get(request,"/deterministic",False)),"/value")),get(request,"/documentPlan")))),
        ("outline",call("document.validate-outline",var("outline"),var("memory"))),
        ("scope_ids",require(all_(keys(get(request,"/narrativePerspectives",{})),"id",
            compare("in",var("id"),map_(get(var("outline"),"/units"),"unit",get(unit,"/id")))),const(True),
            "authored-revised-perspectives-bind-actual-document-units")),
        ("requested",require(all_(get(request,"/documentRevisionUnits",[]),"id",compare("in",var("id"),map_(get(var("outline"),"/units"),"unit",get(unit,"/id")))),
            get(request,"/documentRevisionUnits",[]),"selected-revision-units-belong-to-target-document")),
        ("dirty",branch(var("scoped"),require(both(
            all_(var("requested"),"id",compare("in",var("id"),var("editable_passages"))),
            all_(keys(get(request,"/narrativePerspectives",{})),"id",compare("in",var("id"),var("editable_passages")))),
            var("editable_passages"),"selected-scalar-edit-may-only-revise-its-actual-passage-units"),
            map_(filter_(get(var("outline"),"/units"),"unit",any_(compare("in",get(unit,"/id"),var("requested")),
            compare("in",get(unit,"/id"),keys(get(request,"/narrativePerspectives",{}))),
            negate(compare("in",unit,get(source,"/documentPlan/units"))))),"unit",get(unit,"/id")))),
        ("progress",require(any_(compare("gt",length(var("dirty")),const(0)),compare("ne",var("outline"),get(source,"/documentPlan"))),const(True),
            "owned-structural-revision-proposal-makes-no-requested-change")),
        ("passages",map_(filter_(get(source,"/passages"),"passage",compare("in",get(passage,"/id"),map_(get(var("outline"),"/units"),"unit",get(unit,"/id")))),"passage",
            merge(passage,record(originSpan=array(get(passage,"/start"),get(passage,"/end")),sourceGuards=call("structure.local-guards",source,passage,var("guards")),
                editableSpans=call("structure.local-selection",source,passage,get(var("edit_scope"),"/selected")),revisionHistory=const([]))))),
    ],record(schema=const("asterion.document-state/1"),mode=const("structural-revision"),outline=var("outline"),sourceDocument=source,
        sourceMemory=_hash("owned-long-document-source-memory/v1",var("memory")),memory=var("memory"),temporal=get(source,"/temporal"),factualContext=var("factual"),
        passages=var("passages"),dirty=var("dirty"),guards=var("guards"),scoped=var("scoped"),editablePassages=var("editable_passages"),
        history=const([]),round=const(0),cursor=const(0),pending=const([]),fulfilled=const([]),text=const(""))))

    # Recheck literal semantic readings after every actual graph mutation.
    # This is deliberately separate from the writer and its scoring model.
    f["structure.recheck"]=function(["passage","memory","unit","facts"],bind([
        ("attempt",{"op":"attempt","value":call("document.recheck",passage,var("memory"),var("facts"))})],
        branch(get(var("attempt"),"/accepted"),bind([("checked",get(var("attempt"),"/value"))],record(
            valid=all_(get(unit,"/requiredEvidence"),"reference",call("document.supported",var("checked"),var("reference"))),passage=var("checked"))),
            record(valid=const(False),passage=passage,counterexample=var("attempt")))))
    previous=filter_(get(state,"/passages"),"passage",any_(compare("in",get(passage,"/id"),get(unit,"/dependsOn")),
        compare("eq",get(passage,"/id"),get(unit,"/parent")),compare("eq",call("document.position",get(state,"/outline/units"),get(passage,"/id")),integer("sub",var("position"),const(1)))))
    f["structure.revise-unit"]=function(["state","request"],bind([
        ("identity",at(get(state,"/dirty"),const(0))),
        ("position",call("document.position",get(state,"/outline/units"),var("identity"))),
        ("unit",at(get(state,"/outline/units"),var("position"))),
        ("old",selected(get(state,"/passages"),var("identity"))),
        ("old",branch(compare("eq",length(var("old")),const(0)),const(None),one(var("old"),"actual-revision-unit-identity"))),
        ("perspective",call("document.perspective",request,var("identity"),
            branch(compare("eq",var("old"),const(None)),get(request,"/narrativePerspective",None),get(var("old"),"/narrativePerspective",None)))),
        ("previous",previous),
        ("context_size",{"op":"fold","value":var("previous"),"itemName":"passage","initial":const(0),"body":integer("add",var("acc"),_bytes(get(passage,"/text")))}),
        ("context_bound",require(both(compare("le",length(var("previous")),const(limits["maximum_context_passages"])),compare("le",var("context_size"),const(limits["maximum_context_bytes"]))),const(True),"complete-literal-revision-context-without-truncation")),
        ("roots",_unique(concat(get(unit,"/references"),get(unit,"/requiredEvidence"),get(var("old"),"/references",[]),
            call("document.perspective-roots",get(state,"/memory"),var("perspective")),
            rows(var("previous"),"passage",concat(get(passage,"/references"),get(passage,"/created",[]))),_refs("assertions",get(request,"/protectedAssertions",[]))))),
        ("cut",call("document.cut",get(state,"/memory"),var("roots"),get(state,"/temporal"))),
        ("seed",_hash("owned-document-structural-revision/v1",record(seed=get(request,"/seed"),unit=var("identity"),round=get(state,"/round"),source=get(state,"/sourceMemory")))),
        ("local_request",merge(request,record(nativeMemory=get(var("cut"),"/memory"),memoryHandle=const(None),originalText=get(var("old"),"/text",None),
            narrativePerspective=var("perspective"),
            writingLocale=branch(compare("eq",get(request,"/writingLocale",None),const(None)),
                get(var("old"),"/writingLanguage/locale",None),get(request,"/writingLocale")),
            revisionEditSpans=get(var("old"),"/editableSpans",[]),
            nativeInputs=const({}),documentSource=const(None),documentPlan=const(None),seed=var("seed"),
            instruction=branch(get(state,"/scoped",False),get(request,"/instruction"),get(unit,"/instruction")),
            protectedSpans=get(var("old"),"/sourceGuards",[]),semanticProtectedSpans=const([]),permittedAmbiguities=get(var("old"),"/permissions",[]),
            realizationMode=branch(compare("eq",var("old"),const(None)),get(request,"/realizationMode"),const("learned")),
            documentContext=record(instruction=get(request,"/instruction"),unit=unit,sourceMemory=get(state,"/sourceMemory"),
                previous=map_(var("previous"),"passage",record(id=get(passage,"/id"),text=get(passage,"/text"))),
                navigation=map_(get(state,"/outline/units"),"unit",record(id=get(unit,"/id"),title=get(unit,"/title"),parent=get(unit,"/parent"))),
                pending=get(state,"/outline/obligations"),dependencySlice=get(var("cut"),"/references"),temporal=get(var("cut"),"/temporal"))))),
        ("generated",call("document.realize-passage",var("local_request"),get(state,"/factualContext",{}))),
        ("extent",require(compare("le",_bytes(get(var("generated"),"/text")),const(limits["maximum_passage_bytes"])),const(True),"actual-revised-passage-resource-extent")),
        ("temporal",call("document.temporal",get(state,"/temporal"),get(var("generated"),"/plan/temporal",[]))),
        ("global",call("narrative.apply",get(state,"/memory"),merge(get(var("generated"),"/plan"),record(temporal=var("temporal"))),get(request,"/protectedAssertions",[]))),
        ("created",filter_(call("document.references",get(var("global"),"/memory")),"reference",negate(compare("in",var("reference"),call("document.references",get(state,"/memory")))))),
        ("replacement",record(id=var("identity"),parent=get(unit,"/parent"),kind=get(unit,"/kind"),title=get(unit,"/title"),index=var("position"),
            narrativePerspective=var("perspective"),writingLanguage=get(var("generated"),"/writingLanguage",None),
            editableSpans=get(var("generated"),"/duplexSemantics/selection",[]),
            text=get(var("generated"),"/text"),semantic=get(var("generated"),"/duplexSemantics/semantic"),permissions=get(var("generated"),"/duplexSemantics/permissions"),
            references=get(var("cut"),"/references"),created=_unique(concat(get(var("old"),"/created",[]),var("created"))),plan=get(var("generated"),"/plan"),
            causalTrace=var("global"),contextDigest=get(var("cut"),"/digest"),seed=var("seed"),originSpan=get(var("old"),"/originSpan",None),
            sourceGuards=filter_(get(var("generated"),"/duplexSemantics/protected"),"guard",compare("ne",get(guard,"/guardId",None),const(None))),
            revisionHistory=concat(get(var("old"),"/revisionHistory",[]),array(record(revision=get(var("generated"),"/revision"),
                semanticRepairs=get(var("generated"),"/duplexSemantics/repairs"),sourceText=get(var("old"),"/text",None),targetText=get(var("generated"),"/text")))))),
        ("passages",concat(filter_(get(state,"/passages"),"passage",compare("ne",get(passage,"/id"),var("identity"))),array(var("replacement")))),
        ("checks",map_(var("passages"),"passage",call("structure.recheck",passage,get(var("global"),"/memory"),
            at(get(state,"/outline/units"),call("document.position",get(state,"/outline/units"),get(passage,"/id"))),get(state,"/factualContext",{})))),
        ("invalid",map_(filter_(var("checks"),"check",negate(get(var("check"),"/valid"))),"check",get(var("check"),"/passage/id"))),
        ("dependent",branch(compare("eq",get(var("old"),"/text",None),get(var("replacement"),"/text")),const([]),map_(filter_(get(state,"/outline/units"),"unit",
            compare("in",var("identity"),get(unit,"/dependsOn"))),"unit",get(unit,"/id")))),
        ("scoped",get(state,"/scoped",False)),
        ("invalid",require(branch(var("scoped"),all_(var("invalid"),"id",compare("in",var("id"),get(state,"/editablePassages"))),const(True)),
            var("invalid"),"selected-revision-would-invalidate-unselected-content")),
        ("dirty",_unique(concat(filter_(get(state,"/dirty"),"id",compare("ne",var("id"),var("identity"))),var("invalid"),
            branch(var("scoped"),filter_(var("dependent"),"id",compare("in",var("id"),get(state,"/editablePassages"))),var("dependent"))))),
        ("dirty",map_(filter_(get(state,"/outline/units"),"unit",compare("in",get(unit,"/id"),var("dirty"))),"unit",get(unit,"/id"))),
        ("passages",map_(var("checks"),"check",get(var("check"),"/passage"))),
        ("identity",_hash("owned-structural-revision-state/v1",record(memory=get(var("global"),"/memory"),passages=map_(var("passages"),"passage",record(
            id=get(passage,"/id"),text=get(passage,"/text"),narrativePerspective=get(passage,"/narrativePerspective",None))),dirty=var("dirty")))),
        ("progress",require(negate(compare("in",var("identity"),get(state,"/history"))),const(True),"structural-revision-repeated-unresolved-state")),
    ],merge(state,record(memory=get(var("global"),"/memory"),temporal=var("temporal"),passages=var("passages"),dirty=var("dirty"),
        history=concat(get(state,"/history"),array(var("identity"))),round=integer("add",get(state,"/round"),const(1))))))

    # The final packing is literal. No neural pass rewrites retained prose.
    f["structure.pack"]=function(["state"],get({"op":"fold","value":get(state,"/outline/units"),"itemName":"unit",
        "initial":record(text=const(""),passages=const([])),"body":bind([
            ("passage",current(get(unit,"/id"))),
            ("gap",branch(compare("eq",length(get(var("acc"),"/passages")),const(0)),const(""),const("\n\n"))),
            ("start",integer("add",length(get(var("acc"),"/text")),length(var("gap"))))],
            record(text=concat(get(var("acc"),"/text"),var("gap"),get(passage,"/text")),passages=concat(get(var("acc"),"/passages"),array(merge(passage,
                record(index=length(get(var("acc"),"/passages")),start=var("start"),end=integer("add",var("start"),length(get(passage,"/text"))),
                    parent=get(unit,"/parent"),title=get(unit,"/title"),kind=get(unit,"/kind")))))))},""))
    f["structure.guard-pieces"]=function(["state","packed"],concat(
        rows(get(var("packed"),"/passages"),"passage",map_(get(passage,"/sourceGuards",[]),"guard",merge(guard,record(
            start=integer("add",get(passage,"/start"),get(guard,"/start")),end=integer("add",get(passage,"/start"),get(guard,"/end")))))),
        rows({"op":"range","start":const(1),"end":length(get(state,"/sourceDocument/passages"))},"sourceIndex",bind([
            ("left",at(get(state,"/sourceDocument/passages"),integer("sub",var("sourceIndex"),const(1)))),
            ("right",at(get(state,"/sourceDocument/passages"),var("sourceIndex"))),
            ("leftPosition",call("document.position",get(state,"/outline/units"),get(var("left"),"/id"))),
            ("rightPosition",call("document.position",get(state,"/outline/units"),get(var("right"),"/id")))],
            branch(both(compare("ge",var("leftPosition"),const(0)),compare("eq",var("rightPosition"),integer("add",var("leftPosition"),const(1)))),
                bind([("target",at(get(var("packed"),"/passages"),var("leftPosition")))],
                    map_(filter_(get(state,"/guards"),"guard",any_(both(compare("lt",get(guard,"/start"),get(var("right"),"/start")),compare("gt",get(guard,"/end"),get(var("left"),"/end"))),
                        both(compare("eq",get(guard,"/start"),get(guard,"/end")),compare("ge",get(guard,"/start"),get(var("left"),"/end")),compare("lt",get(guard,"/start"),get(var("right"),"/start"))))),"guard",bind([
                        ("a",branch(compare("gt",get(guard,"/start"),get(var("left"),"/end")),get(guard,"/start"),get(var("left"),"/end"))),
                        ("b",branch(compare("lt",get(guard,"/end"),get(var("right"),"/start")),get(guard,"/end"),get(var("right"),"/start"))),
                        ("delta",integer("sub",get(var("target"),"/end"),get(var("left"),"/end")))],record(guardId=get(guard,"/guardId"),originalStart=var("a"),originalEnd=var("b"),
                            start=integer("add",var("a"),var("delta")),end=integer("add",var("b"),var("delta")),source=text_slice(get(state,"/sourceDocument/text"),var("a"),var("b")))))),const([]))))))
    f["structure.protected"]=function(["state","packed"],bind([("pieces",call("structure.guard-pieces",state,var("packed")))],map_(get(state,"/guards"),"guard",bind([
        ("parts",{"op":"sort","order":"numeric","value":filter_(var("pieces"),"piece",compare("eq",get(var("piece"),"/guardId"),get(guard,"/guardId"))),"key":get(var("item"),"/originalStart")}),
        ("present",require(compare("gt",length(var("parts")),const(0)),const(True),"protected-source-span-was-removed")),
        ("verified",{"op":"fold","value":var("parts"),"itemName":"piece","initial":record(source=get(guard,"/start"),target=get(at(var("parts"),const(0)),"/start")),
            "body":require(both(compare("eq",get(var("piece"),"/originalStart"),get(var("acc"),"/source")),compare("eq",get(var("piece"),"/start"),get(var("acc"),"/target")),
                compare("eq",get(var("piece"),"/source"),text_slice(get(var("packed"),"/text"),get(var("piece"),"/start"),get(var("piece"),"/end")))),
                record(source=get(var("piece"),"/originalEnd"),target=get(var("piece"),"/end")),"protected-span-literal-or-cross-unit-order-changed")})],
        require(compare("eq",get(var("verified"),"/source"),get(guard,"/end")),merge(guard,record(start=get(at(var("parts"),const(0)),"/start"),end=get(var("verified"),"/target"))),
            "complete-protected-source-scalar-coverage")))))
    f["structure.finish"]=function(["state"],bind([
        ("packed",call("structure.pack",state)),
        ("protected",call("structure.protected",state,var("packed"))),
        ("extent",require(compare("le",_bytes(get(var("packed"),"/text")),const(limits["maximum_document_bytes"])),const(True),"complete-revised-document-byte-profile")),
        ("passages",map_(get(var("packed"),"/passages"),"passage",call("document.recheck",passage,get(state,"/memory"),get(state,"/factualContext",{})))),
        ("required",require(all_(get(state,"/outline/units"),"unit",all_(get(unit,"/requiredEvidence"),"reference",call("document.supported",
            at(var("passages"),call("document.position",get(state,"/outline/units"),get(unit,"/id"))),var("reference")))),const(True),"all-target-document-evidence-obligations")),
        ("obligations",require(all_(get(state,"/outline/obligations"),"obligation",all_(get(var("obligation"),"/requiredEvidence"),"reference",compare("gt",length(filter_(var("passages"),"passage",both(
            compare("ge",get(passage,"/index"),call("document.position",get(state,"/outline/units"),get(var("obligation"),"/openedAt"))),
            compare("le",get(passage,"/index"),call("document.position",get(state,"/outline/units"),get(var("obligation"),"/dueAt"))),call("document.supported",passage,var("reference"))))),const(0)))),const(True),"reordered-document-obligations-keep-their-actual-deadlines")),
    ],merge(state,record(text=get(var("packed"),"/text"),passages=var("passages"),protected=var("protected"),cursor=length(get(state,"/outline/units")),
        pending=const([]),fulfilled=get(state,"/outline/obligations"),correspondence=concat(map_(var("passages"),"passage",record(unit=get(passage,"/id"),
            source=get(passage,"/originSpan",None),target=array(get(passage,"/start"),get(passage,"/end")),
            kind=branch(compare("eq",get(passage,"/originSpan",None),const(None)),const("inserted"),
                branch(compare("eq",get(passage,"/text"),text_slice(get(state,"/sourceDocument/text"),get(passage,"/originSpan/0"),get(passage,"/originSpan/1"))),const("unchanged-or-moved"),const("revised"))),
            references=get(passage,"/references"),revisionHistory=get(passage,"/revisionHistory",[]))),
            map_(filter_(get(state,"/sourceDocument/passages"),"passage",negate(compare("in",get(passage,"/id"),
                map_(var("passages"),"target",get(var("target"),"/id"))))),"passage",record(unit=get(passage,"/id"),
                source=array(get(passage,"/start"),get(passage,"/end")),target=const(None),kind=const("deleted"),
                references=get(passage,"/references",[]),revisionHistory=const([]))))))))
    f["structure.step"]=function(["state","request"],bind([
        ("next",branch(compare("eq",length(get(state,"/dirty")),const(0)),state,call("structure.revise-unit",state,request)))],
        branch(compare("eq",length(get(var("next"),"/dirty")),const(0)),call("structure.finish",var("next")),var("next"))))
    return f
