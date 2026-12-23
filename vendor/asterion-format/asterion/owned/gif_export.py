"""Conventional GIF reference path with the same explicit native policy.

No image is created at import time. Production supplies actual frames and its
invocation budget. The native/Android/portable path uses owned_gif.rs; this
reference keeps the development host's conventional exporter functional.
"""
from __future__ import annotations

from fractions import Fraction
from contextlib import contextmanager
from .contracts import OwnedFault
from .animation_exports import gif_policy


def _alpha(pixel, policy):
    value = pixel[3]
    mode = policy["mode"]
    if mode == "binary":
        if value not in (0, 255):
            raise OwnedFault("unsupported_alpha", "GIF cannot exactly preserve a partial-alpha pixel")
        return tuple(pixel[:3]) if value else None
    if mode == "threshold":
        return tuple(pixel[:3]) if value >= policy["threshold"] else None
    return tuple(round(Fraction(pixel[axis] * value + policy["color"][axis] * (255 - value), 255)) for axis in range(3))


def _schedule(durations, policy):
    clock = Fraction(0)
    previous = 0
    ticks, boundaries = [], []
    error = Fraction(0) if policy["mode"] == "exact" else Fraction(policy["maximumBoundaryError"]["numerator"], policy["maximumBoundaryError"]["denominator"])
    original = []
    for raw in durations:
        duration = Fraction(raw)
        if duration <= 0:
            raise OwnedFault("unsupported_timing", "Every actual GIF frame needs a positive duration")
        original.append({"numerator": duration.numerator, "denominator": duration.denominator})
        clock += duration
        encoded = round(clock * 100)
        difference = abs(Fraction(encoded, 100) - clock)
        if difference > error or not 1 <= encoded - previous <= 65535:
            raise OwnedFault("unsupported_timing", "GIF cannot encode the supplied clock within the declared boundary error")
        ticks.append(encoded - previous)
        previous = encoded
        boundaries.append({"encodedCentiseconds": encoded, "exact": difference == 0, "absoluteErrorSeconds": float(difference)})
    return ticks, {"inputDurations": original, "encodedBoundaries": boundaries, "units": "centiseconds", "policy": policy,
        "changed": any(not value["exact"] for value in boundaries), "frameCountPreserved": True, "endpointDuplicated": False}


