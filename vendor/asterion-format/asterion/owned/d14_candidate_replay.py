"""Actual K07 indexed/sequential replay against E08's original candidate pages."""
from __future__ import annotations

import math
import re

from .contracts import OwnedFault,digest
from .conformance import reserved
from .wp03_visual_trials import eq,exact_measure,ref,step,truth_check


PREFIX="d14-candidate-evidence"
ID=re.compile(r"CH[0-9]{1,18}")


def fail(message):
    raise OwnedFault("incomplete_d14_candidate_replay",message)


def candidate_plan(policy):
    bounds={"pageSize":1024,"pageCount":1024,"evidencePageCount":4096,"maximumEvidencePageBytes":32<<20}
    if (not isinstance(policy,dict) or set(policy)!=set(bounds)
            or any(type(policy[k]) is not int or not 1<=policy[k]<=cap for k,cap in bounds.items())):
        fail("Freeze actual canonical paging and retained E08 compact evidence limits")
    return policy


def candidate_truth(truth,policy,budget=None):
    if (not isinstance(truth,dict) or set(truth)!={"canonicalRoster","frontiers"}
            or not isinstance(truth["frontiers"],dict) or set(truth["frontiers"])!={"A","B"}):
        fail("D14 needs the separately known canonical roster and worked eligible sets")
    roster=truth["canonicalRoster"]
    if (not isinstance(roster,list) or not 7<=len(roster)<=policy["pageSize"]*policy["pageCount"]):
        fail("D14 exact canonical roster does not fit its independent paging grant")
    if budget is not None:
        budget.charge(work=len(roster)*8+16)
    if not all(isinstance(value,str) and ID.fullmatch(value) for value in roster):
        fail("Canonical order comparison uses actual enrolled CH identities")
    ordinals=[int(value[2:]) for value in roster]
    if any(a>=b for a,b in zip(ordinals,ordinals[1:])):
        fail("D14 canonical roster must preserve the independent numerical CH sequence")
    # B's seventh hypothesis is open set, not a CH assignment. This
    # instrument checks the six actual canonical candidates only.
    for label,count in (("A",3),("B",6)):
        admissible=truth["frontiers"][label]
        if (not isinstance(admissible,list) or len(admissible)!=count
                or any(not isinstance(value,str) or value not in roster for value in admissible)
                or len(set(admissible))!=count or [identity for identity in roster if identity in admissible]!=admissible):
            fail("D14 requires the worked three/six independently justified canonical candidates in canonical order")
    return truth


def extend_candidate_recipe(experiment,readers,binding):
    policy=candidate_plan(binding["candidateReplay"])
    complete=next(row for row in experiment["steps"] if row["id"]=="complete")
    complete["artifactSets"]=[{"prefix":PREFIX,"pointer":"/artifacts","mediaType":"application/json",
                              "minimumCount":policy["evidencePageCount"],"maximumCount":policy["evidencePageCount"]}]
    for index in range(policy["evidencePageCount"]):
        readers[f"{PREFIX}-{index}"]={"mediaTypes":["application/json"],"maximumBytes":policy["maximumEvidencePageBytes"]}
    taxonomy=binding["taxonomy"]
    experiment["immutableReceivers"].append("taxonomy")
    for index in range(policy["pageCount"]):
        page=f"canonical-page-{index}"
        previous=None if index==0 else ref(f"canonical-page-{index-1}","/result/next_cursor")
        experiment["steps"].append(step(page,"taxonomy","nativeInvoke",operation="taxonomy.page",
            inputs={"revision":taxonomy["revision"],"limit":policy["pageSize"],"cursor":previous}))
        for raw_subject in range(2):
            stem=f"/records/0/payload/regionSubjects/{raw_subject}"
            for mode in ("indexed","sequential"):
                experiment["steps"].append(step(f"candidate-{mode}-{index}-{raw_subject}","taxonomy",
                    "nativeQuery",operation="candidatePostings",mode=mode,revision=taxonomy["revision"],
                    candidates=ref(page,"/result/entries"),subject=ref("construction",stem+"/identity"),
                    observations=ref("construction",stem+"/observations")))


