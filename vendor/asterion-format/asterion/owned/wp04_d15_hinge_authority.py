"""D15 reopened scalar Motion identity and kinematic non-identifiability."""
from fractions import Fraction
import math

from .conformance import rational, reserved
from .contracts import OwnedFault


def _fail(message, **details):
    raise OwnedFault("incomplete_worked_fixture", message, **details)


def _number(value):
    if (type(value) not in (int,float) or (type(value) is int and value.bit_length()>53)
            or not math.isfinite(value) or abs(value)>2**20):
        _fail("D15 requires actual finite bounded harmonic scalar coefficients")
    return float(value)


def _one(value):
    if not isinstance(value,list) or len(value)!=1:
        _fail("D15 scalar hinge law lacks complete native coordinate incidence")
    return _number(value[0])


def _spectrum(native, budget):
    if (not isinstance(native,dict) or native.get("basis")!="harmonic" or rational(native.get("period"))!=2
            or not isinstance(native.get("harmonics"),list) or not 1<=len(native["harmonics"])<=4096):
        _fail("D15 requires the actual reopened harmonic law, not precomputed samples")
    offset=_one(native.get("offset"))
    phase=_number(native.get("phase",0.))%1.
    terms={}
    for term in native["harmonics"]:
        budget.charge(work=64)
        if (not isinstance(term,dict) or type(term.get("order")) is not int
                or not 0<term["order"]<=4096 or term["order"] in terms):
            _fail("D15 native harmonic law has ambiguous or unbounded frequency incidence")
        order=term["order"]
        sine,cosine=_one(term.get("sin")),_one(term.get("cos"))
        angle=math.tau*((phase*order)%1.)
        s,c=math.sin(angle),math.cos(angle)
        terms[order]=(sine*c-cosine*s, sine*s+cosine*c)
    return offset,terms


def _compare(actual, expected, angle_error, rate_error, budget):
    pos=abs(actual[0]-expected[0])
    rate=0.
    for n in actual[1].keys()|expected[1].keys():
        budget.charge(work=96)
        a,b=actual[1].get(n,(0.,0.)),expected[1].get(n,(0.,0.))
        # Uniform bounds on the whole operator, including unsampled high-order
        # residuals whose small position error can conceal a large derivative.
        magnitude=math.hypot(a[0]-b[0],a[1]-b[1])
        pos+=magnitude
        rate+=n*math.pi*magnitude
    if pos>angle_error or rate>rate_error:
        _fail("D15 actual reopened or transported native hinge law differs from its fitted operator",
              allPhaseAngleError=pos,allPhaseRateError=rate)
    return [pos,rate]


def _value(law, phase, budget):
    angles,rates,accelerations=[law[0]],[],[]
    for n,(sine,cosine) in law[1].items():
        budget.charge(work=160)
        angle=math.tau*float((n*phase)%1)
        w=n*math.pi
        s,c=math.sin(angle),math.cos(angle)
        q=sine*s+cosine*c
        angles.append(q)
        rates.append(w*(sine*c-cosine*s))
        accelerations.append(-w*w*q)
    return math.fsum(angles),math.fsum(rates),math.fsum(accelerations)


def _pin_matches(source, expected):
    if isinstance(expected,dict) and expected.get("kind")=="supplied-native-state":
        return source==expected and set(expected)=={"kind","digest"} and isinstance(expected["digest"],str)
    return (isinstance(source,dict) and isinstance(expected,dict)
            and all(isinstance(expected.get(key),str) and expected[key] and source.get(key)==expected[key]
                    for key in ("namespace","revision","object")))


def _unknown_force(field):
    law=field["nativeDriver"]
    # This one D15 capture is purely kinematic. Other independently grounded
    # force-training fixtures are not constrained by this evidence scope.
    if (field.get("units") not in ("rad",["rad"]) or law.get("units") not in ("rad",["rad"])
            or field.get("effect")!="displacement" or law.get("effect")!="displacement"
            or field.get("forceExpressions")!=[] or field.get("constraints")!=[]
            or any(law.get(key) is not None for key in ("stateLaw","stiffness","damping","forceUnits"))):
        _fail("D15 kinematic originals do not authorize actual force, contact or response laws")


