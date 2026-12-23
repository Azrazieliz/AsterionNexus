"""Optional ONNX Runtime execution of an exact native .astmodel contract.

This adapter is a host tool, not a document dependency. It never downloads a
model, adds an execution provider, interprets prompts or invents preprocessing.
Run untrusted heavyweight models in the host's appropriately isolated worker;
portable storage validation is not a resource-isolation certification for ORT.
"""
import hashlib
import math
import tempfile
import time
from pathlib import Path

from .native_model import NativeModel

DTYPES = {
    "f32le": ("<f4", "tensor(float)", 1),
    "f16le": ("<f2", "tensor(float16)", 10),
    "i64le": ("<i8", "tensor(int64)", 7),
    "i32le": ("<i4", "tensor(int32)", 6),
    "u8": ("u1", "tensor(uint8)", 2),
    "i8": ("i1", "tensor(int8)", 3),
    "bool": ("?", "tensor(bool)", 9),
}


def _no_external_data(model):
    """Reject filesystem lookups and custom kernels before ORT sees the model."""
    import onnx
    def tensor(t):
        if t.data_location == onnx.TensorProto.EXTERNAL or t.external_data:
            raise ValueError("external ONNX tensor files require a separately implemented pinned resource contract")
    def graph(g):
        for t in g.initializer:
            tensor(t)
        for t in g.sparse_initializer:
            tensor(t.values)
            tensor(t.indices)
        for n in g.node:
            if n.domain not in ("", "ai.onnx"):
                raise ValueError(f"unsupported custom ONNX operator domain: {n.domain}")
            for a in n.attribute:
                if a.HasField("t"):
                    tensor(a.t)
                for t in a.tensors:
                    tensor(t)
                if a.HasField("g"):
                    graph(a.g)
                for sub in a.graphs:
                    graph(sub)
                if a.HasField("sparse_tensor"):
                    tensor(a.sparse_tensor.values)
                    tensor(a.sparse_tensor.indices)
                for t in a.sparse_tensors:
                    tensor(t.values)
                    tensor(t.indices)
    if model.functions:
        raise ValueError("local ONNX functions require an explicitly supported execution profile")
    graph(model.graph)


def _signature(actual, declared):
    if {p.name for p in actual} != set(declared):
        raise ValueError("ONNX graph port names differ from the pinned contract")
    for port in actual:
        spec = declared[port.name]
        if port.type != DTYPES[spec["dtype"]][1] or port.shape != spec["shape"]:
            raise ValueError(f"ONNX graph port signature differs: {port.name}")


def _shape(actual, declared, symbols):
    if len(actual) != len(declared):
        raise ValueError("tensor rank mismatch")
    for got, expected in zip(actual, declared):
        if type(got) is not int or got < 1:
            raise ValueError("invalid execution dimension")
        if isinstance(expected, str):
            if symbols.setdefault(expected, got) != got:
                raise ValueError("inconsistent symbolic dimension")
        elif got != expected:
            raise ValueError("tensor dimension mismatch")


