"""Canonical K06 grants for distinct periodic load and feedback tapers."""
from fractions import Fraction

from .owned.contracts import OwnedFault


PORT = "forcePlacementEnvelope"
SCHEMA = "asterion.motion-force-placement-envelope/1"
METHOD = "C1-smoothstep-fade"
KEYS = ("schema", "method", "minimumFadeIn", "minimumFadeOut", "maximumGain", "evidence")
SOFT_PORT = "softTargetPlacementEnvelope"
SOFT_SCHEMA = "asterion.motion-soft-target-envelope/1"
SOFT_METHOD = "C1-smoothstep-feedback-gain"


def owned_force_envelope(driver, evidence):
    """Keep this optional and source-owned; a period interval alone is not consent."""
    return _owned_envelope(driver, evidence, PORT, SCHEMA, METHOD, "force",
        "invalid_motion_force_envelope",
        "A phased external force taper needs an actual signed evidence set, exact positive fade minima and admitted attenuation")


def owned_soft_target_envelope(driver, evidence):
    """Authority to attenuate feedback gains, never a target position scale."""
    policy = _owned_envelope(driver, evidence, SOFT_PORT, SOFT_SCHEMA, SOFT_METHOD, "soft-trajectory",
        "invalid_motion_soft_target_envelope",
        "A soft target taper needs signed feedback-only authority, exact fade minima and admitted attenuation")
    if policy is not None:
        k,d = (driver.get(key) for key in ("stiffness","damping"))
        if any(type(x) not in (int,float) or not 0<=x<float("inf") for x in (k,d)) or k==d==0:
            raise OwnedFault("invalid_motion_soft_target_envelope",
                "Feedback attenuation requires actual nonnegative restoring stiffness and damping")
    return policy


def _owned_envelope(driver, evidence, port, schema, method, effect, fault, message):
    policy = driver.get(port)
    if policy is None:
        return None

    def reject():
        raise OwnedFault(fault,message)

    if (not isinstance(policy, dict) or set(policy)!=set(KEYS) or policy["schema"]!=schema or policy["method"]!=method
        or driver.get("representation")!="native-2d" or driver.get("effect")!=effect or driver.get("composition")!="additive"
        or driver.get("basis") not in ("harmonic","periodic-cubic") or driver.get("stateLaw") is not None
        or driver.get("observationPlan") is not None or driver.get("periodInterval") is None):
        reject()
    roots = policy["evidence"]
    gain = policy["maximumGain"]
    admitted_roots = {record["root"] for record in evidence}
    if (not isinstance(roots,list) or not roots or any(not isinstance(root,str) or not root or root not in admitted_roots for root in roots)
        or len(roots)!=len(set(roots)) or type(gain) not in (int,float) or not 0<gain<=1):
        reject()

    def exact_seconds(name):
        row = policy[name]
        if (not isinstance(row,dict) or set(row)!={"numerator","denominator"}
            or type(row["numerator"]) is not int or type(row["denominator"]) is not int
            or not 0<row["numerator"]<2**63 or not 0<row["denominator"]<2**64):
            reject()
        rational = Fraction(row["numerator"],row["denominator"])
        return {"numerator":rational.numerator,"denominator":rational.denominator}

    return {**policy,"minimumFadeIn":exact_seconds("minimumFadeIn"),"minimumFadeOut":exact_seconds("minimumFadeOut")}
