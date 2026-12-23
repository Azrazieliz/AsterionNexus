"""Variable-order Artist form learned from pinned, aligned entire works.

The state machine remembers the longest usable suffix that is a prefix of a
learned history. This does not enumerate every possible previous section
sequence or store any complete piece as a production template.
"""
from collections import Counter, defaultdict
import math


def fit_form_history(examples, *, maximum_order, budget):
    """Learn next section/duration from observed, weighted musical histories."""
    from .knowledge_providers import fail

    if type(maximum_order) is not int or maximum_order <= 0:
        fail("invalid_music_history", "Form history order must use an explicit positive integer")
    counts = defaultdict(Counter)
    weights = defaultdict(set)
    reserved = 0
    try:
        for example in examples:
            if example.get("partition") != "fit" or not example.get("sourceWork"):
                fail("evidence_partition_violation", "Form histories use independently scoped fit works only")
            weight = example.get("posteriorWeight", 1)
            if type(weight) is not int or weight <= 0:
                fail("invalid_music_history", "An aligned form history requires positive exact posterior support")
            work = example["sourceWork"]
            extent = sum(256 + 4 * len(section["function"]) for section in example["sections"])
            budget.charge(work=len(example["sections"]), reserve=extent)
            try:
                sequence = [(section["function"], section["bars"]) for section in example["sections"]]
                for index, event in enumerate(sequence):
                    if not event[0] or type(event[1]) is not int or event[1] <= 0:
                        fail("invalid_music_history", "Native form evidence must identify sections and their exact durations")
                    for order in range(2, min(maximum_order, index) + 1):
                        budget.charge(work=order + 1)
                        prefix = tuple(sequence[index - order:index])
                        amount = ((256 + 24 * order + sum(4 * len(section) for section, _ in prefix)) if prefix not in counts else 0)
                        if prefix not in counts or event not in counts[prefix]:
                            amount += 192 + 4 * len(event[0])
                        if prefix not in weights or work not in weights[prefix]:
                            amount += 128 + 4 * len(work)
                        budget.charge(reserve=amount)
                        reserved += amount
                        counts[prefix][event] += weight
                        weights[prefix].add(work)
            finally:
                budget.release(extent)
        if not counts:
            return None
        # Record the observed choice distributions, not note content or works
        # that could be retrieved as absolute arrangement/score fragments.
        budget.charge(work=sum(len(prefix) + len(row) for prefix, row in counts.items()), reserve=reserved)
        try:
            return {"schema": "asterion.artist-form-history/1", "maximumOrder": maximum_order,
                "model": "variable-order-section-duration-backoff",
                "fitScope": "attributed-aligned-fit-works", "independentSelection": "pending",
                "rows": [{"history": [[section, bars] for section, bars in prefix],
                    "choices": [{"state": state, "bars": bars, "weight": weight}
                                for (state, bars), weight in sorted(counts[prefix].items())],
                    "sourceWorks": sorted(weights[prefix])} for prefix in sorted(counts)]}
        finally:
            budget.release(reserved)
    finally:
        budget.release(reserved)


def context_transitions(form, choices):
    """Compile the learned distributions into finite, grammar-exact transitions.

    Empirical frequencies back off via Witten-Bell interpolation into the
    shorter legal distribution. Every baseline legal state and duration
    keeps positive weight. Undefined history never becomes an invented prior.
    """
    from .knowledge_providers import fail

    model = form.get("learnedHistory")
    if model is None:
        return None
    if model.get("schema") != "asterion.artist-form-history/1" or not model.get("rows"):
        fail("invalid_music_history", "Music form history requires its actual fitted native rows")
    maximum_order = model.get("maximumOrder")
    if type(maximum_order) is not int or maximum_order < 2:
        fail("invalid_music_history", "Music form history must span at least two previous sections")
    baseline = choices
    states = sorted(form["states"]) if isinstance(form["states"], dict) else sorted(row["id"] for row in form["states"])
    section_index = {state: index for index, state in enumerate(states)}
    tokens = {(row["state"], row["bars"]) for outcomes in baseline for row in outcomes}
    histories = {}
    prefixes = {()}
    for row in model["rows"]:
        prefix = tuple(tuple(token) for token in row["history"])
        if not 2 <= len(prefix) <= maximum_order or any(token not in tokens for token in prefix) or prefix in histories:
            fail("invalid_music_history", "Learned form history must use unique valid state/clock sequences")
        observed = {}
        for outcome in row["choices"]:
            token = (outcome["state"], outcome["bars"])
            weight = outcome["weight"]
            if token not in tokens or token in observed or type(weight) is not int or weight <= 0:
                fail("invalid_music_history", "A learned form transition must be aggregated, valid and positively supported")
            observed[token] = weight
        if not observed:
            fail("invalid_music_history", "A retained learned history has no actual outgoing observations")
        histories[prefix] = observed
        prefixes.update(prefix[:end] for end in range(1, len(prefix) + 1))
    ordered = sorted(prefixes)
    context_index = {prefix: index for index, prefix in enumerate(ordered)}
    def transitions(prefix, outcomes):
        # current grammar state is unambiguously the final token of a
        # nonempty context; an empty context may occur anywhere in the form.
        if outcomes:
            offset = max(row["logWeight"] for row in outcomes)
            masses = [math.exp(row["logWeight"] - offset) for row in outcomes]
            total = math.fsum(masses)
            probabilities = [mass / total for mass in masses]
            used = 0
            for order in range(2, len(prefix) + 1):
                counts = histories.get(prefix[-order:])
                if counts is None:
                    continue
                weights = [counts.get((row["state"], row["bars"]), 0) for row in outcomes]
                observed = sum(weights)
                distinct = sum(weight > 0 for weight in weights)
                if observed:
                    denominator = observed + distinct
                    probabilities = [(weight + distinct * prior) / denominator for weight, prior in zip(weights, probabilities)]
                    used = order
            output = []
            for row, probability in zip(outcomes, probabilities):
                path = (*prefix, (row["state"], row["bars"]))
                next_context = next(path[shift:] for shift in range(len(path) + 1) if path[shift:] in prefixes)
                output.append({**row, "logWeight": math.log(probability), "nextContext": context_index[next_context],
                    "historyOrderUsed": used})
            return output
        return []

    return {"withoutContext": [transitions((), choices) for choices in baseline],
            "withContext": [transitions(prefix, baseline[section_index[prefix[-1][0]]]) for prefix in ordered[1:]]}
