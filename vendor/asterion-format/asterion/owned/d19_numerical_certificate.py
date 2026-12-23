"""Independent exact-arithmetic witness for Checkpoint 19's fixed D19 probe.

This encloses only the stipulated two-second flap at phase 1/8 about +z. It
does not certify every trajectory, other applicability frames, or device
results. No producer or host trigonometric library constructs the enclosure.
"""
from fractions import Fraction
from math import factorial, isqrt, isfinite, ldexp, nextafter, sqrt, inf

from .contracts import OwnedFault
from .conformance import reserved


SCHEMA="asterion.d19-fixed-numerical-enclosure/1"


def _add(a,b):
    return a[0]+b[0],a[1]+b[1]


def _neg(a):
    return -a[1],-a[0]


def _mul(a,b):
    products=(a[0]*b[0],a[0]*b[1],a[1]*b[0],a[1]*b[1])
    return min(products),max(products)


def _point(value):
    return value,value


def _alternating(term,count):
    total=sum(((-1)**index)*term(index) for index in range(count))
    adjacent=total+((-1)**count)*term(count)
    return min(total,adjacent),max(total,adjacent)


def _arctan_reciprocal(n,count):
    return _alternating(lambda k:Fraction(1,(2*k+1)*n**(2*k+1)),count)


def _trig_at(x,odd):
    return _alternating(lambda k:x**(2*k+odd)/factorial(2*k+odd),8)


def fixed_law(budget):
    # q=.1 sin(pi/4)=sqrt(1/200); qdot=.1*pi*cos(pi/4)=pi*q.
    # Alternating remainder bounds apply throughout 0 < q < 1/10.
    with reserved(budget,98304):
        budget.charge(work=4608)
        scale=10**24
        root=isqrt(scale**2//200)
        q=(Fraction(root,scale),Fraction(root+1,scale))
        pi=_add(_mul(_point(16),_arctan_reciprocal(5,24)),
                _mul(_point(-4),_arctan_reciprocal(239,12))) # Machin's identity
        if not 0<q[0]**2<Fraction(1,200)<q[1]**2<Fraction(1,100) or not 3<pi[0]<=pi[1]<4:
            raise OwnedFault("incomplete_worked_fixture","D19 independent angle/rate enclosure does not certify the worked law")
        sine=(_trig_at(q[0],1)[0],_trig_at(q[1],1)[1])
        cosine=(_trig_at(q[1],0)[0],_trig_at(q[0],0)[1])
        return sine,cosine,_mul(pi,q)


def fixed_transform(point,law,budget):
    """Use exact decimal fixture dimensions, independent of both native algorithms."""
    budget.charge(work=384)
    with reserved(budget,32768):
        sine,cosine,rate=law
        x,y,z=(_point(Fraction(str(axis))) for axis in point)
        px=_add(_mul(x,cosine),_neg(_mul(y,sine)))
        py=_add(_mul(x,sine),_mul(y,cosine))
        return (px,py,z),(_neg(_mul(py,rate)),_mul(px,rate),_point(Fraction(0)))


def binary_points(vector):
    return tuple(_point(_binary(axis)) for axis in vector)


def _binary(axis):
    if type(axis) is int and axis.bit_length()<=128:
        return Fraction(axis)
    if type(axis) is float and isfinite(axis):
        return Fraction.from_float(axis)
    raise OwnedFault("incomplete_worked_fixture","D19 actual position/derivative is not an admitted finite binary number")


def certified_error(actual,enclosure,tolerance,budget):
    """A Euclidean upper bound against every real point in the exact enclosure."""
    budget.charge(work=512)
    with reserved(budget,32768):
        cap=min(Fraction(str(tolerance)),_binary(tolerance))
        distance_sq=sum(max(abs(value-low),abs(value-high))**2 for value,(low,high)
                        in zip((_binary(axis) for axis in actual),enclosure,strict=True))
        if cap<=0 or distance_sq>cap**2:
            raise OwnedFault("incomplete_worked_fixture","D19 actual output exceeds the independently certified numerical bound")
        # A floating representation is only an output convenience. The exact
        # comparison above is normative, and the reported bound rounds up.
        if not distance_sq:
            return 0.
        exponent=(distance_sq.numerator.bit_length()-distance_sq.denominator.bit_length())//2
        result=ldexp(sqrt(float(distance_sq*Fraction(2)**(-2*exponent))),exponent)
        if Fraction.from_float(result)**2<distance_sq:
            result=nextafter(result,inf)
        if Fraction.from_float(result)**2<distance_sq:
            raise OwnedFault("incomplete_worked_fixture","D19 could not represent a conservative numerical error bound")
        return min(result,tolerance)
