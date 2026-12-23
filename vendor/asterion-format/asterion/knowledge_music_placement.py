"""Owned section placement: evidence learns instrument preferences, not scores.

Every generated section independently solves the original joint assignment
problem. Register, instrument realizability, slot exclusivity and polyphony
remain hard constraints rather than learned preferences.
"""
from collections import Counter, defaultdict


def placement_costs(roles, slots):
    """Build the same hard-compatible cost domain for generation and verification."""
    from .knowledge_providers import finite, fail
    rows = []
    for identity, role in sorted(roles.items()):
        costs = []
        for slot_id, slot in sorted(slots.items()):
            compatible = (identity in slot["roleCosts"] and slot_id in role["slots"]
                and slot["minimum"] <= role["minimum"] <= role["maximum"] <= slot["maximum"]
                and {item["value"] for item in role.get("articulations", [])} <= set(slot["articulations"]))
            cost = finite(slot["roleCosts"][identity]) if compatible else None
            if cost is not None and cost < 0:
                fail("invalid_arrangement", "Instrument assignment cost must be nonnegative", slot=slot_id, role=identity)
            costs.append(cost)
        rows.append(costs)
    return rows


def _layout(instrument):
    from .knowledge_providers import keyed
    models = keyed(instrument.get("articulationModels", {}))
    if not models or not set(instrument["articulations"]) <= set(models):
        return None
    counts = {len(model.get("channels", ())) for model in models.values()}
    return next(iter(counts)) if len(counts) == 1 and counts <= {1, 2} else None


def _playable_instruments(roles, slots, instruments, costs):
    compatible = {}
    for (role, _), row in zip(sorted(roles.items()), costs):
        choices = {slot["instrument"] for (_, slot), cost in zip(sorted(slots.items()), row) if cost is not None}
        layouts = {_layout(instruments[instrument]) for instrument in choices}
        compatible[role] = choices if len(layouts) == 1 and None not in layouts else set()
    return compatible


