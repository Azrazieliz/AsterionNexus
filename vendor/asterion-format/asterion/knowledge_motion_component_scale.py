"""Shared signed dimensionless component-local scale vocabulary for K06 and E04."""
from .knowledge_providers import A, At, Both, C, Len, Q, Range, T, V
from .owned.knowledge_reconstruction_native import All

QUANTITY = "component-local-scale"
UNITS = ["1", "1", "1"]
CHART_SCHEMA = "asterion.native-original-component-scale-chart/1"


def valid_scale(rest, values, uncertainty=None):
    """Prove nonzero signed scales on all three original local axes."""
    lane=V("scaleAxis")
    ref=At(rest,lane)
    value=At(values,lane)
    width=C(0.) if uncertainty is None else uncertainty
    return Both(Q("eq",Len(rest),C(3)),Q("eq",Len(values),C(3)),
        All(Range(C(0),C(3)),T(Q("gt",ref,C(0.)),
            Q("gt",A("sub",value,width),C(0.)),
            Both(Q("lt",ref,C(0.)),Q("lt",A("add",value,width),C(0.)))),"scaleAxis"))


def exact_rest_scale(observed, expected):
    """Compare exact represented numeric values, independent of JSON number spelling."""
    lane=V("scaleAxis")
    a,b=At(observed,lane),At(expected,lane)
    return Both(Q("eq",Len(observed),C(3)),Q("eq",Len(expected),C(3)),
        All(Range(C(0),C(3)),Both(Q("ge",a,b),Q("le",a,b)),"scaleAxis"))
