"""Per-operation phone numerical routes, source constructors only.

This policy contains no hardware performance assertion and no accepted
calibration values. The owner/acquisition authority supplies the actual
mechanism error bounds and calibration lineage. Native execution independently
compares every selected output before promotion.
"""
from copy import deepcopy
import math
from .contracts import OwnedFault

OPERATIONS = frozenset(("add", "sub", "mul", "div", "relu", "sigmoid", "silu", "tanh",
    "exp", "log", "sqrt", "sin", "cos", "softplus", "clamp", "linear", "batch_matmul",
    "conv", "conv_transpose", "rms_norm", "group_norm", "softmax", "attention", "bilinear", "adamw"))


def policy(value):
    value = deepcopy(value)
    def fail(message):
        raise OwnedFault("invalid_acceleration_policy", message)
    if not isinstance(value, dict) or set(value) != {"schema", "operations"} or value["schema"] != "asterion.acceleration-policy/1":
        fail("A native numerical policy needs its exact version and operation-specific rules")
    if not isinstance(value["operations"], dict):
        fail("Actual operation-specific numerical rules are required")
    for operation, phases in value["operations"].items():
        if operation not in OPERATIONS or not isinstance(phases, dict):
            fail("A declared numerical operation has no actual native lowering")
        for phase, rule in phases.items():
            if phase not in ("forward", "backward", "update") or (operation == "adamw") != (phase == "update"):
                fail("A numerical phase must name its actual forward, adjoint, or optimizer path")
            if not isinstance(rule, dict) or not {"routes", "absoluteTolerance", "relativeTolerance", "verification", "required", "maximumDispatchNanoseconds"} <= rule.keys() or rule.keys() - {"routes", "absoluteTolerance", "relativeTolerance", "verification", "required", "maximumDispatchNanoseconds", "exactBoundaryGuards"}:
                fail("An acceleration rule must state its full fidelity and dispatch limits")
            if rule["verification"] not in ("all-output-elements", "host-qualified-with-boundary-reference") or type(rule["required"]) is not bool:
                fail("Actual complete independent output verification is required")
            if rule["verification"] == "host-qualified-with-boundary-reference" and not isinstance(rule.get("exactBoundaryGuards"), list):
                fail("A qualified route needs explicit protected exact-decision boundary guards")
            for guard in rule.get("exactBoundaryGuards", []):
                if not isinstance(guard, dict) or not (set(guard) == {"tensor", "threshold", "referenceMargin"} and guard.get("tensor") == "output" or set(guard) == {"input", "threshold", "referenceMargin"} and type(guard.get("input")) is int and guard["input"] >= 0):
                    fail("A protected boundary must select an actual input or output tensor")
                for key in ("threshold", "referenceMargin"):
                    if type(guard.get(key)) not in (int, float) or not math.isfinite(guard[key]):
                        fail("A protected boundary needs finite actual numerical values")
                if guard["referenceMargin"] < 0:
                    fail("A protected boundary needs a nonnegative reference neighborhood")
            for field in ("absoluteTolerance", "relativeTolerance"):
                if type(rule[field]) not in (int, float) or not math.isfinite(rule[field]) or rule[field] < 0:
                    fail("A mechanism's numerical error bounds must be finite and nonnegative")
            if type(rule["maximumDispatchNanoseconds"]) is not int or not 0 < rule["maximumDispatchNanoseconds"] < 2**64:
                fail("A dispatch must have a positive representable time allowance")
            if not isinstance(rule["routes"], list) or not rule["routes"]:
                fail("An acceleration rule must name actual ordered device routes")
            observed = set()
            for route in rule["routes"]:
                if not isinstance(route, dict) or not {"backend", "precision"} <= route.keys() or route.keys() - {"backend", "precision", "quantization"}:
                    fail("An acceleration route has unsupported fields")
                backend, precision = route["backend"], route["precision"]
                if backend not in ("vulkan", "qnn-htp", "cpu-neon") or precision not in ("float32", "float16", "int8"):
                    fail("The route must identify an actual backend and numerical precision")
                if (backend != "vulkan" and phase != "forward") or (backend == "qnn-htp" and precision == "float32") or (backend != "qnn-htp" and precision != "float32"):
                    fail("QNN inference is not QNN parameter acquisition; unsupported precision cannot silently fall back")
                if (backend, precision) in observed:
                    fail("Repeated numerical routes are ambiguous")
                observed.add((backend, precision))
                if precision == "int8":
                    calibration = route.get("quantization")
                    if not isinstance(calibration, dict) or set(calibration) != {"inputs", "output", "evidence"}:
                        fail("INT8 requires independently calibrated tensor ranges and evidence lineage")
                    if not isinstance(calibration["inputs"], list) or not isinstance(calibration["evidence"], list) or not calibration["evidence"]:
                        fail("INT8 requires actual input ranges and calibration evidence")
                    for tensor in calibration["inputs"] + [calibration["output"]]:
                        if not isinstance(tensor, dict) or set(tensor) != {"scale", "zeroPoint"} or type(tensor["scale"]) not in (int, float) or not math.isfinite(tensor["scale"]) or tensor["scale"] <= 0 or type(tensor["zeroPoint"]) is not int or not -128 <= tensor["zeroPoint"] <= 127:
                            fail("Actual signed INT8 tensor scale and zero point are required")
                elif "quantization" in route:
                    fail("A floating-point route cannot silently reinterpret quantization")
    return value
