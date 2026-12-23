"""D26 connections to the ordinary D11 / D12 / D13 and G11 producers.

Never run an omitted file or a parameter update here. The original and the
one-chunk variant are admitted by the independent private experiment reader;
all conventional artifacts still pass through their existing domain readers.
"""
from hashlib import sha256

from .d26_visual_omission import _export, _invocations, cache_scope, fail, verify_device
from .independent_package import Allocation, chunk_ref, expect, raw
from .package import native_dispatch_body
from .wp04_g13_learned_closure import (_digest, _outputs_use_owned_parameters,
    _project, _signed_bound, _SignedChunk, _verify_parameter_bytes)


OUTPUT = "d26-independent-domain"
DOMAIN = "all_general_domains"
CREATED = "trainable_creator_output"
ROUTES = {"E05": ("D11","G07","complete_form"), "E06": ("D12","G08","character_identity_invoked"),
          "E07": ("D13","G09","long_document")}
ROLES = {"music":"flow", "acoustic":"flow", "speech":"performance",
         "singing":"singing_performance", "document":"document"}
LEARNERS = {
    "flow": ("tensor.flow","/field","velocity",("state","native","time")),
    "performance": ("tensor.program","","hz",("tokens","native")),
    # Identity-bound singing takes pitch centres from the requested notes.
    # The learned voicing control, not the unused pitch residual, reaches K01.
    "singing_performance": ("tensor.program","","voiced",("tokens","native")),
    "document": ("sequence.decode","/forward","logits",("tokens","native")),
}
ACQUIRE = "asterion.acquire.parameters"


def g13_creator(task):
    # G11's two all-sixteen tracks stay mandatory and distinct. G13 may
    # independently qualify a real new target via precisely the same E09
    # publication/clean-use reader without claiming credit for either track.
    return (task.get("gate")=="G13" and task.get("profile") in ROUTES
            and task.get("workedObservations",{}).get("D26",{}).get(CREATED)==CREATED
            and task.get("instruments",{}).get(CREATED,{}).get("identity")=="D26/"+CREATED
            and "D26" in task.get("fixtures",()) and task.get("constructionMode") is None)


def _spatial(task):
    """Signed existing G13 production; its fixture roster intentionally stays empty."""
    profile=task.get("profile")
    if task.get("gate")!="G13" or profile not in ("E03","E04"):
        return None
    from .wp04_g13_learned_qualification import _metric, _observables
    scope={"profile":profile,"sources":{}}
    keys=set(_observables(scope))
    if (task.get("fixtures")!=[] or set(task.get("observables",()))!=keys or
            any(task.get("instruments",{}).get(key,{}).get("identity")!=_metric(scope,key)
                or task["instruments"][key].get("kind")!="exact" for key in keys)):
        return None
    return profile


def require_companion_request(task, binding):
    expected=_spatial(task)
    if expected and (not binding or binding.get("profile")!=expected or "motion" in binding["sources"]):
        fail("ordinary G13 spatial coverage requires its own signed, unclipped execution and recovered reader")


def validate_companions(tasks):
    # Existing G13 mandatory routes cannot be replaced by unrelated numeric
    # tasks. E03 / E04 remain their own original, separately qualified gates.
    if not {"E03","E04"} <= {_spatial(task) for task in tasks}:
        fail("the ordinary signed E03 and E04 unclipped G13 qualification cases are both required")
    if not any(g13_creator(task) for task in tasks):
        fail("G13 requires its own actual E09 creation and independently reopened callable target")
    visual={"owned_global_learned_closure","actual_parameters","unfamiliar_knowledge","immutable_receiver"}
    for task in tasks:
        named=task.get("workedObservations",{}).get("D26",{})
        for claim in (visual|{"heldout_quality"}).intersection(named):
            observable=named[claim]
            instrument=task["instruments"][observable]
            if (task["profile"]!="E01" or task["gate"]!="G13"
                    or instrument["identity"]!="D26/"+claim
                    or (observable!="independent_quality" if claim=="heldout_quality" else instrument["kind"]!="exact")):
                fail("technical ownership and held-out artistic judgment need separate independent observations")


