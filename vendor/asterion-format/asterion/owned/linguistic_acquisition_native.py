"""Phone-native linguistic induction from attributed original-text windows.

Owned observers supply inferred syntax, lemma and feature correspondences.
The acquisition operation reads actual originals, replaces every proposed
surface with those bytes, induces executable rules and evaluates independent
source works. Its results require the ordinary independent evolution gate.
"""
from __future__ import annotations

from copy import deepcopy
from ..knowledge_providers import C,V,I,A,Z,Q,R,L,T,At,List,Call,Map,Filter,Fold,Len,Merge,Concat,Both,Require,Range,Program,finite,fail
from .knowledge_reconstruction_native import G,All,Unique,Flat,reconstruction_contract
from .production_native import resource_functions,native_invocation


def linguistic_policy(value):
    if not isinstance(value,dict):
        fail("unacquired_linguistic_policy","Native grammar/morphology acquisition requires its evidence and resource policy")
    policy=deepcopy(value)
    for key in ("maximumSources","maximumSourceBytes","maximumObservations"):
        if type(policy.get(key)) is not int or policy[key]<=0:
            fail("invalid_linguistic_policy","Linguistic acquisition extent must be an actual positive integer",field=key)
    for family,keys in (("grammar",("maximumObservations","minimumFitWorks","minimumSelectionWorks","maximumRules","maximumLexemes","costScale")),
                        ("morphology",("maximumObservations","minimumFitWorks","minimumSelectionWorks","maximumRules","minimumStemCharacters","minimumDistinctLemmas"))):
        values=policy.get(family)
        if not isinstance(values,dict):
            fail("invalid_linguistic_policy","Actual linguistic induction branch policy is required",family=family)
        for key in keys:
            if type(values.get(key)) is not int or values[key]<=0:
                fail("invalid_linguistic_policy","Positive complete linguistic induction bound required",family=family,field=key)
        if not 0<=finite(values["minimumSelectionExactFraction"])<=1:
            fail("invalid_linguistic_policy","Independent linguistic agreement fraction lies outside its domain")
    for key in ("maximumNodes","maximumStatesPerNode","maximumCombinations","maximumSegments","maximumTextBytes"):
        if type(policy["grammar"]["grammarLimits"].get(key)) is not int or policy["grammar"]["grammarLimits"][key]<=0:
            fail("invalid_linguistic_policy","Actual admitted grammar needs its complete execution limits",field=key)
    if policy["morphology"]["minimumDistinctLemmas"]<2:
        fail("invalid_linguistic_policy","Productive morphology must be supported by different actual lemmas")
    locale_groups=policy.get("localeGroups",{})
    if (not isinstance(locale_groups,dict) or any(not isinstance(locale,str) or not locale or not isinstance(language,str) or not language
            for locale,language in locale_groups.items()) or len(locale_groups)>policy["maximumObservations"]):
        fail("invalid_linguistic_policy","Locale-separated acquisition needs bounded exact locale and model-language identities")
    calibration=policy.get("calibration",{})
    if calibration.get("independent") is not True or not calibration.get("evidence") or not calibration.get("revision"):
        fail("unavailable_linguistic_calibration","Native linguistic acquisition admission needs its independent calibration lineage")
    return policy


