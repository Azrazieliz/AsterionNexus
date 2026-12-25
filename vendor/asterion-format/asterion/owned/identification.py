"""Evidence-grounded perception, ordered taxonomy and Character graph use.

Recognition hypotheses remain inferred. Taxonomy/Character owners retain their
canonical records; missing comparison knowledge cannot eliminate a candidate.
The actual source pixels, masks, support, calibration and query receipts remain
available alongside every identity decision.
"""
from __future__ import annotations

from dataclasses import asdict
import math

from .contracts import OwnedFault, digest
from .resources import handle_from_record
from .resolver import object_schema
from .structured import DecodePolicy, decode_values


def observation_schema(families, *, instances, maximum_nodes, maximum_relations, maximum_quantities, string_bytes=1024, measurements=None):
    label = {"type": "string", "minLength": 1, "maxLength": string_bytes}
    number = {"type": "number", "maxDigits": 20}
    array = lambda value, limit, minimum=0: {"type": "array", "items": value, "minItems": minimum, "maxItems": limit}
    measurement_ids=sorted(measurements or {})
    quantity = object_schema({"id": label, "measurement": {"enum":measurement_ids}}) if measurement_ids else {"type":"null"}
    quantity_capacity=maximum_quantities if measurement_ids else 0
    node = object_schema({"id": label, "role": label, "type": label, "side": label,
                          "quantities": array(quantity, quantity_capacity), "support_region": {"type": "integer", "minimum": 0, "maximum": instances-1}})
    port = object_schema({"role": label, "node": label})
    relation = object_schema({"id": label, "type": label, "ports": array(port, maximum_nodes, 1),
                              "quantities": array(quantity, quantity_capacity)})
    attributes = []
    image_attributes = []
    for identity, family in sorted(families.items()):
        terms = family.get("terms", family.get("values", {}))
        terms = list(terms) if isinstance(terms, dict) else [t if isinstance(t, str) else t["id"] for t in terms]
        if not terms:
            continue
        target=image_attributes if family.get("scope")=="image" else attributes
        target.append(object_schema({"family": {"const": identity}, "values": array({"enum": sorted(terms)}, len(terms)),
            "visibility": {"enum": ["visible", "occluded", "not-visible", "uncertain"]},
            "applicability": {"enum": ["applicable", "inapplicable", "unknown"]},
            "probability": {**number, "minimum": 0, "maximum": 1}, "evidenceGroup": label}))
    attribute = {"oneOf": attributes} if attributes else {"type": "null"}
    subject = object_schema({"region": {"type": "integer", "minimum": 0, "maximum": instances-1},
        "nodes": array(node, maximum_nodes, 1), "relations": array(relation, maximum_relations),
        "attributes": array(attribute, len(families) if attributes else 0)})
    image_attribute={"oneOf":image_attributes} if image_attributes else {"type":"null"}
    scene_port=object_schema({"role":label,"subject_region":{"type":"integer","minimum":0,"maximum":instances-1},"node":label})
    scene_relation=object_schema({"id":label,"type":label,"ports":array(scene_port,maximum_nodes,1),"quantities":array(quantity,quantity_capacity)})
    return object_schema({"subjects": array(subject, instances), "scene_relations": array(scene_relation, maximum_relations),
                          "image_attributes":array(image_attribute,len(image_attributes))})


def admitted_handle(context, value, role):
    if isinstance(value, dict) and not value.get("lease"):
        candidates = [handle for handle in context.handles if handle.namespace == value.get("namespace") and handle.revision == value.get("revision")
                      and (handle.object_id == value.get("object", value.get("object_id")) if value.get("object", value.get("object_id")) else handle.representation == "asterion.profile")]
        if len(candidates) == 1:
            return candidates[0]
        raise OwnedFault("unavailable_source", "Canonical association needs its actual uniquely attached Character handle",
                         selected_count=len(candidates))
    requested = handle_from_record(value, role=role)
    for actual in context.handles:
        if (actual.namespace, actual.revision, actual.object_id, actual.lease, actual.lease_epoch, actual.generation, actual.selector) == (requested.namespace, requested.revision, requested.object_id, requested.lease, requested.lease_epoch, requested.generation, requested.selector):
            return actual
    raise OwnedFault("permission_denied", "Comparison source is outside the actual pinned native context")