def technical_measurement(profile, *, export_policy, max_input_bytes, creator=False):
    """Exact host readback for the G13 target or G09 ordinary text admission."""
    from .independent_metrics import compile_instrument
    if profile not in ROUTES or not creator and profile!="E07":
        fail("Sound and Voice already use their original independently signed domain measures")
    label=CREATED if creator else "long_document"
    root="/conventional/"+OUTPUT
    if creator:
        witness=root+"/actualCallableTrainingGraph"
        checks=[
            {"actual":root+"/targetSha256","relation":"equal","otherActual":"/conventional/g11-independent-created-package/sha256"},
            {"actual":witness+"/profile","relation":"equal","literal":profile},
            {"actual":witness+"/trainingOperation","relation":"equal","literal":ACQUIRE},
            {"actual":witness+"/parameterBytes","relation":"greater-or-equal","literal":4},
            {"actual":witness+"/reachableTrainableEdges","relation":"greater-or-equal","literal":1},
            {"actual":witness+"/trainingExecuted","relation":"equal","literal":False}]
    else:
        artifact=root+"/independentTakes/document/actualOutput"
        checks=[{"actual":artifact+"/mediaType","relation":"equal","literal":"text/plain"},
                {"actual":artifact+"/bytes","relation":"greater-or-equal","truth":"/minimumTextBytes"}]
    descriptor={"operation":"evaluation.measure/D26/"+label,"export_policy":export_policy,
        "max_input_bytes":max_input_bytes,"specification":{"schema":"asterion.independent-measurement/1",
        "metric":"D26/"+label,"measure":"assertions","kind":"exact","actual":"","truth":"/D26Domain",
        "maximumElements":4096,"maximumChecks":len(checks),"maximumLoss":0,"checks":checks,
        "observationScope":"Independently reopened actual operative target or complete long document; not a quality or training result"}}
    compile_instrument(descriptor)
    return descriptor


def allocation(task):
    named = task.get("workedObservations",{}).get("D26",{})
    selected = set(named).intersection((DOMAIN, CREATED))
    if not selected:
        return None
    profile = task.get("profile")
    if len(selected)!=1 or profile not in ROUTES or "D26" not in task.get("fixtures",()):
        fail("an unrelated fixture cannot supply the nonvisual domain or callable Creator result")
    kind = next(iter(selected))
    fixture, gate, dimension = ROUTES[profile]
    dimensions = set(task.get("observables",()))
    actual = named[kind]
    if kind == DOMAIN:
        if (task.get("gate") != gate or fixture not in task.get("fixtures",()) or actual != dimension
                or profile=="E05" and "nonmusic_impulses" not in dimensions
                or profile=="E06" and "notes" not in dimensions):
            fail("the actual paired Sound, Character speech/singing or long Writer observation is required")
    elif not g13_creator(task) and (task.get("gate")!="G11" or actual!="learned_closures" or not
            {"all_sixteen_original","all_sixteen_reconstruction"}.intersection(dimensions)):
        fail("the trainable output must be an actual independently captured and cleanly operated E09 target")
    if kind==DOMAIN and profile in ("E05","E06"):
        if profile=="E05":
            from .d11_sound_trials import GATES
        else:
            from .d12_voice_trials import GATES
        if any(task.get("instruments",{}).get(key,{}).get("identity")!=metric or
               task["instruments"][key].get("kind")!="exact" for key,metric in GATES.items()):
            fail("D26 must retain the actual independently reopened ordinary domain instruments")
    if actual not in dimensions or task.get("instruments",{}).get(actual,{}).get("kind")!="exact":
        fail("the technical connection requires an exact independent instrument, not a quality score")
    return kind


def validate_domains(tasks):
    selected = {(allocation(row),row.get("profile")) for row in tasks}
    if not {(DOMAIN,profile) for profile in ROUTES} <= selected or not any(k==CREATED for k,_ in selected):
        fail("missing actual music/acoustic, speech/singing, long writing or independent trainable construction")


