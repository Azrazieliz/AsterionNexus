"""Future unit fixtures for the native high-resolution default policy."""
from asterion.knowledge_providers import C, Q
from asterion.owned.visual_tiling_native import _reconstruction_canvas, preferred_canvas_extent


def limits(pixels, tiles):
    return {"maximumPixels": pixels, "maximumTiles": tiles, "overlapPixels": 32, "cacheBlocks": 4,
            "compressionLevel": 3, "bitDepth": 8, "maximumOverlapRms": 0.02, "maximumOverlapAbsolute": 0.1}


def test_default_is_native_high_resolution_not_the_internal_tile_extent():
    assert preferred_canvas_extent(limits(4096**2, 128), (256, 512), 8) == (1024, 2048)


def test_declared_tile_and_pixel_capacity_bound_the_preferred_canvas():
    assert preferred_canvas_extent(limits(4096**2, 16), (256, 512), 8) == (928, 1856)
    assert preferred_canvas_extent(limits(128**2, 16), (256, 512), 8) == (90, 180)


def _pure_extent_expr(expr, env):
    """Check the emitted integer-only canvas program without executing media."""
    op = expr["op"]
    if op == "const":
        return expr["value"]
    if op == "var":
        return env[expr["name"]]
    if op == "get":
        return _pure_extent_expr(expr["value"], env)[expr["path"][1:]]
    if op == "record":
        return {key: _pure_extent_expr(value, env) for key, value in expr["fields"].items()}
    if op == "let":
        child = dict(env)
        for binding in expr["bindings"]:
            child[binding["name"]] = _pure_extent_expr(binding["value"], child)
        return _pure_extent_expr(expr["body"], child)
    if op == "if":
        return _pure_extent_expr(expr["then" if _pure_extent_expr(expr["condition"], env) else "else"], env)
    if op == "and":
        return all(_pure_extent_expr(value, env) for value in expr["items"])
    a, b = (_pure_extent_expr(value, env) for value in expr["args"])
    if op == "integer":
        import operator
        return {"add": operator.add, "mul": operator.mul, "div": operator.floordiv}[expr["operator"]](a, b)
    if op == "compare":
        return {"gt": a > b, "ge": a >= b, "ne": a != b, "le": a <= b}[expr["operator"]] if a is not None and b is not None else a != b
    raise AssertionError(f"Unexpected extent grammar: {op}")


def test_native_reconstruction_preserves_nonsquare_oriented_source_proportions():
    program = _reconstruction_canvas((2048, 1024), lambda w, h: C(True))

    def reconstruct(width=None, height=None):
        return _pure_extent_expr(program, {"sourceWidth": 400, "sourceHeight": 1000,
                                          "requestedWidth": width, "requestedHeight": height})

    preferred = reconstruct()
    assert (preferred["width"], preferred["height"]) == (819, 2048)
    width = reconstruct(width=1000)
    assert (width["width"], width["height"]) == (1000, 2500)
    height = reconstruct(height=1201)
    assert (height["width"], height["height"]) == (480, 1201)
    actual = reconstruct(width=1000, height=500)
    assert (actual["width"], actual["height"], actual["policy"]) == (1000, 500, "explicit-two-axes")


def test_native_reconstruction_uses_bounded_aspect_fit_without_stretching():
    program = _reconstruction_canvas((2048, 1024), lambda w, h: Q("le", h, C(1500)))
    result = _pure_extent_expr(program, {"sourceWidth": 800, "sourceHeight": 1600,
                                         "requestedWidth": None, "requestedHeight": None})
    assert (result["width"], result["height"], result["policy"]) == (512, 1024, "oriented-source-aspect-bounded-fit")


def test_large_admitted_native_default_is_not_reduced_to_2048():
    assert preferred_canvas_extent(limits(4096**2, 128), (3072, 3072), 8) == (3072, 3072)
