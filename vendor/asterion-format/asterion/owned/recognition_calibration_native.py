"""Owned numerical calibration acquired from actual prediction/reference files.

Calibration proposals never supply their own numeric predictions or labels.
Exact admitted native records provide both, with separately pinned producers,
canonical family scope and disjoint original source/work partitions. The fitted
values enter ordinary File Creator substitution and retain their evaluation.
"""
from __future__ import annotations
from copy import deepcopy
from ..knowledge_providers import C,V,I,A,Q,R,L,T,At,List,Call,Map,Filter,Len,Merge,Concat,Both,Require,Program,finite,fail
from .knowledge_reconstruction_native import G,All,Unique,Flat
from .production_native import scoped_request

TARGETS=("mask","observation","identity","knownness","partition")
OPTIONAL_TARGETS=("portrait","joint-identity")

def calibration_policy(value, *, portrait_only=False):
    if not isinstance(value,dict):
        fail("unacquired_calibration_policy","Recognition calibration needs its actual source and numerical acquisition policy")
    policy=deepcopy(value)
    for key in ("maximumSources","maximumObservations"):
        if type(policy.get(key)) is not int or policy[key]<=0:
            fail("invalid_calibration_policy","Calibration needs a positive bounded source activation",field=key)
    banks=policy.get("banks")
    required = {"portrait"} if portrait_only else set(TARGETS)
    allowed = {"portrait"} if portrait_only else set(TARGETS+OPTIONAL_TARGETS)
    if not isinstance(banks,dict) or not banks or any(not isinstance(bank,dict) for bank in banks.values()) or not required<={bank.get("target") for bank in banks.values()}<=allowed:
        fail("incomplete_calibration_policy","Mask, canonical observations, identity, knownness and partition calibration require actual acquisition banks")
    for name,bank in banks.items():
        if not isinstance(name,str) or not name or not isinstance(bank,dict) or bank.get("target") not in TARGETS+OPTIONAL_TARGETS:
            fail("invalid_calibration_policy","Calibration bank identity and actual mechanism target required")
        for field in ("producerPointer","sourcePointer","labelPointer","referenceSourcePointer","workPointer","groupsPointer","rootsPointer","referenceKind"):
            if not isinstance(bank.get(field),str) or not bank[field]:
                fail("invalid_calibration_policy","Actual native prediction and independent reference selectors required",field=field)
        if bank["target"]=="joint-identity":
            joint=bank.get("numerical",{})
            if (bank.get("producerPointer")!="/payload/slate/producer" or bank.get("sourcePointer")!="/payload/slate/sourceBinding"
                    or bank.get("referenceSourcePointer")!="/payload/reference/sourceBinding"
                    or bank.get("labelPointer")!="/payload/reference" or bank.get("slatePointer")!="/payload/slate"
                    or bank.get("referenceKind")!="recognition:identity-band-reference"
                    or bank.get("workPointer")!="/payload/sourceWork" or bank.get("groupsPointer")!="/payload/sourceGroups"
                    or bank.get("rootsPointer")!="/payload/sourceRoots"
                    or joint.get("schema")!="asterion.identity-joint-band-policy/1" or not isinstance(joint.get("producer"),dict)
                    or not isinstance(joint.get("taxonomy"),dict) or not isinstance(bank.get("consumerPolicy"),dict)
                    or (joint.get("completeCatalogProof") is not None)!=("completeCatalogProofSource" in bank)):
                fail("invalid_calibration_policy","Joint fit only admits actual separately signed slate and blind reference contracts")
            continue
        features=bank.get("featurePointers")
        if not isinstance(features,list) or not features or any(not isinstance(path,str) or not path.startswith("/") for path in features):
            fail("invalid_calibration_policy","Calibration features must select actual retained numeric predictions")
        target=bank["target"]
        if len(features)!={"mask":1,"observation":1,"knownness":1,"identity":2,"partition":4,"portrait":3}[target]:
            fail("invalid_calibration_policy","Acquired likelihood features must match the existing native consumer",target=target)
        transforms=bank.get("featureTransforms")
        if not isinstance(transforms,list) or len(transforms)!=len(features) or any(t not in ("identity","logit-probability") for t in transforms):
            fail("invalid_calibration_policy","Every observed numerical feature requires its explicit consumer transform")
        if target=="observation" and (not isinstance(bank.get("family"),str) or not bank["family"] or not isinstance(bank.get("familyPointer"),str)):
            fail("invalid_calibration_policy","Canonical attribute calibration is bound to the actual family ID")
        if not isinstance(bank.get("consumerPolicy"),dict):
            fail("invalid_calibration_policy","Retain the actual consumer's projection, visibility, support and comparison policy")
        if target=="portrait":
            consumer=bank["consumerPolicy"]
            if (features != ["/payload/features/featureCosine","/payload/features/meanFamilyJaccard","/payload/features/sharedFamilyFraction"]
                    or transforms != ["identity"]*3
                    or bank["producerPointer"]!="/payload/producer"
                    or bank["sourcePointer"]!="/payload/sourcePair"
                    or bank["referenceSourcePointer"]!="/payload/sourcePair"
                    or bank["labelPointer"]!="/payload/label"
                    or bank["workPointer"]!="/payload/sourceWork"
                    or bank["groupsPointer"]!="/payload/sourceGroups"
                    or bank["rootsPointer"]!="/payload/sourceRoots"
                    or bank["referenceKind"]!="recognition:portrait-reference"
                    or consumer.get("comparisonSchema")!="asterion.portrait-comparison/1"
                    or not isinstance(consumer.get("taxonomyRevision"),str) or not consumer["taxonomyRevision"]
                    or any(type(consumer.get(field)) is not int or consumer[field]<=0 for field in ("minimumCommonFamilies","minimumReferenceWorks"))):
                fail("invalid_calibration_policy","Cross-original identity requires exact separate feature and support calibration")
        numerical=bank.get("numerical",{})
        if numerical.get("dimensions")!=len(features):
            fail("invalid_calibration_policy","Calibration feature shape must match its actual numerical solver")
        for field in ("maximumObservations","dimensions","maximumDimensions","maximumIterations","maximumLineSearch","minimumAcceptedWorks"):
            if type(numerical.get(field)) is not int or numerical[field]<=0:
                fail("invalid_calibration_policy","Positive complete numerical calibration grant required",field=field)
        for phase in ("fit","selection","evaluation"):
            if type(numerical.get("minimumClassWorks",{}).get(phase)) is not int or numerical["minimumClassWorks"][phase]<=0:
                fail("invalid_calibration_policy","Every calibration phase needs independent positive and negative source works")
        for field in ("gradientTolerance","rankTolerance","confidenceNormalQuantile"):
            if finite(numerical[field])<=0:
                fail("invalid_calibration_policy","Positive numerical calibration tolerance required",field=field)
        if numerical["rankTolerance"]>=1 or not 0<=finite(numerical["maximumAcceptedWorkError"])<1 or finite(numerical["ridge"])<0:
            fail("invalid_calibration_policy","Calibration numerical/risk domain differs")
        bounds=numerical.get("coefficientBounds")
        if not isinstance(bounds,list) or len(bounds)!=len(features)+1 or any(finite(row["minimum"])>finite(row["maximum"]) for row in bounds):
            fail("invalid_calibration_policy","Independent coefficient domains must include the intercept")
    return policy