def exact_record(context, handle, pointer):
    result = context.query(handle, {"operation": "get", "kind": "objects", "pointer": pointer})
    if not result.get("complete") or len(result.get("records", ())) != 1 or result["records"][0].get("present") is False:
        raise OwnedFault("unavailable_source", "Native comparison record is unavailable or incomplete")
    row = result["records"][0]
    return row["value"] if "value" in row else row["payload"]


def require_calibration(record, name):
    if not isinstance(record, dict) or not record.get("revision") or not record.get("evidence") or record.get("independent") is not True:
        raise OwnedFault("unacquired", "Identification decision lacks independent owned calibration", mechanism=name)
    return record


def calibrated_probability(value, calibration):
    temperature = float(calibration["temperature"])
    offset = float(calibration.get("offset", 0))
    if not 0 < temperature or not all(map(math.isfinite, (temperature, offset))):
        raise OwnedFault("invalid_calibration", "Actual calibration numerical domain differs")
    value = min(1-1e-12, max(1e-12, float(value)))
    logit = (math.log(value / (1-value)) + offset) / temperature
    return 1 / (1 + math.exp(-max(-700, min(700, logit))))


def grounded_quantities(rows, catalog, region):
    quantities={}
    for row in rows:
        measurement=catalog.get(row["measurement"])
        if row["id"] in quantities or measurement is None or region is not None and measurement["region"]!=region:
            raise OwnedFault("unsupported_observation","Graph quantity lacks unique actual same-subject measured support")
        quantities[row["id"]]=measurement
    return quantities


def observed_attribute(row,source,subject,support,*,assets,families,scope):
    family=row["family"]
    bank=assets.get("observation_calibration")
    if isinstance(bank,dict) and isinstance(bank.get("families"),dict):
        calibration=bank["families"].get(family)
    else:
        calibration=bank
    if calibration is None or calibration.get("supportedFamilies") is not None and family not in calibration["supportedFamilies"]:
        if family not in families or families[family].get("scope")!=scope or not set(row["values"])<=set(families[family]["terms"]):
            raise OwnedFault("unsupported_observation","Observation differs from the actual canonical family/term/scope")
        return {**row,"subject":subject,"source":source,"status":"deferred-review","support":{"mask":support,"probability":None,"epistemic":"inferred-observation"},
            "calibration":None,"conflicts":[],"resolutionState":"uncalibrated-canonical-family","evidenceGroup":digest({"source":source,"subject":subject,"group":row["evidenceGroup"]})}
    calibration=require_calibration(calibration,"observation/"+family)
    threshold=calibration["minimum_supported_probability"]
    if not 0<threshold<1 or family not in families or families[family].get("scope")!=scope or not set(row["values"])<=set(families[family]["terms"]):
        raise OwnedFault("unsupported_observation","Observation differs from its actual selected family/term/scope/calibration")
    probability=calibrated_probability(row["probability"],calibration)
    status="inapplicable" if row["applicability"]=="inapplicable" else "not-visible" if row["visibility"]=="not-visible" else "accepted" if row["visibility"]=="visible" and row["applicability"]=="applicable" and probability>=threshold else "deferred-review"
    return {**row,"subject":subject,"status":status,"source":source,
        "support":{"mask":support,"probability":probability,"epistemic":"inferred-observation"},
        "calibration":calibration["revision"],"conflicts":[],"resolutionState":"observed-not-canonical",
        "evidenceGroup":digest({"source":source,"subject":subject,"group":row["evidenceGroup"]})}


def subject_graph(subject, source, masks, *, assets, families, budget, measurements):
    region = subject["region"]
    identity = digest({"source": source, "region": region})
    nodes, edges = {}, {}
    for row in subject["nodes"]:
        if row["id"] in nodes or row["support_region"] != region:
            raise OwnedFault("cross_subject_evidence", "Observed graph role crosses subject masks or repeats identity")
        quantities = grounded_quantities(row["quantities"],measurements,region)
        nodes[row["id"]] = {**{k: row[k] for k in ("role", "type", "side")}, "quantities": quantities,
                             "source": source, "subject": identity, "region": region, "status": "inferred"}
    for row in subject["relations"]:
        ports = {port["role"]: port["node"] for port in row["ports"]}
        if row["id"] in edges or len(ports) != len(row["ports"]) or not set(ports.values()) <= nodes.keys():
            raise OwnedFault("conflicting_observation", "Observed relation has absent, repeated or cross-subject native roles")
        edges[row["id"]] = {"type": row["type"], "ports": ports, "quantities": grounded_quantities(row["quantities"],measurements,region),
                             "source": source, "subject": identity, "status": "inferred"}
    observations = {}
    for row in subject["attributes"]:
        family = row["family"]
        if family not in families or family in observations:
            raise OwnedFault("conflicting_observation", "Canonical family assignment differs or repeats")
        observations[family]=observed_attribute(row,source,identity,masks[region],assets=assets,families=families,scope="subject")
        budget.charge(work=1)
    return {"identity": identity, "region": region, "nodes": nodes, "relations": edges, "observations": observations,
            "source": source, "canonical_write": False}