def pregraph_truth(truth,canonical):
    """Freeze a single known-identity candidate case per held-out original work."""
    if (not isinstance(truth,dict) or set(truth)!={"subject","candidate","independentIdentity","work","reviewEvidence"}
            or truth["subject"] not in ("A","B") or truth["candidate"] not in canonical["frontiers"][truth["subject"]]
            or truth["independentIdentity"] not in canonical["canonicalRoster"]
            or not isinstance(truth["work"],str) or not re.fullmatch(r"[0-9a-f]{64}",truth["work"])
            or not isinstance(truth["reviewEvidence"],str) or not re.fullmatch(r"[0-9a-f]{64}",truth["reviewEvidence"])):
        fail("D14 grouped cue case requires a frozen blind known identity, work and independently enrolled evidence")
    return truth


def pregraph_checks(output, truth):
    root="/conventional/"+output+"/candidateReplay/pregraphCase"
    return [
        eq(root+"/bound",True), eq(root+"/posteriorAsserted",False), eq(root+"/cueGroupsAdditive",False),
        eq(root+"/label",truth["candidate"]==truth["independentIdentity"]),
        truth_check(root+"/candidate","/D14/annotation/pregraphCase/candidate"),
        truth_check(root+"/work","/D14/annotation/pregraphCase/work"),
        truth_check(root+"/reviewEvidence","/D14/annotation/pregraphCase/reviewEvidence")]


def pregraph_case(trace_candidate,produced_candidate,member,mask,truth,producer,taxonomy,original,budget):
    """Bind the true/false case without making a feature from a disputed label or graph score."""
    evidence=trace_candidate.get("evidence")
    if (trace_candidate.get("identity")!=truth["candidate"] or produced_candidate.get("identity")!=truth["candidate"]
            or not isinstance(evidence,list) or evidence!=produced_candidate.get("evidence")
            or any(field in trace_candidate for field in ("probability","posterior","graph"))):
        fail("D14 pregraph calibration cannot use postgraph evidence or unverified candidate rows")
    observed=member.get("observations",{})
    seen=set()
    pattern=[]
    groups={}
    for row in evidence:
        family=row.get("family")
        if not isinstance(family,str) or family in seen:
            fail("D14 pregraph evidence repeated a canonical family")
        seen.add(family)
        cue=row.get("observed",{})
        canonical=row.get("canonical",{})
        budget.charge(work=1)
        if family in observed and cue!=observed[family]:
            fail("D14 candidate cue was not the actual subject-local observation")
        if family not in observed and cue.get("status")!="missing-evidence":
            fail("D14 pregraph comparison invented a subject cue")
        if (cue.get("status")!="accepted" or canonical.get("status")!="known"
                or canonical.get("applicability")!="applicable" or not canonical.get("evidence")
                or cue.get("applicability")!="applicable" or cue.get("visibility")!="visible"):
            continue
        support=cue.get("support",{})
        probability=support.get("probability")
        cue_group,calibration=cue.get("evidenceGroup"),cue.get("calibration")
        if support.get("epistemic")!="inferred-observation" or not isinstance(cue_group,str) or not cue_group or not isinstance(calibration,str) or not calibration:
            continue
        if type(probability) not in (int,float) or not 0<=probability<=1 or not math.isfinite(probability):
            fail("D14 cue support calibration is not a finite observed value")
        budget.charge(work=len(mask))
        if (support.get("mask")!=mask or cue.get("subject")!=member.get("identity") or cue.get("source")!=member.get("source")):
            fail("D14 pregraph cue scope used another subject, mask or original")
        live_values=cue.get("values")
        canonical_values=canonical.get("values")
        if not canonical_values and isinstance(canonical.get("range"),dict):
            if row.get("state")!=("supported-range-overlap" if row.get("rangeOverlap") is True else "unknown-preserved"):
                fail("D14 range-only evidence cannot be a discrete contradiction or confirmation")
            continue
        if (not isinstance(live_values,list) or not live_values or not isinstance(canonical_values,list) or not canonical_values
                or not all(isinstance(value,str) and value for value in live_values+canonical_values)):
            fail("D14 comparable cue requires actual observed and canonical terms")
        budget.charge(work=len(live_values)+len(canonical_values))
        state="supported-alternative" if set(live_values)&set(canonical_values) else "unresolved-disagreement"
        if state=="unresolved-disagreement" and row.get("rangeOverlap") is True:
            if row.get("state")!="supported-range-overlap":
                fail("D14 overlapping intervals cannot supply negative discrete training evidence")
            continue
        if row.get("state")!=state:
            fail("D14 pregraph category does not match the actual supported canonical alternatives")
        # No scores, postgraph quantities, reference labels or inferred absence enter the feature vector.
        pattern.append({"family":family,"comparison":state,"calibration":calibration})
        groups[family]=cue_group
    if not pattern:
        fail("D14 original did not supply a usable pregraph cue for the independently selected candidate")
    budget.charge(work=len(mask))
    with reserved(budget,len(mask)*8+1024):
        aperture=digest({"original":original,"region":member["region"],"mask":mask})
    return {"schema":"asterion.d14-pregraph-candidate-case/1","bound":True,
        "producer":producer,"taxonomy":{key:taxonomy[key] for key in ("namespace","revision")},
        "originalSha256":original,"work":truth["work"],"reviewEvidence":truth["reviewEvidence"],
        "candidate":truth["candidate"],"label":truth["candidate"]==truth["independentIdentity"],
        "jointSubjectAperture":aperture,
        "orderedJointPattern":pattern,"sourceEvidenceGroups":groups,"cueGroupsAdditive":False,"posteriorAsserted":False,"exclusionAuthority":False}