def fit_section_placements(era, fit, selection, *, budget):
    from .knowledge_providers import fail, finite, keyed
    fit = [row for row in fit if any(section.get("instrumentPlacements") for section in row["sections"])]
    selection = [row for row in selection if any(section.get("instrumentPlacements") for section in row["sections"])]
    if not fit or not selection:
        return None
    configuration = era["arrangement"].get("sectionPlacementPolicy", {})
    minimum_fit = configuration.get("minimumFitWorks", 2)
    minimum_selection = configuration.get("minimumSelectionWorks", 1)
    strength = finite(configuration.get("placementCostStrength", 1.0))
    prior = finite(configuration.get("backoffMass", 1.0))
    minimum_gain = finite(configuration.get("minimumSelectionGain", 0.0))
    if (type(minimum_fit) is not int or minimum_fit < 1 or type(minimum_selection) is not int or minimum_selection < 1
            or strength <= 0 or prior <= 0 or minimum_gain < 0):
        fail("invalid_artist_placement_fit", "Artist placement needs calibrated evidence thresholds and finite costs")
    for group, partition in ((fit, "fit"), (selection, "selection")):
        if any(row.get("partition") != partition or not all(row.get(field) for field in ("source", "audio", "sourceWork", "session")) for row in group):
            fail("unscoped_artist_placement", "Placement evidence needs an independently admitted recording, work, session and partition")
    for field in ("sourceWork", "session"):
        if {row[field] for row in fit} & {row[field] for row in selection}:
            fail("artist_evidence_leakage", "Assignment fit and held-out selection must have distinct works and recording sessions")
    arrangement = era["arrangement"]
    roles, slots, instruments = (keyed(arrangement[name]) for name in ("roles", "slots", "instruments"))
    roles_order, slots_order = sorted(roles), sorted(slots)
    costs = placement_costs(roles, slots)
    legal = {role: {slot for slot, cost in zip(slots_order, costs[index]) if cost is not None}
             for index, role in enumerate(roles_order)}
    compatible = _playable_instruments(roles, slots, instruments, costs)
    if not all(compatible.values()):
        # A joint swap could reassign even a role without a learned preference.
        # Do not silently change its output-channel contract.
        return None
    sections = keyed(era["form"]["states"])
    reserved = 0

    def rows(group):
        for example in group:
            weight = example.get("posteriorWeight")
            if type(weight) is not int or weight <= 0:
                fail("invalid_artist_placement_weight", "Measured placement must carry a positive exact observation weight")
            for section in example["sections"]:
                if not section.get("instrumentPlacements"):
                    continue
                state = section["function"]
                if state not in sections:
                    fail("unscoped_artist_placement", "An observed placement is outside its actual Artist form-state scope")
                observed_roles, observed_slots = set(), set()
                for placement in section["instrumentPlacements"]:
                    role, slot, instrument = (placement[field] for field in ("role", "slot", "instrument"))
                    budget.charge(work=1)
                    if role in observed_roles or slot in observed_slots or role not in legal or slot not in legal[role] or slots[slot]["instrument"] != instrument:
                        fail("invalid_artist_placement_evidence", "Each section must retain its exact conflict-free feasible role placement")
                    observed_roles.add(role)
                    observed_slots.add(slot)
                    if len(compatible[role]) > 1:
                        yield state, role, instrument, example["sourceWork"], weight

    broad = defaultdict(Counter)
    keyed_counts = defaultdict(Counter)
    source_works = defaultdict(set)
    try:
        for state, role, instrument, work, weight in rows(fit):
            key = state, role
            amount = (512 if key not in keyed_counts else 0) + (256 if role not in broad else 0)
            amount += 192 + 4 * (len(instrument) + len(work)) if work not in source_works[key] else 0
            budget.charge(reserve=amount)
            reserved += amount
            keyed_counts[key][instrument] += weight
            broad[role][instrument] += weight
            source_works[key].add(work)
        probabilities = {}
        for (state, role), counter in keyed_counts.items():
            if len(source_works[(state, role)]) < minimum_fit:
                continue
            universe = sorted(compatible[role])
            amount = 1024 + sum(128 + 8 * len(name) for name in universe)
            budget.charge(work=len(universe), reserve=amount)
            reserved += amount
            baseline = {name: (broad[role][name] + prior / len(universe)) / (sum(broad[role].values()) + prior) for name in universe}
            context = {name: (counter[name] + prior * baseline[name]) / (sum(counter.values()) + prior) for name in universe}
            probabilities[(state, role)] = (baseline, context)

        def brier(distribution, instrument):
            return sum((prob - (name == instrument)) ** 2 for name, prob in distribution.items())

        measured = defaultdict(lambda: [0.0, 0.0, 0, set()])
        for state, role, instrument, work, weight in rows(selection):
            key = state, role
            if key not in probabilities:
                continue
            baseline, context = probabilities[key]
            totals = measured[key]
            amount = 128 + 4 * len(work) if work not in totals[3] else 0
            budget.charge(work=2 * len(context), reserve=amount)
            reserved += amount
            totals[0] += weight * brier(context, instrument)
            totals[1] += weight * brier(baseline, instrument)
            totals[2] += weight
            totals[3].add(work)
        accepted = defaultdict(dict)
        for (state, role), (after, before, weight, works) in sorted(measured.items()):
            if len(works) >= minimum_selection and (before - after) / weight > minimum_gain:
                accepted[state][role] = {"probabilities": probabilities[(state, role)][1],
                    "fitWorks": sorted(source_works[(state, role)]), "heldOutWorks": sorted(works),
                    "contextBrier": after / weight, "roleOnlyBrier": before / weight, "selectionWeight": weight}
        return {"schema": "asterion.artist-section-placement/1", "costStrength": strength, "states": dict(accepted),
                "scope": "exact-native-annotation-and-independent-work-placement", "independentRenderedPlacementAccepted": False} if accepted else None
    finally:
        budget.release(reserved)