def _pregraph_cue_sort_key(candidate):
    priority = candidate.get("preGraphCuePriority")
    if not isinstance(priority, dict) or priority.get("scope") != "same-subject-calibrated-positive-cue-priority-only":
        return 0.0
    strength = priority.get("maximumObservationSupport")
    if priority.get("posterior") is not False or priority.get("exclusionAuthority") is not False or (
            type(strength) not in (int, float) or not 0 <= strength <= 1):
        return 0.0
    return -strength


def compare_collection(context, subject, taxonomy, request, assets):
    from .identification_open_set import identity_decision_policy,open_set_result
    policy=identity_decision_policy(require_calibration(assets.get("identity_calibration"),"identity"))
    from ..knowledge_projection import projection_policy
    projection = projection_policy(policy.get("projection"))
    minimum = policy.get("minimum_comparable_quantities", 1)
    if type(minimum) is not int or minimum <= 0:
        raise OwnedFault("invalid_calibration", "Identity calibration requires a positive measured-support minimum")
    if request.get("taxonomy_cursor") is not None:
        raise OwnedFault("unavailable_continuation", "A bare page cursor cannot stand for the preceding candidate evidence; resume the captured product task")
    cursor, candidates, traces, complete = request.get("taxonomy_cursor"), [], [], False
    seen_cursors = set()
    page_limit = request["candidate_page_size"]
    page_budget = request["maximum_candidate_pages"]
    if page_limit <= 0 or page_budget <= 0:
        raise OwnedFault("invalid_budget", "Canonical candidate traversal requires positive limits")
    # Admit the subject-local canonical family traversal before any candidate
    # page or Character graph is requested. Missing families stay missing.
    characterization = context.invoke(request["taxonomy_traverse_contract"], {
        "subject": subject["identity"], "observations": subject["observations"], "sceneryOnly": False})
    classification_complete = all(row["observation"]["status"] in ("accepted", "inapplicable")
                                 for row in characterization["rows"])
    # Actual source-owned paging and comparison operate through the attached
    # semantic contracts. No Character graph is trained into the receiver.
    for _ in range(page_budget):
        inputs = {**request["taxonomy_page_inputs"], "revision": taxonomy.revision, "limit": page_limit}
        if "cursor" in next(o for o in context.offers if o.contract == request["taxonomy_page_contract"]).input_roles:
            inputs["cursor"] = cursor
        elif cursor is not None:
            raise OwnedFault("incompatible_contract", "Taxonomy page contract omitted its real continuation role")
        page = context.invoke(request["taxonomy_page_contract"], inputs)
        if page["revision"] != taxonomy.revision:
            raise OwnedFault("stale_receipt", "Taxonomy candidate page changed source revision")
        compared = context.invoke(request["taxonomy_compare_contract"], {**request["taxonomy_compare_inputs"],
            "subject": subject["identity"], "observations": subject["observations"], "candidates": page["entries"]})
        page_results = {}
        for candidate in sorted(compared["candidates"], key=_pregraph_cue_sort_key):
            result = {**candidate, "graph": None, "probability": None, "status": "unresolved"}
            linked = candidate.get("character")
            if linked is not None:
                if (candidate.get("associationStatus") != "associated" or not isinstance(linked, dict)
                        or not all(linked.get(key) for key in ("namespace", "revision", "object"))):
                    raise OwnedFault("invalid_query", "Comparison requires the resolved canonical Character link")
                try:
                    character = admitted_handle(context, linked, "character-comparison")
                except OwnedFault as failure:
                    # Only a missing or ambiguous selected profile abstains.
                    # Denied authority, incomplete mounted data and graph faults
                    # are not observations about an absent Character.
                    if failure.code != "unavailable_source":
                        raise
                    result["status"] = "comparison-knowledge-unavailable"
                    result["missing"] = {"code": failure.code, "details": failure.details}
                    result["comparisonSource"] = {"schema": "asterion.recognition-character-profile-source/1",
                        "state": "ambiguous-selected-profile" if failure.details["selected_count"] else "no-selected-profile",
                        **{key: linked[key] for key in ("namespace", "revision", "object")}}
                else:
                    native_inputs = {"observed": {"nodes": subject["nodes"], "relations": subject["relations"],
                        "source": subject["source"], "projectionPolicy": projection},
                        "unmatchedCost": policy["unmatched_cost"], "unmatchedRelationCost": policy["relation_missing_cost"],
                        "relationMismatchCost": policy["relation_conflict_cost"], "maximumSearchWork": request["graph_work_per_candidate"]}
                    profile = context.query(character, {"operation": "get", "kind": "objects", "id": character.object_id, "pointer": ""})
                    if profile.get("complete") is not True or len(profile.get("records", ())) != 1:
                        raise OwnedFault("unavailable_dependency", "Pinned Character profile is not fully available through this clip")
                    payload = profile["records"][0]["payload"]
                    if payload.get("data", {}).get("character", {}).get("identity", {}).get("canonicalForm") != linked.get("localIdentity", candidate["identity"]):
                        raise OwnedFault("invalid_query", "Pinned Character graph has a different K07-bound identity")
                    mechanism = payload["operations"].get("character.graph-match")
                    if mechanism is None:
                        match = context.query(character, {"operation": "characterGraphMatch", **native_inputs})
                    else:
                        offers = [offer for offer in context.offers if (offer.owner, offer.revision, offer.mechanism) ==
                                  (character.namespace, character.revision, mechanism)]
                        if len(offers) != 1:
                            raise OwnedFault("unavailable_dependency", "Actual Character matching closure has no unique admitted native offer")
                        match = context.invoke_offer(offers[0], {**native_inputs, "maximumFrontierStates": request["graph_frontier_states"]})
                    result["graph"] = match
                    assignments = match["assignments"]
                    matched = sum(pair["state"] == "assigned" for pair in assignments)
                    comparable = sum(row.get("quantitySupport", {}).get("compared", 0) for row in [*assignments, *match.get("relations", ())])
                    result["measuredQuantityCount"] = comparable
                    actual_projection = match.get("source", {}).get("projection")
                    result["projection"] = actual_projection
                    projection_supported = True
                    if projection and projection["model"] == "perspective-articulated-image/1":
                        projection_supported = isinstance(actual_projection, dict) and all((
                            actual_projection.get("model") == projection["model"],
                            actual_projection.get("calibration") == projection["revision"],
                            actual_projection.get("state") == "heldout-projection",
                            actual_projection.get("independentlyEvaluated") is True,
                            actual_projection.get("fitExcludedFromProjectionScore") is True,
                            actual_projection.get("heldoutUsedForSelection") is False))
                    if projection_supported and match.get("globalOptimumWithinTolerance") is True and matched > 0 and comparable >= minimum:
                        variables = [1.0, match["bestCost"] / max(1, len(assignments)), matched / max(1, len(assignments))]
                        coefficients = policy["logistic_coefficients"]
                        if len(coefficients) != len(variables) or not all(math.isfinite(x) for x in coefficients):
                            raise OwnedFault("invalid_calibration", "Graph likelihood calibration domain differs")
                        logit = sum(a*b for a,b in zip(coefficients, variables))
                        result["probability"] = 1 / (1 + math.exp(-max(-700, min(700, logit))))
                        result["status"] = "compared-inferred"
                    else:
                        result["status"] = ("unresolved-articulated-projection" if not projection_supported else
                            "insufficient-comparable-evidence" if match.get("globalOptimumWithinTolerance") is True else "partial-graph-comparison")
            else:
                result["status"] = "comparison-knowledge-unavailable"
                result["comparisonSource"] = {"schema": "asterion.recognition-character-profile-source/1",
                    "state": "no-selected-profile", "namespace": None, "revision": None, "object": None}
            identity = candidate["identity"]
            if identity in page_results:
                raise OwnedFault("invalid_query", "Duplicate surviving canonical candidate in the same page")
            page_results[identity] = result
        candidates.extend(page_results[candidate["identity"]] for candidate in compared["candidates"])
        traces.append({"cursor": cursor, "evidence": compared, "entries": [e["identity"] for e in page["entries"]]})
        cursor = page["next_cursor"]
        if cursor is None:
            complete = True
            break
        cursor_key=digest(cursor)
        if cursor_key in seen_cursors:
            raise OwnedFault("invalid_query", "Taxonomy cursor failed to advance")
        seen_cursors.add(cursor_key)
    ranked = sorted((c for c in candidates if c["probability"] is not None), key=lambda c: (-c["probability"], c["identity"]))
    unresolved = [c["identity"] for c in candidates if c["probability"] is None]
    decision, status = None, "unresolved"
    if complete and not unresolved and ranked:
        best, runner = ranked[0], ranked[1]["probability"] if len(ranked)>1 else 0.0
        if subject["knownness"]["permitsIdentity"] and best["probability"] >= policy["minimum_identity_probability"] and best["probability"] > runner and best["probability"] - runner >= policy["minimum_margin"]:
            decision, status = best["identity"], "identified-inferred"
        elif all(c["probability"] <= policy["maximum_unknown_probability"] for c in ranked):
            status = "unknown-under-calibrated-scope"
        else:
            status = "ambiguous"
    if decision is None and status!="unknown-under-calibrated-scope" and subject["knownness"]["openSetUnknown"]:
        status="unknown-perceptual-domain"
    fully_compared = bool(complete and not unresolved and ranked)
    return {"subject": subject["identity"], "identity": decision, "status": status, "candidates": candidates,"knownness":subject["knownness"],
            "trace": traces, "complete": fully_compared and classification_complete, "pageScanComplete": complete,
            "characterization": characterization, "classificationComplete": classification_complete,
            "continuation": cursor, "taxonomy": asdict(taxonomy),
            "calibration": policy["revision"],"openSetHypothesis":open_set_result(fully_compared,
                subject["knownness"],decision is not None,status=="unknown-under-calibrated-scope",len(unresolved),policy),
            "missing_comparison_knowledge": unresolved, "canonical_write": False}