def candidate_instruments(*,export_policy,max_input_bytes,maximum_elements,output,pregraph_case_truth=None,grouped_fit=False,graph_replay=False):
    args={"export_policy":export_policy,"max_input_bytes":max_input_bytes,"maximum_elements":maximum_elements}
    root="/conventional/"+output+"/candidateReplay"
    graph_checks=[truth_check(root+"/graphReplay/"+label,"/D14/annotation/graphReplay/"+label) for label in ("A","B")] if graph_replay else []
    grouped_checks=[]
    if grouped_fit:
        from .d14_grouped_fit_observation import checks
        grouped_checks=checks(output)
    return {
        "canonical_order":exact_measure("D14/actual_canonical_page_order","",[
            truth_check(root+"/observedCatalog","/D14/annotation/candidateReplay/canonicalRoster"),
            eq(root+"/allE08FallbackPagesCanonical",True)],**args),
        "indexed_exhaustive_equivalence":exact_measure("D14/actual_indexed_exhaustive_frontiers","",[
            eq(root+"/exhaustiveAndIndexedAgree",True),eq(root+"/observedE08PriorityPosting",True),
            truth_check(root+"/A","/D14/annotation/candidateReplay/frontiers/A"),
            truth_check(root+"/B","/D14/annotation/candidateReplay/frontiers/B"),
            *(pregraph_checks(output,pregraph_case_truth) if pregraph_case_truth is not None else []), *grouped_checks, *graph_checks],**args),
    }


def _rows(values):
    if not isinstance(values,list) or any(not isinstance(row,dict) or not isinstance(row.get("identity"),str) for row in values):
        fail("D14 native page omitted actual candidate identities")
    return [row["identity"] for row in values]


def _projection(value,rows,revision):
    order=_rows(rows)
    frontier=value.get("frontier")
    eliminated=_rows(value.get("eliminated"))
    if not isinstance(frontier,list) or any(not isinstance(identity,str) for identity in frontier):
        fail("D14 native projection did not return an actual candidate frontier")
    accepted,all_projected=set(frontier),set(frontier+eliminated)
    if (value.get("revision")!=revision or value.get("canonicalAuthority")!="pinned-signed-K07"
            or value.get("unknownKnowledgeDoesNotEliminate") is not True or value.get("graphComparisonRequired") is not True
            or value.get("candidateOrder")!=order or len(all_projected)!=len(order)
            or len(frontier)+len(eliminated)!=len(order)
            or all_projected!=set(order) or [identity for identity in order if identity in accepted]!=frontier):
        fail("D14 actual K07 projections must preserve exact candidates and scoped exclusion")
    return frontier


