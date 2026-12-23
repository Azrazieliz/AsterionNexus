"""Future source-revision acceptance cases; not executed in the code-only phase."""
import pytest

from asterion.owned.contracts import Budget, OwnedFault
from asterion.owned.document_revision import apply_revision, revision_schema
from asterion.owned.ownership import MemoryOwner


LIMITS = {"maximum_source_scalars": 4096, "maximum_source_bytes": 16384, "maximum_edits": 16,
          "maximum_replacement_bytes": 4096, "maximum_result_bytes": 16384,
          "maximum_references": 32, "maximum_reference_bytes": 256, "context_capacity": 4096}


def admitted():
    return Budget(max_bytes=10_000_000, max_work=10_000_000, max_outputs=1_000_000)


def test_source_edit_preserves_exact_unicode_and_untouched_spans():
    original = "A\u0301da met 雪 at noon. Keep this line."
    start = original.index("noon")
    proposal = {"edits": [{"start": start, "end": start + 4, "source": "noon", "replacement": "dusk", "references": ["event:meeting"]}]}
    budget = admitted()
    with MemoryOwner(budget) as owner:
        result = apply_revision(original, proposal, references=["event:meeting"], protected=[{"start": original.index("Keep"), "end": len(original)}], limits=LIMITS, budget=budget, retention=owner)
        assert result["text"] == "A\u0301da met 雪 at dusk. Keep this line."
        assert result["originalText"] == original
        assert result["edits"][0]["sourceSpan"] == [start, start + 4]
        for binding in result["correspondence"]:
            if binding["kind"] == "unchanged":
                a, b = binding["source"]
                c, d = binding["target"]
                assert original[a:b] == result["text"][c:d]
        assert budget.reservations > 0
    assert budget.reservations == 0


@pytest.mark.parametrize("edits", [
    [{"start": 0, "end": 2, "source": "zz", "replacement": "x", "references": []}],
    [{"start": 0, "end": 2, "source": "ab", "replacement": "x", "references": []},
     {"start": 1, "end": 3, "source": "bc", "replacement": "y", "references": []}],
    [{"start": 1, "end": 1, "source": "", "replacement": "x", "references": []},
     {"start": 1, "end": 1, "source": "", "replacement": "y", "references": []}],
    [{"start": True, "end": 1, "source": "", "replacement": "x", "references": []}],
])
def test_invalid_correspondence_never_mutates_a_source(edits):
    budget = admitted()
    with MemoryOwner(budget) as owner, pytest.raises(OwnedFault):
        apply_revision("abcd", {"edits": edits}, references=[], protected=[], limits=LIMITS, budget=budget, retention=owner)
    assert budget.reservations == 0


def test_protected_interior_insertion_and_invented_reference_fail():
    budget = admitted()
    with MemoryOwner(budget) as owner:
        for edit in ({"start": 2, "end": 2, "source": "", "replacement": "X", "references": []},
                     {"start": 0, "end": 1, "source": "a", "replacement": "X", "references": ["unavailable"]}):
            with pytest.raises(OwnedFault):
                apply_revision("abcd", {"edits": [edit]}, references=[], protected=[{"start": 1, "end": 3}], limits=LIMITS, budget=budget, retention=owner)


def test_source_bound_never_silently_truncates_native_obligations():
    with pytest.raises(OwnedFault) as failure:
        revision_schema("éé", [], {**LIMITS, "maximum_source_bytes": 3})
    assert failure.value.code == "resumable_pause"