def compile_recognition_calibration(namespace,plan,operations):
    derivative=plan["derivative"]
    if derivative not in ("E08","E09"):
        fail("invalid_calibration_derivative","Native recognition calibration is owned by recognition or File Creator research")
    policy=calibration_policy(plan["calibration_policy"],portrait_only=derivative=="E09");functions={}
    def define(name,args,body):functions[name]={"parameters":args,"body":body}
    def read(handle):
        return L([("queried",{"op":"native.query","request":scoped_request(handle,operation=C("get"),kind=C("objects"),id=G(handle,"/object"),pointer=C(""),retention=C("export"))})],
            Require(Both(G(V("queried"),"/complete"),Q("eq",Len(G(V("queried"),"/records")),C(1))),At(G(V("queried"),"/records"),C(0)),"actual-pinned-calibration-record"))
    define("calibration.read",["resource"],read(V("resource")))
    define("calibration.joint-policy",["bank"],L([("policy",G(V("bank"),"/numerical"))],
        T(Q("eq",G(V("policy"),"/completeCatalogProof",None),C(None)),V("policy"),
          L([("source",G(V("bank"),"/completeCatalogProofSource")),
             ("proof",Call("calibration.read",V("source")))],
            Require(Both(
                Q("eq",G(V("source"),"/namespace"),G(V("policy"),"/taxonomy/namespace")),
                Q("eq",G(V("source"),"/revision"),G(V("policy"),"/taxonomy/revision")),
                Q("eq",G(V("proof"),"/type"),C("taxonomy:complete-identity-roster-proof")),
                Q("eq",G(V("proof"),"/payload"),G(V("policy"),"/completeCatalogProof"))),
              V("policy"),"complete-canonical-roster-requires-the-actual-signed-K07-authority")))))
    define("calibration.feature",["value","transform"],T(Q("eq",V("transform"),C("identity")),V("value"),Require(Both(Q("ge",V("value"),C(0.0)),Q("le",V("value"),C(1.0))),
        L([("p",A("min",C(1.-1e-12),A("max",C(1e-12),V("value"))))],A("log",A("div",V("p"),A("sub",C(1.0),V("p"))))),"actual-calibrated-probability-domain")))
    define("calibration.row",["binding","bank","source"],L([
        ("prediction",Call("calibration.read",G(V("binding"),"/prediction"))),
        ("reference",Call("calibration.read",G(V("binding"),"/reference"))),
        ("predictionDigest",{"op":"digest","domain":"recognition-calibration-record","value":V("prediction")}),
        ("referenceDigest",{"op":"digest","domain":"recognition-calibration-record","value":V("reference")}),
        ("roots",G(V("reference"),G(V("bank"),"/rootsPointer"))),
        ("producer",G(V("prediction"),G(V("bank"),"/producerPointer"))),
        ("valid",Require(Both(Q("ne",G(G(V("binding"),"/prediction"),"/namespace"),G(G(V("binding"),"/reference"),"/namespace")),
            Q("eq",G(V("reference"),"/type"),G(V("bank"),"/referenceKind")),
            Q("eq",V("predictionDigest"),G(V("binding"),"/predictionDigest")),Q("eq",V("referenceDigest"),G(V("binding"),"/referenceDigest")),
            Q("eq",G(V("prediction"),G(V("bank"),"/sourcePointer")),G(V("reference"),G(V("bank"),"/referenceSourcePointer"))),
            T(Q("eq",G(V("bank"),"/target"),C("observation")),Q("eq",G(V("prediction"),G(V("bank"),"/familyPointer")),G(V("bank"),"/family")),C(True)),
            T(Q("eq",G(V("bank"),"/target"),C("portrait")),Both(
                Q("eq",G(V("binding"),"/independentReferenceVerified",False),C(True)),
                Q("eq",G(V("source"),"/native"),V("reference")),
                Q("eq",G(V("reference"),"/payload/schema"),C("asterion.portrait-reference-adjudication/1")),
                Q("eq",G(V("reference"),"/payload/predictionScoresSupplied"),C(False)),
                Q("eq",G(V("reference"),"/payload/partition"),G(V("binding"),"/partition")),
                Q("eq",G(V("reference"),"/payload/adjudication/body/sourcePair"),G(V("reference"),"/payload/sourcePair")),
                Q("eq",G(V("reference"),"/payload/adjudication/body/decision"),T(G(V("reference"),"/payload/label"),C("same"),C("distinct"))),
                Q("eq",G(V("prediction"),"/type"),C("recognition:portrait-prediction")),
                Q("eq",G(V("prediction"),"/payload/state"),C("measured-not-adjudicated")),
                Q("eq",G(V("prediction"),"/payload/taxonomyRevision"),G(G(V("bank"),"/consumerPolicy"),"/taxonomyRevision")),
                Q("eq",G(V("prediction"),"/payload/identityVerified"),C(False)),
                Q("eq",G(V("prediction"),"/payload/canonicalWrite"),C(False)),
                Q("eq",Len(G(V("prediction"),"/payload/sourceRoots")),C(2)),
                Q("ne",At(G(V("prediction"),"/payload/sourceRoots"),C(0)),At(G(V("prediction"),"/payload/sourceRoots"),C(1))),
                All(G(V("prediction"),"/payload/sourceRoots"),Q("in",V("item"),V("roots"))),
                All(G(V("prediction"),"/payload/sourceGroups"),Q("in",V("item"),G(V("reference"),G(V("bank"),"/groupsPointer"))))),C(True)),
            T(Q("eq",G(V("bank"),"/target"),C("joint-identity")),Both(
                Q("eq",G(V("binding"),"/independentReferenceVerified",False),C(True)),
                Q("eq",G(V("source"),"/native"),V("reference")),
                Q("eq",G(V("reference"),"/payload/schema"),C("asterion.identity-band-reference-adjudication/1")),
                Q("eq",G(V("reference"),"/payload/reference/sourceBinding"),G(V("reference"),"/payload/adjudication/body/reference/sourceBinding")),
                Q("eq",G(V("prediction"),"/payload/sourceAperture"),G(V("reference"),"/payload/sourceAperture")),
                Q("eq",G(V("binding"),"/sourceRoots"),G(V("reference"),"/payload/sourceRoots")),
                Q("eq",G(V("binding"),"/sourceGroups"),G(V("reference"),"/payload/sourceGroups")),
                Q("eq",G(V("prediction"),"/type"),C("recognition:identity-band-prediction")),
                Q("eq",G(V("prediction"),"/payload/slate/schema"),C("asterion.identity-candidate-band/1")),
                Q("eq",G(V("prediction"),"/payload/slate/producer"),G(G(V("bank"),"/numerical"),"/producer")),
                Q("eq",G(V("prediction"),"/payload/slate/taxonomy"),G(G(V("bank"),"/numerical"),"/taxonomy")),
                Q("eq",G(V("reference"),"/payload/reference/taxonomy"),G(G(V("bank"),"/numerical"),"/taxonomy")),
                Q("eq",G(V("reference"),"/payload/reference/predictorScoresSupplied"),C(False)),
                Q("eq",G(V("reference"),"/payload/partition"),G(V("binding"),"/partition")),
                Q("ne",G(G(V("binding"),"/reference"),"/namespace"),G(V("producer"),"/namespace"))),C(True)),
            Q("gt",Len(V("roots")),C(0)),All(V("roots"),Q("in",V("item"),G(V("source"),"/evidenceRoots",List(G(V("source"),"/root"))))),
            Q("in",G(V("binding"),"/partition"),C(["fit","selection","evaluation"]))),C(True),"independent-actual-prediction-reference-source-binding"))],
        Merge(R(id=G(V("binding"),"/id"),partition=G(V("binding"),"/partition"),
            sourceWork=G(V("reference"),G(V("bank"),"/workPointer")),sourceGroups=G(V("reference"),G(V("bank"),"/groupsPointer")),sourceRoots=V("roots"),
            predictionSource=G(G(V("binding"),"/prediction"),"/namespace"),referenceSource=G(G(V("binding"),"/reference"),"/namespace"),producer=V("producer")),
            T(Q("eq",G(V("bank"),"/target"),C("joint-identity")),
                R(slate=G(V("prediction"),G(V("bank"),"/slatePointer")),reference=G(V("reference"),G(V("bank"),"/labelPointer")),
                    sourceBinding=G(V("prediction"),G(V("bank"),"/sourcePointer"))),
                R(features=Map({"op":"range","start":C(0),"end":Len(G(V("bank"),"/featurePointers"))},
                    Call("calibration.feature",G(V("prediction"),At(G(V("bank"),"/featurePointers"),V("item"))),At(G(V("bank"),"/featureTransforms"),V("item")))),
                  label=G(V("reference"),G(V("bank"),"/labelPointer")),weight=C(1.0))))))
    coefficients=G(G(V("fit"),"/calibration"),"/logisticCoefficients")
    scalar=Require(Q("gt",At(coefficients,C(1)),C(0.0)),R(temperature=A("div",C(1.0),At(coefficients,C(1))),offset=A("div",At(coefficients,C(0)),At(coefficients,C(1)))),"monotone-scalar-calibration-consumer")
    positive=G(G(V("fit"),"/calibration"),"/positiveThreshold");negative=G(G(V("fit"),"/calibration"),"/negativeThreshold")
    parameters=T(Q("eq",V("target"),C("mask")),Merge(scalar,R(probability_threshold=positive)),
        T(Q("eq",V("target"),C("observation")),Merge(scalar,R(minimum_supported_probability=positive,supportedFamilies=List(G(V("bank"),"/family")))),
        T(Q("eq",V("target"),C("knownness")),Merge(scalar,R(minimum_known_probability=positive,maximum_unknown_probability=negative)),
        T(Q("eq",V("target"),C("identity")),R(logistic_coefficients=coefficients,minimum_identity_probability=positive,maximum_unknown_probability=negative),
            T(Q("eq",V("target"),C("portrait")),R(schema=C("asterion.portrait-reference-calibration/1"),logistic_coefficients=coefficients,
                minimum_same_probability=positive,maximum_distinct_probability=negative),
                R(logistic_coefficients=coefficients,minimum_duplicate_probability=positive,maximum_distinct_probability=negative))))))
    define("calibration.consumer",["bank","fit"],L([("target",G(V("bank"),"/target"))],
        T(Q("eq",V("target"),C("joint-identity")),V("fit"),Merge(G(V("bank"),"/consumerPolicy"),parameters,
        R(revision=G(V("fit"),"/revision"),evidence=G(G(V("fit"),"/calibration"),"/evidence"),independent=G(G(V("fit"),"/calibration"),"/independent"),
            producer=G(G(V("fit"),"/calibration"),"/producer"),independenceScope=G(G(V("fit"),"/calibration"),"/independenceScope"),
            independentEvaluation=G(G(V("fit"),"/calibration"),"/evaluation"),numericalFit=G(G(V("fit"),"/calibration"),"/fit"),generalQualityAcceptance=C(False))))))
    selected=Filter(G(G(V("source"),"/native",{}),"/observations",[]),Q("eq",G(G(V("item"),"/value",{}),"/kind"),C("recognition-calibration")))
    # Direct signed native references enter through the host's verified
    # pair binder; legacy non-portrait observation sources remain usable.
    define("calibration.sources",["source"],Concat(Flat(Map(selected,
        Map(G(G(V("observation"),"/value"),"/bindings"),R(bank=G(V("binding"),"/bank"),source=V("source"),binding=V("binding")),"binding"),"observation")),
        Map(G(V("source"),"/calibrationBindings",[]),R(bank=G(V("binding"),"/bank"),source=V("source"),binding=V("binding")),"binding")))
    define("calibration.bank",["name","bindings"],L([
        ("bank",At(C(policy["banks"]),V("name"))),
        ("selected",Filter(V("bindings"),Q("eq",G(V("item"),"/bank"),V("name")))),
        ("rows",Map(V("selected"),Call("calibration.row",G(V("item"),"/binding"),V("bank"),G(V("item"),"/source")))),
        ("sourceRoots",Unique(Flat(Map(V("selected"),Concat(List(G(G(V("item"),"/source"),"/root")),
            T(G(G(V("item"),"/binding"),"/independentReferenceVerified",False),
                List(G(G(V("item"),"/binding"),"/predictionRoot"),G(G(V("item"),"/binding"),"/referenceRoot")),C([]))))))),
        ("bounded",Require(Q("le",Len(V("rows")),C(policy["maximumObservations"])),C(True),"bounded-actual-calibration-observations")),
        ("fit",T(Q("gt",Len(V("rows")),C(0)),
            T(Q("eq",G(V("bank"),"/target"),C("joint-identity")),
              {"op":"statistics.fit-joint-identity-calibration","observations":V("rows"),"policy":Call("calibration.joint-policy",V("bank"))},
              {"op":"statistics.fit-recognition-calibration","observations":V("rows"),"policy":G(V("bank"),"/numerical")}),
            R(state=C("unresolved"),reason=C("no-independent-observations"))))],R(name=V("name"),target=G(V("bank"),"/target"),
            family=G(V("bank"),"/family",None),fit=V("fit"),rows=Len(V("rows")),sourceRoots=V("sourceRoots"))))
    body=L([("bounded",Require(Q("le",Len(I("/evidence")),C(policy["maximumSources"])),C(True),"bounded-calibration-source-frontier")),
        ("bindings",Flat(Map(I("/evidence"),Call("calibration.sources",V("item"))))),
        ("known",Require(All(V("bindings"),Q("in",G(V("item"),"/bank"),C(list(policy["banks"])))),C(True),"actual-owned-calibration-bank")),
        ("results",Map(C(list(policy["banks"])),Call("calibration.bank",V("item"),V("bindings")))),
        ("complete",All(V("results"),Q("eq",G(G(V("item"),"/fit"),"/state"),C("fitted"))))],
        R(fittedKnowledge={"op":"object","entries":Map(Filter(V("results"),Q("eq",G(G(V("item"),"/fit"),"/state"),C("fitted"))),List(
            Concat(C("recognition.calibration/"),G(V("item"),"/name")),
            R(schema=C("asterion.native-fitted-knowledge/1"),derivative=C(derivative),kind=C("recognition-calibration"),value=Call("calibration.consumer",At(C(policy["banks"]),G(V("item"),"/name")),G(V("item"),"/fit")),
                target=G(V("item"),"/target"),family=G(V("item"),"/family"),sourceScope=R(sourceRoots=G(V("item"),"/sourceRoots")),independentlyAccepted=C(False))))},
            derivative=C(derivative),evidence=Map(I("/evidence"),G(V("item"),"/root")),uncertainty=R(calibration=V("results"),generalQualityAcceptance=C("pending"),numericalFitPerformed=C(True)),
            state=T(V("complete"),C("fitted-unaccepted-native-knowledge"),C("missing-independent-native-evidence")),sourceRevision=I("/revision"),canonicalWrite=C(False),acquisitionPerformed=C(False)))
    return Program(body,functions)



