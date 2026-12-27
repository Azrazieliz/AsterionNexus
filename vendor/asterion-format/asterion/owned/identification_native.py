"""Owned portable E08 interpretation over actual masks and source authorities.

This compiles inference and evidence calculus into the file's own term body.
An acquired owned default supplies generic characterization when unclipped.
Only a selected K07 supplies a corpus candidate catalog, and only each
independently pinned K01 supplies its canonical comparison graph.
"""
from __future__ import annotations

import math

from .contracts import OwnedFault
from .identification import observation_schema, require_calibration
from .resolver_native import const, var, record, array, get, at, bind, call, compare, branch, map_, concat, merge, require, function, schema_object
from .production_native import integer, arithmetic, length, native_invocation, native_result, uuid_functions, value_functions, resource_functions, scoped_request, bounded_image_projection


def filter_(value, name, condition):
    return {"op":"filter","value":value,"itemName":name,"body":condition}


def all_(value, name, condition):
    return compare("eq",length(filter_(value,name,condition)),length(value))


def keys(value):
    return {"op":"keys","value":value}


def object_(rows, name, key, value):
    return {"op":"object","entries":map_(rows,name,array(key,value))}


def bounded_array(item, maximum, minimum=0):
    return record(type=const("array"),items=item,minItems=const(minimum),maxItems=maximum)


def observation_functions(plan):
    bank=plan["observation_calibration"]
    family_policies=bank.get("families") if isinstance(bank,dict) else None
    policies=family_policies.values() if isinstance(family_policies,dict) else [bank]
    for selected in policies:
        policy=require_calibration(selected,"observation")
        if not 0<policy["minimum_supported_probability"]<1 or not 0<policy["temperature"] or not all(math.isfinite(policy.get(k,0)) for k in ("temperature","offset")):
            raise OwnedFault("invalid_calibration","Owned observation calibration has an invalid numerical domain")
    row=var("row")
    functions={}
    p=arithmetic("min",const(1-1e-12),arithmetic("max",const(1e-12),get(row,"/probability")))
    effective=var("effectivePolicy")
    logit=arithmetic("div",arithmetic("add",arithmetic("log",arithmetic("div",p,arithmetic("sub",const(1),p))),get(effective,"/offset",0)),get(effective,"/temperature"))
    probability=arithmetic("div",const(1),arithmetic("add",const(1),arithmetic("exp",arithmetic("neg",arithmetic("min",const(700),arithmetic("max",const(-700),logit))))))
    functions["observation"]=function(["row","subject","source","support","taxonomy"],bind([
        ("family",get(row,"/family")),("values",get(row,"/values")),
        ("effectivePolicy",branch(compare("in",var("family"),const(list(family_policies))),at(const(family_policies),var("family")),const(None)) if isinstance(family_policies,dict) else const(bank)),
        ("calibrationSupported",branch(compare("eq",effective,const(None)),const(False),branch(compare("eq",get(effective,"/supportedFamilies",None),const(None)),const(True),compare("in",var("family"),get(effective,"/supportedFamilies"))))),
        ("valid",require({"op":"and","items":[compare("in",var("family"),keys(get(var("taxonomy"),"/families"))),
            all_(var("values"),"term",branch(compare("in",var("term"),keys(get(var("taxonomy"),"/terms"))),
                compare("eq",get(at(get(var("taxonomy"),"/terms"),var("term")),"/family"),var("family")),const(False)))]},const(True),"canonical-observation-term-membership")),
        ("probability",branch(var("calibrationSupported"),probability,const(None))),
        ("status",branch({"op":"not","value":var("calibrationSupported")},const("deferred-review"),branch(compare("eq",get(row,"/applicability"),const("inapplicable")),const("inapplicable"),
            branch(compare("eq",get(row,"/visibility"),const("not-visible")),const("not-visible"),
                branch({"op":"and","items":[compare("eq",get(row,"/applicability"),const("applicable")),
                    compare("eq",get(row,"/visibility"),const("visible")),compare("gt",length(var("values")),const(0)),compare("ge",var("probability"),get(effective,"/minimum_supported_probability"))]},const("accepted"),const("deferred-review")))))),
    ],merge(row,record(subject=var("subject"),source=var("source"),status=var("status"),
        support=record(mask=var("support"),probability=var("probability"),epistemic=const("inferred-observation")),
        calibration=branch(var("calibrationSupported"),get(effective,"/revision"),const(None)),conflicts=const([]),resolutionState=branch(var("calibrationSupported"),const("observed-not-canonical"),const("uncalibrated-canonical-family")),
        evidenceGroup={"op":"digest","domain":"owned-observation-evidence","value":record(source=var("source"),subject=var("subject"),group=get(row,"/evidenceGroup"))}))))
    # Quantities remain their actual units/frames/uncertainty. No implicit
    # conversion, cross-subject merging or invented canonical fact occurs.
    functions["quantities"]=function(["rows","catalog","region"],require(compare("eq",length(var("rows")),length({"op":"unique","value":map_(var("rows"),"q",get(var("q"),"/id"))})),
        object_(var("rows"),"q",get(var("q"),"/id"),bind([
            ("measured",require(compare("in",get(var("q"),"/measurement"),keys(var("catalog"))),
                at(var("catalog"),get(var("q"),"/measurement")),"actual-owned-measurement-reference")),
        ],require({"op":"or","items":[compare("eq",var("region"),const(None)),compare("eq",get(var("measured"),"/region"),var("region"))]},var("measured"),"same-subject-numeric-source"))),"unique-observed-quantity-identities"))
    functions["subject_graph"]=function(["subject","source","masks","taxonomy","catalog"],bind([
        ("region",get(var("subject"),"/region")),
        ("mask",at(var("masks"),var("region"))),
        ("supported",require(compare("gt",length(filter_(var("mask"),"sample",var("sample"))),const(0)),const(True),"actual-subject-mask-support")),
        ("identity",{"op":"digest","domain":"owned-perceived-subject","value":record(source=var("source"),region=var("region"))}),
        ("nodes",object_(get(var("subject"),"/nodes"),"node",get(var("node"),"/id"),
            require(compare("eq",get(var("node"),"/support_region"),var("region")),merge(var("node"),record(
                quantities=call("quantities",get(var("node"),"/quantities"),var("catalog"),var("region")),source=var("source"),subject=var("identity"),status=const("inferred"))),"no-cross-subject-node"))),
        ("relations",object_(get(var("subject"),"/relations"),"edge",get(var("edge"),"/id"),bind([
            ("ports",object_(get(var("edge"),"/ports"),"port",get(var("port"),"/role"),get(var("port"),"/node"))),
        ],require({"op":"and","items":[compare("eq",length(keys(var("ports"))),length(get(var("edge"),"/ports"))),
            all_(get(var("edge"),"/ports"),"port",compare("in",get(var("port"),"/node"),keys(var("nodes"))))]},
            merge(var("edge"),record(ports=var("ports"),quantities=call("quantities",get(var("edge"),"/quantities"),var("catalog"),var("region")),
                source=var("source"),subject=var("identity"),status=const("inferred"))),"actual-observed-relation-ports")))),
        ("observations",object_(get(var("subject"),"/attributes"),"attribute",get(var("attribute"),"/family"),
            require(compare("eq",get(at(get(var("taxonomy"),"/families"),get(var("attribute"),"/family")),"/scope"),const("subject")),
                call("observation",var("attribute"),var("identity"),var("source"),var("mask"),var("taxonomy")),"actual-subject-family-scope"))),
    ],require({"op":"and","items":[compare("eq",length(keys(var("nodes"))),length(get(var("subject"),"/nodes"))),
        compare("eq",length(keys(var("relations"))),length(get(var("subject"),"/relations"))),
        compare("eq",length(keys(var("observations"))),length(get(var("subject"),"/attributes")))]},
        record(identity=var("identity"),region=var("region"),nodes=var("nodes"),relations=var("relations"),observations=var("observations"),source=var("source"),canonical_write=const(False)),
        "unique-native-observation-identities")))
    return functions