def seal_creator(request, *, identity, profile, stratum, independent_group, evidence, held_out_roots,
                 annex_clauses, export_policy, max_input_bytes, instrument, budget):
    """Seal a separate G13 target using the existing real E09 start, finish,
    physical capture and clean native operation request. No G11 mode credit."""
    from .native_evaluation import observed_fingerprint
    from .wp04_instrument_enrollment import seal_trial_request
    from .g11_created_trials import frozen_route
    descriptor=technical_measurement(profile,creator=True,export_policy=export_policy,max_input_bytes=max_input_bytes)
    metric=descriptor["specification"]["metric"]
    binding={CREATED:{"identity":metric,"kind":"exact","owner":instrument.owner,"revision":instrument.revision}}
    sealed=seal_trial_request(request,[descriptor],instruments={metric:instrument},bindings=binding,budget=budget)
    fields={"identity":identity,"profile":profile,"stratum":stratum,"independent_group":independent_group,"evidence":evidence}
    truth={"D26Domain":{"heldOutRoots":list(held_out_roots)}}
    frozen={**fields,"gate":"G13","fixtures":["D26"],"observables":[CREATED],
        "workedObservations":{"D26":{CREATED:CREATED}},"annexClauses":list(annex_clauses),
        "instruments":binding,"requestDigest":observed_fingerprint(sealed,budget),
        "truthDigest":observed_fingerprint(truth,budget)}
    created=frozen_route(sealed,frozen,truth=truth)
    freeze(frozen,truth,sealed,None,None,None,created)
    return frozen,{**fields,"request":sealed,"truth":truth}


def bind_domain(frozen, trial, scope, *, budget):
    """Compose with an original ordinary enrollment *before* freezing the cohort.

    Never change its signed instruments, request, evidence or source route. The
    additional protected truth is committed through the normal trial digest.
    """
    from .native_evaluation import observed_fingerprint
    profile=frozen.get("profile")
    if (profile not in ROUTES or trial["identity"]!=frozen["identity"] or "D26" in frozen["fixtures"]
            or "D26Domain" in trial["truth"] or "D26" in frozen.get("workedObservations",{})
            or observed_fingerprint(trial["request"],budget)!=frozen["requestDigest"]
            or observed_fingerprint(trial["truth"],budget)!=frozen["truthDigest"]):
        fail("only an intact, distinct original enrollment can be paired with the D26 readback")
    name,actual={"G11":(CREATED,"learned_closures"),"G13":(CREATED,CREATED)}.get(
        frozen["gate"],(DOMAIN,ROUTES[profile][2]))
    truth={**trial["truth"],"D26Domain":scope}
    merged={**frozen,"fixtures":[*frozen["fixtures"],"D26"],
            "workedObservations":{**frozen.get("workedObservations",{}),"D26":{name:actual}},
            "truthDigest":observed_fingerprint(truth,budget)}
    allocation(merged)
    return merged,{**trial,"truth":truth}


def freeze(frozen, truth, request, sound, voice, writing, created):
    kind = allocation(frozen)
    scope = truth.get("D26Domain")
    if kind is None:
        if scope is not None:
            fail("a D26 domain observation cannot be supplied outside its actual allocation")
        return None
    if not isinstance(scope,dict) or not isinstance(request.get("verifiedIndependentTrialInstruments"),dict):
        fail("D26 domain instruments must be independently signed and reopened")
    profile=frozen["profile"]
    held=scope.get("heldOutRoots")
    if not isinstance(held,list) or not held or len(held)>65536 or not all(_digest(k) for k in held):
        fail("the protected case requires independent original held-out evidence identities")
    if kind==CREATED:
        if (not created or not created.get("clean") or set(scope)!={"heldOutRoots"}
                or created["artifact"] not in request.get("outputObservations",{}).get("candidate",{})):
            fail("a Creator training readback needs the clean held-out invocation of its own published artifact")
        return {"profile":profile,"creator":created,"role":created["producer"],"held":held}
    routed={"E05":sound,"E06":voice,"E07":writing}[profile]
    if not routed:
        fail("D26 must use its ordinary domain-specific production, not a substitute experiment")
    experiment=request["experiments"]["candidate"]
    fields={"heldOutRoots","takes"}
    if profile=="E07":
        fields.add("minimumTextBytes")
        role=routed["producer"]
        takes={"document":next(row for row in experiment["steps"] if row["id"]==routed["step"])}
        inputs=takes["document"]["request"]["inputs"]
        if (type(scope.get("minimumTextBytes")) is not int or not 20<scope["minimumTextBytes"]<=routed["maximumBytes"]
                or routed["format"]!="txt" or inputs.get("realizationMode","learned")!="learned"
                or inputs.get("documentAction","create")!="create" or any(inputs.get(key) is not None
                    for key in ("originalText","documentSource","documentPlan","writingPlanChoice"))):
            fail("D26 long Writer must author the independently bounded new document, not a source edit")
    else:
        role=routed["route"]["producer"]
        takes={row["id"]:row for row in routed["steps"]}
        if profile=="E06":
            fields.add("characterBody")
            if not _digest(scope.get("characterBody")):
                fail("the exact callable K01 vocal body omission is required")
    cases=scope.get("takes")
    if (set(scope)!=fields or role not in experiment.get("immutableReceivers",())
            or not isinstance(cases,dict) or set(cases)!=set(takes)):
        fail("each actual immutable production case must have a distinct frozen comparison")
    nonces=set()
    for case in cases.values():
        if not isinstance(case,dict) or set(case)!={"weight","phone"} or not _digest(case["weight"]):
            fail("each produced take needs a real reachable weight and exact cache comparison")
        nonce=cache_scope(case["phone"])["caseNonce"]
        if nonce in nonces:
            fail("independent phone comparisons cannot be reused for another take")
        nonces.add(nonce)
    return {"profile":profile,"takes":takes,"role":role,"held":held,"scope":scope,
            "character":None if voice is None else voice["route"]["character"]}


