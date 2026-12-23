"""Future signed E04 authored-pressure validation through the native expression program."""

import unittest

from asterion.knowledge_providers import Call, I, Program, R
from asterion.owned.mechanical_surface import surface_functions
from asterion.owned.motion_native import realization_functions
import test_knowledge_portable as portable_fixtures


class AcousticMotionAuthority(unittest.TestCase):
    _seed = portable_fixtures.PortableKnowledgeTests._seed
    _public = portable_fixtures.PortableKnowledgeTests._public
    setUp = portable_fixtures.PortableKnowledgeTests.setUp
    invoke = portable_fixtures.PortableKnowledgeTests.invoke
    write_fixture = portable_fixtures.PortableKnowledgeTests.write_fixture

    def test_authored_pressure_can_select_cubic_without_a_competing_generic_mass(self):
        profile = {"operation": "produce/spatial/authored-acoustic",
                   "spatial_profile": {"mechanics": {"maximumExpressionNodes": 4096, "maximumExpressionDepth": 64}, "mechanical_limits": {"constraints": 1}}}
        entries = {name: "unselected/" + name for name in ("mechanical_step", "mechanical_cycle", "mechanical_fluid")}
        compiled = realization_functions(self.namespace, profile, entries)
        functions = {name: compiled[name] for name in ("motion.binding", "motion.validate", "motion.mass")}
        functions["surface.binding-normalized"] = surface_functions()["surface.binding-normalized"]
        compiled = Program(R(result={"op": "attempt", "value": Call("motion.validate", I("/scene"), I("/motion"))}), functions)
        q = [2.0, 0.0, 0.0]
        time = {"numerator": 1, "denominator": 8}
        scene = {"components": [{"id": "original-diaphragm", "vertices": [q]}], "joints": []}
        motion = {"bindings": [{"kind": "component", "id": "original-diaphragm", "vertex": 0, "axis": axis,
                                "frame": "world", "unit": "m"} for axis in range(3)],
                  "initialCoordinates": q, "initialVelocity": [0, 0, 0], "stateScale": [1] * 6, "forceScale": [1] * 3,
                  "velocityUnits": ["m/s"] * 3, "forceUnits": ["N"] * 3, "unresolved": [], "periodic": False,
                  "massMatrix": None, "inverseMass": None, "surfacePhysics": [{"id": "original-diaphragm", "domain": "surface"}],
                  "steps": [{"time": time, "forces": [0, 0, 0]}], "duration": time,
                  "trajectory": {"interpolation": "cubic-hermite"},
                  "liquidChannel": {"schema": "asterion.native-small-signal-environment-pressure/1"}}

        def validate(row):
            return self.invoke(compiled, {"scene": scene, "motion": row}, ["result"])["result"]

        result = validate(motion)
        assert result["accepted"]
        assert result["value"]["trajectory"] == {"interpolation": "cubic-hermite"}
        assert result["value"]["inverseMass"] is None
        assert not validate({**motion, "inverseMass": [1, 1, 1]})["accepted"]
        assert not validate({**motion, "massMatrix": {"roots": [[0, 0, 0]] * 3}})["accepted"]
        generic = {**motion, "liquidChannel": None}
        assert not validate(generic)["accepted"]
        assert validate({**generic, "inverseMass": [1, 1, 1]})["value"]["inverseMass"] == {"diagonal": [1, 1, 1]}
