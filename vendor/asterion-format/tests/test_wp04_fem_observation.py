"""Source fixtures for the independent D09 FEM-to-conventional readback."""
import pytest

from asterion.owned.contracts import Budget, OwnedFault
from asterion.owned.wp04_fem_observation import observe_d09_field_crossing


@pytest.mark.parametrize("defect",(None,"wrong-node","not-adjacent","wrong-field","wrong-mesh","unreferenced"))
def test_d09_reconstructs_worked_crossing_from_actual_lattice_and_active_mesh(defect):
    report={"component":"hinge","domain":{"origin":[0.,0.,0.],"size":1.},
            "surface":{"chosenIsovalue":.5},
            "field":{"schema":"asterion.screened-poisson-field/1","coordinates":"normalized owned domain cube",
                     "latticeExtent":100,"nodes":[[6,20,30],[8,20,30],[6,22,30],[6,20,32],[8,20,32]],
                     "values":[.8,.2,.3,.2,.7],"tetrahedra":[[0,1,2,3]]}}
    read={"steps":{"reconstruct":{"observation":{"operation":"nativeInvoke"},"result":{"mesh":{"fieldReport":report}}}}}
    mesh={"actualIndices":[0,1,2],"actualPositions":[[.07,.2,.3],[.08,.22,.3],[.09,.22,.34]],"node":0,"mode":4}
    decoded={"document":{"nodes":[{"name":"hinge"}]},"poses":[{"primitives":[mesh]}]}
    model={"step":"reconstruct","componentReport":"/mesh/fieldReport","component":"hinge",
           "edgeMetres":[[.06,.2,.3],[.08,.2,.3]],"fieldTolerance":.00001,"positionToleranceMetres":.0002}
    if defect=="wrong-node":
        report["field"]["nodes"][0][1]=19
    if defect=="not-adjacent":
        report["field"]["tetrahedra"][0]=[0,2,3,4]
    if defect=="wrong-field":
        report["field"]["values"][:2]=[.7,.3]
    if defect=="wrong-mesh":
        decoded["document"]["nodes"][0]["name"]="plate"
    if defect=="unreferenced":
        mesh["actualIndices"]=[1,2,1]
    if defect is None:
        actual=observe_d09_field_crossing(read,decoded,model,Budget(1<<20,100_000,0))
        assert actual["actualAdjacentLatticeNodes"]==[0,1]
        assert actual["actualIsoCrossingMetres"]==pytest.approx([.07,.2,.3])
    else:
        with pytest.raises(OwnedFault):
            observe_d09_field_crossing(read,decoded,model,Budget(1<<20,100_000,0))
