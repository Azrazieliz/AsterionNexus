"""Fit-side phone alignment witnesses tied to exact transcript and audio bytes."""
from math import isfinite

from .contracts import OwnedFault
from .identification_native import all_,filter_
from .production_native import arithmetic,integer,length,native_invocation,scoped_request
from .resolver_native import at,bind,branch,call,compare,const,get,map_,record,require,var


def observer_policy(value,evidence):
    keys={"maximumTextBytes","maximumAudioBytes","minimumMeanLogitMargin","calibration"}
    if (not isinstance(value,dict) or set(value)!=keys or
            any(type(value[k]) is not int or value[k]<=0 for k in ("maximumTextBytes","maximumAudioBytes")) or
            type(value["minimumMeanLogitMargin"]) not in (int,float) or not isfinite(value["minimumMeanLogitMargin"]) or
            value["minimumMeanLogitMargin"]<0):
        raise OwnedFault("invalid_profile","Original phoneme observation requires actual input bounds and a calibrated logit margin")
    calibration=value["calibration"]
    if (not isinstance(calibration,dict) or calibration.get("independent") is not True or
            not calibration.get("revision") or not calibration.get("evidence") or not set(calibration["evidence"])<=set(evidence)):
        raise OwnedFault("unavailable_alignment_calibration","Vocal alignment needs actual source-pinned calibration")
    return value