def pinned_joint_fit(calibration_pin, handle):
    """Read the exact separately authorized signed fitted artifact via native scope."""
    if (not isinstance(calibration_pin,dict) or set(calibration_pin)!={"namespace","revision","object","fitRevision"}
            or any(not isinstance(calibration_pin[field],str) or not calibration_pin[field] for field in calibration_pin)
            or any(len(calibration_pin[key])!=64 or any(symbol not in "0123456789abcdef" for symbol in calibration_pin[key])
                   for key in ("revision","fitRevision"))
            or not calibration_pin["object"].startswith(calibration_pin["namespace"]+":")):
        fail("invalid_calibration_policy","Joint posterior application requires the exact separately authorized signed fitted artifact")
    admitted_handle=Require(Both(*[Q("eq",G(handle,"/"+key),C(calibration_pin[key]))
        for key in ("namespace","revision","object")]),handle,"authorized-exact-joint-fit-handle")
    return L([("entry",joint_evidence_record(admitted_handle)),("fitted",G(V("entry"),"/payload")),
              ("value",G(V("fitted"),"/value"))],Require(Both(
        Q("eq",G(V("entry"),"/id"),C(calibration_pin["object"])),
        Q("eq",G(V("fitted"),"/schema"),C("asterion.native-fitted-knowledge/1")),
        Q("eq",G(V("fitted"),"/derivative"),C("E08")),
        Q("eq",G(V("fitted"),"/target"),C("joint-identity")),
        Q("eq",G(V("value"),"/revision"),C(calibration_pin["fitRevision"]))),V("value"),
        "actual-owned-signed-joint-fit"))