def schema_functions(plan):
    base=observation_schema({},instances=plan["instances"],**plan["observation_limits"])
    label={"type":"string","minLength":1,"maxLength":plan["observation_limits"].get("string_bytes",1024)}
    number={"type":"number","maxDigits":20,"minimum":0,"maximum":1}
    family=var("family")
    attribute=schema_object({"family":record(const=family),"values":bounded_array(record(enum=var("terms")),length(var("terms"))),
        "visibility":const({"enum":["visible","occluded","not-visible","uncertain"]}),
        "applicability":const({"enum":["applicable","inapplicable","unknown"]}),"probability":const(number),"evidenceGroup":const(label)})
    families=filter_(keys(get(var("taxonomy"),"/families")),"family",compare("eq",get(at(get(var("taxonomy"),"/families"),family),"/scope"),var("scope")))
    function_=function(["taxonomy","scope"],bind([
        ("families",families),
        ("alternatives",map_(var("families"),"family",bind([
            ("terms",filter_(keys(get(var("taxonomy"),"/terms")),"term",compare("eq",get(at(get(var("taxonomy"),"/terms"),var("term")),"/family"),family))),
        ],attribute))),
    ],bounded_array(branch(compare("eq",length(var("alternatives")),const(0)),const({"type":"null"}),record(oneOf=var("alternatives"))),length(var("families")))))
    from .construction_native import and_
    quantity=schema_object({"id":const(label),"measurement":record(enum=keys(var("catalog")))})
    quantity_array=bounded_array(branch(compare("eq",length(keys(var("catalog"))),const(0)),const({"type":"null"}),quantity),
        branch(compare("eq",length(keys(var("catalog"))),const(0)),const(0),const(plan["observation_limits"]["maximum_quantities"])))
    original=base["properties"]["subjects"]["items"]["properties"]
    node_properties={key:const(value) for key,value in original["nodes"]["items"]["properties"].items() if key!="quantities"}
    node_properties["quantities"]=quantity_array
    relation_properties={key:const(value) for key,value in original["relations"]["items"]["properties"].items() if key!="quantities"}
    relation_properties["quantities"]=quantity_array
    subject_properties={key:const(value) for key,value in original.items() if key not in ("attributes","nodes","relations")}
    subject_properties["nodes"]=bounded_array(schema_object(node_properties),const(plan["observation_limits"]["maximum_nodes"]),1)
    subject_properties["relations"]=bounded_array(schema_object(relation_properties),const(plan["observation_limits"]["maximum_relations"]))
    subject_properties["attributes"]=call("attributes_schema",var("taxonomy"),const("subject"))
    scene_properties=dict(relation_properties)
    scene_properties["ports"]=const(base["properties"]["scene_relations"]["items"]["properties"]["ports"])
    schema=schema_object({"subjects":bounded_array(schema_object(subject_properties),const(plan["instances"])),
        "scene_relations":bounded_array(schema_object(scene_properties),const(plan["observation_limits"]["maximum_relations"])),"image_attributes":call("attributes_schema",var("taxonomy"),const("image"))})
    return {"attributes_schema":function_,"observation_schema":function(["taxonomy","catalog"],schema)}


