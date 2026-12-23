"""Learn context-dependent K05 voice-leading and performance from actual aligned scores.

The model stores weighted moments and articulation counts, not generated
phrases, sample reuse, absolute pitch examples or copies of a selected track.
Independent selection only admits improvements over the same learned role
without context. Fit and selection works/sessions remain separate.
"""
from collections import Counter, defaultdict
from bisect import bisect_left


class _Moments:
    def __init__(self):
        self.weight = 0
        self.move_weight = 0
        self.move = self.move_square = self.velocity = self.velocity_on_move = self.cross = 0.0
        self.low = self.high = None
        self.articulation = Counter()
        self.works = set()

    def add(self, movement, velocity, articulation, work, weight):
        self.weight += weight
        self.velocity += weight * velocity
        self.articulation[articulation] += weight
        self.works.add(work)
        if movement is not None:
            self.move_weight += weight
            self.move += weight * movement
            self.move_square += weight * movement * movement
            self.velocity_on_move += weight * velocity
            self.cross += weight * movement * velocity
            self.low = movement if self.low is None else min(self.low, movement)
            self.high = movement if self.high is None else max(self.high, movement)

    def estimate(self, regularization):
        movement = None
        average = self.velocity / self.weight
        slope = 0.0
        variance = 0.0
        if self.move_weight:
            movement = self.move / self.move_weight
            variance = max(0.0, self.move_square / self.move_weight - movement * movement)
            movement_velocity = self.velocity_on_move / self.move_weight
            covariance = self.cross / self.move_weight - movement * movement_velocity
            slope = covariance / (regularization + variance)
            average = movement_velocity
        return {"meanMove": movement, "moveVariance": variance, "velocityAtMean": average, "velocitySlope": slope,
            "minimumMove": self.low, "maximumMove": self.high,
            "articulations": [{"value": name, "weight": weight} for name, weight in sorted(self.articulation.items())]}


def _predicted_velocity(model, movement):
    if movement is None or model["meanMove"] is None:
        return model["velocityAtMean"]
    evaluated = min(model["maximumMove"], max(model["minimumMove"], movement))
    return max(0.0, min(1.0, model["velocityAtMean"] + model["velocitySlope"] * (evaluated - model["meanMove"])))


def _articulation_loss(model, actual):
    total = sum(row["weight"] for row in model["articulations"])
    return (1.0 + sum((row["weight"] / total) ** 2 for row in model["articulations"])
        - 2.0 * sum(row["weight"] / total for row in model["articulations"] if row["value"] == actual))


def _response_rows(example, era, roles, budget):
    from .knowledge_providers import fail, finite, keyed
    if not example.get("source") or not example.get("audio") or not example.get("sourceWork") or not example.get("session"):
        fail("unscoped_artist_performance", "Artist performance acquisition needs the actual aligned original work and recording session")
    if example.get("ticksPerBeat") != era["rhythmTicksPerBeat"] or example.get("metre") != era["metre"]:
        fail("incompatible_artist_performance_clock", "Native performance evidence needs the exact Artist era's musical clock")
    weight = example.get("posteriorWeight")
    if type(weight) is not int or weight <= 0:
        fail("invalid_artist_performance_weight", "Measured performance needs an exact positive posterior weight")
    by_role = defaultdict(list)
    for event in example["events"]:
        budget.charge(work=1)
        if event["role"] not in roles:
            continue
        onset = event["startTick"]
        pitch = event["pitch"]
        if type(onset) is not int or onset < 0 or type(pitch) is not int:
            fail("invalid_artist_performance_event", "Measured performance needs exact native onset and pitch")
        velocity = finite(event["velocity"])
        label = event["articulation"]
        if not 0 <= velocity <= 1 or not isinstance(label, str) or not label or not roles[event["role"]]["minimum"] <= pitch <= roles[event["role"]]["maximum"]:
            fail("invalid_artist_performance_event", "Measured role event lies outside its actual playable unit or instrument")
        # No movement is inferred through a missing role or unrepresented note.
        by_role[event["role"]].append((onset, pitch, velocity, label))
    indexed = {}
    for role, track in by_role.items():
        budget.charge(work=max(1, len(track)) * (len(track).bit_length() + 1))
        track.sort()
        indexed[role] = (track, [atom[0] for atom in track])
    form = keyed(era["form"]["states"])
    phrases = {key: keyed(value["states"]) for key, value in keyed(era["construction"]["phraseGrammars"]).items()}
    harmonies = {key: keyed(value["states"]) for key, value in keyed(era["construction"]["harmonyGrammars"]).items()}
    onset_contexts = set()
    for section in example["sections"]:
        grammar = phrases[form[section["function"]]["phraseGrammar"]]
        for phrase in section["phrases"]:
            state_definition = grammar[phrase["function"]]
            function = state_definition["function"]
            native_harmonies = harmonies[state_definition["harmonyGrammar"]]
            for chord in phrase["harmonies"]:
                start = chord["startTick"]
                state = chord["function"]
                observed_harmony = native_harmonies.get(state)
                if observed_harmony is None or chord.get("pitchClasses") != observed_harmony["pitchClasses"]:
                    fail("unscoped_artist_performance_harmony", "Role performance must bind an actual observed harmonic state and pitch-class scope")
                if start in onset_contexts:
                    fail("ambiguous_artist_performance_context", "Two annotated harmonic states claim one performance onset")
                onset_contexts.add(start)
                for role, (track, starts) in indexed.items():
                    budget.charge(work=max(1, len(track).bit_length()))
                    if function not in roles[role]["phraseFunctions"]:
                        continue
                    i = bisect_left(starts, start)
                    # Multiple notes on one harmonic role or held notes at a
                    # boundary do not identify a single newly articulated note.
                    if i >= len(track) or starts[i] != start or i + 1 < len(track) and starts[i + 1] == start:
                        continue
                    pitch, velocity, articulation = track[i][1:]
                    previous = track[i - 1][1] if i and (i < 2 or starts[i - 2] != starts[i - 1]) else None
                    yield role, (function, state), None if previous is None else pitch - previous, velocity, articulation, weight


