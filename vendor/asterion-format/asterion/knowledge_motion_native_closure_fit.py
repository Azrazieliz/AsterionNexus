"""Acquire complete native Motion observation/closure bindings from evidence.

Every category is supported by actual source observations in independent work
partitions. A missing category stays unresolved; it is never declared absent
because a reconstruction happened not to observe it. Tolerances are frozen by
the independently calibrated acquisition policy, not fitted to hide a seam.
"""
from __future__ import annotations

from .knowledge_providers import C,V,A,Z,Q,R,L,T,At,List,Call,Map,Filter,Fold,Len,Merge,Concat,Both,Require,Range,Entries,Obj,finite,fail
from .knowledge_motion_closure import CATEGORIES,closure_functions
from .knowledge_motion import _rational
from .owned.knowledge_reconstruction_native import G,All,Unique,Flat,Sum


def closure_fit_functions(policy):
    calibration=policy.get("closureCalibration")
    if not isinstance(calibration,dict) or set(calibration)!=CATEGORIES:
        fail("unacquired_motion_closure","Native Motion acquisition needs calibrated fidelity for all nine closure categories")
    for category,settings in calibration.items():
        for key in ("absoluteTolerance","relativeTolerance"):
            if finite(settings[key])<0:
                fail("invalid_motion_closure_calibration","Actual independent closure tolerances must be nonnegative",category=category,field=key)
    f={};closure_functions(f)
    from .knowledge_motion_applicability import applicability_functions
    f.update(applicability_functions())
    define=lambda name,args,body:f.update({"motion.acquire."+name:{"parameters":args,"body":body}})
    call=lambda name,*args:Call("motion.acquire."+name,*args)
    rule=V("rule");kind=G(rule,"/operator")
    aliases={"phase":["phase"],"pose":["numeric","exact"],"velocity":["numeric"],"contact":["numeric","exact","events"],
        "topology":["exact"],"opacity":["numeric"],"material":["numeric","exact"],"events":["events","exact"],"conservation":["conservation"]}
    # Source selectors and consumer selectors are retained separately. The
    # former always address the original measured construction; the latter are
    # meanings learned across compatible independently produced constructions.
    observed=lambda side:{"op":"get","value":G(V("row"),"/observation"),"path":G(V("row"),"/sourceBinding/"+side+"Path")}
    owned_fields=Obj(Filter(Entries(rule),Q("in",At(V("item"),C(0)),C(["id","category","operator","units","frame","selector","ledgerSelector",
        "modulus","keyPaths","phasePath","channels","retarget"]))))
    # The acquired predicate is gated by actual known observations before it
    # can declare a domain inapplicable. Its false branch must also be backed
    # by explicit original applicability evidence in independent source works.
    present_boundary=Both(*[Q("in",G(V(side),"/status",None),C(["known","observed"])) for side in ("left","right")])
    present_ledger=Q("in",G(V("ledger"),"/status",None),C(["known","observed"]))
    scoped_applicability=R(**{"op":C("if"),"condition":T(Q("eq",kind,C("conservation")),C(present_ledger),C(present_boundary)),
        "then":G(rule,"/applicability",{"op":"const","value":True}),"else":C({"op":"const","value":None})})
    effective=Merge(owned_fields,R(absoluteTolerance=G(V("tolerance"),"/absoluteTolerance"),relativeTolerance=G(V("tolerance"),"/relativeTolerance"),
        applicability=scoped_applicability))
    numeric=Call("motion.closure.numeric",G(V("left"),"/value"),G(V("right"),"/value"),G(rule,"/absoluteTolerance"),G(rule,"/relativeTolerance"),C([]))
    phase=L([("distance",Call("motion.closure.phase-distance",G(V("left"),"/value"),G(V("right"),"/value"),G(rule,"/modulus")))],
        R(complete=C(True),passed=Q("le",V("distance"),G(rule,"/absoluteTolerance")),distance=V("distance")))
    exact=R(complete=C(True),passed=Q("eq",G(V("left"),"/value"),G(V("right"),"/value")))
    events=Call("motion.closure.events",G(V("left"),"/value"),G(V("right"),"/value"),rule)
    flux=Call("motion.closure.conservation",G(V("ledger"),"/value"),rule,V("start"),V("end"))
    comparison=T(Q("eq",kind,C("numeric")),numeric,T(Q("eq",kind,C("phase")),phase,T(Q("eq",kind,C("exact")),exact,
        T(Q("eq",kind,C("events")),events,Require(Q("eq",kind,C("conservation")),flux,"actual-native-source-closure-operator")))))
    boundary_scope=Both(*[Both(Q("in",G(V(side),"/status"),C(["known","observed"])),Q("eq",G(V(side),"/units"),G(rule,"/units")),
        Q("eq",G(V(side),"/frame"),G(rule,"/frame"))) for side in ("left","right")])
    ledger_scope=Both(Q("in",G(V("ledger"),"/status"),C(["known","observed"])),Q("eq",G(V("ledger"),"/units"),G(rule,"/units")),Q("eq",G(V("ledger"),"/frame"),G(rule,"/frame")))
    define("check",["row"],L([("rule",G(V("row"),"/requirement")),("category",G(rule,"/category")),
        ("tolerance",At(C(calibration),V("category"))),("rule",effective),
        ("left",T(Q("eq",kind,C("conservation")),C(None),observed("start"))),
        ("right",T(Q("eq",kind,C("conservation")),C(None),observed("end"))),
        ("ledger",T(Q("eq",kind,C("conservation")),observed("ledger"),C(None))),
        ("start",_rational(G(V("row"),"/observation/clock/start"))),("end",_rational(G(V("row"),"/observation/clock/end"))),
        ("scope",Require(Both(Q("in",kind,At(C(aliases),V("category"))),Q("gt",Len(G(rule,"/id")),C(0)),
            Q("eq",G(V("row"),"/observation/clock/units"),C("s")),Q("gt",V("end"),V("start")),
            Q("eq",G(V("row"),"/observationBinding/requirement"),G(rule,"/id")),
            T(Q("eq",kind,C("conservation")),ledger_scope,boundary_scope)),C(True),"actual-source-closure-scope-and-calibrated-category")),
        ("applicable",Call("motion.acquire.applicability",G(rule,"/applicability"),R(rule=rule,left=V("left"),right=V("right"),ledger=V("ledger"),observation=G(V("row"),"/observation")))),
        ("applicabilitySupport",Require(Both(Q("in",V("applicable"),C([True,False])),T(V("applicable"),C(True),Both(
            Q("eq",G(V("row"),"/applicabilityEvidence/schema",None),C("asterion.motion-original-applicability/1")),
            Q("in",G(V("row"),"/applicabilityEvidence/status",None),C(["known","observed"])),
            Q("eq",G(V("row"),"/applicabilityEvidence/value",None),C(False)),
            Q("gt",Len(G(V("row"),"/applicabilityEvidence/basis",[])),C(0))))),C(True),"inapplicability-needs-explicit-original-evidence-not-missing-state")),
        ("measured",T(V("applicable"),comparison,R(complete=C(True),passed=C(True),applicable=C(False),
            applicabilityEvidence=G(V("row"),"/applicabilityEvidence"))))],Require(Both(G(V("measured"),"/complete"),G(V("measured"),"/passed"),
            T(Both(V("applicable"),Q("eq",kind,C("numeric"))),Q("gt",G(V("measured"),"/compared"),C(0)),C(True))),
            R(rule=rule,binding=G(V("row"),"/observationBinding"),comparison=V("measured"),sourceWork=G(V("row"),"/sourceWork"),
                sourceRoots=G(V("row"),"/sourceRoots"),partition=G(V("row"),"/partition"),extraction=G(V("row"),"/extraction",None)),
            "independent-source-observation-does-not-support-this-closure-obligation")))
    group=L([("samples",Filter(V("checks"),Q("eq",G(V("item"),"/rule/id"),V("identity")))),
        ("fit",Filter(V("samples"),Q("eq",G(V("item"),"/partition"),C("fit")))),
        ("selection",Filter(V("samples"),Q("eq",G(V("item"),"/partition"),C("selection")))),
        ("first",At(V("samples"),C(0)))],Require(Both(
            Q("ge",Len(Unique(Map(V("fit"),G(V("item"),"/sourceWork")))),C(policy["minimumFitWorks"])),
            Q("ge",Len(Unique(Map(V("selection"),G(V("item"),"/sourceWork")))),C(policy["minimumSelectionWorks"])),
            All(V("samples"),Both(Q("eq",G(V("item"),"/rule"),G(V("first"),"/rule")),Q("eq",G(V("item"),"/binding"),G(V("first"),"/binding"))))),
            R(rule=G(V("first"),"/rule"),binding=G(V("first"),"/binding"),support=V("samples")),
            "each-Motion-obligation-needs-consistent-independent-source-work-support"))
    define("closure",["rows"],L([("checks",Map(V("rows"),call("check",V("item")))),
        ("identities",Unique(Map(V("checks"),G(V("item"),"/rule/id")))),("groups",Map(V("identities"),group,"identity")),
        ("categories",Unique(Map(V("groups"),G(V("item"),"/rule/category"))))],
        Require(Both(Q("eq",Len(V("categories")),C(len(CATEGORIES))),All(C(sorted(CATEGORIES)),Q("in",V("item"),V("categories")))),
            R(schema=C("asterion.motion-closure/1"),requirements=Map(V("groups"),G(V("item"),"/rule")),
                observationBindings=Map(V("groups"),G(V("item"),"/binding")),evidence=Call("fit.roots",V("rows")),
                acquisition=R(sourceComparisons=V("groups"),calibration=C(policy["calibration"]),
                    tolerancesFittedToHideResiduals=C(False),missingCategoriesDeclaredInapplicable=C(False),independentProductionAcceptance=C(False))),
            "all-nine-actual-Motion-closure-categories-require-source-support")))
    # Numerical observations are recomputed by the native interval kernel over
    # the complete original retained path. A common program alone is not a
    # competence witness, and uncertain integrals cannot pass on their centers.
    ledger_rule=R(units=G(V("declaration"),"/units"),frame=G(V("declaration"),"/frame"),
        channels=Map(G(V("declaration"),"/channels"),R(id=G(V("item"),"/id"),kind=G(V("item"),"/kind"))),
        absoluteTolerance=C(calibration["conservation"]["absoluteTolerance"]),
        relativeTolerance=C(calibration["conservation"]["relativeTolerance"]))
    ledger_check=L([
        ("measured",At(At(G(V("actual"),"/observations/ledgers/byDriver"),G(V("row"),"/driver")),G(V("declaration"),"/id"))),
        ("same",Require(Both(Q("eq",G(V("measured"),"/status"),C("known")),
            Q("eq",G(V("measured"),"/sourceLaw"),V("declaration"))),C(True),"actual-source-ledger-matches-its-owned-equation-program")),
        ("comparison",T(Q("in",G(V("declaration"),"/id"),G(V("scope"),"/conservedQuantityIds")),
            Call("motion.closure.conservation",G(V("measured"),"/value"),ledger_rule,V("start"),V("end")),
            R(complete=C(True),passed=C(True),conservationClaim=C(False),scope=C("actual-source-quantity-measured;original-scope-does-not-claim-conservation"))))],
        Require(Both(G(V("comparison"),"/complete"),G(V("comparison"),"/passed")),
            R(quantity=G(V("declaration"),"/id"),comparison=V("comparison")),"independent-original-source-conservation-residual"))
    event_boundaries=Both(
        Q("eq",G(At(G(V("actual"),"/observations/startByDriver"),G(V("row"),"/driver")),"/events/status",None),C("known")),
        Q("eq",G(At(G(V("actual"),"/observations/endByDriver"),G(V("row"),"/driver")),"/events/status",None),C("known")))
    define("observer-check",["row"],L([
        ("plan",G(V("row"),"/observationPlan")),("actual",G(V("row"),"/actualObserver")),
        ("start",_rational(G(V("actual"),"/clock/start"))),("end",_rational(G(V("actual"),"/clock/end"))),
        ("scope",G(V("row"),"/observerScope")),
        ("same",Require(Both(
            Q("eq",G(V("actual"),"/schema"),C("asterion.motion-source-observer-evaluation/1")),
            Q("eq",G(V("actual"),"/equationDigest"),{"op":"digest","domain":"actual-Motion-source-observer-program/v1","value":V("plan")}),
            Q("eq",G(V("actual"),"/source/sourceWork"),G(V("row"),"/sourceWork")),
            Q("eq",G(V("actual"),"/source/root"),G(V("row"),"/extraction/sourceRoot")),
            Q("eq",G(V("actual"),"/nativeNumerics"),C(policy["observationNumerics"])),
            Q("gt",V("end"),V("start")),Q("eq",G(V("actual"),"/clock/units"),C("s")),
            Q("eq",G(V("scope"),"/schema"),C("asterion.motion-original-observation-scope/1")),
            Q("eq",G(V("scope"),"/complete"),C(True)),
            Q("eq",G(V("scope"),"/quantityIds"),Map(G(V("plan"),"/ledgers"),G(V("item"),"/id"))),
            Q("eq",Len(Unique(G(V("scope"),"/conservedQuantityIds"))),Len(G(V("scope"),"/conservedQuantityIds"))),
            All(G(V("scope"),"/conservedQuantityIds"),Q("in",V("item"),G(V("scope"),"/quantityIds"))),
            Q("eq",G(V("scope"),"/eventIds",None),T(Q("eq",G(V("plan"),"/events",None),C(None)),C(None),Map(G(V("plan"),"/events"),G(V("item"),"/id"))))),
            C(True),"original-complete-observation-scope-and-actual-native-equation-evaluation")),
        ("ledgers",Map(G(V("plan"),"/ledgers"),ledger_check,"declaration"))],
        Require(T(Q("eq",G(V("plan"),"/events",None),C(None)),C(True),event_boundaries),
            R(sourceWork=G(V("row"),"/sourceWork"),partition=G(V("row"),"/partition"),ledgerChecks=V("ledgers"),
                eventTimelines=G(V("actual"),"/observations/eventTimelines"),source=G(V("actual"),"/source"),
                independentProductionAcceptance=C(False)),"source-event-boundaries-must-be-actually-resolved")))
    # A missing event observer remains missing. An explicitly empty complete
    # source inventory is different evidence and is retained as such.
    define("observer",["rows"],L([("plan",G(At(V("rows"),C(0)),"/observationPlan")),
        ("fit",Filter(V("rows"),Q("eq",G(V("item"),"/partition"),C("fit")))),
        ("selection",Filter(V("rows"),Q("eq",G(V("item"),"/partition"),C("selection")))),
        ("checks",Map(V("rows"),call("observer-check",V("item"))))],
        Require(Both(Q("eq",G(V("plan"),"/schema"),C("asterion.motion-observation-plan/1")),
            Q("eq",G(V("plan"),"/coordinateScope"),C("source-role-local")),Q("gt",Len(G(V("plan"),"/evidence")),C(0)),
            Q("ge",Len(Call("fit.works",V("fit"))),C(policy["minimumFitWorks"])),
            Q("ge",Len(Call("fit.works",V("selection"))),C(policy["minimumSelectionWorks"])),
            All(V("rows"),Both(Q("eq",G(V("item"),"/observationPlan"),V("plan")),
                Q("in",G(V("item"),"/extraction/kind"),C(["actual-original-or-signed-native-measurement","actual-source-receiving-solver-observations"]))))),
            Merge(V("plan"),R(acquisition=R(sourceComparisons=V("checks"),calibration=C(policy["calibration"]),
                evaluatedOnActualOriginalPaths=C(True),unresolvedEventsPreserved=C(True),independentProductionAcceptance=C(False)))),
            "independent-original-operational-observer-equations-required")))
    return f