def _knownness(logit,mask,policy):
    from .identification_correction_native import knownness_policy
    policy=knownness_policy(policy)
    probability=1/(1+math.exp(-max(-700.,min(700.,(float(logit)+policy["offset"])/policy["temperature"]))))
    coverage=float(mask.sum())/mask.size
    supported=coverage>=policy["minimum_visible_fraction"]
    return {"probability":probability,"visibleFraction":coverage,"supported":supported,
        "permitsIdentity":supported and probability>=policy["minimum_known_probability"],
        "openSetUnknown":supported and probability<=policy["maximum_unknown_probability"],"calibration":policy["revision"],"canonicalWrite":False}


def check_reading(reading,source,masks,knownness,*,assets,families,measurements,budget):
    subjects=[]
    used=set()
    for subject in reading["subjects"]:
        region=subject["region"]
        if region in used or not 0<=region<len(masks) or not masks[region].any():
            raise OwnedFault("unsupported_observation","Subject mask is duplicated or lacks actual support")
        used.add(region)
        graph=subject_graph(subject,source,masks,assets=assets,families=families,budget=budget,measurements=measurements)
        graph["knownness"]=_knownness(knownness[region],masks[region],assets["knownness_calibration"])
        subjects.append(graph)
    image={}
    for row in reading["image_attributes"]:
        if row["family"] in image:
            raise OwnedFault("conflicting_observation","Image-level canonical family is repeated")
        image[row["family"]]=observed_attribute(row,source,None,None,assets=assets,families=families,scope="image")
    scene=[]
    seen=set()
    by_region={subject["region"]:subject for subject in subjects}
    for edge in reading["scene_relations"]:
        if edge["id"] in seen:
            raise OwnedFault("conflicting_observation","Scene relation identity is repeated")
        seen.add(edge["id"])
        ports=[];roles=set()
        for port in edge["ports"]:
            target=by_region.get(port["subject_region"])
            if target is None or port["node"] not in target["nodes"] or port["role"] in roles:
                raise OwnedFault("unsupported_observation","Scene relation lacks a unique actual subject/role/node")
            roles.add(port["role"])
            ports.append({**port,"subject":target["identity"]})
        quantities=grounded_quantities(edge["quantities"],measurements,None)
        if any(value["region"] not in {port["subject_region"] for port in ports} for value in quantities.values()):
            raise OwnedFault("unsupported_observation","Scene quantity refers outside the actual participating subjects")
        scene.append({**edge,"ports":ports,"quantities":quantities,"canonicalWrite":False})
    return {"subjects":subjects,"imageObservations":image,"sceneRelations":scene,"canonicalWrite":False}


