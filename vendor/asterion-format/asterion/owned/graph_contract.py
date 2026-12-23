"""Static typing for file-owned, newly synthesized tensor architectures.

This is the actual type algebra of ``owned_inference.rs``. It contains no
domain topology, pretrained parameter or intelligence. An E09 proposal owns
its graph, parameter declarations, semantic boundaries and acquisition plan.
Initialized storage is never admitted as acquired inference state.
"""
from __future__ import annotations

from copy import deepcopy
from dataclasses import dataclass
import math

from .contracts import OwnedFault, digest


ELEMENTWISE = frozenset(("add", "sub", "mul", "div", "not_equal", "silu", "sigmoid", "tanh",
    "sin", "cos", "exp", "log", "sqrt", "relu", "softplus", "clamp"))
OPERATORS = ELEMENTWISE | frozenset(("constant", "position_grid", "linear", "rms_norm", "group_norm",
    "attention", "conv", "conv_transpose", "batch_matmul", "reshape", "transpose", "concat", "slice",
    "pad", "embedding", "adaptive_avg_pool", "softmax", "time_embedding", "expand", "unit_norm", "bilinear",
    "threshold_mask"))


def fail(message, **details):
    raise OwnedFault("invalid_owned_graph", message, **details)


def integer(value, *, minimum=0):
    if type(value) is not int or value < minimum:
        fail("A graph integer is outside its exact native domain", value=value)
    return value


def shape(value, *, maximum_rank=16):
    if not isinstance(value, (list, tuple)) or len(value) > maximum_rank:
        fail("A graph shape is not a bounded native rank")
    return tuple(integer(part, minimum=1) for part in value)


def finite(value, *, positive=False):
    if type(value) not in (int, float) or not math.isfinite(value) or positive and value <= 0:
        fail("A graph scalar is not finite in its declared domain")
    return value


def broadcast(first, second):
    rank = max(len(first), len(second))
    first, second = (1,) * (rank-len(first)) + first, (1,) * (rank-len(second)) + second
    if any(a != b and a != 1 and b != 1 for a, b in zip(first, second)):
        fail("Native tensor edges do not broadcast")
    return tuple(max(a, b) for a, b in zip(first, second))