class ExternalONNX:
    def __init__(self, runtime, package, address, *, dependencies=(),
                 provider="CPUExecutionProvider", max_model_bytes=512 << 20,
                 max_io_bytes=256 << 20, threads=1):
        import onnx
        import onnxruntime as ort
        if provider != "CPUExecutionProvider":
            raise ValueError("this qualified adapter profile explicitly supports CPUExecutionProvider only")
        if type(max_model_bytes) is not int or max_model_bytes < 1 or type(max_io_bytes) is not int or max_io_bytes < 1:
            raise ValueError("explicit positive host byte budgets required")
        if type(threads) is not int or not 1 <= threads <= 64:
            raise ValueError("host thread budget")
        self.max_io_bytes = max_io_bytes
        self.max_model_bytes = max_model_bytes
        self.threads = threads
        self.provider = provider
        self.version = ort.__version__
        with NativeModel(runtime, package, dependencies=dependencies) as rpc:
            descriptor = rpc.ask("externalModelDescribe", address=address)
            binary = descriptor["binary"]
            if binary["byteLength"] > max_model_bytes:
                raise ValueError("model exceeds host export budget")
            with tempfile.TemporaryDirectory(prefix="asterion-external-model-") as d:
                path = Path(d) / "model.onnx"
                receipt = rpc.ask("binaryExport", address=binary["address"], expected=binary["revision"],
                                  sha256=binary["sha256"], maxBytes=max_model_bytes, path=str(path))
                if not receipt["exported"] or not receipt["binary"]["wholeSpanDigestVerified"]:
                    raise ValueError("native model export was not verified")
                with path.open("rb") as f:
                    if hashlib.file_digest(f, "sha256").hexdigest() != binary["sha256"]:
                        raise ValueError("exported model digest differs")
                model = onnx.load(path, load_external_data=False)
                _no_external_data(model)
                onnx.checker.check_model(model)
                options = ort.SessionOptions()
                options.intra_op_num_threads = threads
                options.inter_op_num_threads = 1
                options.execution_mode = ort.ExecutionMode.ORT_SEQUENTIAL
                # Byte input prevents resolution relative to an arbitrary host directory.
                self.session = ort.InferenceSession(model.SerializeToString(), sess_options=options, providers=[provider])
                self.session.disable_fallback()
        if self.session.get_providers() != [provider]:
            raise ValueError("requested provider was replaced or supplemented")
        _signature(self.session.get_inputs(), descriptor["inputs"])
        _signature(self.session.get_outputs(), descriptor["outputs"])
        self.descriptor = descriptor

    def run(self, conditioning):
        import numpy as np
        if set(conditioning) != set(self.descriptor["inputs"]):
            raise ValueError("conditioning names")
        symbols, feed, input_receipts = {}, {}, {}
        used = 0
        for name, spec in self.descriptor["inputs"].items():
            value = conditioning[name]
            if value.get("interface") != spec["interface"] or value.get("dtype") != spec["dtype"]:
                raise ValueError("semantic conditioning or precision mismatch")
            shape = value.get("shape")
            if not isinstance(shape, list):
                raise ValueError("explicit conditioning shape required")
            _shape(shape, spec["shape"], symbols)
            dtype = np.dtype(DTYPES[spec["dtype"]][0])
            size = math.prod(shape) * dtype.itemsize
            used += size
            if used > self.max_io_bytes:
                raise ValueError("conditioning exceeds host byte budget")
            array = np.asarray(value["values"])
            if array.dtype != dtype or array.size != math.prod(shape):
                raise ValueError("conditioning requires exact typed bytes; implicit precision conversion is not allowed")
            # ascontiguousarray promotes a scalar to rank one. Restore the
            # declared rank after obtaining contiguous storage.
            array = np.ascontiguousarray(array.reshape(shape)).reshape(shape)
            if not np.isfinite(array).all():
                raise ValueError("nonfinite conditioning")
            feed[name] = array
            input_receipts[name] = {"interface":spec["interface"],"shape":shape,"dtype":spec["dtype"],
                                    "sha256":hashlib.sha256(memoryview(array).cast("B")).hexdigest()}
        # Bound known outputs before execution. A model must expose symbols that
        # can be resolved from its inputs under this explicit adapter profile.
        output_specs = {}
        for name, spec in self.descriptor["outputs"].items():
            try:
                dims = tuple(symbols[d] if isinstance(d, str) else d for d in spec["shape"])
            except KeyError as error:
                raise ValueError("output dimensions must be resolved from actual inputs") from error
            dtype = np.dtype(DTYPES[spec["dtype"]][0])
            used += math.prod(dims) * dtype.itemsize
            if used > self.max_io_bytes:
                raise ValueError("declared outputs exceed host byte budget")
            output_specs[name] = (dims, dtype)
        # A symbolic ONNX signature is only metadata: data-dependent operators
        # can produce a different extent. Bind concrete host-owned output
        # buffers so ORT must reject an incompatible shape before replacing an
        # output with a larger allocation. Internal model allocations still
        # require a separately isolated host worker.
        binding = self.session.io_binding()
        for name, array in feed.items():
            binding.bind_cpu_input(name, array)
        outputs = {}
        for name, (dims, dtype) in output_specs.items():
            array = np.empty(dims, dtype=dtype)
            outputs[name] = array
            binding.bind_output(name, device_type="cpu", device_id=0,
                                element_type=dtype.type, shape=dims,
                                buffer_ptr=array.ctypes.data)
        start = time.perf_counter_ns()
        self.session.run_with_iobinding(binding)
        elapsed = time.perf_counter_ns() - start
        observed = binding.get_outputs()
        if len(observed) != len(outputs):
            raise ValueError("bound ONNX output count changed")
        output_receipts = {}
        for (name, array), actual in zip(outputs.items(), observed):
            spec = self.descriptor["outputs"][name]
            _shape(actual.shape(), spec["shape"], symbols)
            if actual.data_type() != DTYPES[spec["dtype"]][1] or actual.data_ptr() != array.ctypes.data:
                raise ValueError("ONNX replaced a bound output buffer or its precision")
            if array.dtype != np.dtype(DTYPES[spec["dtype"]][0]) or not np.isfinite(array).all():
                raise ValueError("output dtype or finite-value contract")
            output_receipts[name] = {"interface":spec["interface"],"shape":list(array.shape),"dtype":spec["dtype"],
                                     "sha256":hashlib.sha256(memoryview(array).cast("B")).hexdigest()}
        return outputs, {"classification":"observed-external-backend-execution", "backend":"onnxruntime/onnx-v1",
            "backendVersion":self.version,"provider":self.provider,"model":self.descriptor,
            "inputs":input_receipts,"outputs":output_receipts,"elapsedNs":elapsed,
            "inputOutputBytes":used,"outputAllocation":"concrete host buffers bound before execution",
            "executionBudget":{"modelBytes":self.max_model_bytes,"inputOutputBytes":self.max_io_bytes,
                               "threads":self.threads,"scope":"model export and bound I/O; excludes internal ORT allocations"},
            "preprocessing":"supplied typed tensor; no image preprocessing inferred",
            "ownerAcceptance":"not-established"}