def _signed_program(reader, mechanism, kernel, scratch):
    budget=reader.budget
    effect=["candidate:parameters"] if kernel=="tensor.acquire" else []
    with reader.semantic_record("mechanisms",mechanism) as row:
        if row is None:
            fail("missing signed mechanism for "+kernel)
        kind=expect(row.field("type"),"text")
        body=_project(row.field("payload"),budget,scratch)
        actual=body["body"]
        if (body.get("origin")!="asterion-developed" or body.get("entry")!="run"
                or body.get("abi")!="asterion.native/1" or body.get("effects")!=effect
                or body.get("nativeKernel",kernel)!=kernel or not isinstance(actual,_SignedChunk)
                or actual["kind"]!=6 or effect and body.get("acquisitionGrantRequired") is not True):
            fail("a pure producer and a separately authorized native trainer are distinct operations")
        if (kernel in ("native.program","tensor.acquire") and kind!="owned:program-closure"
                or kernel not in ("native.program","tensor.acquire") and
                (kind!="owned:learned-closure" or body.get("acquisitionState") not in ("trained_candidate","accepted"))):
            fail("the signed mechanism is not the selected learned or operative closure")
        with reader.chunk(actual["chunk"]) as blob:
            budget.charge(work=len(blob.data)*2)
            bound=_signed_bound(blob.data)
            if (blob.kind!=6 or len(blob.data)!=actual["bytes"] or sha256(blob.data).hexdigest()!=body["bodySha256"]
                    or blob.data!=native_dispatch_body(body["program"],max_input_bytes=bound,kernel=kernel)):
                fail("the actual dispatcher does not execute the signed local program")
    with reader.semantic_record("objects",body["program"],with_payload_digest=True) as obj:
        if obj is None:
            fail("the selected operation has no actual owned program")
        program=_project(obj[0].field("payload"),budget,scratch)
        return body,program,obj[1],bound


