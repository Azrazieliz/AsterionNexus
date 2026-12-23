"""Fit and independently select contextual rhythmic responses for native motifs."""
from collections import Counter, defaultdict
from math import log


def fit_rhythmic_responses(families, fit, selection, *, resolution, budget):
    """Learn distributions from aligned motifs, rather than retrieve durations as a phrase."""
    from .knowledge_providers import fail, keyed

    def examples(rows, partition):
        attestations={}
        scopes=set()
        for row in rows:
            budget.charge(work=1)
            work,session,audio=row.get("sourceWork"),row.get("session"),row.get("audio")
            if isinstance(audio,dict):
                audio=audio.get("sha256") or audio.get("object")
            if row.get("partition")!=partition or not all(isinstance(v,str) and v for v in (work,session,audio)):
                fail("unscoped_artist_rhythm","Rhythmic fitting needs exact work, session, and acoustic provenance")
            scopes.update((("work",work),("session",session),("audio",audio)))
            if row.get("ticksPerBeat")!=resolution:
                continue
            notes={event["id"]:event for event in row["events"]}
            budget.charge(work=len(row["events"])*3+1)
            if len(notes)!=len(row["events"]):
                fail("conflicting_artist_rhythm","Rhythmic evidence must identify every note uniquely")
            for motif in keyed(row["motifs"]).values():
                family=motif["family"]
                if family not in families:
                    continue
                sequence=[notes.get(identity) for identity in motif["events"]]
                budget.charge(work=len(sequence)*6+1)
                if not sequence or any(event is None or event.get("role")!=families[family]["role"] for event in sequence):
                    fail("conflicting_artist_rhythm","Rhythmic fitting cannot invent a missing note or transfer role")
                origin=sequence[0]["startTick"]
                cursor=origin
                previous=0
                for event in sequence:
                    duration=event["durationTicks"]
                    if type(duration) is not int or duration<=0 or type(event["startTick"]) is not int:
                        fail("invalid_artist_rhythm","Rhythmic fitting needs admitted positive exact native note clocks")
                    if event["startTick"]!=cursor:
                        break
                    cursor+=duration
                else:
                    for event in sequence:
                        duration=event["durationTicks"]
                        context=((event["startTick"]-origin)%resolution,previous)
                        key=(work,session,audio,family,event["id"],event["startTick"])
                        descriptor=(family,context,duration,row["posteriorWeight"],work)
                        prior=attestations.get(key)
                        if prior is not None and prior!=descriptor:
                            fail("conflicting_artist_rhythm","Repeated rhythmic evidence must agree")
                        attestations[key]=descriptor
                        previous=duration
        return list(attestations.values()),scopes

    if not fit or not selection:
        return {}
    seen,scope=examples(fit,"fit")
    heldout,independent=examples(selection,"selection")
    if scope & independent:
        fail("leaking_artist_rhythm","Rhythm selection must withhold actual work, session and audio independently")

    counts=defaultdict(Counter)
    contexts=defaultdict(Counter)
    work_sets=defaultdict(set)
    for family,context,note,weight,work in seen:
        if type(weight) is not int or weight<=0:
            fail("invalid_artist_rhythm","Rhythmic posterior weights must be positive exact integers")
        budget.charge(work=6)
        counts[family][note]+=weight
        contexts[family,context][note]+=weight
        work_sets[family,context].add(work)
    fitted={}
    for family,baseline in counts.items():
        if len(baseline)<2:
            continue
        admitted={}
        totals={}
        total=sum(baseline.values())
        # Back off continuously to the observed unconditional family, not to
        # catalogue rhythms. Never hard-remove an originally supported duration.
        for (domain,context),occurrences in contexts.items():
            budget.charge(work=1)
            if domain!=family or len(work_sets[domain,context])<2:
                continue
            budget.charge(work=len(baseline)*4)
            row={value:total*occurrences[value]+8*weight for value,weight in baseline.items()}
            admitted[context]=row
            totals[context]=sum(row.values())
        gains=defaultdict(lambda:[0.0,0,set()])
        for domain,context,duration,weight,work in heldout:
            budget.charge(work=1)
            if domain!=family or context not in admitted:
                continue
            if type(weight) is not int or weight<=0:
                fail("invalid_artist_rhythm","Rhythmic selection needs exact positive posterior weights")
            budget.charge(work=12)
            gain=gains[context]
            gain[2].add(work)
            if duration not in baseline:
                # This fit does not support a new duration. Keep the claim
                # inconclusive instead of dropping the held-out observation.
                gain[1]+=1
                continue
            gain[0]+=weight*log((admitted[context][duration]/totals[context])/(baseline[duration]/total))
        observations=[]
        for context,report in sorted(gains.items()):
            if not report[1] and report[0]>0 and len(report[2])>=2:
                row=admitted[context]
                observations.append({"phase":context[0],"previousTicks":context[1],
                    "weights":[{"ticks":value,"weight":weight} for value,weight in sorted(row.items())],
                    "total":totals[context],"fitWorks":sorted(work_sets[family,context]),
                    "selectionWorks":sorted(report[2]),"selectionLogLossGain":report[0]})
        if observations:
            fitted[family]={"schema":"asterion.artist-contextual-rhythm/1","ticksPerBeat":resolution,
                "rows":observations,"selection":"held-out-better-than-family-baseline"}
    return fitted


def rhythm_cost(prefix, fitted, functions):
    from .knowledge_providers import At, Both, C, Call, Filter, G, L, Len, Q, T, V
    operation=prefix+".rhythmic-response"
    if not fitted:
        return None
    rows=C(fitted["rows"])
    match=Filter(rows,Both(Q("eq",G(V("item"),"/phase"),V("phase")),
        Q("eq",G(V("item"),"/previousTicks"),V("previousTicks"))))
    duration=Filter(G(V("context"),"/weights"),Q("eq",G(V("item"),"/ticks"),V("duration")))
    functions[operation]={
        "parameters":["phase","previousTicks","duration","baseline"],
        "body":L([("matching",match)],T(Q("eq",Len(V("matching")),C(1)),L([
            ("context",At(V("matching"),C(0))),("rates",duration)],
            T(Q("eq",Len(V("rates")),C(1)),Call("music.probability-cost",G(At(V("rates"),C(0)),"/weight"),
                G(V("context"),"/total")),V("baseline"))),V("baseline")))}
    return operation
