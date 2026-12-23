"""Portable camera/figure-ground constraints owned by a Theme version.

These use the live geometry's convex support vertices, not RGB evidence or a
fixed pixel grid. The projected envelope is intentionally not an occlusion
measure: use independent sight-line constraints for visible features.
"""
from .knowledge_providers import (
    A, At, C, G, L, List, V, fail, finite,
)


def camera_residual(constraint, get, *, inset=None):
    """Expand semantic camera goals into fixed-incidence solver residuals."""
    near = finite(constraint["minimumDepth"])
    sign = constraint["depthSign"]
    if type(sign) not in (int, float) or sign not in (-1, 1) or near <= 0:
        fail("invalid_camera_depth_scope", "Projected bounds require a positive near plane and signed camera depth")
    def footprint(key):
        return {"op": "geometry.projected-footprint", "camera": get("camera"),
                "vertices": get(key), "depthSign": C(sign), "minimumDepth": C(near)}

    def deficit(required, actual):
        return A("max", C(0.0), A("sub", required, actual))

    if constraint["kind"] == "projected-bounds":
        window = [finite(x) for x in constraint["window"]]
        span = [finite(x) for x in constraint["minimumSpan"]]
        default = finite(constraint.get("frameInset", 0.0))
        if (len(window) != 4 or len(span) != 2 or not 0 <= default < 0.5
                or not all(0 < extent <= (1 - 2 * default) * (window[i + 1] - window[i])
                           for extent, i in zip(span, (0, 2)))):
            fail("invalid_theme_framing", "The camera window must fit both positive minimum subject spans")
        inset = C(default) if inset is None else inset
        adjacent = [window[1] - window[0], window[3] - window[2]]
        edges = [A("add" if i % 2 == 0 else "sub", C(value),
                   A("mul", C(adjacent[i // 2]), inset))
                 for i, value in enumerate(window)]
        return L([("footprint", footprint("vertices")),
                  ("bounds", G(V("footprint"), "/bounds"))],
            List(*(deficit(edges[i], At(V("bounds"), C(i))) if i % 2 == 0
                   else deficit(At(V("bounds"), C(i)), edges[i]) for i in range(4)),
                 deficit(C(span[0]), G(V("footprint"), "/width")),
                 deficit(C(span[1]), G(V("footprint"), "/height")),
                 G(V("footprint"), "/depth")))

    minimum, maximum = (finite(constraint[key]) for key in ("minimum", "maximum"))
    reference_minimum = finite(constraint["minimumReferenceArea"])
    if not 0 < minimum <= maximum or reference_minimum <= 0:
        fail("invalid_theme_hierarchy", "Camera-space hierarchy requires positive comparable areas")
    return L([("focus", footprint("focus")), ("reference", footprint("reference")),
              ("area", G(V("focus"), "/area")),
              ("referenceArea", G(V("reference"), "/area"))],
        List(deficit(A("mul", C(minimum), V("referenceArea")), V("area")),
             deficit(V("area"), A("mul", C(maximum), V("referenceArea"))),
             deficit(C(reference_minimum), V("referenceArea")),
             G(V("focus"), "/depth"), G(V("reference"), "/depth")))
