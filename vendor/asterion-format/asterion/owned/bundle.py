"""Materialized owned model state without executable pickle or external weights."""
from __future__ import annotations

from dataclasses import dataclass
from pathlib import Path
from hashlib import sha256
import json
import math
import os
import shutil
import tempfile
import sys

from .contracts import Architecture, OwnedFault, canonical, digest


def tensor_blocks(tensor, *, maximum_bytes=1<<20):
    """Stream exact row-major logical element bits with bounded host copies."""
    import torch
    if tensor.layout!=torch.strided or tensor.is_quantized:
        raise OwnedFault("unsupported_parameter_representation","Exact hashing requires the actual sparse/quantized storage codec")
    size=tensor.element_size()
    if maximum_bytes<size:
        raise OwnedFault("resource_exhausted","Parameter hash scratch cannot hold one actual element")
    capacity=maximum_bytes//size
    def pieces(value):
        if value.numel()<=capacity:
            if value.numel():yield value
            return
        row=value.numel()//value.shape[0]
        if row>capacity:
            for index in range(value.shape[0]):yield from pieces(value.select(0,index))
        else:
            count=max(1,capacity//row)
            for start in range(0,value.shape[0],count):yield value.narrow(0,start,min(count,value.shape[0]-start))
    for selected in pieces(tensor.detach()):
        cpu=selected.to("cpu").contiguous().reshape(-1)
        raw=cpu.view(torch.uint8).numpy().tobytes()
        if sys.byteorder!="little" and size>1:
            # Complex numbers have two independent real components; endian
            # conversion never swaps their real/imaginary semantic order.
            component=size//2 if cpu.is_complex() else size
            raw=b"".join(raw[index:index+component][::-1] for index in range(0,len(raw),component))
        yield raw


def read_record(path):
    def pairs(items):
        result = {}
        for key, value in items:
            if key in result:
                raise OwnedFault("invalid_bundle", "Duplicate manifest key")
            result[key] = value
        return result
    return json.loads(Path(path).read_text("utf-8"), object_pairs_hook=pairs,
                      parse_constant=lambda value: (_ for _ in ()).throw(OwnedFault("invalid_bundle", "Nonfinite JSON")))


def source_files():
    root = Path(__file__).parent
    result = {path.name: path for path in sorted(root.glob("*.py"))}
    # Actual imported provider/pose/scene/music source belongs to the acquired
    # construction closure too; a host installation cannot silently supply an
    # unpinned domain adapter outside the file-owned source lineage.
    result.update({path.name:path for path in sorted(root.parent.glob("knowledge*.py"))})
    return result


def source_closure():
    return {name: sha256(path.read_bytes()).hexdigest() for name, path in source_files().items()}


@dataclass
class OwnedBundle:
    model: object
    manifest: dict
    root: Path
    revision: str

    @classmethod
    def load(cls, path, expected_digest, grant, *, device="cpu", max_bytes=None):
        import numpy as np
        import torch
        from .networks import create_model
        root = Path(path).resolve()
        manifest = read_record(root / "manifest.json")
        revision = digest(manifest)
        if revision != expected_digest or "inference" not in grant:
            raise OwnedFault("permission_denied", "Model manifest pin or inference grant mismatch")
        if manifest.get("origin") != "asterion-developed" or manifest.get("version") != 1:
            raise OwnedFault("invalid_bundle", "Unowned or unsupported intelligence")
        if manifest.get("state") not in ("trained_candidate", "accepted") or manifest.get("steps", 0) <= 0:
            raise OwnedFault("unacquired", "Initialized parameters are not an acquired inference mechanism")
        if manifest["state"] != "accepted" and "evaluate_candidate" not in grant:
            raise OwnedFault("unvalidated", "Candidate inference needs a candidate evaluation grant")
        if not manifest.get("lineage") or not manifest.get("evidence_roots"):
            raise OwnedFault("invalid_bundle", "Acquisition lineage is required")
        if manifest.get("sources") != source_closure():
            raise OwnedFault("incompatible_runtime", "Installed owned mechanism source differs from the pinned closure")
        for name, expected in manifest["sources"].items():
            if sha256((root / "sources" / name).read_bytes()).hexdigest() != expected:
                raise OwnedFault("corrupt_closure", "Owned program source is missing or corrupt", source=name)
        total = sum(v["bytes"] for v in manifest["parameters"].values())
        if max_bytes is None or total * 2 > max_bytes:
            raise OwnedFault("resource_exhausted", "Explicit model loading memory reservation required", bytes=total * 2)
        if manifest["architecture"].get("kind") == "native-graph":
            from .graph_contract import GraphArchitecture
            from .graph_training import GraphModel
            architecture = GraphArchitecture.from_record(manifest["architecture"])
            model = GraphModel(architecture, seed=0, device="cpu", initialize=False)
        else:
            architecture = Architecture.from_record(manifest["architecture"])
            model = create_model(architecture)
        state = model.state_dict()
        if set(state) != set(manifest["parameters"]):
            raise OwnedFault("corrupt_closure", "Parameter topology mismatch")
        for name, tensor in state.items():
            descriptor = manifest["parameters"][name]
            if descriptor["dtype"] != "f32le" or list(tensor.shape) != descriptor["shape"]:
                raise OwnedFault("corrupt_closure", "Parameter representation mismatch", parameter=name)
            count = math.prod(descriptor["shape"])
            if descriptor["bytes"] != count * 4:
                raise OwnedFault("corrupt_closure", "Parameter extent mismatch")
            chunk = root / "chunks" / descriptor["sha256"]
            with chunk.open("rb") as stream:
                if os.fstat(stream.fileno()).st_size != descriptor["bytes"] or hashlib_file(stream) != descriptor["sha256"]:
                    raise OwnedFault("corrupt_closure", "Required parameter chunk is corrupt")
            array = np.fromfile(chunk, dtype="<f4").reshape(descriptor["shape"])
            if not np.isfinite(array).all():
                raise OwnedFault("corrupt_closure", "Nonfinite acquired parameters")
            tensor.copy_(torch.from_numpy(array))
        model.load_state_dict(state, strict=True)
        model.to(device).eval()
        for parameter in model.parameters():
            parameter.requires_grad_(False)
        return cls(model, manifest, root, revision)

    def parameter_digest(self, *, maximum_block_bytes=1<<20, budget=None):
        """Detect prohibited receiver adaptation, including normalization buffers."""
        h = sha256()
        h.update(b"asterion-owned-parameter-state/2\x00")
        if budget is not None:budget.charge(reserve=maximum_block_bytes*3)
        try:
            state=self.model.state_dict()
            h.update(len(state).to_bytes(8,"little"))
            for name, tensor in sorted(state.items()):
                description=canonical({"name":name,"dtype":str(tensor.dtype),"shape":list(tensor.shape),
                    "layout":str(tensor.layout),"bytes":tensor.numel()*tensor.element_size(),"byteOrder":"little"})
                h.update(len(description).to_bytes(8,"little"));h.update(description)
                for block in tensor_blocks(tensor,maximum_bytes=maximum_block_bytes):
                    if budget is not None:budget.charge(work=len(block))
                    h.update(block)
        finally:
            if budget is not None:budget.release(maximum_block_bytes*3)
        return h.hexdigest()


def hashlib_file(stream):
    h = sha256()
    while block := stream.read(1 << 20):
        h.update(block)
    return h.hexdigest()


def save_candidate(destination, model, architecture, *, steps, evidence_roots, lineage,
                   optimizer=None, training_state=None, native_programs=None, owned_assets=None, parameter_acquisition=None):
    """Write a complete candidate checkpoint atomically, never mark it accepted.

    Its metadata explicitly distinguishes trained source state from a portable
    inference closure. The later materializer supplies verified native programs.
    """
    destination = Path(destination)
    if destination.exists():
        raise OwnedFault("revision_collision", "Candidate destination already exists")
    destination.parent.mkdir(parents=True, exist_ok=True)
    temporary = Path(tempfile.mkdtemp(prefix=".owned-candidate-", dir=destination.parent))
    try:
        (temporary / "chunks").mkdir()
        (temporary / "sources").mkdir()
        def store_tensor(tensor):
            if str(tensor.dtype) != "torch.float32":
                raise OwnedFault("unsupported_parameter_representation", "Actual native checkpoint storage must match its declared f32 representation", dtype=str(tensor.dtype))
            descriptor, path = tempfile.mkstemp(prefix=".tensor-", dir=temporary/"chunks")
            content, extent = sha256(), 0
            try:
                with os.fdopen(descriptor, "wb") as stream:
                    for block in tensor_blocks(tensor):
                        stream.write(block)
                        content.update(block)
                        extent += len(block)
                    stream.flush()
                    os.fsync(stream.fileno())
                key = content.hexdigest()
                target = temporary/"chunks"/key
                if target.exists(): Path(path).unlink()
                else: os.replace(path, target)
                return key, extent
            except BaseException:
                Path(path).unlink(missing_ok=True)
                raise
        parameters = {}
        for name, tensor in sorted(model.state_dict().items()):
            if str(tensor.dtype)!="torch.float32":
                raise OwnedFault("unsupported_parameter_representation","This owned neural checkpoint declares f32 parameters; another actual dtype needs its complete portable codec",parameter=name,dtype=str(tensor.dtype))
            key, extent = store_tensor(tensor)
            parameters[name] = {"sha256": key, "shape": list(tensor.shape), "dtype": "f32le", "bytes": extent}
        sources = source_closure()
        for name, path in source_files().items():
            shutil.copyfile(path, temporary / "sources" / name)
        optimizer_record = None
        if optimizer is not None:
            names = {id(parameter): name for name, parameter in model.named_parameters()}
            optimizer_record = {"groups": [], "state": {}}
            for group in optimizer.param_groups:
                optimizer_record["groups"].append({**{k: v for k, v in group.items() if k != "params"},
                                                   "params": [names[id(p)] for p in group["params"]]})
            for parameter, values in optimizer.state.items():
                stored = {}
                for key, value in values.items():
                    if hasattr(value, "detach"):
                        chunk_id, extent = store_tensor(value)
                        stored[key] = {"chunk": chunk_id, "shape": list(value.shape), "dtype": "f32le", "bytes": extent}
                    else:
                        stored[key] = {"scalar": value}
                optimizer_record["state"][names[id(parameter)]] = stored
        if getattr(architecture, "kind", None) == "native-graph":
            native_programs = {entry: architecture.lower(entry, parameters) for entry in architecture.programs}
        manifest = {"version": 1, "origin": "asterion-developed", "architecture": architecture.record(),
                    "state": "trained_candidate" if steps else "initialized_candidate", "steps": steps,
                    "parameters": parameters, "sources": sources, "lineage": lineage,
                    "parameter_acquisition": parameter_acquisition or {},
                    "evidence_roots": sorted(evidence_roots), "optimizer": optimizer_record,
                    "training": training_state, "native_programs": native_programs or {},
                    "owned_assets": owned_assets or {},
                    "portable_inference": bool(native_programs), "acceptance": []}
        with (temporary / "manifest.json").open("xb") as stream:
            stream.write(canonical(manifest))
            stream.flush()
            os.fsync(stream.fileno())
        os.rename(temporary, destination)
        return {"revision": digest(manifest), "path": str(destination), "state": manifest["state"],
                "portable_inference": manifest["portable_inference"]}
    except BaseException:
        shutil.rmtree(temporary, ignore_errors=True)
        raise