def joint_evidence_record(handle):
    query={"op":"native.query","request":scoped_request(handle,operation=C("get"),kind=C("objects"),
             id=G(handle,"/object"),pointer=C(""))}
    return L([("page",query)],Require(Both(G(V("page"),"/complete"),Q("eq",Len(G(V("page"),"/records")),C(1))),
        At(G(V("page"),"/records"),C(0)),"actual-pinned-joint-calibration-input"))


def joint_result(applied, *, include_coverage=True):
    return R(state=G(applied,"/state"),posterior=G(applied,"/posterior"),calibration=G(applied,"/calibration"),
        reason=G(applied,"/reason",None),scope=G(applied,"/scope",None),
        canonicalWrite=G(applied,"/canonicalWrite"),
        **({"candidateCoverageComplete":G(applied,"/candidateCoverageComplete",None)} if include_coverage else {}))


def joint_identity_prediction_program(calibration_pin):
    """Apply an owner-pinned fitted artifact to actual admitted signed slates."""
    return Program(L([
        ("prediction",joint_evidence_record(I("/slateSource"))),
        ("fitted",pinned_joint_fit(calibration_pin,I("/calibrationSource"))),
        ("authority",Require(Both(
           Q("eq",G(V("prediction"),"/type"),C("recognition:identity-band-prediction")),
           Q("eq",G(V("prediction"),"/payload/slate/producer/namespace"),G(I("/slateSource"),"/namespace")),
           Q("eq",G(V("prediction"),"/payload/slate/producer/namespace"),G(V("prediction"),"/payload/retainedConstruction/namespace")),
           Q("eq",G(V("prediction"),"/payload/slate/producer/revision"),G(V("prediction"),"/payload/retainedConstruction/revision")),
           Q("gt",Len(G(V("prediction"),"/payload/retainedPageDigests")),C(0))),
           C(True),"actual-owned-joint-calibration-and-signed-slate")),
        ("applied",{"op":"statistics.apply-joint-identity-calibration",
                    "slate":G(V("prediction"),"/payload/slate"),"calibration":V("fitted")})],
        joint_result(V("applied"), include_coverage=False)))