def _training_graph(reader, child, learner, pointer, graph, reachable, held, scratch):
    from .portable_acquisition import policy, escaped
    delivery=_export(reader,ACQUIRE)
    mechanism,trainer,program_hash,limit=_signed_program(reader,delivery,"tensor.acquire",scratch)
    contract=mechanism.get("contract",{})
    budget=reader.budget
    if (contract.get("id")!=ACQUIRE+"/1" or contract.get("owner_revision")!="self"
            or contract.get("effects")!=["candidate:parameters"] or trainer.get("schema")!="asterion.native-acquisition/1"
            or trainer.get("origin")!="asterion-developed" or trainer.get("source")!="authenticated-operational-episodes"
            or trainer.get("releaseAuthority")!="independent-evolution-gates"
            or not isinstance(trainer.get("policy"),dict) or policy(trainer["policy"])["maximumInputBytes"]!=limit):
        fail("training must use the target's signed, bounded, episode-authorized parameter operation")
    with reader.semantic_record("objects",_export(reader,"asterion.profile")) as profile:
        if profile is None or expect(profile.field("type"),"text")!="asterion:profile":
            fail("missing independently reopened target profile")
        root=profile.field("payload")
        item=root.field("data").field("nativeAcquisitionOperations").field(ACQUIRE)
        if (expect(root.field("operations").field(ACQUIRE),"text")!=delivery
                or expect(item.field("mechanism"),"text")!=delivery or expect(item.field("program"),"text")!=mechanism["program"]):
            fail("the actual target owner has not enrolled its acquisition export")
    path="/payload"+pointer
    program=learner["program"]
    key=program+"#"+path
    route=trainer["graphs"].get(key,{})
    if (route.get("object")!=program or route.get("pointer")!=path or route.get("outputs")!=graph["outputs"]
            or route.get("inputSignatures")!=graph["inputs"] or not isinstance(route.get("parameters"),dict)
            or set(route["parameters"])!=set(graph["parameters"])):
        fail("training and clean production select different graphs or parameter edges")
    bindings=trainer["bindings"]+trainer["lineageBindings"]+trainer["stateBindings"]
    assets=learner.get("acquiredAssets",[])
    scratch.reserve(480*(len(bindings)+len(assets)+len(held)))
    excluded=set(held)
    catalog={row["name"]:(index,row) for index,row in enumerate(assets)}
    if len(catalog)!=len(assets):
        fail("ambiguous acquired asset name")
    writes={}
    for row in bindings:
        budget.charge(work=1)
        location=(row["table"],row["id"],row["pointer"])
        if location in writes:
            fail("conflicting writeback authority over one graph location")
        writes[location]=row["parameter"]
    selected={}
    for local,edge in graph["parameters"].items():
        name=route["parameters"][local]
        declared=trainer["parameters"][name]
        budget.charge(work=1+len(edge["chunks"])+len(local))
        if (any(declared.get(f)!=edge.get(f) for f in ("bytes","shape","dtype","sha256","chunks","initializer"))
                or writes.get(("objects",program,path+"/parameters/"+escaped(local)))!=name):
            fail("a target-local parameter has no exact operative graph writeback")
        if local not in reachable:
            continue
        if "nativeModelRevision" in learner:
            model=learner["nativeModelRevision"]
            source=edge["owned_name"]
            if name!=model+"/"+source or declared["owned_name"]!=source:
                fail("the graph parameter has a different native model or identity")
            owned=learner["parameters"][source]
            lineage=learner["parameterAcquisition"][source]
            aliases=("/parameters/"+escaped(source),"/parameterAcquisition/"+escaped(source))
        else:
            index,asset=catalog[name]
            model=asset["model"]
            owned=asset["descriptor"]
            lineage=asset["acquisition"]
            base="/acquiredAssets/"+str(index)+"/"
            if (declared.get("trainable")!=asset.get("trainable",False)
                    or asset.get("origin")!="asterion-developed" or asset.get("state") not in ("trained_candidate","accepted")):
                fail("the Creator cannot promote an unacquired or frozen asset")
            aliases=(base+"descriptor",base+"acquisition",base+"state")
        budget.charge(work=len(lineage["evidence"])+len(owned["chunks"])+len(declared["chunks"]))
        if (any(writes.get(("mechanisms",child,"/payload"+alias))!=name for alias in aliases)
                or any(owned.get(k)!=edge.get(k) for k in ("bytes","shape","dtype","chunks","sha256"))
                or not all(isinstance(span,_SignedChunk) for row in (edge,declared,owned) for span in row["chunks"])
                or not _digest(model) or model!=declared["originModel"] or declared["acquisition"]!=lineage
                or type(lineage.get("updates")) is not int or lineage["updates"]<=0 or not lineage.get("objectives")
                or not lineage["evidence"] or any(root in excluded for root in lineage["evidence"])):
            fail("a reachable graph edge has stale aliases or missing or contaminated acquisition lineage")
        if declared.get("trainable") is True:
            selected[local]=(name,declared)
    if not selected:
        fail("the executed output depends on no trainable parameter of its own file")
    return selected,{"trainingOperation":ACQUIRE,"trainingMechanism":delivery,"trainingProgramSha256":program_hash,
                     "graph":key,"reachableTrainableEdges":len(selected)}


def _active_adjoints(graph, output, budget, scratch):
    """Mirror the native reverse pass's differentiable edges, not just use.

    A mask or embedding *index* can affect a prediction but cannot learn via
    that branch. Do not count it as a parameter reachable by this objective.
    """
    scratch.reserve(192*(sum(len(row["inputs"]) for row in graph["nodes"])+1))
    active={graph["outputs"][output]}
    for node in reversed(graph["nodes"]):
        budget.charge(work=1+len(node["inputs"]))
        op=node["op"]
        if node["id"] not in active or op in ("constant","position_grid","not_equal","threshold_mask"):
            continue
        for index, name in enumerate(node["inputs"]):
            if (op,index) not in (("embedding",0),("attention",3)):
                active.add(name)
    return active