def infer_node(operation, arguments, attributes):
    """Return the exact output extent; reject unimplemented native operators."""
    if operation not in OPERATORS or not isinstance(attributes, dict):
        fail("Operator/attributes have no actual native implementation", operation=operation)
    admitted = {
        "constant":{"shape","values"}, "position_grid":{"shape","spatial"}, "linear":set(),
        "rms_norm":{"epsilon"}, "group_norm":{"epsilon","groups"}, "attention":{"heads","causal"},
        "conv":{"stride","padding"}, "conv_transpose":{"stride","padding"}, "batch_matmul":set(),
        "reshape":{"shape"}, "transpose":{"permutation"}, "concat":{"axis"}, "slice":{"shape","start"},
        "pad":{"shape","start"}, "embedding":set(), "adaptive_avg_pool":{"length"}, "softmax":{"axis"},
        "time_embedding":{"width","scale"}, "expand":{"shape"}, "unit_norm":{"epsilon"},
        "bilinear":{"height","width"}, "threshold_mask":{"prefix"},
        **{name:{"scalar"} for name in ("add","sub","mul","div","not_equal")},
        **{name:set() for name in ("silu","sigmoid","tanh","sin","cos","exp","log","sqrt","relu","softplus")},
        "clamp":{"min","max"},
    }
    if set(attributes)-admitted[operation]:
        fail("A proposed operator requests attributes with no implemented native semantics", operation=operation, attributes=sorted(set(attributes)-admitted[operation]))
    count = len(arguments)
    if operation in ("constant", "position_grid"):
        if count:
            fail("Generated tensor operators cannot hide input edges")
        out = shape(attributes["shape"])
        if operation == "constant":
            values = attributes.get("values")
            if not isinstance(values, list) or len(values) != math.prod(out):
                fail("Constant contains no complete actual numeric tensor")
            for value in values:
                if abs(finite(value)) > 3.4028234663852886e38:
                    fail("Constant cannot be represented in native f32 storage")
        else:
            spatial = shape(attributes["spatial"])
            if len(out) != 3 or out[0] != 1 or out[2] % 2 or not spatial or math.prod(spatial) != out[1]:
                fail("Native positional construction extent differs from its topology")
        return out
    if not count:
        fail("Tensor operation has no actual input edge")
    x = arguments[0]
    if operation in ELEMENTWISE:
        if operation in ("add", "sub", "mul", "div", "not_equal"):
            if count not in (1, 2):
                fail("Binary operator arity")
            if count == 1:
                finite(attributes["scalar"])
            return x if count == 1 else broadcast(x, arguments[1])
        if count != 1:
            fail("Unary operator arity")
        if operation == "clamp" and finite(attributes.get("min", -3.4028234663852886e38)) > finite(attributes.get("max", 3.4028234663852886e38)):
            fail("Clamp domain is inverted")
        return x
    if operation == "linear":
        if count not in (2, 3) or not x or len(arguments[1]) != 2 or x[-1] != arguments[1][1]:
            fail("Native linear input/parameter dimensions")
        out = (*x[:-1], arguments[1][0])
        if count == 3 and arguments[2] != (out[-1],):
            fail("Native linear bias dimensions")
        return out
    if operation in ("rms_norm", "group_norm"):
        finite(attributes.get("epsilon", 1e-5 if operation == "group_norm" else 1e-6), positive=True)
        if operation == "rms_norm":
            if count != 2 or not x or arguments[1] != (x[-1],):
                fail("RMS normalization dimensions")
        else:
            groups = integer(attributes["groups"], minimum=1)
            if count != 3 or len(x) < 3 or x[1] % groups or arguments[1] != (x[1],) or arguments[2] != (x[1],):
                fail("Grouped normalization dimensions")
        return x
    if operation == "attention":
        heads = integer(attributes["heads"], minimum=1)
        if count not in (3, 4) or len(x) != 3 or len(arguments[1]) != 3 or arguments[1] != arguments[2] or x[0] != arguments[1][0] or x[2] != arguments[1][2] or x[2] % heads:
            fail("Native attention dimensions")
        if type(attributes.get("causal", False)) is not bool:
            fail("Attention causal policy is not boolean")
        extent = (x[0], heads, x[1], arguments[1][1])
        if count == 4 and broadcast(arguments[3], extent) != extent:
            fail("Attention mask does not describe the actual query/key pairs")
        return x
    if operation in ("conv", "conv_transpose"):
        if count not in (2, 3) or len(x) not in (3, 4, 5) or len(arguments[1]) != len(x):
            fail("Native convolution rank/arity")
        dimensions, weight = len(x)-2, arguments[1]
        stride = tuple(integer(value, minimum=1) for value in attributes["stride"])
        padding = tuple(integer(value) for value in attributes["padding"])
        if len(stride) != dimensions or len(padding) != dimensions:
            fail("Native convolution stride/padding rank")
        transpose = operation == "conv_transpose"
        inputs, outputs = (weight[0], weight[1]) if transpose else (weight[1], weight[0])
        if x[1] != inputs or count == 3 and arguments[2] != (outputs,):
            fail("Native convolution channel/bias extent")
        spatial = tuple((n-1)*s+k-2*p if transpose else (n+2*p-k)//s+1
                        for n, s, p, k in zip(x[2:], stride, padding, weight[2:]))
        if any(value <= 0 for value in spatial):
            fail("Native convolution has an empty output")
        return (x[0], outputs, *spatial)
    if operation == "batch_matmul":
        if count != 2 or len(x) != 3 or len(arguments[1]) != 3 or x[0] != arguments[1][0] or x[2] != arguments[1][1]:
            fail("Native matrix product dimensions")
        return (x[0], x[1], arguments[1][2])
    if operation == "concat":
        axis = integer(attributes["axis"])
        if axis >= len(x) or any(len(value) != len(x) or any(a != b for index, (a, b) in enumerate(zip(x, value)) if index != axis) for value in arguments):
            fail("Native concatenation dimensions")
        return (*x[:axis], sum(value[axis] for value in arguments), *x[axis+1:])
    if operation == "embedding":
        if count != 2 or len(arguments[1]) != 2:
            fail("Native embedding table rank")
        return (*x, arguments[1][1])
    if count != 1:
        fail("Structural operator arity")
    if operation in ("reshape", "expand", "slice", "pad"):
        out = shape(attributes["shape"])
        if operation == "reshape" and math.prod(out) != math.prod(x):
            fail("Native reshape changes the actual element count")
        if operation == "expand" and broadcast(x, out) != out:
            fail("Native expansion cannot preserve input values")
        if operation in ("slice", "pad"):
            start = tuple(integer(value) for value in attributes["start"])
            if len(x) != len(out) or len(start) != len(x):
                fail("Native slice/pad rank")
            if operation == "slice" and any(begin+size > original for begin, size, original in zip(start, out, x)):
                fail("Native slice exceeds actual input storage")
        return out
    if operation == "transpose":
        permutation = attributes["permutation"]
        if not isinstance(permutation, list) or any(type(value) is not int for value in permutation) or sorted(permutation) != list(range(len(x))):
            fail("Native transpose is not a permutation")
        return tuple(x[index] for index in permutation)
    if operation == "adaptive_avg_pool":
        if len(x) != 3:
            fail("Native pool rank")
        return (x[0], integer(attributes["length"], minimum=1), x[2])
    if operation == "softmax":
        if integer(attributes["axis"]) >= len(x):
            fail("Native softmax axis")
        return x
    if operation == "time_embedding":
        width = integer(attributes["width"], minimum=1)
        if len(x) != 1 or width % 2:
            fail("Native time feature dimensions")
        finite(attributes.get("scale", 1000.0))
        return (x[0], width)
    if operation == "unit_norm":
        if not x:
            fail("Native unit normalization rank")
        finite(attributes.get("epsilon", 1e-12), positive=True)
        return x
    if operation == "bilinear":
        if len(x) != 4:
            fail("Native image interpolation rank")
        return (*x[:2], integer(attributes["height"], minimum=1), integer(attributes["width"], minimum=1))
    if operation == "threshold_mask":
        if len(x) != 4:
            fail("Native threshold mask rank")
        return (x[0], 1, x[1], integer(attributes["prefix"])+x[2]*x[3])
    fail("A native operator has no matching static type algebra", operation=operation)


