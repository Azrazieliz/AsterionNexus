"""Direct native construction conditioning with exact retained source values.

This is a numerical view of selected native fields and structural/reference
edges. It neither rewrites their authority nor replaces their representations.
The field encoder is acquired independently inside each receiving executable.
No receiving model is trained or adapted during consumption.
"""
from __future__ import annotations

import math
from .contracts import OwnedFault, canonical


KINDS = ("object", "array", "null", "boolean", "integer", "number", "string")


def native_fields(value, *, maximum_nodes, maximum_depth, budget=None):
    rows = []

    def visit(value, parent, path, ordinal, unit, frame, depth):
        if depth > maximum_depth or len(rows) >= maximum_nodes:
            raise OwnedFault("resource_exhausted", "Complete native construction requires a larger admitted field profile",
                             nodes=len(rows), depth=depth, retained_source=True)
        if budget is not None:
            budget.charge(work=1, reserve=256 + len(canonical(path)))
        if isinstance(value, dict):
            if any(not isinstance(key, str) for key in value):
                raise OwnedFault("semantic_incompatibility", "Native object keys must retain string identities")
            kind = "object"
            unit, frame = value.get("units", value.get("unit", unit)), value.get("frame", frame)
        elif isinstance(value, (list, tuple)):
            kind = "array"
        elif value is None:
            kind = "null"
        elif type(value) is bool:
            kind = "boolean"
        elif type(value) is int:
            if not -(1 << 63) <= value < 1 << 64:
                raise OwnedFault("semantic_incompatibility", "Native integer exceeds the declared signed/unsigned 64-bit numerical profile")
            kind = "integer"
        elif type(value) is float and math.isfinite(value):
            kind = "number"
        elif isinstance(value, str):
            kind = "string"
        else:
            raise OwnedFault("semantic_incompatibility", "Unsupported or nonfinite native field")
        identity = value.get("id") if kind == "object" else None
        if not isinstance(identity, str):
            identity = None
        index = len(rows)
        rows.append({"index": index, "parent": parent, "path": list(path), "ordinal": ordinal,
                     "kind": kind, "value": None if kind in ("object", "array") else value,
                     "identity": identity, "unit": unit, "frame": frame})
        if kind == "object":
            for ordinal, key in enumerate(sorted(value)):
                visit(value[key], index, (*path, key), ordinal, unit, frame, depth + 1)
        elif kind == "array":
            for ordinal, child in enumerate(value):
                visit(child, index, (*path, ordinal), ordinal, unit, frame, depth + 1)
    visit(value, None, (), 0, None, None, 0)
    return rows


def numeric_fields(row):
    kind, value = row["kind"], row["value"]
    sign, logarithm, limbs = 0.0, 0.0, [0.0] * 4
    if kind in ("integer", "number"):
        sign = float((value > 0) - (value < 0))
        magnitude = abs(value)
        if magnitude:
            logarithm = math.log(float(magnitude)) / 745.0
        if kind == "integer":
            limbs = [float((magnitude >> (16 * i)) & 65535) / 65535.0 for i in range(4)]
    return [float(kind == other) for other in KINDS] + [float(kind == "boolean" and value), sign, logarithm, *limbs,
        math.log1p(row["ordinal"]) / 64.0, math.log1p(len(row["path"])) / 64.0]


def conditioning_tensors(construction, tokenizer, *, node_capacity, label_capacity, maximum_depth, budget=None):
    """Produce training/inference inputs and an exact original-source witness."""
    import numpy as np
    if min(node_capacity, label_capacity, maximum_depth) <= 0:
        raise OwnedFault("invalid_resource_profile", "Native construction profile bounds")
    rows = native_fields(construction, maximum_nodes=node_capacity, maximum_depth=maximum_depth, budget=budget)
    if budget is not None:
        budget.charge(reserve=(node_capacity * (label_capacity + 17) + node_capacity ** 2) * 8)
    # Padding has real BOS/EOS token delimiters, and its node mask is zero.
    # No all-masked lexical attention row is sent to a numerical backend.
    labels = np.zeros((1, node_capacity, label_capacity), dtype=np.int64)
    fields = np.zeros((1, node_capacity, 16), dtype=np.float32)
    adjacency = np.zeros((1, node_capacity, node_capacity), dtype=np.float32)
    valid = np.zeros((1, node_capacity), dtype=np.float32)
    for index in range(node_capacity):
        label = {"path": [], "kind": "null", "text": None, "unit": None, "frame": None}
        if index < len(rows):
            row = rows[index]
            label = {"path": row["path"], "kind": row["kind"], "text": row["value"] if row["kind"] == "string" else None,
                     "unit": row["unit"], "frame": row["frame"]}
            fields[0, index] = numeric_fields(row)
            valid[0, index] = 1.0
        tokens = tokenizer.encode(canonical(label).decode("utf-8"), bos=True, eos=True)
        if len(tokens) > label_capacity:
            raise OwnedFault("resource_exhausted", "An exact native field label exceeds the admitted lexical profile", field=index)
        labels[0, index, :len(tokens)] = tokens
        for other in range(node_capacity):
            edge = index == other
            if index < len(rows) and other < len(rows):
                left, right = rows[index], rows[other]
                edge |= left["parent"] == other or right["parent"] == index
                edge |= left["kind"] == "string" and right["identity"] is not None and left["value"] == right["identity"]
                edge |= right["kind"] == "string" and left["identity"] is not None and right["value"] == left["identity"]
            adjacency[0, index, other] = float(edge)
        adjacency[0, index] /= adjacency[0, index].sum()
    return {"labels": labels, "fields": fields, "adjacency": adjacency, "valid": valid,
            "retained": {"nativeConstruction": construction, "rows": rows, "projection": "owned-typed-fields/1",
                         "canonicalAuthorityChanged": False, "receiverAdaptation": False}}


def direct_context(model, tokenizer, construction, profile, *, device, budget):
    import torch
    views = conditioning_tensors(construction, tokenizer, node_capacity=profile["nodes"], label_capacity=profile["label_tokens"],
                                 maximum_depth=profile["maximum_depth"], budget=budget)
    tensors = {name: torch.as_tensor(views[name], device=device) for name in ("labels", "fields", "adjacency", "valid")}
    context = model.construction(**tensors)
    mask = tensors["valid"][:, None, None, :].bool()
    if construction is None:
        context = torch.zeros_like(context)
        mask = torch.zeros_like(mask)
    return context, mask, views["retained"]