def observe_hinge_authority(fit, captured, mapped, actual_pin, retarget_pin, receiver_pin, samples,
                            mapped_samples, independent_arm_metres, expected_angle, expected_rate, budget):
    """Actually reopen the consumed and transferred laws and recompute derivatives."""
    field_sizes=0
    transfer=mapped.get("transfer")
    if not isinstance(transfer,dict):
        _fail("D15 actual native transfer did not return its retained correspondence")
    laws=(fit,captured.get("nativeDriver"),mapped.get("nativeDriver"),transfer.get("originalDriver"))
    for law in laws:
        if not isinstance(law,dict) or not isinstance(law.get("harmonics"),list) or not 0<len(law["harmonics"])<=4096:
            _fail("D15 native fit and reopened kinematics must retain the actual owned harmonic law")
        field_sizes+=len(law["harmonics"])
    if (not _pin_matches(transfer.get("source"),actual_pin)
            or not _pin_matches(transfer.get("receiver"),receiver_pin)
            or not _pin_matches(mapped["nativeDriver"].get("receiver"),receiver_pin)
            or not _pin_matches(mapped.get("receiver"),receiver_pin)):
        _fail("D15 actual correspondence does not bind the reopened source and novel receiver objects")
    with reserved(budget,4096+field_sizes*2048):
        if (not _pin_matches(captured.get("source"),actual_pin)
                or not _pin_matches(mapped.get("source"),actual_pin)
                or not _pin_matches(retarget_pin,actual_pin)
                or not _pin_matches(captured["nativeDriver"].get("source"),actual_pin)
                or not _pin_matches(mapped["nativeDriver"].get("source"),actual_pin)):
            _fail("D15 actual source and transferred law do not share the exact reopened K06 object")
        for field in (captured,mapped):
            _unknown_force(field)
        fitted,reopened,transferred,original=(_spectrum(law,budget) for law in laws)
        # Reopening and preserving this scalar radian coordinate requires
        # precision beyond the noisy stereo tolerance. The runner's stored
        # authored fit and native samples have no external unit conversion.
        closure_error=1e-8
        law_errors=[_compare(actual,fitted,min(expected_angle,closure_error),min(expected_rate,closure_error),budget)
                    for actual in (reopened,transferred,original)]
        maxima=[0.,0.]
        for spectrum,actual in ((reopened,samples),(transferred,mapped_samples)):
            for phase,(angle,rate) in actual.items():
                q,dq,_=_value(spectrum,phase,budget)
                p_error,r_error=abs(q-angle),abs(dq-rate)
                if p_error>closure_error or r_error>closure_error:
                    _fail("D15 actual native samples contradict the reopened law or its derivative")
                maxima[0],maxima[1]=max(maxima[0],p_error),max(maxima[1],r_error)
            if not {Fraction(0),Fraction(1,16),Fraction(1)}<=actual.keys():
                _fail("D15 actual source and novel receiver both need independent off-grid and wrap samples")
            if any(abs(a-z)>closure_error for a,z in zip(actual[Fraction(0)],actual[Fraction(1)],strict=True)):
                _fail("D15 actual native position or derivative fails its two-second wrap")

        # Kinematics alone identify no moment of inertia, response coefficient,
        # or driving torque. Construct two passive positive-parameter plants
        # and their distinct inverse torques for the very same fitted curve.
        # Neither hypothesis is authorized to become the reconstructed K06.
        candidates=((.025,.012,.08),(.055,.032,.21))
        unequal=[]
        for phase in (Fraction(0),Fraction(1,16),Fraction(1,4)):
            q,dq,ddq=_value(reopened,phase,budget)
            torques=[i*ddq+d*dq+k*(q-reopened[0]) for i,d,k in candidates]
            unequal.append(abs(torques[1]-torques[0]))
        if max(unequal)<=.001:
            _fail("D15 measured law is not a discriminating independent inverse-torque fixture")
        angle,rate=mapped_samples[Fraction(1,8)]
        # Derivative of the independently measured receiver segment's physical
        # point, evaluated using actual retained retargeted state, not the
        # producer's precomputed Cartesian response.
        x=independent_arm_metres*math.cos(angle)
        y=independent_arm_metres*math.sin(angle)
        return {"actualAllPhaseFitBindingErrorRadiansAndRate":law_errors,
                "actualMaximumSampleErrorRadiansAndRate":maxima,
                "actualRetargetTipTangentMetresPerSecond":[-y*rate,x*rate],
                "actualSameMotionDifferentTorqueWitnessNewtonMetres":max(unequal),
                "forceHypothesisAuthority":"none-kinematics-only"}