def _actual_weight(reader, selected, reachable, omitted, size, excluded):
    """Byte-check the frozen omission, or one real trainable edge on the new closure."""
    for local,(name,declaration) in selected.items():
        edge=reachable[local]
        spans=edge["chunks"]
        reader.budget.charge(work=1+len(spans))
        if omitted is not None and not any(s=={"chunk":omitted,"kind":6,"bytes":size} for s in spans):
            continue
        acquisition=declaration["acquisition"]
        if not _digest(declaration["originModel"]) or set(acquisition["evidence"]).intersection(excluded):
            fail("actual trained lineage is missing or contaminated by protected evidence")
        # Normalize the two schemas by catalog identity, never digest equality:
        # a relocated target may have no separate Python owned_name field.
        source={k:declaration[k] for k in ("shape","dtype","sha256","bytes","chunks")}
        raw_edge={k:edge[k] for k in source}
        proof=_verify_parameter_bytes(reader,{"parameters":{name:source},"parameterAcquisition":{name:acquisition}},
            {local:{**raw_edge,"owned_name":name}},reader.budget,{})[name]
        return {"parameter":name,"model":declaration["originModel"],"parameterBytes":proof["bytes"],
                "parameterSha256":proof["sha256"],"evidence":proof["evidence"]}
    fail("the removed span is not on the actual executed learned output path")


def observe_signed(reader, dispatch, omitted=None, kind=None, size=None):
    report=reader.report()
    if (report["profile"]!=dispatch["profile"] or report["authority"]!="authorized-for-observation"
            or omitted is not None and (kind!=6 or not size)):
        fail("the exact signed native producer is required")
    operation=dispatch["operation"]
    root=_export(reader,operation)
    budget=reader.budget
    signatures=expect(reader.selected.document.root.field(2),"array")
    budget.charge(work=32*len(signatures))
    result={"profile":report["profile"],"directOperation":operation,"directMechanism":root,
            "producerKeys":[sha256(raw(sig.field(0),32)).hexdigest() for sig in signatures]}
    if report["profile"]=="K01":
        with reader.semantic_record("mechanisms",root) as identity:
            body=identity.field("payload")
            address,wire_kind,extent=chunk_ref(body.field("body"))
            if (address.hex()!=omitted or (wire_kind,extent)!=(kind,size)
                    or expect(body.field("bodySha256"),"text")!=dispatch["body"]):
                fail("the deletion is not the actually invoked Character vocal body")
            with reader.chunk(address) as actual:
                budget.charge(work=len(actual.data))
                if sha256(actual.data).hexdigest()!=dispatch["body"]:
                    fail("the invoked K01 body is not the missing original byte span")
        return {**result,"bodySha256":dispatch["body"]}
    with Allocation(budget) as scratch:
        body,producer,program_hash,_=_signed_program(reader,root,"native.program",scratch)
        child=dispatch["learned"]
        if (root!=dispatch["mechanism"] or body["bodySha256"]!=dispatch["body"]
                or not any(name==child for name,_ in _invocations(producer,report["namespace"],budget,scratch))):
            fail("the actual ordinary producer does not dispatch the claimed learned role")
    kernel,pointer,output,required=LEARNERS[dispatch["role"]]
    with Allocation(budget) as scratch:
        learner,program,learned_hash,_=_signed_program(reader,child,kernel,scratch)
        if kernel=="tensor.flow":
            schedule=program.get("integration",{})
            if (any(schedule.get(k)!=v for k,v in (("time","time"),("state","state"),("velocity","velocity"),("output","state")))
                    or type(schedule.get("steps")) is not int or schedule["steps"]<=0):
                fail("the active sound field does not integrate its own learned velocity")
        if kernel=="sequence.decode":
            context=[key for key,port in program["context_inputs"].items() if port=="context_tensor"]
            if len(context)!=1 or program["token_input"]==context[0]:
                fail("Writer requires independent token and contextual decoder inputs")
            output,required=program["logits_output"],(program["token_input"],context[0])
        graph=program[pointer[1:]] if pointer else program
        reachable=_outputs_use_owned_parameters(graph,budget,scratch,output=output,required=required)
        selected,training=_training_graph(reader,child,learner,pointer,graph,reachable,dispatch["held"],scratch)
        active=_active_adjoints(graph,output,budget,scratch)
        selected={key:value for key,value in selected.items() if key in active}
        training["reachableTrainableEdges"]=len(selected)
        weight=_actual_weight(reader,selected,reachable,omitted,size,dispatch["held"])
        return {**result,**training,**weight,"programSha256":program_hash,"learnedProgramSha256":learned_hash,
                "learnedMechanism":child,"learnedRole":dispatch["role"],"learnedOutput":output,"trainingExecuted":False}


