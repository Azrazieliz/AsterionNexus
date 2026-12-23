"""Actual D14 K07 family replay against protected independent canonical order."""
from __future__ import annotations

import re

from .contracts import OwnedFault, digest
from .conformance import reserved
from .ownership import inventory
from .wp03_visual_trials import eq, exact_measure, ref, step, truth_check


KEY = "canonicalFamilyTrace"
LABELS = ("subject", "image")
HEX = re.compile(r"[a-f0-9]{64}")


def fail(message):
    raise OwnedFault("incomplete_d14_family_trace", message)


def _name(value):
    return isinstance(value, str) and 0 < len(value) <= 256


def family_truth(evidence, budget=None):
    if not isinstance(evidence, dict) or set(evidence) != {"subject", "image", "familyLimit"}:
        fail("D14 requires independently frozen exact Character and image family rosters")
    limit = evidence["familyLimit"]
    if type(limit) is not int or not 1 <= limit <= 2048:
        fail("D14 scoped family observation escaped its fixed row grant")
    used = set()
    for mode in LABELS:
        entries = evidence[mode]
        if not isinstance(entries, list) or not 1 <= len(entries) <= limit-len(used):
            fail("D14 needs the bounded complete family roster in both scopes")
        if budget is not None:
            budget.charge(work=len(entries)*32)
        for row in entries:
            if (not isinstance(row, dict) or set(row) != {"identity","authoritySha256"}
                    or not _name(row["identity"]) or row["identity"] in used
                    or not isinstance(row["authoritySha256"], str)
                    or HEX.fullmatch(row["authoritySha256"]) is None):
                fail("D14 sealed family order has a duplicate, mixed scope or nonexact family authority")
            used.add(row["identity"])
    return evidence


def extend_family_route(experiment, binding):
    revision = binding["taxonomy"]["revision"]
    if "taxonomy" not in experiment["immutableReceivers"]:
        experiment["immutableReceivers"].append("taxonomy")
    previous = None
    for index in range(2):
        stem = f"/records/0/payload/regionSubjects/{index}"
        name = f"family-subject-{index}"
        # The second real dispatch and then scene replay have an actual
        # resolved-result dependency; a merely sorted transcript is not enough.
        scenery = False if previous is None else ref(previous, "/result/canonicalFactsAssertedVisible")
        experiment["steps"].append(step(name,"taxonomy","nativeInvoke",operation="taxonomy.traverse",revision=revision,
            inputs={"subject":ref("construction",stem+"/identity"),"observations":ref("construction",stem+"/observations"),
                    "sceneryOnly":scenery}))
        previous = name
    experiment["steps"].append(step("family-image","taxonomy","nativeInvoke",operation="taxonomy.traverse",revision=revision,
        inputs={"subject":None,"observations":ref("construction","/records/0/payload/interpretations/0/imageObservations"),
                "sceneryOnly":ref(previous,"/result/canonicalFactsAssertedVisible")}))


def family_measure(*, output, export_policy, max_input_bytes, maximum_elements):
    root = "/conventional/"+output+"/familyTrace"
    checks = [
        eq(root+"/canonicalScopesBeforeImage",True), eq(root+"/matchesRetainedE08",True),
        eq(root+"/canonicalFactsAssertedVisible",False),
        truth_check(root+"/A","/D14/annotation/canonicalFamilyTrace/subject"),
        truth_check(root+"/B","/D14/annotation/canonicalFamilyTrace/subject"),
        truth_check(root+"/image","/D14/annotation/canonicalFamilyTrace/image"),
    ]
    return exact_measure("D14/actual_subject_then_image_family_replay","",checks,export_policy=export_policy,
                         max_input_bytes=max_input_bytes,maximum_elements=maximum_elements)


