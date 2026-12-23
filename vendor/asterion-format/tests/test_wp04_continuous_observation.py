"""Authored independent geometric counterexamples for future execution."""
from copy import deepcopy
from fractions import Fraction

import pytest

from asterion.owned.contracts import Budget, OwnedFault
from asterion.owned.wp04_continuous_observation import observe_spatial_separation


def case(shared_motion=False, shifted=1):
    coordinate={"op":"coordinate","index":0}
    left=coordinate if shared_motion else 0
    right={"op":"add","args":[coordinate,shifted]}
    bindings=[{"unit":"m","kind":"component"}]
    geometry={"sourceBindings":bindings,
        "vertices":[{"position":[x,y,z]} for x in (left,right) for y,z in ((0,0),(1,0),(0,1))],
        "triangles":[{"source":{"component":name,"triangle":0},
                      "vertices":corners,"thickness":.125}
                     for name,corners in (("body",[0,1,2]),("hair",[3,4,5]))]}
    states=[{"coordinates":[0.],"velocity":[-2.]},{"coordinates":[0.],"velocity":[2.]}]
    policy={"pairs":[{"negative":"body","positive":"hair","axis":[2,0,0],"minimumClearance":.25}],
            "maximumVertices":6,"maximumTriangles":2,"maximumExpressions":24,"maximumCells":16,"maximumDepth":6}
    return geometry,[Fraction(0),Fraction(1)],states,bindings,policy


def test_spatial_co_motion_keeps_exact_directional_gap_despite_large_common_change():
    geometry,clock,states,bindings,policy=case(shared_motion=True)
    states[0]["velocity"]=[-80.]
    states[1]["velocity"]=[80.]
    result=observe_spatial_separation(geometry,clock,states,bindings,policy,Budget(1<<24,100_000,0))
    assert result["pairs"][0]["projectedGapLower"]==[2,1]
    assert result["pairs"][0]["directionNormSquared"]==[4,1]


def test_bisects_a_tight_but_separated_native_cubic_and_never_uses_endpoint_only():
    geometry,clock,states,bindings,policy=case()
    result=observe_spatial_separation(geometry,clock,states,bindings,policy,Budget(1<<24,100_000,0))
    assert result["pairs"][0]["actualCellsProved"] == 2
    assert result["pairs"][0]["projectedGapLower"] == [1,1]
    crossing=deepcopy(states)
    crossing[0]["velocity"]=[-4.]
    crossing[1]["velocity"]=[4.]
    with pytest.raises(OwnedFault,match="crosses"):
        observe_spatial_separation(geometry,clock,crossing,bindings,policy,Budget(1<<24,100_000,0))


@pytest.mark.parametrize("change",("forged-binding","duplicate-facet","overflowing-grant"))
def test_native_geometry_admission_rejects_source_or_resource_substitution(change):
    geometry,clock,states,bindings,policy=case()
    if change=="forged-binding":
        geometry["sourceBindings"]=[{"unit":"rad","kind":"component"}]
    elif change=="duplicate-facet":
        geometry["triangles"][1]["source"]=geometry["triangles"][0]["source"]
    else:
        policy["maximumExpressions"]=1
    with pytest.raises(OwnedFault):
        observe_spatial_separation(geometry,clock,states,bindings,policy,Budget(1<<24,100_000,0))


def test_actual_retained_material_anchors_remain_attached_under_common_native_motion():
    from asterion.owned.wp04_continuous_observation import observe_spatial_contact
    geometry,clock,states,bindings,_=case(shared_motion=True)
    policy={"pairs":[{"identity":"sewn-material-pair",
                      "one":{"component":"body","triangle":0,"weights":[1,2,1],"denominator":4},
                      "two":{"component":"hair","triangle":0,"weights":[1,2,1],"denominator":4},
                      "offset":[1,0,0],"maximumPositionError":.001}],
            "maximumTriangles":2,"maximumExpressions":32,"maximumCells":16,"maximumDepth":6}
    result=observe_spatial_contact(geometry,clock,states,bindings,policy,Budget(1<<24,100_000,0))
    assert result["observations"][0]["maximumSquaredWorldResidual"] == [0,1]
    detached=deepcopy(geometry)
    # The world endpoints still coincide, but the original material anchor
    # follows different control velocity in the interior of the actual span.
    for index in (3,4,5):
        detached["vertices"][index]["position"][0]=1
    with pytest.raises(OwnedFault,match="anchors separate"):
        observe_spatial_contact(detached,clock,states,bindings,policy,Budget(1<<24,100_000,0))
