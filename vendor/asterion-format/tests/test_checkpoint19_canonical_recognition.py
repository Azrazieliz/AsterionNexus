"""Future code-only acceptance regressions for canonical recognition ordering."""
import pytest
from asterion.knowledge_providers import taxonomy_order, _taxonomy_interval


def taxonomy(*rows):
    return {"families": {name: {"scope": scope, "dependencies": list(deps), "order": order}
                         for name, scope, order, deps in rows}}


def test_numeric_canonical_ranges_require_honest_axes_and_representable_bounds():
    valid = {"lower": 0.1, "upper": 0.1, "frame": "front", "unit": "ratio"}
    assert _taxonomy_interval(valid)
    assert not _taxonomy_interval(None)
    for change in ({"frame": ""}, {"unit": None}, {"lower": 2}, {"upper": float("inf")},
                   {"upper": 2**53+1}, {"lower": False}):
        with pytest.raises(Exception):
            _taxonomy_interval({**valid, **change})


def test_dynamic_subject_prerequisites_and_eye_slot():
    t = taxonomy(("SP", "subject", 0, ("SA",)), ("SA", "subject", 0, ()),
                 ("HC", "subject", 0, ()), ("ET", "subject", 0, ()),
                 ("EA", "subject", 0, ("ET",)), ("AG", "subject", 0, ()),
                 ("ZB", "subject", 1, ("ZA",)), ("ZA", "subject", 9, ()),
                 ("EN", "image", 0, ()), ("FR", "image", 0, ()))
    assert taxonomy_order(t) == ["HC", "ET", "EA", "AG", "ZA", "ZB", "SA", "SP", "FR", "EN"]
    assert taxonomy_order(t, scenery=True) == ["EN", "FR"]


@pytest.mark.parametrize("rows", [
    (("HC", "subject", 0, ("ET",)), ("ET", "subject", 0, ())),
    (("HC", "subject", 0, ("MISSING",)),),
    (("ZA", "subject", 0, ("ZB",)), ("ZB", "subject", 0, ("ZA",))),
    (("HC", "image", 0, ()),),
    (("EY", "subject", 0, ()),),
    (("MO", "subject", 0, ()),),
    (("EX", "subject", 0, ()),),
])
def test_invalid_family_graph_is_not_silently_admitted(rows):
    with pytest.raises(Exception):
        taxonomy_order(taxonomy(*rows))
