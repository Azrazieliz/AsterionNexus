"""Authored G11 K01 surface instruments; not an enrolled real Character trial."""
from types import SimpleNamespace
import pytest

from asterion.owned import g11_clean_character as k01
from asterion.owned.contracts import Budget, OwnedFault, digest


def _case():
    scope = {
        "operation": k01.OPERATION, "inputs": {"mesh": "exact-mesh"},
        "maximumVertices": 16, "maximumTriangles": 16,
        "rays": [
            {"origin": [0.25, 0.25, -2], "direction": [0, 0, 1], "until": 4},
            {"origin": [0.5, 0.25, -3], "direction": [0, 0, 2], "until": 4},
            {"origin": [2, 2, -2], "direction": [0, 0, 1], "until": 4},
        ],
    }
    truth = {"evidence": "separate-evidence", "frame": "metric-room", "units": "m",
             "constructionOriginals": ["a" * 64], "rays": [
                 {"originalSha256": "b" * 64, "firstHitInterval": [2, 2]},
                 {"originalSha256": "c" * 64, "firstHitInterval": [1.5, 1.5]},
                 {"originalSha256": "c" * 64, "firstHitInterval": None},
             ]}
    native = {"mesh": "exact-mesh", "source": {"namespace": "candidate", "revision": "revision",
                "object": "exact-mesh"}, "canonicalMutation": False,
              "native": {"frame": "metric-room", "units": "m", "vertices": [[0, 0, 0], [1, 0, 0], [0, 1, 0]],
                         "faces": [[0, 1, 2]]}}
    return scope, truth, native


def _retained(scope, truth, observed):
    route = {"clean": "clean", "capture": "capture", "namespace": "candidate",
             "character": scope, "characterTruth": truth}
    result = {"namespace": "candidate", "revision": "revision", "profile": "K01", "sourceSha256": "package",
              "creatorActive": False, "ordinaryReadOnlyOpening": True, "characterObservation": observed}
    proof = {"operation": k01.KIND, "source": "capture", "actualNativeDispatch": True,
             "requestDigest": digest(k01.request(scope, "revision"))}
    return SimpleNamespace(native_state={"steps": {
        "clean": {"result": result, "observation": proof}, "capture": {"result": {"revision": "revision", "sha256": "package"}},
    }}), route


def test_future_k01_checks_actual_first_hits_and_rejects_an_added_occluder():
    budget = Budget(1 << 22, 1 << 22, 1 << 22)
    scope, truth, native = _case()
    enrolled = k01.validate_truth({k01.TRUTH: truth}, {"evidence": truth["evidence"]}, scope)
    observed = k01.capture_character({"result": native}, scope, budget, "candidate", "revision")
    assert observed["firstPositiveHits"] == [["2", "1"], ["3", "2"], None]
    outcome, route = _retained(scope, enrolled, observed)
    assert k01.observe_retained(outcome, route, budget)["independentEditableSurfaceEstablished"] is True
    native["native"]["vertices"].extend([[0, 0, -1], [1, 0, -1], [0, 1, -1]])
    native["native"]["faces"].append([3, 4, 5])
    observed = k01.capture_character({"result": native}, scope, budget, "candidate", "revision")
    outcome, route = _retained(scope, enrolled, observed)
    with pytest.raises(OwnedFault, match="first surface"):
        k01.observe_retained(outcome, route, budget)


def test_future_k01_cannot_use_construction_media_as_held_out_truth():
    scope, truth, _ = _case()
    truth["rays"][1]["originalSha256"] = truth["constructionOriginals"][0]
    with pytest.raises(OwnedFault, match="not a reconstruction input"):
        k01.validate_truth({k01.TRUTH: truth}, {"evidence": truth["evidence"]}, scope)