def selection(result, profile, mode):
    """Project the role from the actual ordinary construction, never the plan."""
    produced=result["result"]
    matches=[obj["payload"] for obj in produced["objects"] if obj.get("id")==produced.get("construction")
             and obj.get("type")=="owned:"+profile+"-construction"]
    if len(matches)!=1:
        fail("a single actual typed construction is required")
    body=matches[0]
    role=ROLES[mode]
    if profile=="E05":
        if (not body.get("scoreTokens") or not body.get("stems") or body.get("nativeScore") is not None
                or any(not row.get("latent") or not row.get("tokens") or row.get("nativeSource",{}).get("sourceBinding")
                       for row in body["stems"])):
            fail("the actual master must originate in the learned score and source fields")
    elif profile=="E06":
        head,series,field=("voiced","voicing","value") if mode=="singing" else ("hz","pitch","valueHz")
        values=body.get("acousticPerformance",{}).get(head,{}).get("values")
        controls=body.get("performance",{}).get(series)
        segments=body.get("timeline",{}).get("segments")
        if (body.get("deliveryMode")!=mode or not isinstance(segments,list) or not segments
                or not isinstance(values,list) or len(values)<len(segments)
                or not isinstance(controls,list) or len(controls)!=len(segments)
                or any(control.get("sample")!=segments[i]["start_sample"] or control.get(field)!=values[i]
                       for i,control in enumerate(controls))):
            fail("the selected learned voice head must actually feed the performed controls")
    elif (not body.get("tokens") or body.get("grammarRealization") is not None
          or body.get("revision") is not None or body.get("sourceDocument") is not None):
        fail("the actual Writer must realize a new learned document")
    return {"profile":profile,"role":role,"learned":body["ownedOperations"][role],
            "mechanism":result["mechanism"],"body":result["receipt"]["body"]}


def created_observation(reader, outcome, route):
    """Reopen the retained E09-created target and its actual training entry on every replay."""
    target=route["creator"]
    state=outcome.native_state["steps"]
    clean=state[target["clean"]]
    actual=clean["result"]
    selected=actual.get("learnedDispatch")
    profile=route["profile"]
    key,role={"E05":("sound","flow"),"E06":("voice","performance"),"E07":("writing","document")}[profile]
    report=reader.report()
    if (not isinstance(selected,dict) or selected.get("profile")!=profile or selected.get("role")!=role
            or selected.get("body")!=clean["observation"]["nativeReceipt"].get("body")
            or actual.get("creatorActive") is not False or actual.get("ordinaryReadOnlyOpening") is not True
            or any(actual.get(k)!=report[k] for k in ("namespace","revision","profile"))
            or state[target["capture"]]["result"]["report"]["signedManifestChunk"]!=report["signedManifestChunk"]):
        fail("the independently reopened trainable program is not the actual clean G11 successor")
    return observe_signed(reader,{**selected,"operation":target[key]["operation"],"held":route["held"]})


def _take(state, route, mode):
    step=route["takes"][mode]
    row=state["steps"][step["id"]]
    actual=row["result"]
    source=state["receiversBefore"][route["role"]]
    if (state["receiversBefore"]!=state["receiversAfter"] or source.get("materialized") is not True
            or source.get("authority")!="authorized-for-observation"
            or any(actual.get(k)!=source[k] for k in ("namespace","revision"))
            or row["observation"].get("actualNativeDispatch") is not True
            or row["observation"]["nativeReceipt"].get("body")!=actual["receipt"]["body"]):
        fail("the original signed receiver or native production changed")
    return {**selection(actual,route["profile"],mode),"operation":step["request"]["operation"],"held":route["held"]}