def _compare(actual, retained, subject, observations, roster, taxonomy, budget):
    if not isinstance(actual,dict) or not isinstance(observations,dict) or not isinstance(retained,dict):
        fail("D14 family observation requires the actual retained and independently replayed traversal")
    proof,value = actual.get("observation"),actual.get("result")
    if (not isinstance(proof,dict) or not isinstance(value,dict) or proof.get("actualNativeDispatch") is not True
            or proof.get("nativeRequestMethod") != "nativeInvoke" or proof.get("nativeOperation") != "taxonomy.traverse"
            or proof.get("sourceNamespace") != taxonomy["namespace"] or proof.get("sourceRevision") != taxonomy["revision"]):
        fail("D14 family replay did not actually call the independently admitted K07")
    request = {"method":"nativeInvoke","operation":"taxonomy.traverse","revision":taxonomy["revision"],
               "inputs":{"subject":subject,"observations":observations,"sceneryOnly":False}}
    allocations = inventory((request,value,retained))
    extent = sum(allocations.values())
    with reserved(budget,4096+extent*4):
        budget.charge(work=extent+len(allocations))
        if (proof.get("requestDigest") != digest(request) or proof.get("resultDigest") != digest(value)
                or value.get("result") != retained):
            fail("D14 actual K07 family replay differs from the exact recognition evidence")
    rows = retained.get("rows")
    scope = "image" if subject is None else "subject"
    if (retained.get("state") != "traversed" or retained.get("subject") != subject
            or retained.get("canonicalFactsAssertedVisible") is not False
            or not isinstance(rows,list) or len(rows) != len(roster) or len(observations)>len(roster)):
        fail("D14 omitted, collapsed or reclassified independently enrolled family scopes")
    seen_observations = set()
    result = []
    for row,expected in zip(rows,roster):
        family = expected["identity"]
        if (not isinstance(row,dict) or row.get("family") != family or row.get("subject") != subject
                or not isinstance(row.get("authority"),dict) or row["authority"].get("scope") != scope):
            fail("D14 recognition did not follow its independently frozen canonical family order")
        authority = row["authority"]
        storage = sum(inventory(authority).values())
        budget.charge(work=storage+64)
        with reserved(budget,4096+storage*4):
            observed_hash = digest(authority)
        if observed_hash != expected["authoritySha256"]:
            fail("D14 native family has different authority despite its matching label")
        if family in observations:
            expected_observation = observations[family]
            seen_observations.add(family)
            if (not isinstance(expected_observation,dict) or expected_observation.get("subject") != subject
                    or expected_observation.get("family",family) != family):
                fail("D14 scope cannot import another subject or family observation")
        else:
            expected_observation={"status":"missing-evidence","family":family,"subject":subject,"values":[]}
        if row.get("observation") != expected_observation:
            fail("D14 family traversal copied canonical traits into missing evidence or changed observation state")
        result.append({"identity":family,"authoritySha256":observed_hash})
    if len(seen_observations)!=len(observations):
        fail("D14 replay skipped an actual subject or image observation")
    return result


def observe_families(native,binding,annotation,output,members,matched,budget):
    taxonomy=binding["taxonomy"]
    if native.get("files",{}).get("taxonomy")!={"namespace":taxonomy["namespace"],"revision":taxonomy["revision"],"profile":"K07"}:
        fail("D14 family replay must independently reopen the exact admitted K07")
    reading=output["interpretations"][0]
    originals=output.get("regionSubjects")
    decisions=reading.get("identifications")
    truth=annotation[KEY]
    if (not isinstance(originals,list) or len(originals)!=2 or not all(isinstance(row,dict) for row in originals)
            or any(not _name(row.get("identity")) for row in originals)
            or len({row["identity"] for row in originals})!=2
            or not isinstance(decisions,list) or len(decisions)!=2 or not all(isinstance(row,dict) for row in decisions)):
        fail("D14 needs the two actual per-region decisions from its retained ordinary native result")
    steps=native["steps"]
    result={}
    with reserved(budget,8192+truth["familyLimit"]*1536):
        for label,(member_index,_) in matched.items():
            member=members[member_index]
            pos=next((index for index,row in enumerate(originals) if row==member),None)
            if pos is None:
                fail("D14 held-out family trace lost its independently matched subject")
            scope=member["identity"]
            decisions_for_scope=[row for row in decisions if row.get("subject")==scope]
            if len(decisions_for_scope)!=1:
                fail("D14 native decision does not uniquely own the retained canonical traversal")
            result[label]=_compare(steps.get(f"family-subject-{pos}"),decisions_for_scope[0].get("characterization"),
                scope,member.get("observations"),truth["subject"],taxonomy,budget)
        retained_scene=reading.get("scene")
        if output.get("scene") != retained_scene:
            fail("D14 could not bind the ordinary displayed scene and retained image-specific traversal")
        result["image"]=_compare(steps.get("family-image"),retained_scene,None,reading.get("imageObservations"),
            truth["image"],taxonomy,budget)
    return {**result,"canonicalScopesBeforeImage":True,"matchesRetainedE08":True,"canonicalFactsAssertedVisible":False}
