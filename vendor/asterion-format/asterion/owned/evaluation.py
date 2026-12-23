"""Independent acceptance machinery, distinct from training and proposal scores."""
from __future__ import annotations

from dataclasses import dataclass
from collections import defaultdict
from hashlib import sha256
import math
import random

from .contracts import OwnedFault, digest


@dataclass(frozen=True)
class MetricPolicy:
    name: str
    degradation_allowance: float
    minimum_improvement: float
    minimum_independent_units: int
    alpha: float
    direction: str = "lower"


def binomial_upper(errors, units, alpha):
    """One-sided exact binomial upper limit with fixed independent units."""
    if not 0 <= errors <= units or units <= 0 or not 0 < alpha < 1:
        raise OwnedFault("invalid_evaluation", "Binomial evidence scope")
    if errors == units:
        return 1.0
    if errors == 0:
        return 1.0 - alpha ** (1.0 / units)
    def cdf(probability):
        logarithms = [math.lgamma(units + 1) - math.lgamma(k + 1) - math.lgamma(units - k + 1)
                      + k * math.log(probability) + (units - k) * math.log1p(-probability)
                      for k in range(errors + 1)]
        maximum = max(logarithms)
        return math.exp(maximum) * sum(math.exp(x - maximum) for x in logarithms)
    low, high = errors / units, 1 - 1e-15
    for _ in range(80):
        middle = (low + high) / 2
        if cdf(middle) > alpha:
            low = middle
        else:
            high = middle
    return high


def paired_group_interval(records, policy, *, seed, repetitions):
    """Resample independent provenance groups, never correlated image variants."""
    if repetitions <= 0:
        raise OwnedFault("invalid_evaluation", "Bootstrap work bound")
    groups = defaultdict(list)
    for record in records:
        baseline, candidate = float(record["baseline"]), float(record["candidate"])
        if not math.isfinite(baseline) or not math.isfinite(candidate):
            raise OwnedFault("invalid_evaluation", "Nonfinite outcome")
        change = candidate - baseline
        groups[record["independent_group"]].append(change if policy.direction == "lower" else -change)
    if len(groups) < policy.minimum_independent_units:
        return {"verdict": "unknown", "reason": "insufficient_independent_units", "units": len(groups)}
    values = [sum(group) / len(group) for _, group in sorted(groups.items())]
    randomizer = random.Random(seed)
    samples = sorted(sum(values[randomizer.randrange(len(values))] for _ in values) / len(values) for _ in range(repetitions))
    upper = samples[min(repetitions - 1, math.ceil((1 - policy.alpha) * repetitions) - 1)]
    lower = samples[max(0, math.floor(policy.alpha * repetitions))]
    return {"verdict": "true" if upper <= policy.degradation_allowance else "false",
            "target_improvement": upper <= -policy.minimum_improvement,
            "lower": lower, "upper": upper, "mean_change": sum(values) / len(values),
            "units": len(values), "seed": seed, "resamples": repetitions}


class EvidenceAllocation:
    def __init__(self, *, owner, sealed_revision, family, alpha, issued=0, retired=()):
        self.owner, self.sealed_revision, self.family = owner, sealed_revision, family
        self.alpha, self.issued, self.retired = alpha, issued, set(retired)

    def allocate(self, candidate, evidence_groups):
        groups = frozenset(evidence_groups)
        if not groups or groups & self.retired:
            raise OwnedFault("evidence_leakage", "Independent release allocation was reused")
        self.issued += 1
        allocation = {"owner": self.owner, "truth": self.sealed_revision, "family": self.family,
                      "candidate": candidate, "groups": sorted(groups), "alpha": self.alpha / 2**self.issued,
                      "sequence": self.issued}
        self.retired.update(groups)
        return allocation


def protected_pixels(before, after, editable_mask):
    import numpy as np
    if before.shape != after.shape or editable_mask.shape != before.shape[:2]:
        return {"verdict": "false", "reason": "image_contract_changed"}
    differences = np.any(before != after, axis=-1) & ~editable_mask
    return {"verdict": "true" if not differences.any() else "false", "changed_protected_pixels": int(differences.sum())}


def audio_contract(audio, stems, sample_rate, expected_samples, ceiling):
    import numpy as np
    if sample_rate <= 0 or len(audio) != expected_samples or not np.isfinite(audio).all():
        return {"verdict": "false", "reason": "audio_extent_or_numeric"}
    if abs(audio).max(initial=0) > ceiling:
        return {"verdict": "false", "reason": "sample_ceiling"}
    if any(len(stem) != expected_samples or not np.isfinite(stem).all() for stem in stems.values()):
        return {"verdict": "false", "reason": "stem_alignment"}
    # True-peak, perceptual quality and independent playability are separate
    # required witnesses; this predicate cannot claim those observations.
    return {"verdict": "true", "scope": ["sample_extent", "finite_pcm", "sample_ceiling", "stem_alignment"]}


class OwnedAcceptance:
    """Run independent, predeclared derivative tasks and retain actual outcomes."""
    def __init__(self, policy, independent_tasks, checkers, *, allocation, publisher):
        self.policy, self.tasks, self.checkers = policy, independent_tasks, checkers
        self.allocation, self.publisher = allocation, publisher

    def evaluate(self, session, *, budget, grants):
        if "independent_evaluation" not in grants:
            raise OwnedFault("permission_denied", "Evaluation has a separate owner capability")
        required = set(self.policy["required_tests"])
        if required - self.checkers.keys():
            raise OwnedFault("unavailable_verifier", "Required independent acceptance checks are not installed",
                             missing=sorted(required - self.checkers.keys()))
        if session.bundle.revision != self.allocation["candidate"]:
            raise OwnedFault("stale_receipt", "Evaluation candidate differs from the frozen allocation")
        declared_groups = set(self.allocation["groups"])
        results, used = [], set()
        receiver = session.bundle.parameter_digest()
        for task in self.tasks:
            group = task["independent_group"]
            if group not in declared_groups:
                raise OwnedFault("evidence_leakage", "Evaluator accessed unallocated sealed evidence")
            used.add(group)
            budget.charge(work=1)
            outcome = session.produce(task["request"])
            observations = {}
            for name in sorted(required):
                observations[name] = self.checkers[name](task, outcome)
                if observations[name].get("source_role") == "candidate_generated_truth":
                    raise OwnedFault("circular_evaluation", "Candidate artifacts cannot establish their own recovered authenticity")
            results.append({"task": task["identity"], "group": group, "observations": observations,
                            "actual_outputs": outcome.outputs, "native_receipts": outcome.receipts})
        if used != declared_groups or not results:
            raise OwnedFault("incomplete_evaluation", "The declared sealed allocation was not completely evaluated")
        unchanged = receiver == session.bundle.parameter_digest()
        exact = unchanged and all(item["observations"][name].get("verdict") == "true"
                                  for item in results for name in self.policy["exact_tests"])
        report = {"candidate": session.bundle.revision, "policy": digest(self.policy), "allocation": self.allocation,
                  "results": results, "receiver_unchanged": unchanged, "exact_acceptance": exact,
                  "empirical_acceptance": "pending_independent_metric_and_owner_decision"}
        return self.publisher(report)