def candidate_priority_functions():
    functions={}
    # K07's positive index is a prioritization witness, not a population
    # authority or an exclusion proof. The exact catalog visits all others.
    definition=var("taxonomy_definition")
    subject=var("subject")
    observation=var("candidate_observation")
    term=var("candidate_term")
    family=var("candidate_family")
    # An accepted observation may describe more than one real attribute
    # (or unresolved alternatives). Its calibration is on the whole
    # observation, not a separately calibrated claim for every value.
    # Singleton evidence retains its exact old priority. Multiple values
    # participate only as retrieval cues, never individual observed facts.
    active_term=branch(compare("in",term,keys(get(definition,"/terms"))),bind([
        ("indexed_term",at(get(definition,"/terms"),term)),
    ],{"op":"and","items":[compare("eq",get(var("indexed_term"),"/family"),family),
        compare("ne",get(var("indexed_term"),"/lifecycle","active"),const("retired"))]}),const(False))
    safe_terms=bind([
        ("candidate_observation",at(get(subject,"/observations"),family)),
    ],filter_(get(observation,"/values",[]),"candidate_term",active_term))
    supported_family=filter_(get(definition,"/subjectOrder",[]),"candidate_family",branch(
        compare("in",family,keys(get(subject,"/observations"))),bind([
            ("candidate_observation",at(get(subject,"/observations"),family)),
        ],{"op":"and","items":[compare("eq",get(at(get(definition,"/families"),family),"/scope"),const("subject")),
            compare("eq",get(observation,"/status"),const("accepted")),
            compare("eq",get(observation,"/subject"),get(subject,"/identity")),
            compare("eq",get(observation,"/family"),family),
            compare("eq",get(observation,"/visibility"),const("visible")),
            compare("eq",get(observation,"/applicability"),const("applicable")),
            compare("ne",get(observation,"/calibration",None),const(None)),
            compare("gt",length(get(observation,"/values",[])),const(0))]}),const(False)))
    singleton=compare("eq",length(get(at(get(subject,"/observations"),family),"/values",[])),const(1))
    def observation_cues(single):
        rows=filter_(supported_family,"candidate_family",singleton if single else compare("eq",singleton,const(False)))
        return {"op":"fold","value":map_(rows,"candidate_family",safe_terms),"initial":const([]),
            "body":concat(var("acc"),var("item"))}
    learned=var("learned")
    learned_term=get(learned,"/term")
    # Inferred cross-attribute relations are weak candidate retrieval only.
    # Rebind both ends to the current signed active taxonomy, and never
    # reinterpret two values in the same family as a separate corroboration.
    learned_cue=get(learned,"/associationCue",None)
    learned_association_active=branch(compare("eq",get(learned,"/retrievalBasis",None),const("held-reviewed-attribute-association")),
        branch(compare("in",learned_cue,keys(get(definition,"/terms"))),bind([
            ("cue_entry",at(get(definition,"/terms"),learned_cue)),
            ("target_entry",at(get(definition,"/terms"),learned_term)),
        ],{"op":"and","items":[compare("ne",get(var("cue_entry"),"/lifecycle","active"),const("retired")),
            compare("eq",get(at(get(definition,"/families"),get(var("cue_entry"),"/family")),"/scope"),const("subject")),
            compare("ne",get(var("cue_entry"),"/family"),get(var("target_entry"),"/family"))]}),const(False)),const(True))
    # Learned proposals may increase retrieval recall, but only stable active
    # subject terms of the exact K07 are admitted. They never become observed
    # attributes, calibrated identification probabilities or exclusions.
    supported_learned=filter_(get(subject,"/reviewedConceptProposals",[]),"learned",branch(
        {"op":"and","items":[compare("in",get(learned,"/status"),const(["learned-concept-proposal","learned-positive-retrieval"])),
            compare("eq",get(learned,"/calibrated"),const(False)),
            compare("eq",get(learned,"/scope"),const("subject")),
            compare("eq",get(learned,"/subject",None),get(subject,"/identity")),
            compare("ne",get(subject,"/region",None),const(None)),
            compare("eq",get(learned,"/region",None),get(subject,"/region",None)),
            compare("in",learned_term,keys(get(definition,"/terms")))]},
        bind([("learned_term",at(get(definition,"/terms"),learned_term))],
            {"op":"and","items":[compare("ne",get(var("learned_term"),"/lifecycle","active"),const("retired")),
                compare("eq",get(at(get(definition,"/families"),get(var("learned_term"),"/family")),"/scope"),const("subject")),learned_association_active]}),
        const(False)))
    # The independently assessed projection and aperture metrics expose
    # their *own* positive support, even when raw angular evidence conflicts.
    # Early positive-only retrieval remains a separate, weaker scheduling
    # tier. None of these become a new calibrated subject observation.
    def positive_metric(path):
        value=get(learned,path,0.0)
        return branch(get({"op":"match","value":value,"pattern":{"$var":"typed","$type":"number"}},"/matched"),
            compare("gt",value,const(0.0)),const(False))
    factor=get(learned,"/attributeFactorialTransferEvidence",None)
    nuisance=get(factor,"/nuisanceTerms",[])
    nuisance_term=var("nuisanceTerm")
    factor_qualified={"op":"and","items":[
        compare("eq",get(factor,"/completeFactorialControls",None),const(True)),
        compare("eq",get(factor,"/identityDisjoint",None),const(True)),
        compare("eq",get(factor,"/confidenceCalibrated",None),const(False)),
        compare("eq",get(factor,"/exclusionAuthority",None),const(False)),
        compare("eq",get(factor,"/competingFactorEvidence",None),const(False)),
        positive_metric("/attributeFactorialTransferEvidence/margin"),
        compare("gt",length(nuisance),const(0)),
        all_(nuisance,"nuisanceTerm",branch(
            {"op":"and","items":[compare("ne",nuisance_term,learned_term),
                compare("in",nuisance_term,keys(get(definition,"/terms")))]},
            bind([("nuisanceEntry",at(get(definition,"/terms"),nuisance_term))],
                {"op":"and","items":[compare("ne",get(var("nuisanceEntry"),"/lifecycle","active"),const("retired")),
                    compare("eq",get(at(get(definition,"/families"),get(var("nuisanceEntry"),"/family")),"/scope"),const("subject"))]}),
            const(False)))]}
    qualified={"op":"and","items":[compare("ne",get(learned,"/retrievalBasis",None),const("held-reviewed-attribute-association")),compare("eq",get(learned,"/exclusionAuthority",None),const(False)),
        {"op":"or","items":[positive_metric("/attributeProjectionMargin"),{"op":"and","items":[
            compare("eq",get(learned,"/attributeApertureEvidence/support",None),const("two-independent-reviewed-source-groups")),
            compare("eq",get(learned,"/attributeApertureEvidence/confidenceCalibrated",None),const(False)),
            positive_metric("/attributeApertureEvidence/margin")]},{
            "op":"and","items":[compare("eq",get(learned,"/attributeIdentityTransferEvidence/identityDisjoint",None),const(True)),
            compare("eq",get(learned,"/attributeIdentityTransferEvidence/confidenceCalibrated",None),const(False)),
            compare("eq",get(learned,"/attributeIdentityTransferEvidence/exclusionAuthority",None),const(False)),
            positive_metric("/attributeIdentityTransferEvidence/margin")]},factor_qualified]}]}
    unique=lambda value:{"op":"unique","value":value}
    functions["candidate.priority-groups"]=function(["subject","taxonomy_definition"],branch(
        compare("eq",get(definition,"/canonicalIndex/namespaces/CH/state",None),const("active")),
        record(observed=unique(observation_cues(True)),
            qualifiedLearned=unique(map_(filter_(supported_learned,"learned",qualified),"learned",learned_term)),
            retrievalOnly=unique(concat(observation_cues(False),map_(filter_(supported_learned,"learned",compare("eq",qualified,const(False))),"learned",learned_term)))),
        record(observed=const([]),qualifiedLearned=const([]),retrievalOnly=const([]))))
    functions["candidate.priority-terms"]=function(["subject","taxonomy_definition"],bind([
        ("groups",call("candidate.priority-groups",subject,definition)),
    ],unique(concat(get(var("groups"),"/observed"),get(var("groups"),"/qualifiedLearned"),get(var("groups"),"/retrievalOnly")))))
    proposed=var("proposal");proposed_id=get(proposed,"/term")
    association_cue=get(proposed,"/associationCue",None)
    association_active=branch(compare("eq",get(proposed,"/retrievalBasis",None),const("held-reviewed-cue-association")),
        branch(compare("in",association_cue,keys(get(definition,"/terms"))),
            bind([("association_term",at(get(definition,"/terms"),association_cue))],
                {"op":"and","items":[compare("ne",get(var("association_term"),"/lifecycle","active"),const("retired")),
                    compare("eq",get(at(get(definition,"/families"),get(var("association_term"),"/family")),"/scope"),const("subject"))]}),
            const(False)),const(True))
    # A learned CH conjunction is a retrieval priority only. Both
    # signed cue terms must still be active subject attributes in distinct
    # families, and the native proposal binds to this exact subject region.
    compound_cues=get(proposed,"/associationCues",[])
    cue=var("compound_cue")
    compound_families=map_(compound_cues,"compound_cue",get(at(get(definition,"/terms"),cue),"/family"))
    compound_active=branch(compare("eq",get(proposed,"/retrievalBasis",None),const("held-reviewed-compound-cue-association")),
        branch({"op":"and","items":[compare("eq",length(compound_cues),const(2)),
            all_(compound_cues,"compound_cue",compare("in",cue,keys(get(definition,"/terms"))))]},
            {"op":"and","items":[compare("eq",length({"op":"unique","value":compound_families}),const(2)),
                all_(compound_cues,"compound_cue",bind([("compound_term",at(get(definition,"/terms"),cue))],
                    {"op":"and","items":[compare("ne",get(var("compound_term"),"/lifecycle","active"),const("retired")),
                        compare("eq",get(at(get(definition,"/families"),get(var("compound_term"),"/family")),"/scope"),const("subject"))]}))]},
            const(False)),const(True))
    contrast=get(proposed,"/identityContrastEvidence",None)
    contrast_margin=get(contrast,"/margin",None)
    qualified_contrast={"op":"and","items":[compare("eq",get(contrast,"/sourceDisjoint",False),const(True)),
        compare("eq",get(contrast,"/confidenceCalibrated",None),const(False)),
        compare("eq",get(contrast,"/exclusionAuthority",None),const(False)),
        get({"op":"match","value":contrast_margin,"pattern":{"$var":"typed","$type":"number"}},"/matched")]}
    contrast_negative=branch(qualified_contrast,compare("lt",contrast_margin,const(0.0)),const(False))
    contrast_positive=branch(qualified_contrast,compare("gt",contrast_margin,const(0.0)),const(False))
    functions["candidate.priority-identities"]=function(["subject","taxonomy_definition"],branch(
        compare("eq",get(definition,"/canonicalIndex/namespaces/CH/state",None),const("active")),
        {"op":"unique","value":map_(filter_(get(subject,"/reviewedConceptProposals",[]),"proposal",
            branch({"op":"and","items":[compare("eq",get(proposed,"/scope"),const("subject")),
                compare("eq",get(proposed,"/subject",None),get(subject,"/identity")),
                compare("ne",get(subject,"/region",None),const(None)),
                compare("eq",get(proposed,"/region",None),get(subject,"/region",None)),
                compare("in",get(proposed,"/status"),const(["learned-concept-proposal","learned-positive-retrieval"])),
                compare("eq",get(proposed,"/calibrated"),const(False)),association_active,compound_active,compare("eq",contrast_negative,const(False)),compare("gt",length(proposed_id),const(2))]},
                compare("eq",{"op":"text.slice","value":proposed_id,"start":const(0),"end":const(2)},const("CH")),const(False))),
            "proposal",proposed_id)},const([])))
    # The reviewed retrieval routes use overlapping teaching originals;
    # their agreement is not a set of independent probabilities. Retain one
    # corroborating retrieval witness after exact candidate/region binding.
    def finite_similarity(path):
        value=get(proposed,path,None)
        return branch(get({"op":"match","value":value,"pattern":{"$var":"typed","$type":"number"}},"/matched"),
            {"op":"and","items":[compare("ge",value,const(-1.0)),compare("le",value,const(1.0))]},const(False))
    diagonal=compare("eq",get(proposed,"/retrievalBasis",None),const("held-out-reviewed-original-metric"))
    descriptor=finite_similarity("/descriptorPrioritySimilarity")
    aperture=finite_similarity("/aperturePrioritySimilarity")
    interpolation=finite_similarity("/viewInterpolationSimilarity")
    reviewed_matches=filter_(get(subject,"/reviewedConceptProposals",[]),"proposal",
        {"op":"and","items":[compare("eq",proposed_id,var("candidateIdentity")),
            compare("eq",get(proposed,"/subject",None),get(subject,"/identity")),
            compare("ne",get(subject,"/region",None),const(None)),
            compare("eq",get(proposed,"/region",None),get(subject,"/region",None)),
            compare("eq",get(proposed,"/scope"),const("subject")),
            compare("eq",get(proposed,"/calibrated"),const(False)),
            compare("eq",get(proposed,"/exclusionAuthority",None),const(False)),
            compare("ne",get(proposed,"/competingNegativeEvidence",False),const(True)),
            compare("in",get(proposed,"/status"),const(["learned-concept-proposal","learned-positive-retrieval"])),
            {"op":"or","items":[diagonal,descriptor,aperture,interpolation,contrast_positive]}]})
    functions["candidate.reviewed-corroboration"]=function(["subject","candidateIdentity"],bind([
        ("matches",reviewed_matches),
        ("routes",{"op":"unique","value":{"op":"fold","value":var("matches"),"initial":const([]),"itemName":"proposal",
            "body":concat(var("acc"),branch(diagonal,const(["held-reviewed-diagonal"]),const([])),
                branch(descriptor,const(["held-reviewed-descriptor"]),const([])),branch(aperture,const(["held-reviewed-apertures"]),const([])),
                branch(interpolation,const(["held-reviewed-view-interpolation"]),const([])),
                branch(contrast_positive,const(["held-reviewed-identity-contrast"]),const([])))}}),
    ],branch(compare("gt",length(var("routes")),const(0)),record(
        identity=var("candidateIdentity"),subject=get(subject,"/identity"),region=get(subject,"/region"),routes=var("routes"),
        scope=const("reviewed-retrieval-priority-not-probability"),independentProbabilities=const(False),canonicalWrite=const(False)),const(None))))
    # An unassociated CH can still have owner-authored K07 facts and
    # genuine independently held reviewed visual contrast. This is a
    # separate direct Review route; it never supplies a graph probability.
    cue=var("cue")
    canonical=get(cue,"/canonical")
    observed=get(cue,"/observed")
    independent_cues=filter_(get(var("candidate"),"/evidence",[]),"cue",{"op":"and","items":[
        compare("eq",get(cue,"/state"),const("supported-alternative")),
        compare("eq",get(canonical,"/status"),const("known")),
        compare("ne",get(canonical,"/evidenceGrade",None),const("signed-character-identity")),
        compare("gt",length(get(canonical,"/evidence",[])),const(0)),
        compare("eq",get(observed,"/subject",None),get(subject,"/identity")),
        compare("eq",get(observed,"/family",None),get(cue,"/family")),
        compare("eq",get(observed,"/status"),const("accepted")),
        compare("eq",get(observed,"/visibility"),const("visible")),
        compare("eq",get(observed,"/applicability"),const("applicable")),
        compare("ne",get(observed,"/calibration",None),const(None)),
        compare("eq",length(get(observed,"/values",[])),const(1)),
        compare("eq",length(filter_(get(observed,"/values",[]),"term",compare("in",var("term"),get(canonical,"/values",[])))),const(1))
    ]})
    functions["candidate.index-review-witness"]=function(["subject","candidate"],branch(
        {"op":"and","items":[compare("in",get(var("candidate"),"/associationStatus",None),const(["unassociated","unknown"])),
            compare("eq",get(var("candidate"),"/character",None),const(None)),
            get(subject,"/knownness/permitsIdentity",False),
            compare("gt",get(var("candidate"),"/preGraphCuePriority/familyCount",0),const(0))]},bind([
            ("families",{"op":"unique","value":map_(independent_cues,"cue",get(cue,"/family"))}),
            ("corroboration",branch(compare("gt",length(var("families")),const(0)),
                call("candidate.reviewed-corroboration",subject,get(var("candidate"),"/identity")),const(None))),
        ],branch({"op":"and","items":[compare("ne",var("corroboration"),const(None)),
            compare("in",const("held-reviewed-identity-contrast"),get(var("corroboration"),"/routes",[])),
            compare("gt",length(var("families")),const(0))]},
            record(state=const("index-and-reviewed-contrast"),identity=get(var("candidate"),"/identity"),
                subject=get(subject,"/identity"),region=get(subject,"/region"),families=var("families"),
                reviewedCorroboration=var("corroboration"),calibrated=const(False),identityClaim=const(False),canonicalWrite=const(False)),const(None))),const(None)))
    functions["candidate.priority-term"]=function(["subject","taxonomy_definition"],bind([
        ("priority_terms",call("candidate.priority-terms",subject,definition)),
    ],branch(compare("gt",length(var("priority_terms")),const(0)),at(var("priority_terms"),const(0)),const(None))))
    functions["candidate.unvisited"]=function(["entries","prioritized"],filter_(var("entries"),"entry",
        compare("eq",compare("in",get(var("entry"),"/identity"),var("prioritized")),const(False))))
    return functions