def fit_performance_responses(era, fit, selection, *, budget):
    from .knowledge_providers import fail, finite, keyed
    # Silence and missing voices remain missing, not negative observations.
    if not fit or not selection:
        return {}
    policy = era["arrangement"].get("performanceResponsePolicy", {})
    minimum_fit = policy.get("minimumFitWorks", 2)
    minimum_selection = policy.get("minimumSelectionWorks", 1)
    ridge = finite(policy.get("minimumMotionRidge", 1.0))
    gain = finite(policy.get("minimumSelectionGain", 0.0))
    if type(minimum_fit) is not int or minimum_fit < 1 or type(minimum_selection) is not int or minimum_selection < 1 or ridge <= 0 or gain < 0:
        fail("invalid_artist_performance_fit_policy", "Artist response fitting needs its actual positive calibrated response limits")
    fit_works = {row["sourceWork"] for row in fit}
    selected_works = {row["sourceWork"] for row in selection}
    if fit_works & selected_works or {row["session"] for row in fit} & {row["session"] for row in selection}:
        fail("artist_evidence_leakage", "Works and recording sessions must be disjoint across learned performance fit and selection")
    if any(row.get("partition") != "fit" for row in fit) or any(row.get("partition") != "selection" for row in selection):
        fail("artist_evidence_leakage", "Only actual fit or held-out selection evidence may reach its corresponding response computation")
    roles = {key: value for key, value in keyed(era["arrangement"]["roles"]).items() if value["kind"] == "harmonic"}
    global_moments, conditional = {}, {}
    reserve = 0

    def accumulate(table, key, work, row):
        nonlocal reserve
        _, _, movement, velocity, articulation, weight = row
        current = table.get(key)
        amount = 1024 if current is None else 0
        if current is None or work not in current.works:
            amount += 128 + 4 * len(work)
        if current is None or articulation not in current.articulation:
            amount += 128 + 4 * len(articulation)
        budget.charge(work=1, reserve=amount)
        reserve += amount
        if current is None:
            current = table[key] = _Moments()
        current.add(movement, velocity, articulation, work, weight)

    def rows(example):
        extent = 1024 + len(example["events"]) * 416 + sum(192 * len(phrase["harmonies"])
            for section in example["sections"] for phrase in section["phrases"])
        budget.charge(reserve=extent)
        try:
            yield from _response_rows(example, era, roles, budget)
        finally:
            budget.release(extent)

    try:
        for example in fit:
            for row in rows(example):
                role, context = row[:2]
                accumulate(global_moments, role, example["sourceWork"], row)
                accumulate(conditional, (role, *context), example["sourceWork"], row)
        estimate_extent = 512 * (len(global_moments) + len(conditional)) + reserve
        budget.charge(reserve=estimate_extent)
        reserve += estimate_extent
        global_response = {role: value.estimate(ridge) for role, value in global_moments.items()}
        local_response = {key: value.estimate(ridge) for key, value in conditional.items() if len(value.works) >= minimum_fit}
        evaluation = defaultdict(lambda: {name: [0.0, 0.0, 0, set()] for name in ("motion", "velocity", "articulation")})
        for example in selection:
            for role, context, movement, velocity, articulation, weight in rows(example):
                key = (role, *context)
                local = local_response.get(key)
                if local is None:
                    continue
                broad = global_response[role]
                budget.charge(work=2 + len(local["articulations"]) + len(broad["articulations"]))
                comparisons = {
                    "velocity": ((velocity - _predicted_velocity(local, movement)) ** 2, (velocity - _predicted_velocity(broad, movement)) ** 2),
                    "articulation": (_articulation_loss(local, articulation), _articulation_loss(broad, articulation)),
                }
                if movement is not None and local["meanMove"] is not None and broad["meanMove"] is not None:
                    comparisons["motion"] = (abs(movement - local["meanMove"]), abs(movement - broad["meanMove"]))
                for dimension, (after, before) in comparisons.items():
                    totals = evaluation[key][dimension]
                    work = example["sourceWork"]
                    if work not in totals[3]:
                        amount = 160 + 4 * len(work)
                        budget.charge(reserve=amount)
                        reserve += amount
                        totals[3].add(work)
                    totals[0] += after * weight
                    totals[1] += before * weight
                    totals[2] += weight
        result = defaultdict(list)
        for key, dimensions in evaluation.items():
            support = {}
            for name, (after, before, weight, works) in dimensions.items():
                if weight and len(works) >= minimum_selection and (before - after) / weight > gain:
                    support[name] = {"contextLoss": after / weight, "roleOnlyLoss": before / weight,
                        "selectionWorks": sorted(works), "selectionWeight": weight}
            if support:
                role, phrase, chord = key
                result[role].append({"phraseFunction": phrase, "harmonicState": chord,
                    "model": local_response[key], "enabled": sorted(support), "heldOut": support,
                    "fitWorks": sorted(conditional[key].works), "scope": "exact-original-score-event-performance",
                    "independentCreativeQualityAccepted": False})
        return {key: sorted(values, key=lambda row: (row["phraseFunction"], row["harmonicState"])) for key, values in result.items()}
    finally:
        budget.release(reserve)