def validate_graph(program, *, maximum_nodes, maximum_parameters, maximum_tensor_elements, maximum_total_elements):
    """Check every edge, parameter and computed shape before tensor allocation."""
    if program.get("version") != 1 or program.get("origin") != "asterion-developed":
        fail("An architecture must own its actual native graph")
    nodes, parameters, inputs, outputs = (program.get(key) for key in ("nodes", "parameters", "inputs", "outputs"))
    if not isinstance(nodes, list) or not isinstance(parameters, dict) or not isinstance(inputs, dict) or not isinstance(outputs, dict) or not outputs:
        fail("Native graph records are incomplete")
    if len(nodes) > maximum_nodes or len(parameters) > maximum_parameters:
        fail("Proposed graph exceeds the explicitly granted structural extent")
    if set(parameters) & set(inputs):
        fail("Parameter/input identities collide")
    shapes, total, used, dependencies = {}, 0, set(), {}
    for name, descriptor in (*inputs.items(), *parameters.items()):
        if not isinstance(name, str) or not name or not isinstance(descriptor, dict):
            fail("Graph edge identity/descriptor")
        extent = shape(descriptor.get("shape"))
        count = math.prod(extent)
        if count > maximum_tensor_elements:
            fail("A tensor exceeds its acquired resource grant", edge=name)
        total += count
        if total > maximum_total_elements:
            fail("Complete native input/parameter storage exceeds the admitted graph extent")
        shapes[name] = extent
        dependencies[name] = {name} if name in parameters else set()
    for node in nodes:
        if not isinstance(node, dict) or not isinstance(node.get("id"), str) or not node["id"] or node["id"] in shapes:
            fail("Duplicate or absent native node identity")
        edges = node.get("inputs")
        if not isinstance(edges, list) or any(not isinstance(edge, str) or edge not in shapes for edge in edges):
            fail("Node refers to an unavailable/forward tensor")
        calculated = infer_node(node.get("op"), [shapes[edge] for edge in edges], node.get("attrs"))
        if calculated != shape(node.get("shape")):
            fail("Node claims an output shape different from its actual operation", node=node["id"])
        count = math.prod(calculated)
        if count > maximum_tensor_elements:
            fail("An intermediate tensor exceeds the granted extent", node=node["id"])
        total += count
        if total > maximum_total_elements:
            fail("The complete owned graph exceeds its admitted allocation extent")
        shapes[node["id"]] = calculated
        dependencies[node["id"]] = set().union(*(dependencies[edge] for edge in edges))
        used.update(edges)
    for name, edge in outputs.items():
        if not isinstance(name, str) or not name or not isinstance(edge, str) or edge not in shapes or edge in parameters:
            fail("Native graph output is not an implemented computed/input edge")
        used.add(edge)
    reachable = set().union(*(dependencies[edge] for edge in outputs.values()))
    if reachable != set(parameters):
        fail("Unreachable declared parameters cannot count as owned intelligence", parameters=sorted(set(parameters)-reachable))
    if any(node["id"] not in used for node in nodes):
        fail("Dead graph nodes must be removed explicitly, not counted as implementation")
    return {"shapes": shapes, "total_elements": total, "parameter_elements": sum(math.prod(shapes[key]) for key in parameters),
            "output_dependencies": {name: sorted(dependencies[edge]) for name, edge in outputs.items()}, "revision": digest(program)}


