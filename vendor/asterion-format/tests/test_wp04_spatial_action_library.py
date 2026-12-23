"""Future source fixture for the normal exact-clock spatial controls."""
from copy import deepcopy
import pytest

from asterion.owned.contracts import OwnedFault
from asterion.owned.spatial_action_library_native import admit_action_library,event_library_controls,library_functions


def _author():
    anchor={"component":"actual-region","triangle":1,"weights":[1,2,1],"denominator":4}
    counterpart={**anchor,"component":"actual-support"}
    hold={"id":"hold","kind":"hold","actor":anchor,"target":counterpart,
        "window":{"start":{"numerator":1,"denominator":2},"end":{"numerator":1,"denominator":1}},
        "distance":{"nearMetres":.01,"farMetres":.2},
        "solverConstraint":{"schema":"asterion.spatial-distance-solver-authority/1","marginMetres":.001,"residualScale":1.}}
    program={"schema":"asterion.spatial-anchor-action-program/1","id":"original-program","actions":[hold],"precedence":[]}
    return {"placement":{"title":"Hold at the selected support","requirements":[program],
        "maximumStartOffsetMillis":500,"minimumTempoPercent":50,"maximumTempoPercent":200}}


def test_visual_action_binds_the_actual_native_exact_clock_and_original_relative_faces():
    library=admit_action_library(_author(),32)
    defaults,controls=event_library_controls(library)
    assert defaults["nativeSpatialActionPreset"]=="none"
    assert controls[0]["options"][1]["value"]=="placement"
    resolved=library_functions(library)["spatial.actions.from-controls"]
    assert resolved["parameters"]==["key","offset","tempo","raw"]
    assert library==_author()


def test_unbound_or_reversed_spatial_control_cannot_stage_a_signed_action():
    library=_author()
    invalid=deepcopy(library)
    invalid["placement"]["requirements"][0]["actions"][0]["window"]["end"]["numerator"]=0
    with pytest.raises(OwnedFault):
        admit_action_library(invalid,32)
    invalid=deepcopy(library)
    del invalid["placement"]["requirements"][0]["actions"][0]["solverConstraint"]
    with pytest.raises(OwnedFault):
        admit_action_library(invalid,32)