def _palette(frames, policy, budget):
    histogram = {}
    exact = {}
    overflow, transparent = False, False
    maximum = policy["maximumColors"]
    for frame in frames:
        for offset in range(0, len(frame), 4 * 4096):
            chunk = frame[offset:offset + 4 * 4096]
            budget.charge(work=len(chunk) // 4 * 16)
            for start in range(0, len(chunk), 4):
                color = _alpha(chunk[start:start + 4], policy["alpha"])
                if color is None:
                    transparent = True
                    continue
                index = ((color[0] >> 3) << 10) | ((color[1] >> 3) << 5) | (color[2] >> 3)
                value = histogram.setdefault(index, [0, 0, 0, 0])
                value[0] += 1
                for axis in range(3):
                    value[axis + 1] += color[axis]
                if not overflow:
                    exact[color] = exact.get(color, 0) + 1
                    if len(exact) > maximum:
                        exact.clear()
                        overflow = True
    capacity = maximum - int(transparent)
    result = [(0, 0, 0)] if transparent else []
    approximate = overflow or len(exact) > capacity
    if not approximate:
        return result + sorted(exact), transparent, False
    if policy["palette"] == "exact":
        raise OwnedFault("unsupported_palette", "GIF cannot exactly represent the actual source colors")
    means = {index: tuple((value[axis + 1] + value[0] // 2) // value[0] for axis in range(3)) for index, value in histogram.items()}
    groups = [sorted(histogram)]
    while len(groups) < capacity:
        budget.charge(work=32768 + len(groups) * 3)
        candidates = []
        for index, group in enumerate(groups):
            if len(group) < 2:
                continue
            spreads = [(max(means[i][axis] for i in group) - min(means[i][axis] for i in group), -axis) for axis in range(3)]
            spread, inverse_axis = max(spreads)
            population = sum(histogram[i][0] for i in group)
            candidates.append((population * spread, -index, -inverse_axis, population))
        if not candidates:
            break
        _, inverse_index, axis, population = max(candidates, key=lambda value: value[:2])
        index = -inverse_index
        group = groups.pop(index)
        budget.charge(work=len(group) * (len(group).bit_length() + 1))
        group.sort(key=lambda i: (means[i][axis], i))
        accumulated, cut = 0, 1
        for position, i in enumerate(group[:-1]):
            accumulated += histogram[i][0]
            cut = position + 1
            if accumulated * 2 >= population:
                break
        groups[index:index] = [group[:cut], group[cut:]]
    for group in groups:
        count = sum(histogram[i][0] for i in group)
        result.append(tuple((sum(histogram[i][axis + 1] for i in group) + count // 2) // count for axis in range(3)))
    return result, transparent, True


def _lzw(indices, minimum, budget):
    clear = 1 << minimum
    stop = clear + 1
    width, next_code = minimum + 1, stop + 1
    table, output = {}, bytearray()
    pending = bits = 0

    def emit(code, size):
        nonlocal pending, bits
        pending |= code << bits
        bits += size
        while bits >= 8:
            output.append(pending & 255)
            pending >>= 8
            bits -= 8

    emit(clear, width)
    prefix = indices[0]
    for position, value in enumerate(indices[1:]):
        if position % 4096 == 0:
            budget.charge(work=min(4096, len(indices) - position - 1) * 16)
        key = (prefix, value)
        if key in table:
            prefix = table[key]
            continue
        emit(prefix, width)
        if next_code < 4096:
            table[key] = next_code
            next_code += 1
            if next_code > 1 << width and width < 12:
                width += 1
        else:
            emit(clear, width)
            table.clear()
            width, next_code = minimum + 1, stop + 1
        prefix = value
    emit(prefix, width)
    if next_code == 1 << width and width < 12:
        width += 1
    emit(stop, width)
    if bits:
        output.append(pending & 255)
    return output


@contextmanager
def encode(frames, durations, *, policy, budget, plays=0):
    """Keep actual bytes and measured conversion facts charged through use."""
    import numpy as np
    policy = gif_policy(policy)
    if len(frames) == 0 or len(frames) != len(durations):
        raise OwnedFault("invalid_animation", "Every GIF frame needs its actual duration")
    shape = frames[0].shape
    if len(shape) != 3 or shape[2] not in (3, 4) or not 1 <= shape[0] <= 65535 or not 1 <= shape[1] <= 65535:
        raise OwnedFault("invalid_animation", "Actual GIF RGB/RGBA canvas is not representable")
    height, width, channels = shape
    pixels = height * width
    # Python histogram/dictionary objects are charged at their retained host
    # representation size, independently of the smaller native allocations.
    reserve = 32768 * 640 + 4096 * 256 + len(frames) * (pixels * 12 + 4096) + pixels * 8 + 8192
    budget.charge(reserve=reserve)
    try:
        native = []
        for frame in frames:
            if frame.shape != shape or frame.dtype != np.uint8:
                raise OwnedFault("invalid_animation", "GIF source frames must be actual equal-sized uint8 pixels")
            budget.charge(work=pixels * 4)
            rgba = frame if channels == 4 else np.concatenate((frame, np.full((height, width, 1), 255, dtype=np.uint8)), axis=2)
            native.append(rgba.tobytes())
        ticks, timing = _schedule(durations, policy["timing"])
        colors, transparent, approximate = _palette(native, policy, budget)
        if not colors:
            colors = [(0, 0, 0)]
        color_bits = (max(2, len(colors)) - 1).bit_length()
        minimum = max(2, color_bits)
        out = bytearray(b"GIF89a")
        out.extend(width.to_bytes(2, "little") + height.to_bytes(2, "little") + bytes((0x80 | 0x70 | (color_bits - 1), 0, 0)))
        for index in range(1 << color_bits):
            out.extend(colors[index] if index < len(colors) else (0, 0, 0))
        if type(plays) is not int or not 0 <= plays <= 65536:
            raise OwnedFault("unsupported_playback", "GIF playback count is outside its actual extension field")
        repeats = 0 if plays == 0 else None if plays == 1 else plays - 1
        if repeats is not None:
            out.extend(b"\x21\xff\x0bNETSCAPE2.0\x03\x01" + repeats.to_bytes(2, "little") + b"\x00")
        first = int(transparent)
        lookup = {color: index for index, color in enumerate(colors) if index >= first}
        changes = []
        for index, frame in enumerate(native):
            indices = bytearray()
            maximum_error = total_error = changed = alpha_changed = opaque = 0
            for offset in range(0, len(frame), 4 * 1024):
                chunk = frame[offset:offset + 4 * 1024]
                budget.charge(work=len(chunk) // 4 * (len(colors) + 8))
                for start in range(0, len(chunk), 4):
                    pixel = chunk[start:start + 4]
                    color = _alpha(pixel, policy["alpha"])
                    alpha_changed += pixel[3] != (255 if color is not None else 0)
                    if color is None:
                        indices.append(0)
                        continue
                    opaque += 1
                    if color in lookup:
                        selected, error = lookup[color], 0
                    else:
                        error, selected = min((sum((color[axis] - colors[i][axis]) ** 2 for axis in range(3)), i) for i in range(first, len(colors)))
                    if error > policy["maximumSquaredColorError"]:
                        raise OwnedFault("color_error", "GIF palette exceeds the declared actual color-error bound")
                    indices.append(selected)
                    maximum_error = max(maximum_error, error)
                    total_error += error
                    changed += error != 0
            compressed = _lzw(indices, minimum, budget)
            out.extend(bytes((0x21, 0xf9, 4, 9 if transparent else 4)) + ticks[index].to_bytes(2, "little") + b"\x00\x00")
            out.extend(b"\x2c\x00\x00\x00\x00" + width.to_bytes(2, "little") + height.to_bytes(2, "little") + bytes((0, minimum)))
            for offset in range(0, len(compressed), 255):
                block = compressed[offset:offset + 255]
                out.append(len(block))
                out.extend(block)
            out.append(0)
            changes.append({"frame": index, "colorChangedPixels": changed, "alphaChangedPixels": alpha_changed,
                "maximumSquaredColorError": maximum_error, "meanSquaredColorError": total_error / opaque if opaque else 0.0,
                "colorErrorScope": "after-the-explicit-alpha-policy; encoded-RGB-code-values"})
        out.append(0x3b)
        budget.charge(work=len(out), output=len(out))
        metadata = {"schema": "asterion.gif-encoding/1", "width": width, "height": height, "frameCount": len(frames),
            "palette": colors, "globalPalette": True, "paletteApproximation": approximate, "alphaPolicy": policy["alpha"],
            "frameChanges": changes, "timing": timing, "encodedDurations": [{"numerator": tick, "denominator": 100} for tick in ticks],
            "plays": plays, "extensionRepeatCount": repeats, "disposal": "restore-transparent-background" if transparent else "full-frame-replacement",
            "originalNativeStateUnchanged": True, "independentAppearanceAndClockAcceptance": "required"}
        yield bytes(out), metadata
    finally:
        budget.release(reserve)