def identify(model, tokenizer, observed, native, *, context, request, assets, source_pixels, retention, native_mask=None):
    from .identification_default import acquired_default_taxonomy,traverse_default
    from .perceptual_measurements import measure,measurement_summary,measurement_catalog
    from .construction import direct_context
    from .identification_partitions import partitions,grouped_decisions
    taxonomy = None
    default=acquired_default_taxonomy(assets.get("default_taxonomy"))
    record=default["taxonomy"]
    request=dict(request)
    if request.get("taxonomy"):
        taxonomy = admitted_handle(context, request["taxonomy"], "identification-taxonomy")
        profile=exact_record(context,taxonomy,"")
        record=profile["data"]["taxonomy"]
        for name,field in (("taxonomy.page","taxonomy_page_contract"),("taxonomy.compare-page","taxonomy_compare_contract"),("taxonomy.traverse","taxonomy_traverse_contract")):
            mechanism=profile["operations"][name]
            offers=[offer for offer in context.offers if (offer.owner,offer.revision,offer.mechanism)==(taxonomy.namespace,taxonomy.revision,mechanism)]
            if len(offers)!=1:
                raise OwnedFault("unavailable_dependency","Actual selected taxonomy operation lacks a unique admitted offer",operation=name)
            if field in request and request[field]!=offers[0].contract:
                raise OwnedFault("conflicting_revision","Caller comparison contract differs from the pinned taxonomy")
            request[field]=offers[0].contract
        request.setdefault("taxonomy_page_inputs",{})
        request.setdefault("taxonomy_compare_inputs",{})
    family_rows,term_rows=record["families"],record["terms"]
    families=family_rows if isinstance(family_rows,dict) else {row["id"]:row for row in family_rows}
    terms=term_rows if isinstance(term_rows,dict) else {row["id"]:row for row in term_rows}
    families={identity:{**family,"terms":{key:term for key,term in terms.items() if term["family"]==identity}} for identity,family in families.items()}
    limits = request.get("observation_limits", assets.get("observation_limits"))
    policy = assets.get("observation_decode_policy")
    if not limits or not policy:
        raise OwnedFault("unacquired", "Owned native evidence extraction lacks its actual grammar/decoding policy")
    mask_policy = require_calibration(assets.get("mask_calibration"), "subject-mask")
    threshold = mask_policy["probability_threshold"]
    temperature,offset=mask_policy["temperature"],mask_policy["offset"]
    if not 0 < threshold < 1 or not 0<temperature or not math.isfinite(temperature) or not math.isfinite(offset):
        raise OwnedFault("invalid_calibration", "Subject mask threshold must be calibrated")
    cutoff=temperature*math.log(threshold/(1-threshold))-offset
    amount=observed["mask_logits"].numel()*5+observed["landmarks"].numel()*8+observed["knownness"].numel()*8+source_pixels.numel()*4
    context.budget.charge(reserve=amount)
    masks = (observed["mask_logits"][0]>=cutoff).cpu().numpy()
    landmarks=observed["landmarks"][0].detach().cpu().numpy()
    knownness=observed["knownness"][0].detach().cpu().numpy()
    pixels=source_pixels.detach().cpu().numpy()
    retention.claim((masks,landmarks,knownness,pixels),credit=amount)
    source = request["source_evidence"]
    measured=measure(pixels,masks,landmarks,source=source,policy=assets["measurement_policy"],budget=context.budget,retention=retention)
    catalog=measurement_catalog(measured,assets["measurement_policy"])
    summary=measurement_summary(measured)
    retention.claim((catalog,summary))
    schema=observation_schema(families,instances=model.spec.instances,measurements=catalog,**limits)
    profile=request.get("construction_profile",assets.get("construction_profile"))
    repair=assets["observation_repair_limits"]
    if profile is None or type(repair.get("maximum_attempts")) is not int or repair["maximum_attempts"]<=0:
        raise OwnedFault("unavailable_resource","Actual complete measurement/correction conditioning profile is absent")
    import torch  # Only the numerical runtime needs this development dependency.
    if native_mask is None:
        native_mask=torch.ones((native.shape[0],1,1,native.shape[1]),device=native.device,dtype=torch.bool)
    traces=[];errors=[];readings=[];history=set();decoder_complete=False
    for _ in range(repair["maximum_attempts"]):
        before=context.budget.reservations
        fields,field_mask,retained=direct_context(model,tokenizer,{"measurements":summary,"taxonomy":record,"counterexamples":errors},profile,
            device=native.device,budget=context.budget)
        conditioned=model.native_evidence_context(observed,torch.cat((native,fields),1))
        mask=torch.cat((native_mask,field_mask,torch.ones((1,1,1,model.spec.instances),device=native.device,dtype=torch.bool)),-1)
        retention.claim((fields,field_mask,retained,conditioned,mask),credit=context.budget.reservations-before)
        before=context.budget.reservations
        decoded=decode_values(model.knowledge,tokenizer,conditioned,schema,DecodePolicy(**policy),context.budget,native_mask=mask)
        retention.claim(decoded,credit=context.budget.reservations-before)
        attempts=[];readings=[];errors=[];decoder_complete=decoded["complete"]
        for proposal in decoded["values"]:
            try:
                checked=check_reading(proposal["value"],source,masks,knownness,assets=assets,families=families,measurements=catalog,budget=context.budget)
                readings.append({"proposal":proposal,"checked":checked})
                attempts.append({"proposal":proposal,"accepted":True,"value":checked})
            except OwnedFault as failure:
                if failure.code not in ("cross_subject_evidence","conflicting_observation","unsupported_observation"):
                    raise
                error={"proposal":proposal["value"],"error":{"code":failure.code,"message":str(failure),"details":failure.details}}
                errors.append(error);attempts.append({"proposal":proposal,"accepted":False,"error":error})
        fingerprint=digest(errors)
        repeated=fingerprint in history
        history.add(fingerprint)
        traces.append({"decoded":decoded,"attempts":attempts,"fieldProjection":retained,"repeated":repeated})
        retention.claim(traces)
        if readings or not decoder_complete or repeated:
            break
    interpretations=[]
    for reading in readings:
        checked=reading["checked"];decisions=[]
        for graph in checked["subjects"]:
            decisions.append(compare_collection(context,graph,taxonomy,request,assets) if taxonomy is not None else
                {"subject":graph["identity"],"identity":None,"status":"characterized-with-owned-default","canonical_write":False,
                 "characterization":traverse_default(default,graph["observations"],subject=graph["identity"]),"taxonomyRevision":default["revision"],"corpusIdentityAuthority":False})
        scenery_only = not checked["subjects"]
        scene=context.invoke(request["taxonomy_traverse_contract"],{"subject":None,"observations":checked["imageObservations"],"sceneryOnly":scenery_only}) if taxonomy is not None else traverse_default(default,checked["imageObservations"],subject=None,scenery=scenery_only)
        partition=partitions(checked["subjects"],masks,measured,observed["features"][0].detach().cpu().numpy(),source=source,
            policy=assets["partition_calibration"],budget=context.budget,retention=retention)
        for alternative in partition["alternatives"]:
            alternative["identifications"]=grouped_decisions(alternative,decisions)
        retention.claim(partition)
        interpretations.append({**checked,"identifications":decisions,"scene":scene,"proposal":reading["proposal"],"partitions":partition})
    unique=decoder_complete and len(interpretations)==1 and interpretations[0]["partitions"]["complete"] and len(interpretations[0]["partitions"]["alternatives"])==1
    selected=interpretations[0] if unique else None
    selected_partition=selected["partitions"]["alternatives"][0] if unique else None
    result={"subjects":selected_partition["subjects"] if unique else [],"identifications":selected_partition["identifications"] if unique else [],
        "regionSubjects":interpretations[0]["subjects"] if len(interpretations)==1 else [],
        "scene":selected["scene"] if unique else None,"scene_relations":selected["sceneRelations"] if unique else [],
        "interpretations":interpretations,"correction":{"trace":traces,"counterexamples":errors,"decoderComplete":decoder_complete},
        "measurements":{"measurements":measured,"catalog":catalog,"summary":summary,"calibration":assets["measurement_policy"]["revision"]},
        "masks":masks,"observations":observed,"pixels":source_pixels,"source":source,"taxonomy":asdict(taxonomy) if taxonomy else None,
        "ownedDefault":None if taxonomy else default,"interpretationState":"grounded-interpretation" if unique else "ambiguous-interpretation" if len(interpretations)>1 else "unresolved-interpretation",
        "status":"evidence-grounded-inference","canonical_write":False}
    return retention.claim(result)