@dataclass(frozen=True)
class GraphArchitecture:
    """Actual proposed graphs and parameter construction, independently owned."""
    profile: str
    programs: dict
    parameters: dict
    boundaries: dict
    source: dict
    limits: dict
    version: int = 1
    kind: str = "native-graph"

    def __post_init__(self):
        if self.version != 1 or self.kind != "native-graph" or self.profile not in {f"K{i:02}" for i in range(1, 8)} | {f"E{i:02}" for i in range(1, 10)}:
            fail("Unknown owned synthesized architecture identity")
        required = {"maximum_nodes", "maximum_parameters", "maximum_tensor_elements", "maximum_total_elements"}
        if set(self.limits) != required or any(type(value) is not int or value <= 0 for value in self.limits.values()):
            fail("Synthesized topology needs exact explicit resource grants")
        if not self.programs or not self.parameters or not self.boundaries or not self.source:
            fail("Owned architecture lacks topology, actual semantic boundaries or proposal lineage")
        used = set()
        if set(self.boundaries) != set(self.programs):
            fail("Each actual graph must retain its own complete operative contract")
        for name, program in self.programs.items():
            if not isinstance(name, str) or not name:
                fail("Native program identity")
            validate_graph(program, **self.limits)
            contract = self.boundaries[name]
            if not isinstance(contract, dict) or set(contract.get("inputs", {})) != set(program["inputs"]) or set(contract.get("outputs", {})) != set(program["outputs"]):
                fail("Synthesized graph ports differ from its actual native contract", entry=name)
            if contract.get("owner_revision") != "self" or contract.get("numeric_policy") != "strict-reference-v1" or contract.get("effects") != []:
                fail("Pure acquired tensor graphs cannot introduce hidden owner/effect authority", entry=name)
            for role in (*contract["inputs"].values(), *contract["outputs"].values()):
                if not isinstance(role, dict) or not all(isinstance(role.get(key), str) and role[key] for key in ("semantic_id", "native_type", "schema_revision")):
                    fail("An acquired graph edge needs a real native semantic/type boundary", entry=name)
            for key, declaration in program["parameters"].items():
                if key not in self.parameters or declaration["shape"] != self.parameters[key]["shape"]:
                    fail("Shared owned parameter declarations disagree between programs", parameter=key)
            used.update(program["parameters"])
        if used != set(self.parameters):
            fail("Owned architecture contains unreferenced parameters")
        for key, declaration in self.parameters.items():
            shape(declaration["shape"])
            if declaration.get("dtype") != "f32le" or type(declaration.get("trainable")) is not bool:
                fail("Native training storage/ownership must be explicit", parameter=key)
            initializer = declaration.get("initializer", {})
            if initializer.get("kind") not in ("constant", "normal", "uniform", "owned-parent"):
                fail("Parameter initializer has no implemented native acquisition route", parameter=key)
            if initializer["kind"] == "constant":
                finite(initializer["value"])
            elif initializer["kind"] == "normal":
                finite(initializer["mean"]); finite(initializer["standard_deviation"], positive=True)
            elif initializer["kind"] == "uniform":
                if finite(initializer["low"]) >= finite(initializer["high"]):
                    fail("Uniform initializer interval is empty")
            elif not all(isinstance(initializer.get(field), str) and initializer[field] for field in ("model", "parameter", "sha256")):
                fail("Inherited parameters need exact acquired owner lineage and bytes")
            if not declaration["trainable"] and initializer["kind"] != "owned-parent":
                fail("Unacquired constants/random weights cannot be marked frozen intelligence")

    def record(self):
        return deepcopy({"version": self.version, "kind": self.kind, "profile": self.profile, "programs": self.programs,
            "parameters": self.parameters, "boundaries": self.boundaries, "source": self.source, "limits": self.limits})

    @classmethod
    def from_record(cls, value):
        return cls(**deepcopy(value))

    def lower(self, entry, parameters):
        if entry not in self.programs:
            fail("Owned architecture has no selected actual native entry", entry=entry)
        result = deepcopy(self.programs[entry])
        for name in result["parameters"]:
            if name not in parameters or parameters[name]["shape"] != self.parameters[name]["shape"]:
                fail("Acquired parameter does not match the synthesized native topology", parameter=name)
            result["parameters"][name] = {**parameters[name], "owned_name": name}
        result["owned_architecture"] = digest(self.record())
        result["entry"] = entry
        return result
