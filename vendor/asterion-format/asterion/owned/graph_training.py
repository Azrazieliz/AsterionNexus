"""Acquisition of actual file-owned tensor graphs with generic autograd.

No topology or weight is obtained from a third-party AI checkpoint. This module
implements the same primitive algebra as the portable CPU interpreter. E09
owns the proposed topology, initializers, objectives and evidence bindings;
the host only provides separately authorized optimization and immutable I/O.
Importing the module never constructs, trains or evaluates a model.
"""
from __future__ import annotations

from copy import deepcopy
from hashlib import sha256
from pathlib import Path
import math

import torch
from torch import nn
from torch.nn import functional as F

from .bundle import read_record, save_candidate, tensor_blocks
from .contracts import OwnedFault, canonical, digest
from .graph_contract import GraphArchitecture, ELEMENTWISE, finite, integer, validate_graph
from .ownership import MemoryOwner


def _generator(seed, name, device):
    raw = sha256(canonical({"seed": seed, "parameter": name, "stream": "owned-architecture-initialization/1"})).digest()
    return torch.Generator(device=device).manual_seed(int.from_bytes(raw[:8], "little") & ((1 << 63)-1))


def _primitive(operation, arguments, attrs, *, device):
    """All implemented native primitives, with explicit f32 edge storage."""
    if operation == "constant":
        return torch.tensor(attrs["values"], dtype=torch.float32, device=device).reshape(attrs["shape"])
    if operation == "position_grid":
        spatial, shape = attrs["spatial"], attrs["shape"]
        axes = torch.meshgrid(*(torch.arange(size, dtype=torch.float64, device=device) for size in spatial), indexing="ij")
        frequency = torch.exp(-math.log(10000.0)*torch.arange(0, shape[2], 2, dtype=torch.float64, device=device)/shape[2])
        result = torch.zeros(shape, dtype=torch.float32, device=device)
        for axis in axes:
            phase = axis.reshape(-1, 1)*frequency[None]
            part = torch.stack((phase.sin(), phase.cos()), -1).flatten(-2)/math.sqrt(len(spatial))
            result = result + part.float()[None]
        return result
    x = arguments[0]
    if operation in ELEMENTWISE:
        value = x.double()
        other = arguments[1].double() if len(arguments) == 2 else attrs.get("scalar", 0.0)
        if operation == "add": result = value+other
        elif operation == "sub": result = value-other
        elif operation == "mul": result = value*other
        elif operation == "div": result = value/other
        elif operation == "not_equal": result = value != other
        elif operation == "silu": result = value*value.sigmoid()
        elif operation == "sigmoid": result = value.sigmoid()
        elif operation == "tanh": result = value.tanh()
        elif operation == "sin": result = value.sin()
        elif operation == "cos": result = value.cos()
        elif operation == "exp": result = value.exp()
        elif operation == "log": result = value.log()
        elif operation == "sqrt": result = value.sqrt()
        elif operation == "relu": result = value.clamp_min(0)
        elif operation == "softplus": result = F.softplus(value, beta=1.0, threshold=20.0)
        else: result = value.clamp(attrs.get("min", -3.4028234663852886e38), attrs.get("max", 3.4028234663852886e38))
        return result.float()
    if operation == "linear":
        return F.linear(x.double(), arguments[1].double(), None if len(arguments) == 2 else arguments[2].double()).float()
    if operation == "rms_norm":
        value = x.double()
        return (value*torch.rsqrt(value.square().mean(-1, keepdim=True)+attrs.get("epsilon", 1e-6))*arguments[1].double()).float()
    if operation == "group_norm":
        return F.group_norm(x.double(), attrs["groups"], arguments[1].double(), arguments[2].double(), attrs.get("epsilon", 1e-5)).float()
    if operation == "attention":
        batch, queries, width = x.shape
        heads, keys = attrs["heads"], arguments[1].shape[1]
        q, k, v = (value.double().reshape(batch, value.shape[1], heads, width//heads).transpose(1, 2) for value in arguments[:3])
        logits = q @ k.transpose(-2, -1) / math.sqrt(width//heads)
        mask = torch.ones((batch, heads, queries, keys), dtype=torch.bool, device=device)
        if attrs.get("causal", False):
            mask = mask & (torch.arange(keys, device=device)[None, :] <= torch.arange(queries, device=device)[:, None])
        if len(arguments) == 4:
            mask = mask & (arguments[3] != 0)
        available = mask.any(-1, keepdim=True)
        logits = torch.where(available, logits.masked_fill(~mask, -math.inf), torch.zeros_like(logits))
        probability = logits.softmax(-1)*available
        return (probability @ v).transpose(1, 2).reshape(batch, queries, width).float()
    if operation in ("conv", "conv_transpose"):
        dimension = x.ndim-2
        transpose = operation == "conv_transpose"
        function = (F.conv_transpose1d, F.conv_transpose2d, F.conv_transpose3d)[dimension-1] if transpose else (F.conv1d, F.conv2d, F.conv3d)[dimension-1]
        # The portable transpose primitive accumulates f32; ordinary convolution
        # and matrix products explicitly accumulate f64 before edge storage.
        values = arguments if transpose else [value.double() for value in arguments]
        return function(values[0], values[1], None if len(values) == 2 else values[2], stride=attrs["stride"], padding=attrs["padding"]).float()
    if operation == "batch_matmul":
        return torch.bmm(x.double(), arguments[1].double()).float()
    if operation == "reshape": return x.reshape(attrs["shape"])
    if operation == "transpose": return x.permute(attrs["permutation"])
    if operation == "concat": return torch.cat(arguments, attrs["axis"])
    if operation == "expand": return x.expand(attrs["shape"])
    if operation == "slice": return x[tuple(slice(start, start+size) for start, size in zip(attrs["start"], attrs["shape"]))]
    if operation == "pad":
        result = x.new_zeros(attrs["shape"])
        sizes = [max(0, min(original, target-start)) for original, target, start in zip(x.shape, attrs["shape"], attrs["start"])]
        if all(sizes):
            target = tuple(slice(start, start+size) for start, size in zip(attrs["start"], sizes))
            source = tuple(slice(0, size) for size in sizes)
            result[target] = x[source]
        return result
    if operation == "embedding":
        if (x != x.trunc()).any() or (x < 0).any() or (x >= arguments[1].shape[0]).any():
            raise OwnedFault("invalid_training_sample", "Actual native indices are outside their owned table")
        return F.embedding(x.long(), arguments[1])
    if operation == "adaptive_avg_pool":
        return F.adaptive_avg_pool1d(x.double().transpose(1, 2), attrs["length"]).transpose(1, 2).float()
    if operation == "softmax": return x.double().softmax(attrs["axis"]).float()
    if operation == "time_embedding":
        width = attrs["width"]
        frequency = torch.exp(-math.log(10000.0)*torch.arange(0, width, 2, dtype=torch.float64, device=device)/width)
        phase = x.double()[:, None]*frequency[None]*attrs.get("scale", 1000.0)
        return torch.stack((phase.sin(), phase.cos()), -1).flatten(-2).float()
    if operation == "unit_norm":
        value = x.double()
        return (value/value.square().sum(-1, keepdim=True).sqrt().clamp_min(attrs.get("epsilon", 1e-12))).float()
    if operation == "bilinear":
        return F.interpolate(x.double(), (attrs["height"], attrs["width"]), mode="bilinear", align_corners=False).float()
    if operation == "threshold_mask":
        values = x.flatten(2)
        mask = (values >= 0) | ~(values >= 0).any(-1, keepdim=True)
        prefix = torch.ones((*mask.shape[:2], attrs["prefix"]), dtype=torch.bool, device=device)
        return torch.cat((prefix, mask), -1)[:, None].float()
    raise OwnedFault("unsupported_native_operator", "Graph operator has no matching acquired implementation", operation=operation)


def graph_allocation(program):
    """Conservative forward/backward primitive storage and arithmetic admission.

    This covers explicit native tensors and saved autograd activations. Backend
    allocator/workspace behavior remains a separately measured execution gate.
    No claimed allocator measurement is fabricated by this static estimate.
    """
    shapes = {name: tuple(value["shape"]) for name, value in {**program["inputs"], **program["parameters"]}.items()}
    memory, work = sum(math.prod(value)*4 for value in shapes.values()), 0
    for node in program["nodes"]:
        shape = tuple(node["shape"])
        count = math.prod(shape)
        args = [shapes[name] for name in node["inputs"]]
        memory += (count+sum(math.prod(value) for value in args))*48
        cost = count
        if node["op"] == "attention":
            pairs = args[0][0]*node["attrs"]["heads"]*args[0][1]*args[1][1]
            memory += pairs*96
            cost += pairs*args[0][2]//node["attrs"]["heads"]*4
        elif node["op"] == "linear": cost += math.prod(args[0])*args[1][0]*2
        elif node["op"] in ("conv", "conv_transpose"):
            cost += count*math.prod(args[1][2:])*args[0][1]*2
        elif node["op"] == "batch_matmul": cost += count*args[0][2]*2
        work += cost*4
        shapes[node["id"]] = shape
    return memory, work


class GraphModel(nn.Module):
    """Trainable realization of an owned graph, with exact exported names."""
    def __init__(self, architecture, *, seed, device="cpu", inherited=None, initialize=True):
        super().__init__()
        self.architecture = architecture
        self.spec = architecture
        self.names = tuple(sorted(architecture.parameters))
        self.weights = nn.ParameterList()
        self.acquired_parents = {}
        inherited = {} if inherited is None else inherited
        for name in self.names:
            declaration = architecture.parameters[name]
            value = torch.empty(declaration["shape"], dtype=torch.float32, device=device)
            initial = declaration["initializer"]
            if initialize:
                generator = _generator(seed, name, device)
                if initial["kind"] == "constant": value.fill_(initial["value"])
                elif initial["kind"] == "normal": value.normal_(initial["mean"], initial["standard_deviation"], generator=generator)
                elif initial["kind"] == "uniform": value.uniform_(initial["low"], initial["high"], generator=generator)
                else:
                    key = (initial["model"], initial["parameter"], initial["sha256"])
                    if key not in inherited:
                        raise OwnedFault("unacquired_parent", "Actual owned parent parameter/lineage is unavailable", parameter=name)
                    parent, acquisition = inherited[key]
                    if list(parent.shape) != declaration["shape"] or parent.dtype != torch.float32 or not acquisition.get("updates") or not acquisition.get("evidence") or not acquisition.get("objectives"):
                        raise OwnedFault("invalid_parent", "Inherited bytes/actual acquisition do not match the owned graph", parameter=name)
                    actual = sha256()
                    for block in tensor_blocks(parent): actual.update(block)
                    if actual.hexdigest() != initial["sha256"]:
                        raise OwnedFault("corrupt_parent", "Actual inherited parameter differs from its owned source pin")
                    value.copy_(parent.to(device))
                    self.acquired_parents[name] = deepcopy(acquisition)
            self.weights.append(nn.Parameter(value, requires_grad=declaration["trainable"]))

    def native_state(self):
        return dict(zip(self.names, self.weights))

    def state_dict(self, *args, **kwargs):
        if args or kwargs:
            raise OwnedFault("unsupported_state_projection", "Native graph state must keep its exact owned parameter identities")
        return {name: parameter.detach() for name, parameter in self.native_state().items()}

    def load_state_dict(self, state_dict, strict=True, assign=False):
        if not strict or assign or set(state_dict) != set(self.names):
            raise OwnedFault("invalid_state", "Synthesized graph requires its complete exact parameter state")
        with torch.no_grad():
            for name, parameter in self.native_state().items():
                source = state_dict[name]
                if source.shape != parameter.shape or source.dtype != parameter.dtype:
                    raise OwnedFault("invalid_state", "Synthesized graph parameter representation differs", parameter=name)
                parameter.copy_(source)
        return torch.nn.modules.module._IncompatibleKeys([], [])

    def named_parameters(self, prefix="", recurse=True, remove_duplicate=True):
        if prefix:
            raise OwnedFault("unsupported_state_projection", "Owned parameter namespace cannot be silently rewritten")
        yield from self.native_state().items()

    def forward(self, entry, inputs, *, budget=None):
        if entry not in self.architecture.programs:
            raise OwnedFault("unknown_owned_entry", "Selected native graph does not exist")
        program = self.architecture.programs[entry]
        if set(inputs) != set(program["inputs"]):
            raise OwnedFault("invalid_training_sample", "Actual native graph inputs differ from its semantic boundary")
        values = {}
        for name, value in inputs.items():
            if list(value.shape) != program["inputs"][name]["shape"] or value.dtype != torch.float32 or not torch.isfinite(value).all():
                raise OwnedFault("invalid_training_sample", "Actual native tensor representation/extent differs", input=name)
            values[name] = value
        values.update({name: self.native_state()[name] for name in program["parameters"]})
        for node in program["nodes"]:
            if budget is not None: budget.charge(work=1)
            value = _primitive(node["op"], [values[name] for name in node["inputs"]], node["attrs"], device=self.weights[0].device)
            if list(value.shape) != node["shape"] or value.dtype != torch.float32 or not torch.isfinite(value).all():
                raise OwnedFault("invalid_acquisition_state", "A computed owned edge is nonfinite or differs from its declared native shape", node=node["id"])
            values[node["id"]] = value
        return {name: values[edge] for name, edge in program["outputs"].items()}


def _sample_tensor(array, signature, device):
    value = torch.as_tensor(array, device=device)
    if list(value.shape) != signature["shape"] or not torch.isfinite(value).all():
        raise OwnedFault("invalid_training_sample", "Evidence tensor does not match the actual owned input")
    if value.dtype != torch.float32:
        conversion = signature.get("conversion", {})
        actual = str(value.dtype).removeprefix("torch.")
        if actual not in conversion.get("from", ()) or conversion.get("to") != "f32":
            raise OwnedFault("unauthorized_numeric_conversion", "Owned graph did not declare this acquisition conversion", dtype=actual)
        converted = value.float()
        if conversion.get("rounding") == "exact" and conversion.get("purpose") == "lossless-integer-index":
            # Compare actual Python integers, avoiding a wrapping/saturating
            # uint64 round-trip at the top of the original integer domain.
            if value.is_floating_point() or any(int(a) != int(b) for a, b in zip(value.reshape(-1).cpu().tolist(), converted.reshape(-1).cpu().tolist())):
                raise OwnedFault("lossy_native_index", "Acquisition index is not exactly representable by the native kernel")
        elif conversion.get("rounding") != "nearest-even" or conversion.get("purpose") != "derived-conditioning":
            raise OwnedFault("unauthorized_numeric_conversion", "Acquisition conversion has no actual declared semantic purpose")
        value = converted
    return value


def objective_loss(outputs, sample, objective):
    """Generic numerical objectives; all target semantics belong to the file."""
    prediction = outputs[objective["output"]]
    target = torch.as_tensor(sample[objective["target"]], device=prediction.device)
    kind, weight = objective["kind"], finite(objective["weight"], positive=True)
    if not torch.isfinite(target).all():
        raise OwnedFault("invalid_training_sample", "An actual acquired target contains a nonfinite value")
    if kind == "cross_entropy":
        axis = integer(objective["class_axis"])
        if axis >= prediction.ndim or target.is_floating_point() and (target != target.trunc()).any():
            raise OwnedFault("invalid_training_sample", "Exact acquired class labels/axis are required")
        expected = prediction.shape[:axis]+prediction.shape[axis+1:]
        if target.shape != expected:
            raise OwnedFault("invalid_training_sample", "Class target topology differs from actual logits")
        labels = target.long()
        ignore = integer(objective["ignore_index"], minimum=-(1 << 63))
        valid = labels != ignore
        if not valid.any() or ((labels[valid] < 0) | (labels[valid] >= prediction.shape[axis])).any():
            raise OwnedFault("invalid_training_sample", "Class target labels leave the owned vocabulary")
        loss = F.cross_entropy(prediction.movedim(axis, -1).reshape(-1, prediction.shape[axis]), labels.reshape(-1), ignore_index=ignore)
    else:
        if target.shape != prediction.shape:
            raise OwnedFault("invalid_training_sample", "Actual acquired target cannot broadcast over a different native topology")
        target = target.to(prediction.dtype)
        if kind == "spatial_gradient":
            distance = integer(objective["distance"], minimum=1)
            if prediction.ndim != 4 or distance >= max(prediction.shape[-2:]):
                raise OwnedFault("invalid_training_sample", "Spatial gradient requires NCHW and a valid observation distance")
            if objective.get("validity") is None:
                mask = torch.ones_like(prediction[:, :1])
            else:
                mask = torch.as_tensor(sample[objective["validity"]], dtype=prediction.dtype, device=prediction.device)
                if mask.shape not in (prediction.shape, prediction[:, :1].shape) or not torch.isfinite(mask).all() or ((mask < 0) | (mask > 1)).any():
                    raise OwnedFault("invalid_training_sample", "Spatial gradient needs exact observed image validity")
            residual = prediction-target
            total = prediction.new_zeros(())
            divisor = prediction.new_zeros(())
            for axis in (-2, -1):
                if distance >= prediction.shape[axis]:
                    continue
                left = residual.narrow(axis, 0, prediction.shape[axis]-distance)
                right = residual.narrow(axis, distance, prediction.shape[axis]-distance)
                valid = torch.minimum(mask.narrow(axis, 0, prediction.shape[axis]-distance),
                                      mask.narrow(axis, distance, prediction.shape[axis]-distance))
                total = total + ((left-right).square()*valid).sum()
                divisor = divisor + valid.sum()*(prediction.shape[1] if mask.shape[1] == 1 else 1)
            if divisor <= 0:
                raise OwnedFault("invalid_training_sample", "Spatial gradient has no actually observed pair")
            return total/divisor*weight
        if kind == "mse": values = (prediction-target).square()
        elif kind == "l1": values = (prediction-target).abs()
        elif kind == "huber": values = F.huber_loss(prediction, target, reduction="none", delta=finite(objective["delta"], positive=True))
        elif kind == "binary_cross_entropy":
            if ((target < 0) | (target > 1)).any():
                raise OwnedFault("invalid_training_sample", "Actual binary labels are outside their declared domain")
            values = F.binary_cross_entropy_with_logits(prediction, target, reduction="none")
        elif kind == "cosine":
            axis = integer(objective["axis"])
            if axis >= prediction.ndim:
                raise OwnedFault("invalid_training_objective", "Cosine feature axis")
            values = 1-F.cosine_similarity(prediction, target, dim=axis, eps=finite(objective["epsilon"], positive=True))
        else:
            raise OwnedFault("invalid_training_objective", "No implemented mathematical objective", objective=kind)
        if objective.get("validity") is not None:
            mask = torch.as_tensor(sample[objective["validity"]], dtype=values.dtype, device=values.device)
            if mask.shape != values.shape or not torch.isfinite(mask).all() or ((mask < 0) | (mask > 1)).any() or mask.sum() <= 0:
                raise OwnedFault("invalid_training_sample", "Acquired validity weights do not cover the actual objective")
            loss = (values*mask).sum()/mask.sum()
        else: loss = values.mean()
    return loss*weight


def validate_acquisition_plan(architecture, plan):
    required = {"seed", "steps", "learning_rate", "weight_decay", "gradient_clip", "checkpoint_every", "device", "stages", "maximum_sample_bytes"}
    if set(plan) != required or not isinstance(plan["stages"], list) or not plan["stages"]:
        raise OwnedFault("invalid_training_plan", "Owned graph acquisition plan is not complete and bounded")
    for name in ("steps", "checkpoint_every", "maximum_sample_bytes"): integer(plan[name], minimum=1)
    integer(plan["seed"])
    finite(plan["learning_rate"], positive=True); finite(plan["gradient_clip"], positive=True)
    if finite(plan["weight_decay"]) < 0 or not isinstance(plan["device"], str):
        raise OwnedFault("invalid_training_plan", "Actual acquisition optimizer/device policy")
    reached = set()
    for stage in plan["stages"]:
        if set(stage) != {"entry", "inputs", "objectives", "corpus", "weight"} or stage["entry"] not in architecture.programs or integer(stage["weight"], minimum=1) <= 0:
            raise OwnedFault("invalid_training_plan", "An acquisition stage lacks its actual owned entry/evidence binding")
        graph = architecture.programs[stage["entry"]]
        checked = validate_graph(graph, **architecture.limits)
        if set(stage["inputs"]) != set(graph["inputs"]) or not stage["objectives"] or not isinstance(stage["corpus"], str):
            raise OwnedFault("invalid_training_plan", "Acquisition target/input/evidence schema differs from the native graph")
        for objective in stage["objectives"]:
            if objective["output"] not in graph["outputs"] or objective["kind"] not in ("mse", "l1", "huber", "cross_entropy", "binary_cross_entropy", "cosine", "spatial_gradient"):
                raise OwnedFault("invalid_training_plan", "An acquisition objective has no actual reachable native output")
            if objective["kind"] == "spatial_gradient":
                integer(objective["distance"], minimum=1)
                if set(objective)-{"kind", "output", "target", "validity", "weight", "distance"}:
                    raise OwnedFault("invalid_training_objective", "Spatial gradient objective must use exact observation fields")
            elif "distance" in objective:
                raise OwnedFault("invalid_training_objective", "Distance is only a spatial gradient parameter")
            finite(objective["weight"], positive=True)
            reached.update(checked["output_dependencies"][objective["output"]])
    missing = {name for name, declaration in architecture.parameters.items() if declaration["trainable"]} - reached
    if missing:
        raise OwnedFault("untrained_path", "Acquisition does not reach every newly synthesized parameter", parameters=sorted(missing))
    return digest({"architecture": architecture.record(), "plan": plan})


def restore_graph_optimizer(optimizer, model, root, saved):
    import numpy as np
    from .bundle import hashlib_file
    parameters = model.native_state()
    if not isinstance(saved, dict) or len(saved.get("groups", ())) != len(optimizer.param_groups):
        raise OwnedFault("corrupt_closure", "Owned graph optimizer groups are unavailable")
    for group, original in zip(optimizer.param_groups, saved["groups"]):
        if [id(value) for value in group["params"]] != [id(parameters[name]) for name in original["params"]]:
            raise OwnedFault("corrupt_closure", "Owned graph optimizer parameter identities differ")
        group.update({key: value for key, value in original.items() if key != "params"})
    for name, slots in saved["state"].items():
        if name not in parameters or set(slots) != {"step", "exp_avg", "exp_avg_sq"}:
            raise OwnedFault("corrupt_closure", "Owned graph optimizer state is not its declared AdamW state")
        values = {}
        for key, descriptor in slots.items():
            if "scalar" in descriptor:
                values[key] = descriptor["scalar"]
                continue
            path = root/"chunks"/descriptor["chunk"]
            expected = [] if key == "step" else list(parameters[name].shape)
            if descriptor["dtype"] != "f32le" or descriptor["shape"] != expected or descriptor["bytes"] != math.prod(expected)*4 or path.parent.resolve() != (root/"chunks").resolve():
                raise OwnedFault("corrupt_closure", "Optimizer slot native shape/extent differs")
            with path.open("rb") as stream:
                if path.stat().st_size != descriptor["bytes"] or hashlib_file(stream) != descriptor["chunk"]:
                    raise OwnedFault("corrupt_closure", "Actual optimizer slot digest differs")
            value = torch.from_numpy(np.fromfile(path, dtype="<f4").reshape(expected))
            if not torch.isfinite(value).all():
                raise OwnedFault("corrupt_closure", "Optimizer contains nonfinite actual state")
            values[key] = value if key == "step" else value.to(parameters[name].device)
        optimizer.state[parameters[name]] = values


def acquire_graph(architecture, plan, corpora, destination, *, budget, grants, inherited=None, resume=None):
    """Run only after later explicit training authorization; never publish.

    Resume consumes the immutable exact architecture/optimizer/corpus journal.
    Each acquired parameter records actual objective, evidence and update counts.
    Independent quality/evolution acceptance is deliberately a separate caller.
    """
    if grants.get("executionAuthorized") is not True or grants.get("trainingGrant") is not True:
        raise OwnedFault("permission_denied", "Actual graph acquisition is outside the code-only phase")
    plan_digest = validate_acquisition_plan(architecture, plan)
    if any(stage["corpus"] not in corpora for stage in plan["stages"]):
        raise OwnedFault("unavailable_evidence", "An owned objective has no authorized actual corpus")
    evidence_pins = {name: corpus.revision for name, corpus in corpora.items()}
    if any(corpus.max_sample_bytes > plan["maximum_sample_bytes"] for corpus in corpora.values()):
        raise OwnedFault("resource_exhausted", "Corpus decoding grant exceeds the owned acquisition plan")
    parameter_bytes = sum(math.prod(value["shape"])*4 for value in architecture.parameters.values())
    model_owner = MemoryOwner(budget)
    # Parameters, gradients, Adam first/second moments and load/initialization
    # copies are admitted before allocation; actual retained roots take credit.
    budget.charge(reserve=parameter_bytes*8)
    credit = parameter_bytes*8
    state = {"plan": plan_digest, "corpora": evidence_pins, "step": 0, "cursors": {}, "epochs": {}, "seed": plan["seed"]}
    model = optimizer = None
    hooks = []
    evidence, acquisition, lineage = set(), {}, [architecture.source]
    try:
        model = GraphModel(architecture, seed=plan["seed"], device=plan["device"], inherited=inherited)
        optimizer = torch.optim.AdamW([value for value in model.parameters() if value.requires_grad], lr=plan["learning_rate"], weight_decay=plan["weight_decay"])
        acquisition = {name: deepcopy(model.acquired_parents.get(name, {"updates": 0, "evidence": [], "objectives": []})) for name in model.names}
        if resume is not None:
            manifest = read_record(Path(resume)/"manifest.json")
            saved = manifest.get("training", {})
            if manifest.get("architecture") != architecture.record() or saved.get("plan") != plan_digest or saved.get("corpora") != evidence_pins or saved.get("seed") != plan["seed"]:
                raise OwnedFault("stale_checkpoint", "Resume would change the actual owned graph/acquisition context")
            from .bundle import OwnedBundle
            bundle = OwnedBundle.load(resume, digest(manifest), {"inference", "evaluate_candidate"}, device=plan["device"], max_bytes=parameter_bytes*4)
            model.load_state_dict(bundle.model.state_dict())
            del bundle
            restore_graph_optimizer(optimizer, model, Path(resume), manifest["optimizer"])
            state = deepcopy(saved)
            evidence = set(manifest["evidence_roots"])
            acquisition = deepcopy(manifest["parameter_acquisition"])
            lineage.append({"parent": digest(manifest), "operation": "resume-identical-owned-graph"})
        for parameter in model.parameters():
            if parameter.requires_grad:
                parameter.grad = torch.zeros_like(parameter)
                if parameter not in optimizer.state:
                    optimizer.state[parameter] = {"step": torch.zeros((), dtype=torch.float32),
                        "exp_avg": torch.zeros_like(parameter), "exp_avg_sq": torch.zeros_like(parameter)}
        residency = {"parameters": model.native_state(), "gradients": {name: value.grad for name, value in model.native_state().items() if value.requires_grad},
            "optimizer": optimizer.state}
        model_owner.claim(residency, credit=credit); credit = 0
        observed_gradients = set()
        for name, parameter in model.native_state().items():
            if parameter.requires_grad:
                def observe(value, parameter_name=name):
                    observed_gradients.add(parameter_name)
                    return value
                hooks.append(parameter.register_hook(observe))
        schedule = [index for index, stage in enumerate(plan["stages"]) for _ in range(stage["weight"])]
        last = None
        while state["step"] < plan["steps"]:
            index = schedule[state["step"] % len(schedule)]
            stage = plan["stages"][index]
            key = str(index)
            graph = architecture.programs[stage["entry"]]
            reservation, work = graph_allocation(graph)
            budget.charge(work=work, reserve=reservation+plan["maximum_sample_bytes"]*2)
            outputs = inputs = loss = sample = None
            try:
                # Close each source generator after its one actual immutable
                # sample. Suspended generators must not retain earlier stage
                # arrays outside this explicitly admitted lifetime.
                stream = iter(corpora[stage["corpus"]].samples("construction", start=state["cursors"].get(key, 0)))
                try:
                    try: sample_index, record, sample = next(stream)
                    except StopIteration:
                        state["cursors"][key] = 0
                        state["epochs"][key] = state["epochs"].get(key, 0)+1
                        stream.close()
                        stream = iter(corpora[stage["corpus"]].samples("construction"))
                        try: sample_index, record, sample = next(stream)
                        except StopIteration: raise OwnedFault("unavailable_evidence", "An owned acquisition stage has no actual construction examples")
                finally: stream.close()
                inputs = {name: _sample_tensor(sample[field], graph["inputs"][name], plan["device"]) for name, field in stage["inputs"].items()}
                optimizer.zero_grad(set_to_none=False)
                observed_gradients.clear()
                outputs = model(stage["entry"], inputs, budget=budget)
                losses = [objective_loss(outputs, sample, objective) for objective in stage["objectives"]]
                loss = sum(losses)
                if not torch.isfinite(loss) or not loss.requires_grad:
                    raise OwnedFault("invalid_acquisition_state", "Actual objective is nonfinite or has no trainable owned path")
                loss.backward()
                gradients = {name: value.grad for name, value in model.native_state().items() if name in observed_gradients}
                if not gradients or any(not torch.isfinite(value).all() for value in gradients.values()):
                    raise OwnedFault("invalid_acquisition_state", "Owned gradients are absent/nonfinite")
                norm = nn.utils.clip_grad_norm_(list(model.parameters()), plan["gradient_clip"], error_if_nonfinite=True)
                unused = {name: value.grad for name, value in model.native_state().items() if value.requires_grad and name not in observed_gradients}
                try:
                    for name in unused: model.native_state()[name].grad = None
                    optimizer.step()
                finally:
                    for name, value in unused.items(): model.native_state()[name].grad = value
                for name in gradients:
                    row = acquisition[name]
                    row["updates"] += 1
                    row["evidence"] = sorted(set(row["evidence"]) | {record.sha256})
                    row["objectives"] = sorted(set(row["objectives"]) | {digest({"entry": stage["entry"], "objectives": stage["objectives"]})})
                evidence.add(record.sha256)
                state["step"] += 1
                state["cursors"][key] = sample_index+1
                state["last"] = {"evidence": record.sha256, "entry": stage["entry"], "loss": float(loss.detach().cpu()), "gradientNorm": float(norm.detach().cpu())}
                model_owner.claim(residency)
            finally:
                outputs = inputs = loss = None
                if "losses" in locals(): del losses
                sample = None
                budget.release(reservation+plan["maximum_sample_bytes"]*2)
            if state["step"] % plan["checkpoint_every"] == 0 or state["step"] == plan["steps"]:
                missing = [name for name in model.names if not acquisition[name].get("updates") or not acquisition[name].get("evidence") or not acquisition[name].get("objectives")]
                if missing and state["step"] == plan["steps"]:
                    raise OwnedFault("unacquired_path", "Final acquired graph still has actual unreachable/unupdated parameters", parameters=missing)
                destination_path = Path(destination)/f"step-{state['step']:012d}"
                budget.charge(reserve=3 << 20)
                try:
                    last = save_candidate(destination_path, model, architecture, steps=state["step"], evidence_roots=evidence,
                        lineage=lineage, optimizer=optimizer, training_state=state, native_programs=architecture.programs,
                        owned_assets={"boundaries": architecture.boundaries}, parameter_acquisition=acquisition)
                finally: budget.release(3 << 20)
        if last is None:
            raise OwnedFault("invalid_training_resume", "Resume did not produce a new actual immutable acquired candidate")
        return {**last, "architecture": digest(architecture.record()), "parameterAcquisition": acquisition,
            "accepted": False, "nativeParityVerified": False, "qualityVerified": False, "sourceComplete": False}
    finally:
        for hook in hooks: hook.remove()
        model = optimizer = None
        model_owner.close()
        if credit: budget.release(credit)