def _character(state,route):
    observed=[]
    for step in route["takes"].values():
        result=state["steps"][step["id"]]["result"]["result"]
        body=next(o["payload"] for o in result["objects"] if o.get("id")==result["construction"])
        observed.append((step["request"]["inputs"]["voiceIdentity"]["operation"],body["realization"]["receipt"]["body"]))
    if len(set(observed))!=1:
        fail("speech and singing did not invoke the same actual Character identity body")
    return {"profile":"K01","operation":observed[0][0],"body":observed[0][1]}


def capture(session, outcome, route):
    """Use existing host-only physical variants; no damaged file is invoked."""
    state=outcome.native_state
    role=route["role"]
    if session.primary!=role or outcome.profile!=route["profile"]:
        fail("an unrelated native primary cannot discharge D26")
    proofs={}
    for mode,case in route["scope"]["takes"].items():
        dispatch=_take(state,route,mode)
        proofs[mode]=session.closure_variant_observation(role,"d26-"+mode,case["weight"],domain_dispatch=dispatch)
    if route["character"] is not None:
        proofs["character"]=session.closure_variant_observation(route["character"],"d26-character",
            route["scope"]["characterBody"],domain_dispatch=_character(state,route))
    return proofs


def _check_proof(state, role, proof, omitted, dispatch):
    source=state["receiversBefore"][role]
    witnessed=proof["d26Omission"]
    if (any(proof.get(k)!=source[k] for k in ("namespace","revision","signedManifestChunk"))
            or proof.get("baselineClosureDigest")!=source["closureDigest"] or proof.get("omittedDigest")!=omitted
            or proof.get("actualLocatorAbsent") is not True or proof.get("requiredClosureRejected") is not True
            or proof.get("nativeExecutionObserved") is not False or witnessed.get("profile")!=dispatch["profile"]
            or witnessed.get("directOperation")!=dispatch["operation"]):
        fail("the independently omitted bytes do not belong to the actual immutable production")
    if dispatch["profile"]=="K01":
        if witnessed.get("bodySha256")!=dispatch["body"]:
            fail("the removed Character body was not actually called")
    elif (witnessed.get("learnedRole")!=dispatch["role"] or witnessed.get("learnedMechanism")!=dispatch["learned"]
            or witnessed.get("directMechanism")!=dispatch["mechanism"] or not witnessed.get("parameterBytes")
            or not witnessed.get("reachableTrainableEdges") or set(dispatch["held"]).intersection(witnessed["evidence"])):
        fail("the frozen learned operator, training or excluded evidence changed")
    return witnessed


def observe(outcome, records, route, host, budget):
    state=outcome.native_state
    if "creator" in route:
        target=route["creator"]
        package=records[target["artifact"]]
        witness=package["decoded"]["d26CallableTrainer"]
        if (package["sha256"]!=state["steps"][target["clean"]]["result"]["sourceSha256"]
                or not witness.get("reachableTrainableEdges") or witness["trainingExecuted"] is not False):
            fail("the Creator clean operation and the independently inspected trainer belong to different files")
        return {"targetSha256":package["sha256"],"actualCallableTrainingGraph":witness,"empiricalAcceptance":False}
    proofs=state["d26DomainOmissions"]
    if not isinstance(host,dict) or set(host)!=set(route["takes"]):
        fail("the independent device comparison grant does not match the full set of ordinary takes")
    extra_keys=[]
    if route["character"] is not None:
        identity=_check_proof(state,route["character"],proofs["character"],route["scope"]["characterBody"],
                              _character(state,route))
        extra_keys=identity["producerKeys"]
    takes={}
    for mode,step in route["takes"].items():
        case=route["scope"]["takes"][mode]
        proof=_check_proof(state,route["role"],proofs[mode],case["weight"],_take(state,route,mode))
        artifact=outcome.outputs[step["artifacts"][0]["id"]]
        mime="text/plain" if mode=="document" else "audio/wav"
        if artifact.media_type!=mime or mode=="document" and artifact.size<route["scope"]["minimumTextBytes"]:
            fail("missing actual native master or independently bounded long document")
        measured={"mediaType":mime,"bytes":artifact.size,"sha256":artifact.sha256}
        device=verify_device(case["phone"],host[mode],budget,source=state["receiversBefore"][route["role"]],
            dispatch=proof,producer_keys=proof["producerKeys"]+extra_keys,mime=mime,actual=measured)
        takes[mode]={"actualOutput":measured,"weight":proof,"signedDeviceObservation":device["signedReceiptSha256"]}
    return {"independentTakes":takes,"empiricalAcceptance":False,"trainingExecuted":False}