def comparison_functions(plan):
    from .identification_open_set import identity_decision_policy,open_set_term
    policy=identity_decision_policy(require_calibration(plan["identity_calibration"],"identity"))
    coefficients=policy["logistic_coefficients"]
    if len(coefficients)!=3:
        raise OwnedFault("invalid_calibration","Actual Character graph calibration needs intercept/cost/coverage coefficients")
    minimum=policy.get("minimum_comparable_quantities",1)
    if type(minimum) is not int or minimum<=0:
        raise OwnedFault("invalid_calibration","Identity calibration requires a positive measured-support minimum")
    from ..knowledge_projection import projection_policy
    projection=projection_policy(policy.get("projection"))
    handle=var("character")
    graph_request=scoped_request(handle,operation=const("characterGraphMatch"),id=get(handle,"/object"),
        observed=record(nodes=get(var("subject"),"/nodes"),relations=get(var("subject"),"/relations")),
        unmatchedCost=const(policy["unmatched_cost"]),unmatchedRelationCost=const(policy["relation_missing_cost"]),
        relationMismatchCost=const(policy["relation_conflict_cost"]),maximumSearchWork=var("work"))
    owned_inputs=record(observed=record(nodes=get(var("subject"),"/nodes"),relations=get(var("subject"),"/relations"),
        source=get(var("subject"),"/source"),projectionPolicy=const(projection)),
        unmatchedCost=const(policy["unmatched_cost"]),unmatchedRelationCost=const(policy["relation_missing_cost"]),
        relationMismatchCost=const(policy["relation_conflict_cost"]),maximumSearchWork=var("work"),
        maximumFrontierStates=const(plan["graph_frontier_states"]))
    count=length(get(var("match"),"/assignments"))
    matched=length(filter_(get(var("match"),"/assignments"),"pair",compare("eq",get(var("pair"),"/state"),const("assigned"))))
    comparable={"op":"fold","value":concat(get(var("match"),"/assignments"),get(var("match"),"/relations",[])),
        "initial":const(0),"body":integer("add",var("acc"),get(var("item"),"/quantitySupport/compared",0))}
    projected=get(var("match"),"/source/projection",None)
    # An acquired articulated-projection calibration describes this actual
    # algorithm and its independent evidence regime. An old Character fallback,
    # an unfinished pose search, or a failed visibility/held-out check cannot be
    # scored under that calibration by counting unrelated structural matches.
    projection_supported=const(True)
    if projection and projection["model"]=="perspective-articulated-image/1":
        projection_supported={"op":"and","items":[
            compare("eq",get(projected,"/model",None),const(projection["model"])),
            compare("eq",get(projected,"/calibration",None),const(projection["revision"])),
            compare("eq",get(projected,"/state",None),const("heldout-projection")),
            get(projected,"/independentlyEvaluated",False),get(projected,"/fitExcludedFromProjectionScore",False),
            compare("eq",get(projected,"/heldoutUsedForSelection",None),const(False))]}
    supported={"op":"and","items":[projection_supported,get(var("match"),"/globalOptimumWithinTolerance",False),compare("gt",matched,const(0)),compare("ge",comparable,const(minimum))]}
    logit=arithmetic("add",const(coefficients[0]),arithmetic("mul",const(coefficients[1]),arithmetic("div",get(var("match"),"/bestCost"),arithmetic("max",const(1),count))),
        arithmetic("mul",const(coefficients[2]),arithmetic("div",matched,arithmetic("max",const(1),count))))
    probability=arithmetic("div",const(1),arithmetic("add",const(1),arithmetic("exp",arithmetic("neg",arithmetic("min",const(700),arithmetic("max",const(-700),logit))))))
    functions={}
    source_schema="asterion.recognition-character-profile-source/1"
    def unavailable_comparison(source):
        return merge(var("candidate"),record(graph=const(None),probability=const(None),
            status=const("comparison-knowledge-unavailable"),comparisonSource=source,
            independentIndexEvidence=call("candidate.index-review-witness",var("subject"),var("candidate"))))
    # Extra original-resolution viewpoint evidence is a review ordering
    # witness only. An independently calibrated, complete graph must already
    # support this exact candidate at the owner's confidence threshold, with
    # no explicit closed relation disagreement. It never changes probability,
    # open-set decisions, the margin or the complete catalog traversal.
    # The old above-threshold route remains intact. A separately
    # qualified exact-region reviewed identity can also justify reading
    # an independent K01 appearance atlas when a settled graph was unable
    # to be calibrated, e.g. a changed silhouette or an unfamiliar pose.
    # It cannot override explicit graph disagreement or a scored result.
    priority_review=call("candidate.reviewed-corroboration",var("subject"),get(var("candidate"),"/identity"))
    fallback_view={"op":"and","items":[compare("eq",supported,const(False)),
        get(var("match"),"/globalOptimumWithinTolerance",False),
        compare("ne",var("view_review"),const(None))]}
    actual_view=branch({"op":"and","items":[
        {"op":"or","items":[branch(supported,compare("ge",probability,const(policy["minimum_identity_probability"])),const(False)),fallback_view]},
        compare("ne",get(var("subject"),"/appearanceLandmarks",None),const(None)),
        all_(get(var("match"),"/relations",[]),"relation",
            compare("ne",get(var("relation"),"/state"),const("closed-graph-disagreement")))]},
        {"op":"attempt","value":{"op":"native.query","request":scoped_request(handle,
            operation=const("characterAffineEvidence"),id=get(handle,"/object"),
            source=get(var("subject"),"/source"),region=get(var("subject"),"/region"),
            observation=get(var("subject"),"/appearanceLandmarks"))}},const(None))
    corroborated={"op":"and","items":[
        compare("eq",get(var("view_attempt"),"/accepted",False),const(True)),
        compare("eq",get(var("view_attempt"),"/value/state",None),const("positive-geometric-witness")),
        compare("eq",get(var("view_attempt"),"/value/calibrated",None),const(False)),
        compare("eq",get(var("view_attempt"),"/value/identityClaim",None),const(False)),
        compare("eq",get(var("view_attempt"),"/value/canonicalWrite",None),const(False)),
        compare("eq",get(var("view_attempt"),"/value/original",None),get(var("subject"),"/source/sha256")),
        compare("eq",get(var("view_attempt"),"/value/region",None),get(var("subject"),"/region")),
        *[compare("eq",get(var("view_attempt"),"/value/pin/"+key,None),get(handle,"/"+key))
          for key in ("namespace","revision")]]}
    actual_comparison=bind([
        ("profile",get(require({"op":"and","items":[get(var("queried"),"/complete"),compare("eq",length(get(var("queried"),"/records")),const(1))]},
            at(get(var("queried"),"/records"),const(0)),"actual-pinned-Character-profile"),"/payload")),
        ("same_identity",require(compare("eq",get(var("profile"),"/data/character/identity/canonicalForm",None),
            get(var("link"),"/localIdentity",get(var("candidate"),"/identity"))),const(True),"canonical-or-K07-bound-local-identity-of-pinned-Character")),
        ("owned_operation",get(var("profile"),"/operations/character.graph-match",None)),
        ("match",branch(compare("eq",var("owned_operation"),const(None)),{"op":"native.query","request":graph_request},
            get({"op":"native.invoke","request":scoped_request(handle,operation=var("owned_operation"),inputs=owned_inputs)},"/result"))),
        ("view_review",branch({"op":"and","items":[get(var("match"),"/globalOptimumWithinTolerance",False),
            compare("ne",get(var("subject"),"/appearanceLandmarks",None),const(None)),
            branch(supported,compare("ge",probability,const(policy["minimum_identity_probability"])),const(True))]},priority_review,const(None))),
        ("view_attempt",actual_view),
    ],merge(var("candidate"),record(graph=var("match"),probability=branch(supported,probability,const(None)),
        measuredQuantityCount=comparable,projection=projected,
        alternateViewEvidence=branch(corroborated,record(state=branch(supported,const("corroborated-review-priority"),const("unscored-reference-review-priority")),
            geometry=get(var("view_attempt"),"/value"),
            reviewedCorroboration=var("view_review"),
            canonicalWrite=const(False),calibrated=const(False),identityClaim=const(False)),const(None)),
        status=branch(supported,const("compared-inferred"),branch(projection_supported,
            branch(get(var("match"),"/globalOptimumWithinTolerance",False),const("insufficient-comparable-evidence"),const("partial-graph-comparison")),
            const("unresolved-articulated-projection"))))))
    functions["compare_character"]=function(["candidate","subject","characters","work"],bind([
        ("link",get(var("candidate"),"/character",None)),
        ("handles",branch(compare("eq",var("link"),const(None)),const([]),filter_(var("characters"),"handle",{"op":"and","items":[
            compare("eq",get(var("handle"),"/namespace"),get(var("link"),"/namespace")),
            compare("eq",get(var("handle"),"/revision"),get(var("link"),"/revision")),
            compare("eq",get(var("handle"),"/object"),get(var("link"),"/object"))]}))),
    ],branch(compare("eq",length(var("handles")),const(1)),bind([
        ("character",at(var("handles"),const(0))),
        ("queried",{"op":"native.query","request":scoped_request(handle,operation=const("get"),kind=const("objects"),
            id=get(handle,"/object"),pointer=const(""),recognitionCharacterProfile=const(True))}),
        ("comparison_source",get(var("queried"),"/comparisonSource")),
        ("bound",require({"op":"and","items":[
            compare("eq",get(var("comparison_source"),"/schema"),const(source_schema)),
            compare("in",get(var("comparison_source"),"/state"),const(["available","source-not-mounted","stale-handle-generation"])),
            *[compare("eq",get(var("comparison_source"),"/"+key),get(handle,"/"+key))
              for key in ("namespace","revision","object")]]},const(True),"exact-Character-profile-availability")),
    ],branch(compare("eq",get(var("comparison_source"),"/state"),const("available")),actual_comparison,
        unavailable_comparison(var("comparison_source")))),
        unavailable_comparison(record(schema=const(source_schema),state=branch(
            compare("eq",length(var("handles")),const(0)),const("no-selected-profile"),const("ambiguous-selected-profile")),
            namespace=get(var("link"),"/namespace",None),revision=get(var("link"),"/revision",None),
            object=get(var("link"),"/object",None))))))
    functions.update(candidate_priority_functions())
    definition=var("taxonomy_definition")
    subject=var("subject")
    ordinary_page=get({"op":"native.invoke","request":scoped_request(var("taxonomy"),operation=at(var("operations"),const("taxonomy.page")),
        inputs=record(revision=get(var("taxonomy"),"/revision"),limit=var("page_limit"),cursor=get(var("state"),"/cursor")))},"/result")
    indexed_page=bind([
        ("posting",{"op":"native.query","request":scoped_request(var("taxonomy"),operation=const("canonicalCatalog"),
            mode=const("recognition-shortlist"),canonicalNamespace=const("CH"),terms=var("priority_terms"),
            priorityTermGroups=var("priority_groups"),reviewedCandidates=var("priority_identities"),limit=var("page_limit"))}),
        ("positive",require({"op":"and","items":[compare("eq",get(var("posting"),"/scope"),const("positive-character-support-only")),
            get(var("posting"),"/missingKnowledgeDoesNotEliminate"),get(var("posting"),"/requiresCharacterGraphComparison")]},
            get(var("posting"),"/entries"),"pinned-positive-Character-postings")),
    ],record(revision=get(var("posting"),"/revision"),entries=var("positive"),next_cursor=get(var("state"),"/cursor"),
        priorityEvidence=get(var("posting"),"/priorityEvidence",None)))
    entry_identity=get(var("entry"),"/identity")
    canonical_candidates=get(var("compared"),"/candidates")
    from .pregraph_identity_fit_native import CARRIER_OPERATION, pregraph_carrier_contract
    carrier=var("carrier")
    producer=var("producer")
    tax_pin=record(namespace=get(var("taxonomy"),"/namespace"),revision=get(var("taxonomy"),"/revision"))
    carrier_pin=record(namespace=get(carrier,"/namespace"),revision=get(carrier,"/revision"))
    carrier_scope=record(producer=producer,taxonomy=tax_pin)
    grouped_scores=bind([
        ("fit_handle",require({"op":"and","items":[
            compare("eq",get(carrier,"/operation"),const(CARRIER_OPERATION)),
            compare("ne",get(carrier,"/namespace"),get(producer,"/namespace")),
            compare("ne",get(carrier,"/namespace"),get(var("taxonomy"),"/namespace")),
            compare("ne",get(carrier,"/binding",None),const(None)),
            compare("ne",get(carrier,"/lease",None),const(None)),
            compare("ne",get(carrier,"/lease_epoch",None),const(None)),
            compare("ne",get(carrier,"/generation",None),const(None))]},carrier,
            "separately-bound-independent-approved-fit-carrier")),
        ("approval",get({"op":"native.invoke","request":scoped_request(var("fit_handle"),
            operation=const(CARRIER_OPERATION),expectedProfile=const("E08"),expectedRequiredContract=const(pregraph_carrier_contract()),
            inputs=record(scope=carrier_scope))},"/result")),
        ("approved",require({"op":"and","items":[
            compare("eq",get(var("approval"),"/schema"),const("asterion.approved-pregraph-group-fit-carrier/1")),
            compare("eq",get(var("approval"),"/canonicalWrite"),const(False)),
            compare("eq",get(var("approval"),"/exclusionAuthority"),const(False)),
            compare("in",get(var("approval"),"/state"),const(["approved-fit","outside-approved-scope"]))]},
            var("approval"),"signed-read-only-grouped-fit")),
    ],branch(compare("eq",get(var("approved"),"/state"),const("approved-fit")),bind([
        ("verifiedFit",{"op":"native.query","request":record(operation=const("recognitionApprovedPregraphFit"),
            carrier=var("fit_handle"),producer=producer,taxonomy=tax_pin,
            caseReviewer=get(var("approved"),"/fit/calibration/policy/reviewer"),
            fitEvidenceDigest=get(var("approved"),"/fit/calibration/evidenceDigest"),
            fitRevision=get(var("approved"),"/fit/revision"),approval=get(var("approved"),"/approval"))}),
        ("acceptedFit",require(compare("eq",get(var("verifiedFit"),"/approved"),const(True)),const(True),
            "independently-approved-exact-live-grouped-fit")),
    ],map_({"op":"statistics.apply-pregraph-group-page","calibration":get(var("approved"),"/fit"),
       "observation":record(schema=const("asterion.pregraph-group-live-page/1"),
           comparison=var("compared"),subject=subject,producer=producer,taxonomy=tax_pin,carrier=carrier_pin,pageLimit=var("page_limit"))},
       "scored",merge(var("scored"),record(approvalStatementDigest=get(var("verifiedFit"),"/statementDigest"),
           approvalReportDigest=get(var("verifiedFit"),"/reportDigest"))))),
        const(None)))
    def candidate_indexes(size):
        return {"op":"range","start":const(0),"end":size}
    cue_priority=get(at(canonical_candidates,var("item")),"/preGraphCuePriority",None)
    cue_strength=get(cue_priority,"/maximumObservationSupport",0.0)
    # Only lightweight indexes are sorted. Restore K07's exact surviving
    # candidate order before persistence, regardless of graph work order.
    grouped_at_index=branch(compare("eq",var("grouped"),const(None)),const(None),at(var("grouped"),var("item")))
    lower_bound=get(grouped_at_index,"/logRatioLowerBound",None)
    old_priority=branch({"op":"and","items":[
            compare("eq",get(cue_priority,"/scope",None),const("same-subject-calibrated-positive-cue-priority-only")),
            compare("eq",get(cue_priority,"/posterior",None),const(False)),
            compare("eq",get(cue_priority,"/exclusionAuthority",None),const(False)),
            get({"op":"match","value":cue_strength,"pattern":{"$var":"typed","$type":"number"}},"/matched")]},
            branch({"op":"and","items":[compare("ge",cue_strength,const(0.0)),compare("le",cue_strength,const(1.0))]},
                arithmetic("neg",cue_strength),const(0.0)),const(0.0))
    candidate_count=length(canonical_candidates)
    canonical_order=candidate_indexes(candidate_count)
    search_scope={"op":"and","items":[compare("ne",producer,const(None)),
        compare("gt",candidate_count,const(0)),compare("le",candidate_count,const(128))]}
    search_order=branch(search_scope,
        branch({"op":"native.query","request":record(operation=const("recognitionSearchEmbeddingAvailable"))},
            {"op":"native.query","request":record(operation=const("recognitionSearchEmbeddingOrder"),
                producer=producer,taxonomy=tax_pin,taxonomyOperation=at(var("operations"),const("taxonomy.compare-page")),
                comparison=record(subject=get(var("compared"),"/subject"),candidates=canonical_candidates),
                subject=record(identity=get(subject,"/identity"),observations=get(subject,"/observations")))},
            canonical_order),canonical_order)
    # Stable numeric sorting preserves the independently approved primary
    # priorities. Only ties may use the complete disposable signature order.
    ranked_indexes={"op":"sort","order":"numeric","value":search_order,
        "key":branch(compare("eq",get(grouped_at_index,"/state",None),const("scored-within-exact-group-scope")),
            branch(compare("gt",lower_bound,const(0.0)),arithmetic("sub",const(-2.0),lower_bound),old_priority),old_priority)}
    functions["candidate_page"]=function(["state","taxonomy","operations","subject","taxonomy_definition","characters","page_limit","work","carrier","producer"],
        branch(get(var("state"),"/complete"),var("state"),bind([
            ("priority_groups",branch(get(var("state"),"/priorityChecked",False),
                record(observed=const([]),qualifiedLearned=const([]),retrievalOnly=const([])),call("candidate.priority-groups",subject,definition))),
            ("priority_terms",{"op":"unique","value":concat(get(var("priority_groups"),"/observed"),get(var("priority_groups"),"/qualifiedLearned"),get(var("priority_groups"),"/retrievalOnly"))}),
            ("priority_term",branch(compare("gt",length(var("priority_terms")),const(0)),at(var("priority_terms"),const(0)),const(None))),
            ("priority_identities",branch(get(var("state"),"/priorityChecked",False),const([]),call("candidate.priority-identities",subject,definition))),
            ("priority",compare("gt",length(concat(var("priority_terms"),var("priority_identities"))),const(0))),
            ("page",branch(var("priority"),indexed_page,ordinary_page)),
            ("valid",require(compare("eq",get(var("page"),"/revision"),get(var("taxonomy"),"/revision")),const(True),"pinned-canonical-candidate-page")),
            ("prioritized",get(var("state"),"/priorityIds",[])),
            ("entries",branch(var("priority"),get(var("page"),"/entries"),call("candidate.unvisited",get(var("page"),"/entries"),var("prioritized")))),
            ("compared",get({"op":"native.invoke","request":scoped_request(var("taxonomy"),operation=at(var("operations"),const("taxonomy.compare-page")),
                inputs=record(subject=get(subject,"/identity"),observations=get(subject,"/observations"),candidates=var("entries")))},"/result")),
            ("grouped",branch(compare("eq",carrier,const(None)),const(None),grouped_scores)),
            ("work_order",ranked_indexes),
            # One exact native join over the captured roster per page, not
            # one full roster scan per candidate. The selected positions
            # still undergo the original tuple and signed lease verification.
            ("handle_positions",{"op":"recognition.select-pinned-handles","handles":var("characters"),
                "candidates":canonical_candidates}),
            ("compared_graphs",map_(var("work_order"),"sourceIndex",call("compare_character",
                at(canonical_candidates,var("sourceIndex")),subject,
                map_(at(var("handle_positions"),var("sourceIndex")),"handlePosition",at(var("characters"),var("handlePosition"))),
                var("work")))),
            ("work_positions",object_(candidate_indexes(length(var("work_order"))),"workIndex",
                get(at(canonical_candidates,at(var("work_order"),var("workIndex"))),"/identity"),var("workIndex"))),
            ("candidates",map_(candidate_indexes(length(canonical_candidates)),"canonicalIndex",bind([
                ("candidate",at(canonical_candidates,var("canonicalIndex"))),
                ("graph",at(var("compared_graphs"),at(var("work_positions"),get(var("candidate"),"/identity")))),
            ],branch(compare("eq",var("grouped"),const(None)),var("graph"),merge(var("graph"),record(
                pregraphGroupedEvidence=at(var("grouped"),var("canonicalIndex")))))))),
            ("next",get(var("page"),"/next_cursor")),
            ("advanced",require({"op":"or","items":[var("priority"),compare("eq",var("next"),const(None)),compare("ne",var("next"),get(var("state"),"/cursor"))]},const(True),"canonical-cursor-advance")),
        ],record(cursor=var("next"),complete={"op":"and","items":[compare("eq",var("priority"),const(False)),compare("eq",var("next"),const(None))]},
            priorityChecked=const(True),priorityIds=branch(var("priority"),map_(var("entries"),"entry",entry_identity),var("prioritized")),
            candidates=concat(get(var("state"),"/candidates"),var("candidates")),
            trace=concat(get(var("state"),"/trace"),array(record(page=get(var("page"),"/entries"),comparison=var("compared"),
                scanOrder=branch(var("priority"),const("positive-K01-postings"),const("complete-catalog-fallback")),
                subject=get(subject,"/identity"),priorityTerm=var("priority_term"),priorityTerms=var("priority_terms"),priorityTermGroups=var("priority_groups"),
                priorityEvidence=get(var("page"),"/priorityEvidence",None),reviewedPriorityIdentities=var("priority_identities"),previouslyCompared=branch(var("priority"),const([]),
                    map_(filter_(get(var("page"),"/entries"),"entry",compare("in",entry_identity,var("prioritized"))),"entry",entry_identity)))))))))
    probability_=get(var("item"),"/probability")
    functions["identity_decision"]=function(["state","subject","taxonomy"],bind([
        ("candidates",get(var("state"),"/candidates")),
        ("known",filter_(var("candidates"),"item",compare("ne",probability_,const(None)))),
        ("view_candidates",filter_(var("known"),"item",compare("eq",get(var("item"),"/alternateViewEvidence/state",None),const("corroborated-review-priority")))),
        ("reviewed_view_candidates",filter_(var("view_candidates"),"item",{"op":"and","items":[
            compare("eq",get(var("item"),"/alternateViewEvidence/reviewedCorroboration/scope",None),const("reviewed-retrieval-priority-not-probability")),
            compare("eq",get(var("item"),"/alternateViewEvidence/reviewedCorroboration/identity",None),get(var("item"),"/identity")),
            compare("eq",get(var("item"),"/alternateViewEvidence/reviewedCorroboration/independentProbabilities",None),const(False)),
            compare("eq",get(var("item"),"/alternateViewEvidence/reviewedCorroboration/canonicalWrite",None),const(False))]})),
        ("reference_candidates",filter_(var("candidates"),"item",{"op":"and","items":[
            compare("eq",probability_,const(None)),
            compare("eq",get(var("item"),"/alternateViewEvidence/state",None),const("unscored-reference-review-priority")),
            compare("eq",get(var("item"),"/alternateViewEvidence/reviewedCorroboration/scope",None),const("reviewed-retrieval-priority-not-probability")),
            compare("eq",get(var("item"),"/alternateViewEvidence/reviewedCorroboration/identity",None),get(var("item"),"/identity")),
            compare("eq",get(var("item"),"/alternateViewEvidence/reviewedCorroboration/independentProbabilities",None),const(False)),
            compare("eq",get(var("item"),"/alternateViewEvidence/reviewedCorroboration/canonicalWrite",None),const(False))]})),
        ("index_candidates",filter_(var("candidates"),"item",{"op":"and","items":[
            compare("eq",probability_,const(None)),
            compare("eq",get(var("item"),"/independentIndexEvidence/state",None),const("index-and-reviewed-contrast")),
            compare("eq",get(var("item"),"/independentIndexEvidence/identity",None),get(var("item"),"/identity")),
            compare("eq",get(var("item"),"/independentIndexEvidence/subject",None),get(var("subject"),"/identity")),
            compare("eq",get(var("item"),"/independentIndexEvidence/region",None),get(var("subject"),"/region",None)),
            compare("eq",get(var("item"),"/independentIndexEvidence/calibrated",None),const(False)),
            compare("eq",get(var("item"),"/independentIndexEvidence/canonicalWrite",None),const(False)),
            compare("eq",get(var("item"),"/independentIndexEvidence/identityClaim",None),const(False))]})),
        ("unscored_candidates",concat(var("reference_candidates"),var("index_candidates"))),
        ("best",{"op":"fold","value":var("known"),"initial":const(None),"body":branch(compare("eq",var("acc"),const(None)),var("item"),
            branch(compare("gt",probability_,get(var("acc"),"/probability")),var("item"),var("acc")))}),
        ("runner",{"op":"fold","value":var("known"),"initial":const(0),"body":branch(compare("eq",get(var("item"),"/identity"),get(var("best"),"/identity")),var("acc"),arithmetic("max",var("acc"),probability_))}),
        ("fully_compared",{"op":"and","items":[get(var("state"),"/complete"),compare("eq",length(var("known")),length(var("candidates"))),compare("gt",length(var("known")),const(0))]}),
        ("accepted",branch(var("fully_compared"),{"op":"and","items":[get(var("subject"),"/knownness/permitsIdentity"),compare("ge",get(var("best"),"/probability"),const(policy["minimum_identity_probability"])),
            compare("gt",get(var("best"),"/probability"),var("runner")),compare("ge",arithmetic("sub",get(var("best"),"/probability"),var("runner")),const(policy["minimum_margin"]))]},const(False))),
        ("unknown",branch(var("fully_compared"),all_(var("known"),"item",compare("le",probability_,const(policy["maximum_unknown_probability"]))),const(False))),
    ],record(subject=get(var("subject"),"/identity"),identity=branch(var("accepted"),get(var("best"),"/identity"),const(None)),
        status=branch(var("accepted"),const("identified-inferred"),branch(var("unknown"),const("unknown-under-calibrated-scope"),
            branch(get(var("subject"),"/knownness/openSetUnknown"),const("unknown-perceptual-domain"),branch(var("fully_compared"),const("ambiguous"),const("unresolved"))))),
        alternateViewReview=branch({"op":"and","items":[var("fully_compared"),compare("eq",var("accepted"),const(False)),
            compare("eq",var("unknown"),const(False)),get(var("subject"),"/knownness/permitsIdentity")]},
            branch(compare("eq",length(var("view_candidates")),const(1)),
                record(identity=get(at(var("view_candidates"),const(0)),"/identity"),basis=const("geometry-only"),
                    scope=const("review-first-not-identity"),canonicalWrite=const(False)),
                branch({"op":"and","items":[compare("gt",length(var("view_candidates")),const(1)),
                    compare("eq",length(var("reviewed_view_candidates")),const(1))]},
                    record(identity=get(at(var("reviewed_view_candidates"),const(0)),"/identity"),basis=const("geometry-and-reviewed-retrieval"),
                        scope=const("review-first-not-identity"),canonicalWrite=const(False)),const(None))),
            branch({"op":"and","items":[get(var("state"),"/complete"),compare("eq",var("fully_compared"),const(False)),
                get(var("subject"),"/knownness/permitsIdentity"),compare("eq",length(var("unscored_candidates")),const(1)),
                branch(compare("eq",var("best"),const(None)),const(True),
                    compare("lt",get(var("best"),"/probability"),const(policy["minimum_identity_probability"]))) ]},
                record(identity=get(at(var("unscored_candidates"),const(0)),"/identity"),basis=branch(compare("eq",length(var("index_candidates")),const(1)),const("independent-index-and-reviewed-contrast"),const("unscored-reference-and-reviewed-retrieval")),
                    scope=const("review-first-not-identity"),canonicalWrite=const(False)),const(None))),
        candidates=var("candidates"),trace=get(var("state"),"/trace"),complete=var("fully_compared"),pageScanComplete=get(var("state"),"/complete"),
        continuation=get(var("state"),"/cursor"),taxonomy=var("taxonomy"),calibration=const(policy["revision"]),knownness=get(var("subject"),"/knownness"),
        openSetHypothesis=open_set_term(var("fully_compared"),get(var("subject"),"/knownness"),var("accepted"),var("unknown"),
            length(filter_(var("candidates"),"missing",compare("eq",get(var("missing"),"/probability"),const(None)))),policy),
        missing_comparison_knowledge=map_(filter_(var("candidates"),"item",compare("eq",probability_,const(None))),"item",get(var("item"),"/identity")),canonical_write=const(False))))
    functions["compare_subject"]=function(["subject","taxonomy","operations","taxonomy_definition","characters","page_limit","maximum_pages","work","carrier","producer"],bind([
        # Admit canonical subject evidence before candidate work or any K01 graph call.
        ("characterization",get({"op":"native.invoke","request":scoped_request(var("taxonomy"),
            operation=at(var("operations"),const("taxonomy.traverse")),inputs=record(subject=get(var("subject"),"/identity"),
                observations=get(var("subject"),"/observations"),sceneryOnly=const(False)))},"/result")),
        ("state",{"op":"fold","value":{"op":"range","start":const(0),"end":integer("add",var("maximum_pages"),branch(compare("gt",length(concat(call("candidate.priority-terms",subject,definition),call("candidate.priority-identities",subject,definition))),const(0)),const(1),const(0)))},
            "initial":const({"cursor":None,"complete":False,"candidates":[],"trace":[]}),
            "body":call("candidate_page",var("acc"),var("taxonomy"),var("operations"),var("subject"),definition,var("characters"),var("page_limit"),var("work"),carrier,producer)}),
        ("classificationComplete",all_(get(var("characterization"),"/rows"),"row",
            compare("in",get(var("row"),"/observation/status"),const(["accepted","inapplicable"])))),
        ("decision",call("identity_decision",var("state"),var("subject"),var("taxonomy"))),
    ],merge(var("decision"),record(characterization=var("characterization"),classificationComplete=var("classificationComplete"),
        complete={"op":"and","items":[get(var("decision"),"/complete"),var("classificationComplete")]}))))
    return functions