def compile_placements(era, functions, prefix):
    """Solve actual complete section assignments and preserve the source scope."""
    from .knowledge_providers import At, C, Call, G, L, Map, Q, R, T, V, fail, finite, keyed
    model = era["arrangement"].get("sectionPlacementLearning")
    if model is None:
        return False
    if model.get("schema") != "asterion.artist-section-placement/1" or not model.get("states") or finite(model["costStrength"]) <= 0:
        fail("invalid_artist_placement_model", "Section placement requires a bounded learned owned form scope")
    arrangement = era["arrangement"]
    roles, slots, instruments = (keyed(arrangement[name]) for name in ("roles", "slots", "instruments"))
    base = placement_costs(roles, slots)
    playable = _playable_instruments(roles, slots, instruments, base)
    if not all(playable.values()):
        fail("invalid_artist_placement_layout", "A joint learned reassignment cannot alter any retained role channel layout")
    by_state = {}
    for state, observations in model["states"].items():
        if state not in keyed(era["form"]["states"]):
            fail("invalid_artist_placement_model", "Section placement addresses an absent form state", state=state)
        for role, data in observations.items():
            choices = data["probabilities"]
            if (role not in playable or set(choices) != playable[role] or len(choices) <= 1
                    or any(not 0 < finite(value) <= 1 for value in choices.values())
                    or abs(sum(choices.values()) - 1) > 1e-8):
                fail("invalid_artist_placement_model", "Alternative instruments must share the source role's actual playable channel layout", role=role)
        by_state[state] = [
            [cost if cost is None or role not in observations else (
                cost + model["costStrength"] * (1 - observations[role]["probabilities"][slot["instrument"]]))
             for (_, slot), cost in zip(sorted(slots.items()), row)]
            for role, row in zip(sorted(roles), base)]
    role_ids, slot_ids = sorted(roles), sorted(slots)
    column = At(G(V("solution"), "/columns"), V("item"))
    selected_slot = At(C(slot_ids), column)
    from .knowledge_providers import Range
    assignments = Map(Range(C(0), C(len(role_ids))), R(
        role=At(C(role_ids), V("item")), slot=selected_slot, instrument=G(At(C(slots), selected_slot), "/instrument")))
    definitions = {
        prefix + ".section-instrument-assignment": {"parameters": ["section"], "body": L([
            ("solution", {"op":"linear.assign","costs":T(Q("in",G(V("section"),"/state"),C(sorted(by_state))),
                At(C(by_state),G(V("section"),"/state")),C(base))})], R(
            startBar=G(V("section"),"/startBar"),state=G(V("section"),"/state"),bars=G(V("section"),"/bars"),
            voices=assignments, optimality=V("solution"),
            sourceScope=C("learned-owned-form-conditioned-joint-instrument-placement")))},
        prefix + ".form-instrument-assignments": {"parameters": ["sections"], "body":
            Map(V("sections"),Call(prefix + ".section-instrument-assignment",V("item")))},
    }
    functions.update(definitions)
    return True


def event_placement(era, locations):
    """Resolve the actual issued instrument for a native absolute-tick note."""
    from .knowledge_providers import At, Both, Filter, G, Len, Q, R, Require, V, Z, C, L
    frames = Z("mul", C(era["metre"]["beatsPerBar"]), V("placementResolution"))
    onset = G(V("placementEvent"), "/startTick")
    begin = Z("mul", G(V("item"), "/startBar"), frames)
    end = Z("mul", Z("add", G(V("item"), "/startBar"), G(V("item"), "/bars")), frames)
    selected = Filter(locations, Both(Q("ge", onset, begin), Q("lt", onset, end),
        Q("le", Z("add", onset, G(V("placementEvent"), "/durationTicks")), end),
        Q("eq", G(V("placementEvent"), "/section"), G(V("item"), "/state"))))
    role = Filter(G(V("placementSection"), "/voices"), Q("eq", G(V("item"), "/role"), G(V("placementEvent"), "/role")))
    return L([("placementSection", At(Require(Q("eq", Len(selected), C(1)), selected,
        "unique-native-section-placement-for-the-whole-note"), C(0))),
        ("placedVoice", At(Require(Q("eq", Len(role), C(1)), role, "unique-jointly-assigned-instrument-slot-for-role"), C(0)))],
        R(instrument=G(V("placedVoice"), "/instrument"), slot=G(V("placedVoice"), "/slot"),
          sectionStartBar=G(V("placementSection"), "/startBar")))