def compile_linguistic_acquisition(namespace,plan,operations):
    policy=linguistic_policy(plan["linguistic_policy"])
    locales=policy.get("localeGroups",{})
    functions=resource_functions()
    def define(name,args,body):functions[name]={"parameters":args,"body":body}
    decode=operations[plan["entries"]["text_decode"]]
    slice_=lambda value,start,end:{"op":"text.slice","value":value,"start":start,"end":end}
    actual_text=slice_(V("text"),G(V("row"),"/sourceSpan/0"),G(V("row"),"/sourceSpan/1"))
    known_language=T(Q("eq",Len(C(locales)),C(0)),C(None),
        At(C(locales),Require(Q("in",V("locale"),{"op":"keys","value":C(locales)}),V("locale"),"exact-admitted-alignment-locale")))
    lexical_matches=T(Q("eq",V("kind"),C("grammar")),All(G(V("row"),"/tree/nodes"),
        T(Q("eq",G(V("item"),"/lexeme"),C(None)),C(True),Q("eq",G(V("item"),"/language"),V("language")))),
        Q("eq",G(V("row"),"/language"),V("language")))
    define("language.row",["row","source","text","kind","observer","locale"],L([
        ("surface",actual_text),
        ("language",known_language),
        ("roots",Unique(Concat(List(G(V("source"),"/root")),G(V("row"),"/sourceRoots",[]))))],Require(Both(
            Q("in",G(V("row"),"/partition"),C(["fit","selection"])),
            Q("gt",Len(G(V("row"),"/sourceWork")),C(0)),Q("gt",Len(G(V("row"),"/id")),C(0)),
            Q("in",G(V("row"),"/sourceWork"),G(V("source"),"/groups",G(G(V("source"),"/provenance",{}),"/groups",[]))),
            All(V("roots"),Q("in",V("item"),Map(I("/evidence"),G(V("item"),"/root")))),
            Q("gt",Len(V("surface")),C(0)),T(Q("eq",V("language"),C(None)),C(True),lexical_matches)),
        Merge(V("row"),T(Q("eq",V("kind"),C("grammar")),R(text=V("surface")),R(surface=V("surface"))),
            R(sourceRoots=V("roots"),sourceSha256=G(V("source"),"/sha256"),extractorRevision=V("observer"),
                epistemic=C("owned-inferred-alignment-of-actual-original-text"),acquisitionLocale=V("locale"))),"actual-source-bound-linguistic-correspondence")))
    observed=Filter(G(G(V("source"),"/native",{}),"/observations",[]),
        Q("ne",G(G(V("item"),"/native",{}),"/linguisticEvidence",None),C(None)))
    observation_rows=Flat(Map(V("observations"),L([("alignment",G(V("observation"),"/native/linguisticEvidence"))],
        Require(Both(Q("eq",G(V("observation"),"/claimsCanonicalTruth"),C(False)),
            Q("eq",G(V("observation"),"/epistemic"),C("owned-inferred-from-observed-source")),
            Q("eq",G(V("alignment"),"/schema"),C("asterion.aligned-linguistic-evidence/1")),
            Q("eq",G(V("alignment"),"/sourceSha256"),G(V("source"),"/sha256")),
            Q("gt",Len(G(V("observation"),"/sourceRevision")),C(0))),
            Concat(Map(G(V("alignment"),"/grammar",[]),R(kind=C("grammar"),value=Call("language.row",V("row"),V("source"),V("text"),C("grammar"),
                G(V("observation"),"/sourceRevision"),G(V("alignment"),"/locale",C(None)))),"row"),
                Map(G(V("alignment"),"/morphology",[]),R(kind=C("morphology"),value=Call("language.row",V("row"),V("source"),V("text"),C("morphology"),
                    G(V("observation"),"/sourceRevision"),G(V("alignment"),"/locale",C(None)))),"row")),
            "actual-owned-linguistic-alignment-lineage")),"observation"))
    define("language.source",["source"],L([("observations",observed)],T(Q("eq",Len(V("observations")),C(0)),C([]),L([
        ("descriptor",G(V("source"),"/native/nativeResource/descriptor")),
        ("bounded",Require(Both(Q("eq",G(V("descriptor"),"/sha256"),G(V("source"),"/sha256")),
            Q("le",G(V("descriptor"),"/size"),C(policy["maximumSourceBytes"]))),C(True),"bounded-actual-linguistic-original")),
        ("read",Call("read_resource_bounded",G(V("source"),"/native/nativeResource/source"),C(policy["maximumSourceBytes"]))),
        ("bound",Require(Both(Q("eq",G(V("read"),"/metadata/size"),G(V("descriptor"),"/size")),
            Q("eq",{"op":"bytes.sha256","bytes":G(V("read"),"/bytes")},G(V("source"),"/sha256"))),C(True),"unchanged-original-linguistic-bytes")),
        ("text",G(native_invocation(namespace,decode,R(bytes=G(V("read"),"/bytes"))),"/result/text"))],observation_rows))))
    empty=R(state=C("unresolved"),reason=C("no-independent-aligned-original-text"))
    grammar_rows=Map(Filter(V("rows"),Q("eq",G(V("item"),"/kind"),C("grammar"))),G(V("item"),"/value"))
    morphology_rows=Map(Filter(V("rows"),Q("eq",G(V("item"),"/kind"),C("morphology"))),G(V("item"),"/value"))
    define("language.envelope",["kind","value","observations"],R(schema=C("asterion.native-fitted-knowledge/1"),derivative=C("E07"),kind=V("kind"),value=V("value"),
        sourceScope=R(sourceRoots=Unique(Flat(Map(V("observations"),G(V("item"),"/sourceRoots")))),
            sourceWorks=Unique(Map(V("observations"),G(V("item"),"/sourceWork"))),extractorRevisions=Unique(Map(V("observations"),G(V("item"),"/extractorRevision")))),
        uncertainty=C([{"scope":"linguistic semantics and editorial quality","status":"independent-acceptance-required"}]),independentlyAccepted=C(False)))
    if locales:
        def sufficient(rows, family):
            return Both(*[Q("ge",Len(Unique(Map(Filter(rows,Q("eq",G(V("item"),"/partition"),C(partition))),
                G(V("item"),"/sourceWork")))),C(policy[family][key]))
                for partition,key in (("fit","minimumFitWorks"),("selection","minimumSelectionWorks"))])
        define("language.fit-locale",["scopeRows","locale"],L([
            ("rows",Filter(V("scopeRows"),Q("eq",G(V("item"),"/value/acquisitionLocale"),V("locale")))),
            ("grammarRows",grammar_rows),("morphologyRows",morphology_rows),
            ("grammar",T(sufficient(V("grammarRows"),"grammar"),
                {"op":"text.acquire-grammar","observations":V("grammarRows"),"policy":C(policy["grammar"])},empty)),
            ("morphology",T(sufficient(V("morphologyRows"),"morphology"),
                {"op":"text.acquire-morphology","observations":V("morphologyRows"),"policy":C(policy["morphology"])},empty)),
        ],R(locale=V("locale"),grammar=V("grammar"),morphology=V("morphology"),fitted=Flat(List(
            T(Q("eq",G(V("grammar"),"/state"),C("fitted")),
                List(List(Concat(C("language.grammar/"),V("locale")),
                    Merge(Call("language.envelope",C("synchronous-grammar"),G(V("grammar"),"/grammar"),V("grammarRows")),R(locale=V("locale"))))),C([])),
            T(Q("eq",G(V("morphology"),"/state"),C("fitted")),
                List(List(Concat(C("language.morphology/"),V("locale")),
                    Merge(Call("language.envelope",C("productive-morphology"),G(V("morphology"),"/morphology"),V("morphologyRows")),R(locale=V("locale"))))),C([])))))))
        return Program(L([
            ("bounded",Require(Q("le",Len(I("/evidence")),C(policy["maximumSources"])),C(True),"bounded-linguistic-source-frontier")),
            ("rows",Flat(Map(I("/evidence"),Call("language.source",V("item"))))),
            ("rowBound",Require(Q("le",Len(V("rows")),C(policy["maximumObservations"])),C(True),"bounded-actual-linguistic-observations")),
            ("localeFits",Map(C(sorted(locales)),Call("language.fit-locale",V("rows"),V("item")))),
            ("fits",{"op":"object","entries":Flat(Map(V("localeFits"),G(V("item"),"/fitted")))}),
        ],R(fittedKnowledge=V("fits"),derivative=C("E07"),evidence=Map(I("/evidence"),G(V("item"),"/root")),
            uncertainty=Map(V("localeFits"),R(scope=C("locale-separated linguistic induction"),locale=G(V("item"),"/locale"),
                grammar=G(V("item"),"/grammar"),morphology=G(V("item"),"/morphology"),independentlyAccepted=C(False))),
            state=T(Q("gt",Len({"op":"keys","value":V("fits")}),C(0)),C("fitted-unaccepted-native-knowledge"),C("missing-independent-native-evidence")),
            sourceRevision=I("/revision"),canonicalWrite=C(False),acquisitionPerformed=C(False))),functions)
    body=L([("bounded",Require(Q("le",Len(I("/evidence")),C(policy["maximumSources"])),C(True),"bounded-linguistic-source-frontier")),
        ("rows",Flat(Map(I("/evidence"),Call("language.source",V("item"))))),
        ("rowBound",Require(Q("le",Len(V("rows")),C(policy["maximumObservations"])),C(True),"bounded-actual-linguistic-observations")),
        ("grammarRows",grammar_rows),("morphologyRows",morphology_rows),
        ("grammar",T(Q("gt",Len(V("grammarRows")),C(0)),{"op":"text.acquire-grammar","observations":V("grammarRows"),"policy":C(policy["grammar"])},empty)),
        ("morphology",T(Q("gt",Len(V("morphologyRows")),C(0)),{"op":"text.acquire-morphology","observations":V("morphologyRows"),"policy":C(policy["morphology"])},empty)),
        ("fits",Merge(T(Q("eq",G(V("grammar"),"/state"),C("fitted")),R(**{"language.grammar":Call("language.envelope",C("synchronous-grammar"),G(V("grammar"),"/grammar"),V("grammarRows"))}),C({})),
            T(Q("eq",G(V("morphology"),"/state"),C("fitted")),R(**{"language.morphology":Call("language.envelope",C("productive-morphology"),G(V("morphology"),"/morphology"),V("morphologyRows"))}),C({}))))],
        R(fittedKnowledge=V("fits"),derivative=C("E07"),evidence=Map(I("/evidence"),G(V("item"),"/root")),
            uncertainty=List(R(scope=C("linguistic induction"),grammar=V("grammar"),morphology=V("morphology"),independentlyAccepted=C(False))),
            state=T(Q("gt",Len({"op":"keys","value":V("fits")}),C(0)),C("fitted-unaccepted-native-knowledge"),C("missing-independent-native-evidence")),
            sourceRevision=I("/revision"),canonicalWrite=C(False),acquisitionPerformed=C(False)))
    return Program(body,functions)