def identification_program(namespace, plan, operations):
    from .identification_relations_native import relational_observation
    entries={name:operations[value] for name,value in plan["entries"].items()}
    if not {"context","source_decode","perception_decode","perception","evidence_context","interpret","default_taxonomy","measurements","construction_labels","construction_fields"}<=entries.keys():
        raise OwnedFault("incomplete_plan","Native E08 needs its actual image, native-evidence and decision paths")
    mask_policy=require_calibration(plan["mask_calibration"],"subject-mask")
    threshold=mask_policy["probability_threshold"]
    temperature,offset=mask_policy["temperature"],mask_policy["offset"]
    if not 0<threshold<1 or not 0<temperature or not math.isfinite(temperature) or not math.isfinite(offset):
        raise OwnedFault("invalid_calibration","Subject support threshold has no valid acquired domain")
    threshold_logit=temperature*math.log(threshold/(1-threshold))-offset
    if not math.isfinite(threshold_logit):
        raise OwnedFault("invalid_calibration","Subject support threshold has no finite signed logit boundary")
    inputs={"op":"input","path":""}
    from .identification_default import acquired_default_taxonomy
    default_taxonomy=acquired_default_taxonomy(plan["default_taxonomy"])
    learned_proposals={"op":"statistics.reviewed-concept-proposals",
        "value":record(producer=record(namespace=const(namespace),revision=get(inputs,"/revision")),
            model=var("reviewed_model"),source=get(var("source"),"/sha256"),
            features=get(var("perception"),"/features"),regionGroups=map_(get(var("observed"),"/subjects"),"native_subject",array(get(var("native_subject"),"/region"))),
            measurements=get(var("measurement"),"/measurements"))}
    learned_subject=bind([("native_subject",at(get(var("observed"),"/subjects"),var("native_index")))],
        merge(var("native_subject"),record(reviewedConceptProposals=map_(at(var("reviewed_batch"),var("native_index")),"subject_proposal",
        merge(var("subject_proposal"),record(subject=get(var("native_subject"),"/identity"),region=get(var("native_subject"),"/region")))))))
    enriched=bind([("reviewed_batch",learned_proposals),
        ("batch_matches",require(compare("eq",length(var("reviewed_batch")),length(get(var("observed"),"/subjects"))),const(True),"exact-reviewed-region-batch"))],
        merge(var("observed"),record(subjects=map_({"op":"range","start":const(0),"end":length(get(var("observed"),"/subjects"))},"native_index",learned_subject))))
    learned_reading=bind([("checked",get(var("reviewed_reading"),"/checked")),
        ("observed",get(var("checked"),"/value"))],merge(var("reviewed_reading"),
        record(checked=merge(var("checked"),record(value=enriched)))))
    values=[
        ("sources",get(inputs,"/nativeInputs/source")),
        ("source",require(compare("eq",length(var("sources")),const(1)),at(var("sources"),const(0)),"one-selected-source-evidence")),
        ("conditioned",bounded_image_projection(var("source"),plan)),
        ("pixels",record(shape=array(const(1),const(4),get(var("conditioned"),"/native/height"),get(var("conditioned"),"/native/width")),
            source=var("source"),sourceSha256=get(var("conditioned"),"/sourceSha256"),
            sourceRasterRetained=const(False),sampleConvention=const("normalized-decoded-rgba8"),
            originalResourcePreserved=const(True))),
        ("perception_pixels",get(var("conditioned"),"/pixels")),
        ("taxonomy_handle",get(inputs,"/taxonomy",None)),
        ("taxonomy_profile",branch(compare("eq",var("taxonomy_handle"),const(None)),const({"data":{"taxonomy":default_taxonomy["taxonomy"]},"operations":{}}),bind([
            ("queried",{"op":"native.query","request":scoped_request(var("taxonomy_handle"),operation=const("get"),kind=const("objects"),id=get(var("taxonomy_handle"),"/object"),pointer=const(""))}),
        ],get(require({"op":"and","items":[get(var("queried"),"/complete"),compare("eq",length(get(var("queried"),"/records")),const(1))]},
            at(get(var("queried"),"/records"),const(0)),"actual-canonical-taxonomy-profile"),"/payload")))),
        ("taxonomy",get(var("taxonomy_profile"),"/data/taxonomy")),
        ("directProducer",{"op":"native.query","request":const({"operation":"recognitionProducerScope","producerOperation":plan["operation"]})}
            if plan.get("continuation_protocol")!="asterion.continuation/1" else const(None)),
        ("encoded",get(native_invocation(namespace,entries["context"],record(captured_context=record(instruction=get(inputs,"/instruction"),canonicalFamilies=get(var("taxonomy"),"/families"),canonicalTerms=get(var("taxonomy"),"/terms")))),"/result")),
        ("perception",get(native_invocation(namespace,entries["perception"],record(image=var("perception_pixels"),native=get(var("encoded"),"/context"))),"/result/outputs")),
        ("mask_logits",get(var("perception"),"/mask_logits")),
        ("mask_size",integer("mul",at(get(var("mask_logits"),"/shape"),const(2)),at(get(var("mask_logits"),"/shape"),const(3)))),
        ("masks",map_({"op":"range","start":const(0),"end":const(plan["instances"])},"region",map_({"op":"range","start":const(0),"end":var("mask_size")},"pixel",
            compare("ge",at(get(var("mask_logits"),"/values"),integer("add",integer("mul",var("region"),var("mask_size")),var("pixel"))),const(threshold_logit))))),
        ("region_measurement",get(native_invocation(namespace,entries["measurements"],record(pixels=var("pixels"),masks=var("masks"),
            maskShape=array(at(get(var("mask_logits"),"/shape"),const(2)),at(get(var("mask_logits"),"/shape"),const(3))),
            landmarks=get(var("perception"),"/landmarks"),source=var("source"))),"/result")),
        ("relational",relational_observation(plan,var("source"),var("pixels"),var("perception"),threshold_logit)),
        ("measurement",merge(var("region_measurement"),record(relational=var("relational"),
            catalog=merge(get(var("region_measurement"),"/catalog"),get(var("relational"),"/catalog"))))),
        ("base_interpretation",call("identify.interpret",var("encoded"),var("perception"),var("measurement"),var("taxonomy"),var("source"),var("masks"))),
        ("reviewed_model",get(inputs,"/reviewConceptModel",None)),
        ("interpretation",branch(compare("eq",var("reviewed_model"),const(None)),var("base_interpretation"),
            merge(var("base_interpretation"),record(readings=map_(get(var("base_interpretation"),"/readings"),"reviewed_reading",learned_reading))))),
        ("interpretations",map_(get(var("interpretation"),"/readings"),"reading",bind([
            ("observed",get(var("reading"),"/checked/value")),
            ("partition",call("partition.all",get(var("observed"),"/subjects"),var("masks"),get(var("measurement"),"/measurements"),get(var("perception"),"/features"),var("source"))),
            ("identifications",map_(get(var("observed"),"/subjects"),"subject",branch(compare("eq",var("taxonomy_handle"),const(None)),
            record(subject=get(var("subject"),"/identity"),identity=const(None),status=const("characterized-with-owned-default"),canonical_write=const(False),
                characterization=get(native_invocation(namespace,entries["default_taxonomy"],record(subject=get(var("subject"),"/identity"),observations=get(var("subject"),"/observations"),sceneryOnly=const(False))),"/result"),
                taxonomyRevision=const(default_taxonomy["revision"]),corpusIdentityAuthority=const(False)),
            call("compare_subject",var("subject"),var("taxonomy_handle"),get(var("taxonomy_profile"),"/operations"),var("taxonomy"),get(inputs,"/characters",[]),
                const(plan["candidate_page_size"]),const(plan["maximum_candidate_pages"]),const(plan["graph_work_per_candidate"]),
                get(inputs,"/pregraphFit",None),var("directProducer"))))),
            ("scene",branch(compare("eq",var("taxonomy_handle"),const(None)),get(native_invocation(namespace,entries["default_taxonomy"],record(subject=const(None),observations=get(var("observed"),"/imageObservations"),sceneryOnly=compare("eq",length(get(var("observed"),"/subjects")),const(0)))),"/result"),get({"op":"native.invoke","request":scoped_request(var("taxonomy_handle"),
                operation=at(get(var("taxonomy_profile"),"/operations"),const("taxonomy.traverse")),inputs=record(subject=const(None),observations=get(var("observed"),"/imageObservations"),sceneryOnly=compare("eq",length(get(var("observed"),"/subjects")),const(0))))},"/result"))),
        ],merge(var("observed"),record(identifications=var("identifications"),scene=var("scene"),proposal=get(var("reading"),"/proposal"),
            partitions=merge(var("partition"),record(alternatives=map_(get(var("partition"),"/alternatives"),"alternative",merge(var("alternative"),
                record(identifications=call("partition.decisions",var("alternative"),var("identifications")))))))))))),
        ("unique",{"op":"and","items":[get(var("interpretation"),"/decoderComplete"),compare("eq",length(var("interpretations")),const(1)),
            get(at(var("interpretations"),const(0)),"/partitions/complete"),compare("eq",length(get(at(var("interpretations"),const(0)),"/partitions/alternatives")),const(1))]}),
    ]
    only=at(var("interpretations"),const(0))
    retained=record(source=var("source"),pixels=var("pixels"),observations=var("perception"),masks=var("masks"),measurements=var("measurement"),
        interpretations=var("interpretations"),correction=var("interpretation"),
        regionSubjects=branch(compare("eq",length(var("interpretations")),const(1)),get(only,"/subjects"),const([])),
        subjects=branch(var("unique"),get(at(get(only,"/partitions/alternatives"),const(0)),"/subjects"),const([])),
        identifications=branch(var("unique"),get(at(get(only,"/partitions/alternatives"),const(0)),"/identifications"),const([])),
        scene=branch(var("unique"),get(only,"/scene"),const(None)),scene_relations=branch(var("unique"),get(only,"/sceneRelations"),const([])),
        interpretationState=branch(var("unique"),const("grounded-interpretation"),branch(compare("gt",length(var("interpretations")),const(1)),const("ambiguous-interpretation"),const("unresolved-interpretation"))),
        taxonomy=var("taxonomy_handle"),ownedDefault=branch(compare("eq",var("taxonomy_handle"),const(None)),const(default_taxonomy),const(None)),canonical_write=const(False),calibrations=const({k:plan[k] for k in ("mask_calibration","observation_calibration","identity_calibration","knownness_calibration")}),
        ownedOperations=const(entries),empiricalAcceptance=const("pending"))
    body=bind(values,native_result("E08",namespace,plan,payload=retained,construction=retained))
    from .construction_native import native_functions
    from .identification_correction_native import correction_functions
    from .identification_partitions_native import partition_functions
    functions={
        **uuid_functions(),**value_functions(),**resource_functions(),**schema_functions(plan),**observation_functions(plan),**comparison_functions(plan),
        **native_functions(namespace,plan,entries),**correction_functions(namespace,plan,entries),**partition_functions(plan["partition_calibration"])}
    if plan.get("continuation_protocol")=="asterion.continuation/1":
        from .identification_continuation_native import identification_task_program
        preparation=values[:next(index for index,(name,_) in enumerate(values) if name=="interpretations")]
        capture=bind(preparation,record(**{name:var(name) for name in ("source","pixels","perception","masks","measurement","interpretation","taxonomy_handle","taxonomy_profile")}))
        return identification_task_program(namespace,plan,entries,functions,capture)
    return {"schema":"asterion.program/1","numericPolicy":"strict-reference-v1","functions":functions,"body":body}
