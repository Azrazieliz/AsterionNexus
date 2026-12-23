"""Future source checks of the ordinary replaceable E04 hinge closure."""
from asterion.owned.spatial_hinge_transform_native import (
    BATCH_INPUTS,SINGLE_INPUTS,hinge_contract,hinge_policy,hinge_transform_program,
)


def profile(**changes):
    return hinge_policy({"surface_limits":{"vertices":128},"hinge_transform":changes},[16,64,64])


def walk(value):
    if isinstance(value,dict):
        yield value
        for child in value.values():
            yield from walk(child)
    elif isinstance(value,list):
        for child in value:
            yield from walk(child)


def test_matrix_and_vector_editions_keep_exact_same_angle_and_metric_contracts():
    a=profile(algorithm="matrix",roleFrames={"flap/hinge":["metric world","metric local"]})
    z={**a,"algorithm":"rodrigues"}
    for batch in (False,True):
        old=hinge_contract(a,batch=batch)
        new=hinge_contract(z,batch=batch)
        assert old==new
        assert set(new["inputs"])==set(BATCH_INPUTS if batch else SINGLE_INPUTS)
        assert old["fidelity"]["position_error_m"]["upper"]=={"numerator":1,"denominator":100_000_000}
        assert old["fidelity"]["velocity_error_m_per_s"]["upper"]=={"numerator":1,"denominator":10_000_000}
        assert hinge_transform_program("owner",a,batch=batch)!=hinge_transform_program("owner",z,batch=batch)
        assert hinge_contract({**z,"roleFrames":{"flap/hinge":["metric world"]}},batch=batch)!=new


def test_ordinary_batch_invokes_native_K06_once_and_uses_actual_sample_derivative():
    tree=hinge_transform_program("owner",profile(),batch=True)
    records=list(walk(tree))
    assert sum(row.get("op")=="native.invoke" for row in records)==1
    assert any(row.get("path")=="/derivative" for row in records)
    assert any(row.get("path")=="/nativeDriver/period" for row in records)
    assert any(row.get("name")=="hinge.matrix-velocity" for row in records)
    assert any(row.get("name")=="hinge.rodrigues" for row in records)
    assert any(row.get("code")=="owned hinge implementation does not match the stable position and velocity tolerance" for row in records)