def _e08_pages(native,records,binding,output,member,catalog,budget,*,pregraph_identity=None):
    producer=binding["producer"]
    subject=member["identity"]
    decisions=[row for row in output["interpretations"][0]["identifications"] if row.get("subject")==subject]
    if len(decisions)!=1 or decisions[0].get("pageScanComplete") is not True or decisions[0].get("continuation") is not None:
        fail("D14 actual E08 subject must finish both the index and canonical fallback, never infer from a partial page")
    decision=decisions[0]
    catalog_positions={identity:i for i,identity in enumerate(catalog)}
    roster=set(catalog)
    resources={}
    complete=native["steps"]["complete"]["result"]["artifacts"]
    artifacts=[row for row in complete if row.get("mime")=="application/json"]
    if len(artifacts)!=binding["candidateReplay"]["evidencePageCount"]:
        fail("D14 retained evidence collection does not cover its frozen actual pages")
    for index,handle in enumerate(artifacts):
        budget.charge(work=1)
        record=records[f"{PREFIX}-{index}"]
        resource=handle.get("resource")
        if ((record.get("namespace"),record.get("revision"))!=(producer["namespace"],producer["revision"])
                or record["decoded"].get("decoder")!="independent-strict-json/1"
                or not isinstance(resource,str) or resource in resources):
            fail("D14 evidence pages require actual uniquely retained and independently decoded native bytes")
        resources[resource]=(record["sha256"],record["decoded"]["value"])
    fallback=[]
    candidates=[]
    raw_candidates=[]
    pregraph_candidate=None
    observed_priority=False
    pages=decision.get("candidatePages")
    if not isinstance(pages,list) or not pages:
        fail("D14 native E08 must retain real candidate comparison pages")
    start=0
    scope=pages[0].get("scope")
    for ordinal,page in enumerate(pages):
        budget.charge(work=1)
        observed_hash,value=resources.get(page.get("resource"),(None,None))
        if (value is None or observed_hash!=page.get("sha256")
                or value.get("schema")!="asterion.recognition-evidence-page/1"
                or value.get("kind")!="candidate-comparisons" or value.get("source")!=output["source"]
                or value.get("scope")!=scope or page.get("scope")!=scope or value.get("selection")!=page.get("selection")):
            fail("D14 candidate proof cannot substitute another raw page, subject, or canonical revision")
        selection=value["selection"]
        content=value["content"]
        actual=_rows(content.get("candidates"))
        if (selection!={"reading":0,"subject":subject,"ordinal":ordinal,"count":len(actual),"start":start}
                or content.get("taxonomy")!=binding["taxonomy"]
                or (ordinal==len(pages)-1 and (content.get("pageScanComplete") is not True or content.get("cursor") is not None))
                or (ordinal<len(pages)-1 and content.get("pageScanComplete") is True)):
            fail("D14 native E08 page ordering, source or terminal cursor differed from the retained scan")
        start+=len(actual)
        candidates.extend(actual)
        raw_candidates.extend(content["candidates"])
        for trace in content.get("trace",()):
            ids=_rows(trace.get("page"))
            budget.charge(work=len(ids)*2+1)
            if pregraph_identity is not None:
                compared=trace.get("comparison",{})
                prior=compared.get("candidates")
                if compared.get("subject")!=subject or _rows(prior)!=actual:
                    fail("D14 pregraph candidate vectors must come from the corresponding original K07 candidate page")
                for row in prior:
                    if row["identity"]==pregraph_identity:
                        if pregraph_candidate is not None:
                            fail("D14 candidate was repeated across pregraph evidence pages")
                        pregraph_candidate=row
            if trace.get("scanOrder")=="positive-K01-postings":
                if observed_priority or fallback or not ids or not set(ids)<=roster or not trace.get("priorityTerm"):
                    fail("D14 positive evidence prioritized a foreign/duplicate scope or lacked actual support")
                observed_priority=True
            elif trace.get("scanOrder")=="complete-catalog-fallback":
                if any(identity not in catalog_positions for identity in ids):
                    fail("D14 E08 canonical fallback introduced an unpinned identity")
                fallback.extend(ids)
            else:
                fail("D14 cannot substitute an unrecognized candidate traversal")
    if fallback!=catalog or len(candidates)!=len(set(candidates)) or decision.get("candidateCount")!=len(candidates):
        fail("D14 E08 fallback omitted/reordered canonical rows or compared duplicate candidates")
    return set(candidates),observed_priority,decision,raw_candidates,pregraph_candidate


