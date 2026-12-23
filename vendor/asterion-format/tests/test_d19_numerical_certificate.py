"""Authored enclosure assertions, not a D19 product or acceptance run."""
from fractions import Fraction

import pytest

from asterion.owned.contracts import Budget, OwnedFault
from asterion.owned.d19_numerical_certificate import binary_points, certified_error, fixed_law, fixed_transform


def _budget():
    return Budget(8<<20,1<<20,1<<20)


def test_d19_exact_enclosure_covers_the_fixed_point_derivative_and_off_axis_batch():
    budget=_budget()
    law=fixed_law(budget)
    position,velocity=fixed_transform((.40,0.,0.),law,budget)
    assert Fraction(3990,10000)<position[0][0]<=position[0][1]<Fraction(39901,100000)
    assert Fraction(282,10000)<position[1][0]<=position[1][1]<Fraction(283,10000)
    assert velocity[0][1]<0<velocity[1][0] and position[2]==velocity[2]==(0,0)
    assert all(upper-lower<Fraction(1,10**20) for lower,upper in (*position,*velocity))
    other,_=fixed_transform((0.,.20,.15),law,budget)
    assert other[0][1]<0<other[1][0] and other[2]==(Fraction(3,20),Fraction(3,20))
    actual=[float((lo+hi)/2) for lo,hi in position]
    assert certified_error(actual,position,1e-8,budget)<1e-15


def test_d19_exact_error_keeps_sub_ulp_uncertainty_and_rejects_bad_differential():
    budget=_budget()
    interval=((Fraction(1),Fraction(1)+Fraction(1,10**18)),(0,0),(0,0))
    assert certified_error((1.,0.,0.),interval,1e-17,budget)>=1e-18
    with pytest.raises(OwnedFault,match="certified numerical bound"):
        certified_error((1.,0.,0.),interval,1e-19,budget)
    with pytest.raises(OwnedFault,match="certified numerical bound"):
        certified_error((.4001,0.,0.),binary_points((.4,0.,0.)),1e-8,budget)