def fitted_acoustic_policy(value,evidence,phones):
    """The native fitted observer is an optional additional calibrated law,
    never a replacement for the signed voice model or evidence authority."""
    if not isinstance(value,dict) or set(value)!={"model","modelDigest"} or not isinstance(value["modelDigest"],str) or len(value["modelDigest"])!=64 or any(c not in "0123456789abcdef" for c in value["modelDigest"]):
        raise OwnedFault("unavailable_alignment_calibration","Acoustic observer needs its exact signed native fit result")
    model=value["model"]
    if (not isinstance(model,dict) or model.get("policy")!="asterion.voice-acoustic-phone-observer/1" or model.get("qualified") is not True or
            model.get("claimsCanonicalPronunciation") is not False or model.get("claimsSpeakerIdentity") is not False):
        raise OwnedFault("unavailable_alignment_calibration","An unqualified candidate cannot authorize phonetic observations")
    roots=model.get("roots")
    if not isinstance(roots,dict) or set(roots)!={"fit","calibration","validation"} or any(not isinstance(v,list) or not v for v in roots.values()):
        raise OwnedFault("unavailable_alignment_calibration","Acoustic observer needs separated actual source roots")
    annotation_roots=model.get("annotationRoots")
    if not isinstance(annotation_roots,dict) or set(annotation_roots)!=set(roots) or any(not isinstance(v,list) or not v for v in annotation_roots.values()):
        raise OwnedFault("unavailable_alignment_calibration","Acoustic observer needs exact independent annotation roots")
    flattened=[root for group in [*roots.values(),*annotation_roots.values()] for root in group]
    authorized=set(evidence)
    if isinstance(evidence,dict):
        authorized.update(row.get("sha256") for row in evidence.values() if isinstance(row,dict) and isinstance(row.get("sha256"),str))
    if len(set(flattened))!=len(flattened) or not set(flattened)<=authorized:
        raise OwnedFault("unavailable_alignment_calibration","Acoustic observation cannot invent or reuse independent source authority")
    cohorts=model.get("validationCohorts")
    # This function admits newly signed observers. Previously signed files
    # reopen directly through the native reader; their exact legacy laws
    # remain usable for historical diagnostic observation. A new compilation
    # cannot promote a single-population probe as robust acoustic competence.
    if (not isinstance(cohorts,dict) or len(cohorts)<2 or model.get("qualificationScope")!="every-predeclared-independent-source-cohort" or
            model.get("mayAuthorizeNewSignedModel") is not True):
        raise OwnedFault("unavailable_alignment_calibration","New acoustic validation needs each independent declared cohort")
    members=[]
    for cohort,cohort_value in cohorts.items():
        if not isinstance(cohort,str) or len(cohort)!=64 or any(c not in "0123456789abcdef" for c in cohort) or not isinstance(cohort_value,dict):
            raise OwnedFault("unavailable_alignment_calibration","Invalid acoustic validation cohort")
        metric=cohort_value.get("metrics")
        roster=cohort_value.get("roots")
        if (not isinstance(roster,list) or not roster or not isinstance(metric,dict) or
                type(metric.get("accepted")) is not int or metric["accepted"]<=0 or
                type(metric.get("precisionLower95")) not in (int,float) or not isfinite(metric["precisionLower95"]) or
                type(model.get("minimumPrecision")) not in (int,float) or not isfinite(model["minimumPrecision"]) or
                metric["precisionLower95"]<model["minimumPrecision"]):
            raise OwnedFault("unavailable_alignment_calibration","A failing independent acoustic cohort cannot authorize phonetic observations")
        members.extend(roster)
    if len(set(members))!=len(members) or set(members)!=set(roots["validation"]):
        raise OwnedFault("unavailable_alignment_calibration","Acoustic validation cohort roots must cover the exact held population")
    if model.get("acousticMetric") is not None:
        metric=model["acousticMetric"]
        calibration=model.get("calibrationCohorts")
        selection=model.get("metricSelection")
        if (not isinstance(metric,dict) or metric.get("policy")!="asterion.voice-within-class-acoustic-covariance/1" or
                not isinstance(selection,dict) or selection.get("policy")!="matched-independent-calibration-coverage/1" or
                selection.get("usesValidationForSelection") is not False or not isinstance(calibration,dict) or len(calibration)<2):
            raise OwnedFault("unavailable_alignment_calibration","Learned acoustic geometry needs separate calibration, never held-derived metric selection")
        comparison=model.get("matchedBaselineValidation")
        if (not isinstance(comparison,dict) or comparison.get("policy")!="matched-held-cohort-acoustic-metric-comparison/1" or
                comparison.get("baseline")!="scaled-euclidean" or comparison.get("replacesPreviouslySignedObserver") is not False or
                comparison.get("claimsUniversalImprovement") is not False or not isinstance(comparison.get("cohorts"),dict) or
                set(comparison["cohorts"])!=set(cohorts)):
            raise OwnedFault("unavailable_alignment_calibration","Learned acoustic geometry needs the unchanged metric comparison on the same held originals")
        for cohort,proof in comparison["cohorts"].items():
            if not isinstance(proof,dict) or proof.get("roots")!=cohorts[cohort].get("roots") or not isinstance(proof.get("metrics"),dict):
                raise OwnedFault("unavailable_alignment_calibration","Mismatched acoustic metric baseline held roster")
        members=[]
        for cohort,proof in calibration.items():
            if not isinstance(cohort,str) or len(cohort)!=64 or any(c not in "0123456789abcdef" for c in cohort) or not isinstance(proof,dict):
                raise OwnedFault("unavailable_alignment_calibration","Invalid acoustic calibration cohort")
            observed=proof.get("metrics");roster=proof.get("roots")
            if (not isinstance(roster,list) or not roster or not isinstance(observed,dict) or
                    type(observed.get("accepted")) is not int or observed["accepted"]<=0 or
                    type(observed.get("precisionLower95")) not in (int,float) or not isfinite(observed["precisionLower95"]) or
                    observed["precisionLower95"]<model["minimumPrecision"]):
                raise OwnedFault("unavailable_alignment_calibration","A failing learned-metric calibration cohort cannot authorize phonetic observations")
            members.extend(roster)
        if len(set(members))!=len(members) or set(members)!=set(roots["calibration"]):
            raise OwnedFault("unavailable_alignment_calibration","Exact calibration cohort roster required for learned acoustic geometry")
    if model.get("agreementCoverage") is not None:
        coverage=model["agreementCoverage"]
        proof=model.get("agreementCoverageComparison")
        if (model.get("acousticMetric") is None or not isinstance(coverage,dict) or
                coverage.get("policy")!="asterion.voice-acoustic-calibrated-agreement-coverage/1" or
                coverage.get("requiresBlindGeometryAgreement") is not True or coverage.get("preservesPreviouslyAcceptedRegions") is not True or
                not isinstance(proof,dict) or proof.get("policy")!="matched-held-acoustic-coverage-comparison/1" or
                proof.get("candidateAccepted") is not True or proof.get("candidate")!=coverage or
                proof.get("preservesPreviouslyAcceptedRegions") is not True or proof.get("claimsUniversalImprovement") is not False or
                proof.get("replacesPreviouslySignedObserver") is not False or
                proof.get("candidateCalibration")!=model.get("calibrationCohorts") or proof.get("candidateValidation")!=cohorts):
            raise OwnedFault("unavailable_alignment_calibration","Acoustic coverage extension must preserve the matched prior acceptance law")
        rules=coverage.get("rules");used=set();threshold=model.get("threshold")
        if not isinstance(rules,list) or not rules or type(threshold) not in (int,float) or not isfinite(threshold):
            raise OwnedFault("unavailable_alignment_calibration","Invalid learned agreement coverage roster")
        for row in rules:
            if (not isinstance(row,dict) or type(row.get("phone")) is not int or row["phone"] not in phones or row["phone"] in used or
                    type(row.get("minimumMargin")) not in (int,float) or not isfinite(row["minimumMargin"]) or not 0<row["minimumMargin"]<threshold):
                raise OwnedFault("unavailable_alignment_calibration","Acoustic coverage must use the exact learned phonetic inventory")
            used.add(row["phone"])
        earlier=proof.get("previousValidation")
        if not isinstance(earlier,dict) or set(earlier)!=set(cohorts):
            raise OwnedFault("unavailable_alignment_calibration","Acoustic coverage has no matched previous validation population")
        improves=False
        for cohort,previous in earlier.items():
            if not isinstance(previous,dict) or previous.get("roots")!=cohorts[cohort].get("roots"):
                raise OwnedFault("unavailable_alignment_calibration","Changed acoustic coverage validation roots")
            a=previous.get("metrics",{}).get("correct");z=cohorts[cohort]["metrics"].get("correct")
            if type(a) is not int or type(z) is not int or a<0 or z<a:
                raise OwnedFault("unavailable_alignment_calibration","Acoustic agreement coverage may not erase independently retained observations")
            improves|=z>a
        if not improves:raise OwnedFault("unavailable_alignment_calibration","Acoustic agreement coverage has no independently held improvement")
    examples=model.get("examples")
    if not isinstance(examples,list) or not examples or any(not isinstance(row,dict) or type(row.get("phone")) is not int or row["phone"] not in phones for row in examples):
        raise OwnedFault("unavailable_alignment_calibration","Acoustic observer phone identities must match the signed owner inventory")
    return value