def observe_candidates(native,records,binding,annotation,output,members,matched,budget):
    policy=candidate_plan(binding["candidateReplay"])
    taxonomy=binding["taxonomy"]
    result=native["steps"]
    if native["files"].get("taxonomy")!={"namespace":taxonomy["namespace"],"revision":taxonomy["revision"],"profile":"K07"}:
        fail("D14 exhaustive comparator must independently open the same actual signed K07")
    catalog=[]
    eligible=[[],[]]
    associations={}
    interval_hits=[{},{}]
    used_cursors=set()
    with reserved(budget,4096+(policy["pageSize"]*policy["pageCount"]+policy["evidencePageCount"])*384):
        for index in range(policy["pageCount"]):
            observed=result[f"canonical-page-{index}"]
            page=observed["result"]
            inner=page.get("result",{})
            cursor=inner.get("next_cursor")
            rows=inner.get("entries")
            if (page.get("namespace")!=taxonomy["namespace"] or page.get("revision")!=taxonomy["revision"]
                    or observed["observation"].get("nativeOperation")!="taxonomy.page"
                    or inner.get("revision")!=taxonomy["revision"] or inner.get("canonical_order") is not True
                    or (cursor is None)!=(index==policy["pageCount"]-1)
                    or cursor is not None and (not isinstance(cursor,dict) or set(cursor)!={"revision","query","after"}
                        or cursor["revision"]!=taxonomy["revision"] or not isinstance(cursor["after"],str)
                        or not ID.fullmatch(cursor["after"]))):
                fail("D14 direct native K07 enumeration must finish its actual stable canonical cursor")
            if cursor is not None:
                cursor_digest=digest(cursor)
                if cursor_digest in used_cursors:
                    fail("D14 direct native K07 enumeration repeated a canonical cursor")
                used_cursors.add(cursor_digest)
            catalog.extend(_rows(rows))
            for candidate in rows:
                status=candidate.get("associationStatus","unknown")
                link=candidate.get("character") if status=="associated" else None
                if status=="associated" and not isinstance(link,dict):
                    fail("D14 signed K07 association has no actual target")
                associations[candidate["identity"]]=(status,link)
            for subject in range(2):
                projections=[]
                for mode in ("indexed","sequential"):
                    actual=result[f"candidate-{mode}-{index}-{subject}"]
                    payload=actual["result"]
                    if actual["observation"].get("operation")!="nativeQuery":
                        fail("D14 must execute the actual native candidate postings route both ways")
                    projections.append(_projection(payload,rows,taxonomy["revision"]))
                left=result[f"candidate-indexed-{index}-{subject}"]["result"]
                right=result[f"candidate-sequential-{index}-{subject}"]["result"]
                if (projections[0]!=projections[1] or left.get("eliminated")!=right.get("eliminated")
                        or left.get("families")!=right.get("families") or left.get("rangeSupport")!=right.get("rangeSupport")):
                    fail("D14 actual indexed and independent sequential projections disagree on frontier, exclusions or audit")
                hits=right.get("rangeSupport")
                if not isinstance(hits,dict) or set(hits)!=set(_rows(rows)) or not all(isinstance(v,list) for v in hits.values()):
                    fail("D14 exhaustive K07 interval support must be bound to the exact page roster")
                interval_hits[subject].update(hits)
                eligible[subject].extend(projections[1])
        if len(set(catalog))!=len(catalog):
            fail("D14 authoritative canonical enumeration produced duplicate identities")
        raw=output["regionSubjects"]
        if len(raw)!=2 or len({row.get("identity") for row in raw})!=2:
            fail("D14 actual direct replay does not have the same two independent subject observations")
        projected={"observedCatalog":catalog,"allE08FallbackPagesCanonical":True,
                   "exhaustiveAndIndexedAgree":True,"observedE08PriorityPosting":False}
        for label,(member_index,_) in matched.items():
            member=members[member_index]
            position=next((i for i,row in enumerate(raw) if row==member),None)
            if position is None:
                fail("D14 native grouped subject address differs from the native candidate replay input")
            case=annotation.get("pregraphCase")
            selected_identity=case["candidate"] if case is not None and label==case["subject"] else None
            candidates,priority,decision,rows,pregraph=_e08_pages(native,records,binding,output,member,catalog,budget,
                pregraph_identity=selected_identity)
            if candidates!=set(eligible[position]):
                fail("D14 actual E08 priority/fallback survivors differ from the independent exhaustive native projection")
            for candidate in rows:
                identity=candidate["identity"]
                status,link=associations[identity]
                if (candidate.get("associationStatus")!=status or candidate.get("character")!=link or
                        (link is None and (candidate.get("probability") is not None or candidate.get("graph") is not None or
                            candidate.get("status")!="comparison-knowledge-unavailable"))):
                    fail("D14 graph comparison used a withdrawn, disputed or different canonical association")
                cues=candidate.get("evidence")
                if not isinstance(cues,list):
                    fail("D14 retained comparison omitted its actual family evidence")
                budget.charge(work=len(cues)+1)
                if [cue.get("family") for cue in cues if cue.get("rangeOverlap") is True]!=interval_hits[position][identity]:
                    fail("D14 retained E08 interval support differs from exhaustive signed K07 measurements")
            if "graphReplay" in binding:
                # Inspect the independently reopened, actually retained output of the native
                # K01 graph comparison rather than the taxonomy postcondition that calls for it.
                chart=annotation["graphReplay"][label]
                matches={item["identity"]:item for item in rows if item["identity"] in chart}
                handles={(h["namespace"],h["revision"],h["object"]) for h in binding["characters"]}
                if set(matches)!=set(chart):
                    fail("D14 omitted an independently allocated actual Character comparison")
                for item in matches.values():
                    link=item.get("character") or {}
                    graph=item.get("graph") or {}
                    source=graph.get("source") or {}
                    assignments=graph.get("assignments")
                    address=tuple(link.get(field) for field in ("namespace","revision","object"))
                    budget.charge(work=1)
                    if (address not in handles or source.get("revision")!=link.get("revision")
                            or source.get("profile")!=link.get("object") or graph.get("receiverModified") is not False
                            or type(graph.get("searchWork")) is not int or graph["searchWork"]<1
                            or not isinstance(assignments,list) or not assignments
                            or not any(a.get("state") in {"assigned","unresolved-correspondence"} for a in assignments)):
                        fail("D14 graph result is absent, unrelated to the pinned Character, or a taxonomy-only result")
                    if label=="A" and not any(a.get("state")=="assigned" for a in assignments):
                        fail("D14 positive case contains no native supported correspondence")
                projected.setdefault("graphReplay",{})[label]=[identity for identity in chart if identity in matches]
            projected[label]=eligible[position]
            projected["observedE08PriorityPosting"]|=priority
            if selected_identity is not None:
                retained=[candidate for candidate in rows if candidate["identity"]==selected_identity]
                if pregraph is None or len(retained)!=1:
                    fail("D14 blind pregraph case requires one actual independently selected candidate on the retained frontier")
                band_producer=output.get("identityBandProducer",{})
                if {key:band_producer.get(key) for key in ("namespace","revision")}!=binding["producer"] or not band_producer.get("mechanism"):
                    fail("D14 pregraph evidence requires the exact E08 operation that produced the candidate trace")
                projected["pregraphCase"]=pregraph_case(pregraph,retained[0],member,output["masks"][member["region"]],
                    case,band_producer,taxonomy,binding["source"]["sha256"],budget)
            if "abstention" in annotation:
                from .d14_abstention import observe_abstention
                projected.setdefault("abstention",{})[label]=observe_abstention(
                    output,member,decision,rows,annotation["abstention"],budget)
        return projected