def compile_performance_functions(prefix, roles, functions):
    """Compile response laws into the owned voicing and actual note events."""
    from .knowledge_providers import A, At, Both, C, Call, Filter, G, L, Len, Q, R, T, V, finite, fail
    active = False
    for role, value in roles.items():
        contexts = set()
        for item in value.get("performanceResponses", ()):
            active = True
            context = (item["phraseFunction"], item["harmonicState"])
            model = item["model"]
            if (value["kind"] != "harmonic" or context in contexts or context[0] not in value["phraseFunctions"]
                    or not set(item["enabled"]) <= {"motion", "velocity", "articulation"}
                    or not item["enabled"] or finite(model["moveVariance"]) < 0
                    or not 0 <= finite(model["velocityAtMean"]) <= 1):
                fail("invalid_artist_performance_response", "Native voicing response must address an actual role and source scope", role=role)
            contexts.add(context)
            finite(model["velocitySlope"])
            if "motion" in item["enabled"] and model["meanMove"] is None:
                fail("invalid_artist_performance_response", "Learned motion requires an observed signed native interval", role=role)
            if model["meanMove"] is not None and not finite(model["minimumMove"]) <= finite(model["meanMove"]) <= finite(model["maximumMove"]):
                fail("invalid_artist_performance_response", "Learned voice response support must contain its expected move", role=role)
            allowed = {row["value"] for row in value["articulations"]}
            if not model["articulations"] or any(row["value"] not in allowed or type(row["weight"]) is not int or row["weight"] <= 0
                                                for row in model["articulations"]):
                fail("invalid_artist_performance_response", "The owned source must realize every fitted articulation", role=role)
    if not active:
        return False
    row = V("response")
    specific = Filter(G(V("role"), "/performanceResponses", C([])), Both(
        Q("eq", G(V("item"), "/phraseFunction"), V("phrase")),
        Q("eq", G(V("item"), "/harmonicState"), V("harmony"))))
    functions[prefix + ".response"] = {"parameters": ["role", "phrase", "harmony"], "body":
        L([("found", specific)], T(Q("eq", Len(V("found")), C(1)), At(V("found"), C(0)), C(None)))}
    enabled = lambda dimension: Both(Q("ne", row, C(None)), Q("in", C(dimension), G(row, "/enabled")))
    model = G(row, "/model")
    response_velocity = T(Q("eq", G(model, "/meanMove"), C(None)), G(model, "/velocityAtMean"),
        A("max", C(0.0), A("min", C(1.0), A("add", G(model, "/velocityAtMean"),
            A("mul", G(model, "/velocitySlope"), A("sub",
                A("max", G(model, "/minimumMove"), A("min", G(model, "/maximumMove"), V("movement"))), G(model, "/meanMove")))))))
    functions[prefix + ".motion-cost"] = {"parameters": ["response", "movement"], "body":
        T(enabled("motion"), A("div", A("pow", A("sub", V("movement"), G(model, "/meanMove")), C(2.0)),
            A("mul", C(2.0), A("add", C(1.0), G(model, "/moveVariance")))), C(0.0))}
    draw = lambda field, rows: Call("weighted", rows, R(seed=V("seed"), responseField=C(field)))
    functions[prefix + ".perform"] = {"parameters": ["role", "response", "movement", "seed"], "body":
        R(velocity=T(enabled("velocity"), response_velocity, draw("velocity", G(V("role"), "/velocities"))),
          articulation=T(enabled("articulation"), draw("articulation", G(model, "/articulations")), draw("articulation", G(V("role"), "/articulations"))),
          performanceResponse=T(Q("eq", row, C(None)), C(None), R(phraseFunction=G(row, "/phraseFunction"),
            harmonicState=G(row, "/harmonicState"), dimensions=G(row, "/enabled"),
            responsePin={"op":"digest","domain":"artist-heldout-role-response/v1","value":row},
            actualSignedMovement=V("movement"), scope=C("Artist-learned-contextual-native-performance"))))}
    return True