def transcript_bindings(namespace,operation,inputs,maximum):
    source=get(inputs,"/transcriptResource")
    capture={"op":"native.query","request":scoped_request(source,operation=const("resourceInfo"),id=get(source,"/object"))}
    expected=get(inputs,"/transcriptSha256")
    def both(*items):return {"op":"and","items":list(items)}
    return [
        ("text_info",get(capture,"/info")),
        ("text_bound",require(both(compare("eq",get(var("text_info"),"/sha256"),expected),
            compare("le",get(var("text_info"),"/size"),const(maximum))),const(True),"bounded-exact-original-transcript")),
        ("text_bytes",get(call("read_resource",source),"/bytes")),
        ("literal_verified",require(compare("eq",{"op":"bytes.sha256","value":var("text_bytes")},expected),
            const(True),"verified-original-transcript")),
        ("literal",get(native_invocation(namespace,operation,record(bytes=var("text_bytes"))),"/result/text")),
        ("text",{"op":"text.slice","value":var("literal"),"start":get(inputs,"/transcriptSpan/0"),"end":get(inputs,"/transcriptSpan/1")}),
    ]


def output(inputs,policy):
    unit=get(var("row"),"/unit")
    support=get(var("row"),"/support")
    logits=get(var("source"),"/logits")
    selected=get(unit,"/phone")
    def range_(start,stop):return {"op":"range","start":start,"end":stop}
    rows=map_(range_(const(0),length(get(var("pronunciation"),"/units"))),"index",bind([
        ("row",record(unit=at(get(var("pronunciation"),"/units"),var("index")),
            support=at(get(var("alignment"),"/units"),var("index")))),
        ("meanMargin",get(support,"/meanLogitMargin")),
    ],record(phone=selected,start=get(unit,"/start"),end=get(unit,"/end"),
        stressMilli=integer("div",get({"op":"rational","value":arithmetic("floor",arithmetic("add",
            arithmetic("mul",get(unit,"/stress"),const(1000)),const(0.5)))},"/numerator"),const(1)),
        boundary=get(unit,"/boundary"),startSample=get(support,"/start_sample"),endSample=get(support,"/end_sample"),
        meanLogitMargin=var("meanMargin"),eligible=compare("ge",var("meanMargin"),const(policy["minimumMeanLogitMargin"])))))
    return bind([
        ("alignment",call("voice.ctc",logits,map_(get(var("pronunciation"),"/units"),"unit",get(var("unit"),"/phone")),
            get(var("source"),"/audio/shape/2"))),
        ("rows",rows),
        ("complete",all_(var("rows"),"row",get(var("row"),"/eligible"))),
    ],record(state={"op":"if","condition":var("complete"),"then":const("aligned-fit-side-hypothesis"),"else":const("underconstrained")},
        observation=record(schema=const("asterion.acoustic-pronunciation-observation/1"),
            clock=record(sampleRate=get(var("alignment"),"/sampleRate"),originalAudioRate=get(var("source"),"/originalClock"),
                observedSamples=get(var("alignment"),"/samples")),audioSource=get(var("source"),"/handle"),
            audioSha256=get(var("source"),"/sourceSha256"),transcriptSource=get(inputs,"/transcriptResource"),
            transcriptSha256=get(inputs,"/transcriptSha256"),transcriptSpan=get(inputs,"/transcriptSpan"),literal=var("text"),
            phonology=var("pronunciationAuthority"),units=var("rows"),calibrationRevision=const(policy["calibration"]["revision"]),
            partition=const("fit"),suitableForIndependentSelection=const(False),claimsCanonicalTruth=const(False)),
        fittedLexicalCandidate=branch({"op":"and","items":[var("complete"),
            compare("in",get(inputs,"/lexicalScope",None),const(["word","grapheme"])),
            compare("ne",get(inputs,"/sourceWork",None),const(None))]},
            record(id={"op":"digest","domain":"source-aligned-lexical-fit-candidate/1","value":record(
                    audio=get(inputs,"/audioSha256"),transcript=get(inputs,"/transcriptSha256"),
                    span=get(inputs,"/transcriptSpan"),locale=get(inputs,"/locale"))},
                sourceSpan=get(inputs,"/transcriptSpan"),sourceWork=get(inputs,"/sourceWork"),locale=get(inputs,"/locale"),
                audioSourceSha256=get(inputs,"/audioSha256"),scope=get(inputs,"/lexicalScope"),partition=const("fit"),units=var("rows")),
            const(None)),
        failedUnits=filter_(var("rows"),"row",compare("eq",get(var("row"),"/eligible"),const(False)))))
