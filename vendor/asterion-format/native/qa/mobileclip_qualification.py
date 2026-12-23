#!/usr/bin/env python3
"""Qualify the existing, exact MobileCLIP2 model through native .astmodel storage.

No model download, corpus input, image preprocessing, or training occurs. Supply
the already authorized original ONNX file and an exact native release receipt.
The output directory must be new. It retains one model package and a small
independent document with its typed input, result and execution provenance.

This establishes storage/backend/composition behavior for this real pretrained
architecture. It does not establish visual knowledge fidelity or Astra approval.
"""
import argparse
from collections import Counter
import hashlib
import json
import os
from pathlib import Path
import platform
import subprocess
import sys
import tempfile

from asterion.external_onnx import ExternalONNX
from asterion.native_model import NativeModel, array_for_tensor


MODEL_SHA256 = "13d20ebfa8a8f63890eb2727fe4dc63009ff970f43e0f7d9d2ed999659f70c8a"
MODEL_BYTES = 45_555_784
SOURCE_REVISION = "99ca0cde6c76c0c56fcfeace07eb3a340ba17fc0"
INPUT_INTERFACE = "vision/mobileclip2-pixel-values-v1"
OUTPUT_INTERFACE = "vision/mobileclip2-features-v1"


def sha(path):
    with Path(path).open("rb") as stream:
        return hashlib.file_digest(stream, "sha256").hexdigest()


def require(condition, message):
    # Do not let Python's -O option remove qualification gates.
    if not condition:
        raise ValueError(message)


def record(name, kind, value):
    return {"id": name, "type": kind, "authority": "fixed", "refs": [], "value": value}


def port(shape, interface):
    return {"shape": shape, "dtype": "f32le", "interface": interface}


def create(runtime, path, identity, profile):
    subprocess.run([str(runtime), "new", str(path), identity, profile], check=True,
                   capture_output=True, text=True, timeout=60)


def package_record(runtime, path):
    with NativeModel(runtime, path) as rpc:
        return {"file": path.name, "sha256": sha(path), "bytes": path.stat().st_size,
                "id": rpc.initial["manifest"]["id"], "revision": rpc.initial["revision"]}


def typed(array):
    return dict(port(list(array.shape), INPUT_INTERFACE), values=array)


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--runtime", required=True, type=Path)
    parser.add_argument("--platform-receipt", required=True, type=Path)
    parser.add_argument("--model", required=True, type=Path)
    parser.add_argument("--output", required=True, type=Path)
    args = parser.parse_args()
    runtime, original = args.runtime.resolve(), args.model.resolve()
    root = args.output.resolve()
    require(not root.exists(), "qualification output must be a new directory")
    require(original.stat().st_size == MODEL_BYTES and sha(original) == MODEL_SHA256,
            "existing model is not the exact qualified MobileCLIP2 source")
    runtime_hash = sha(runtime)
    release = json.loads(args.platform_receipt.read_text(encoding="utf-8"))
    require(release["schema"] == "asterion/native-platform-receipt/v1", "native release receipt schema")
    require(release["source_dirty"] is False, "a clean exact-source native release is required")
    candidates = [item for item in release["artifacts"] if item["name"] == runtime.name]
    require(len(candidates) == 1 and candidates[0]["sha256"] == runtime_hash
            and candidates[0]["bytes"] == runtime.stat().st_size, "native artifact does not match release receipt")
    source_files = [Path(__file__).resolve(),
                    Path(sys.modules[NativeModel.__module__].__file__).resolve(),
                    Path(sys.modules[ExternalONNX.__module__].__file__).resolve()]
    source_hashes = {path.name: sha(path) for path in source_files}
    root.mkdir(parents=True)
    model_package = root / "MobileClip2.astmodel"
    document = root / "MobileClipQualification.asterion"
    create(runtime, model_package, "MobileClip2", "model")
    with NativeModel(runtime, model_package, edit=True) as rpc:
        rpc.ask("author", expected=rpc.initial["revision"],
                resources=[{"name": "model", "path": str(original)}], objects=[
                    record("Weights", "core:binary", {
                        "version": 1, "interface": "onnx/model-v1", "contract": {"schema": "onnx/1"},
                        "resource": "model", "byteLength": MODEL_BYTES, "sha256": MODEL_SHA256}),
                    record("Model", "model:external", {
                        "version": 1, "backend": "onnxruntime/onnx-v1", "model": "MobileClip2/Weights",
                        "inputs": {"pixel_values": port(["batch", 3, 256, 256], INPUT_INTERFACE)},
                        "outputs": {"image_embeds": port(["batch", 512], OUTPUT_INTERFACE)}}),
                    record("Provenance", "core:record", {
                        "source": "https://huggingface.co/felixhrdyn/mobileclip2-s0-onnx/tree/" + SOURCE_REVISION,
                        "sourceRevision": SOURCE_REVISION, "sourceSha256": MODEL_SHA256,
                        "purpose": "existing authorized pretrained architecture interoperability qualification",
                        "preprocessing": "explicit supplied tensor; no image preprocessing inferred",
                        "ownerAcceptance": "not-established", "approvedAstraModelInventory": False})])
        native_descriptor = rpc.ask("externalModelDescribe", address="MobileClip2/Model", verifyResources=True)
        require(native_descriptor["binary"]["wholeSpanDigestVerified"], "native model resource verification")
    model_before = package_record(runtime, model_package)

    # Native package authoring and inspection above require neither ONNX import
    # nor inference. Optional engines are loaded only for this execution gate.
    inspection_before_backend_import = "onnxruntime" not in sys.modules
    import numpy as np
    import onnx
    import onnxruntime as ort
    onnx_model = onnx.load(original, load_external_data=False)
    operators = dict(sorted(Counter(n.op_type for n in onnx_model.graph.node).items()))
    require(len(onnx_model.graph.node) == 559 and operators.get("Conv") == 95
            and operators.get("MatMul") == 8 and operators.get("Softmax") == 2,
            "actual pretrained architecture differs")
    options = ort.SessionOptions()
    options.intra_op_num_threads = 1
    options.inter_op_num_threads = 1
    options.execution_mode = ort.ExecutionMode.ORT_SEQUENTIAL
    direct = ort.InferenceSession(str(original), sess_options=options, providers=["CPUExecutionProvider"])
    direct.disable_fallback()
    require(direct.get_providers() == ["CPUExecutionProvider"], "original model execution provider")
    tensor = np.linspace(-1, 1, 3 * 256 * 256, dtype=np.float32).reshape(1, 3, 256, 256)
    expected = direct.run(["image_embeds"], {"pixel_values": tensor})[0]
    require(expected.shape == (1, 512) and expected.dtype == np.dtype("<f4")
            and np.isfinite(expected).all(), "original model output contract")

    create(runtime, document, "MobileClipQualification", "intelligence")
    with tempfile.TemporaryDirectory(prefix="asterion-mobileclip-input-") as temp:
        raw = Path(temp) / "input.f32"
        raw.write_bytes(tensor.tobytes())
        with NativeModel(runtime, document, edit=True, dependencies=[model_package]) as rpc:
            authored = rpc.ask("author", expected=rpc.initial["revision"],
                dependencies={"MobileClip2": model_before["revision"]},
                resources=[{"name": "input", "path": str(raw)}], objects=[record("Input", "model:tensor", {
                    "version": 1, "resource": "input", "shape": list(tensor.shape), "dtype": "f32le",
                    "interface": INPUT_INTERFACE, "sha256": sha(raw)})])
    with NativeModel(runtime, document) as rpc:
        require(rpc.initial["revision"] == authored["revision"], "independent document reopen")
        availability = rpc.ask("capabilities")["dependencies"]["MobileClip2"]
        require(availability == {"pin": model_before["revision"], "available": False},
                "missing optional package is not honestly reported")
        try:
            rpc.ask("externalModelDescribe", address="MobileClip2/Model")
        except ValueError as exc:
            missing_dependency_error = str(exc)
            require("E_DEP" in missing_dependency_error, "unexpected missing-dependency diagnostic")
        else:
            raise ValueError("unavailable external model was silently substituted")
    with NativeModel(runtime, document, dependencies=[model_package]) as rpc:
        require(rpc.ask("capabilities")["dependencies"]["MobileClip2"]["available"], "independent model resolution")
        loaded_input = array_for_tensor(rpc, rpc.ask("tensorDescribe", address="MobileClipQualification/Input"))
        require(np.array_equal(loaded_input, tensor), "native stored input preservation")
    backend = ExternalONNX(runtime, document, "MobileClip2/Model", dependencies=[model_package])
    actual, first_receipt = backend.run({"pixel_values": typed(loaded_input)})
    again, second_receipt = backend.run({"pixel_values": typed(loaded_input)})
    require(np.array_equal(actual["image_embeds"], expected), "native-exported model differs from original ONNX")
    require(np.array_equal(actual["image_embeds"], again["image_embeds"]), "same-session deterministic replay")
    require(first_receipt["outputs"] == second_receipt["outputs"], "replay output receipt")
    changed = loaded_input[..., ::-1].copy()
    varied, varied_receipt = backend.run({"pixel_values": typed(changed)})
    variation_delta = float(np.max(np.abs(actual["image_embeds"] - varied["image_embeds"])))
    require(variation_delta > 0, "model failed to respond to changed typed input")
    reopened = ExternalONNX(runtime, document, "MobileClip2/Model", dependencies=[model_package])
    reopened_out, reopened_receipt = reopened.run({"pixel_values": typed(loaded_input)})
    require(np.array_equal(actual["image_embeds"], reopened_out["image_embeds"]), "reopened model replay")
    wrong = typed(loaded_input)
    wrong["interface"] = "vision/unrelated-conditioning-v1"
    try:
        reopened.run({"pixel_values": wrong})
    except ValueError:
        invalid_conditioning_rejected = True
    else:
        raise ValueError("incompatible semantic conditioning was accepted")

    # The independent result document stores actual typed bytes and the native
    # revision-pinned model receipt. No model bytes are embedded a second time.
    with tempfile.TemporaryDirectory(prefix="asterion-mobileclip-result-") as temp:
        raw = Path(temp) / "output.f32"
        raw.write_bytes(actual["image_embeds"].tobytes())
        with NativeModel(runtime, document, edit=True, dependencies=[model_package]) as rpc:
            final = rpc.ask("author", expected=authored["revision"],
                resources=[{"name": "output", "path": str(raw)}], objects=[
                    record("ImageEmbeds", "model:tensor", {
                        "version": 1, "resource": "output", "shape": [1, 512], "dtype": "f32le",
                        "interface": OUTPUT_INTERFACE, "sha256": sha(raw)}),
                    record("Execution", "core:record", {
                        "receipt": first_receipt, "inputRevision": authored["revision"],
                        "input": "MobileClipQualification/Input", "output": "MobileClipQualification/ImageEmbeds",
                        "originalModelEquality": "bitwise", "sameSessionReplay": "bitwise",
                        "reopenedReplay": "bitwise", "scope": "synthetic tensor; no visual fidelity acceptance"})])
    with NativeModel(runtime, document, dependencies=[model_package]) as rpc:
        persisted = array_for_tensor(rpc, rpc.ask("tensorDescribe", address="MobileClipQualification/ImageEmbeds"))
        require(np.array_equal(persisted, expected), "reopened persistent result tensor")
        require(rpc.initial["revision"] == final["revision"] and not rpc.initial["manifest"]["embedded"],
                "result document revision or independent model composition")
        require(rpc.ask("object", id="Execution")["value"]["receipt"] == first_receipt,
                "reopened execution provenance")
    require(package_record(runtime, model_package) == model_before, "source .astmodel changed during composition")
    require(sha(original) == MODEL_SHA256 and original.stat().st_size == MODEL_BYTES, "original model was changed")
    require(sha(runtime) == runtime_hash, "runtime changed during qualification")
    require({path.name: sha(path) for path in source_files} == source_hashes, "qualification source changed while running")
    report = {
        "schema": "asterion/pretrained-native-model-qualification/v1",
        "classification": "observed native storage, optional backend execution and independent package composition",
        "platform": {"system": platform.system(), "release": platform.release(), "machine": platform.machine(),
                     "processor": platform.processor(), "logicalCpus": os.cpu_count(), "python": platform.python_version()},
        "runtime": {"sha256": runtime_hash, "sourceRevision": release["source_revision"],
                    "sourceDirty": release["source_dirty"], "releaseReceiptSha256": sha(args.platform_receipt)},
        "qualificationSources": source_hashes,
        "original": {"sha256": MODEL_SHA256, "bytes": MODEL_BYTES, "sourceRevision": SOURCE_REVISION,
                     "preserved": True, "nodes": len(onnx_model.graph.node), "operators": operators,
                     "irVersion": onnx_model.ir_version,
                     "opsets": [{"domain": o.domain, "version": o.version} for o in onnx_model.opset_import]},
        "packages": {"model": model_before, "result": package_record(runtime, document)},
        "optionalBackend": {"onnxVersion": onnx.__version__, "onnxruntimeVersion": ort.__version__,
                            "numpyVersion": np.__version__, "provider": "CPUExecutionProvider", "threads": 1},
        "inputGenerator": "numpy.linspace(-1,1,3*256*256,dtype=numpy.float32).reshape(1,3,256,256)",
        "first": first_receipt, "repeated": second_receipt, "reopened": reopened_receipt,
        "variation": {"operation": "horizontal tensor flip", "maxAbsoluteOutputDifference": variation_delta,
                      "inputs": varied_receipt["inputs"], "outputs": varied_receipt["outputs"]},
        "checks": {"nativeInspectionBeforeBackendImport": inspection_before_backend_import,
                   "independentExactRevisionComposition": True, "originalOutputBitwiseEqual": True,
                   "sameSessionReplayBitwiseEqual": True, "reopenReplayBitwiseEqual": True,
                   "persistedResultReopenedBitwiseEqual": True, "sourcePackageUnchanged": True,
                   "incompatibleConditioningRejected": invalid_conditioning_rejected,
                   "inspectionWithoutDependency": True, "missingDependencyError": missing_dependency_error,
                   "modelEmbeddedOnlyOnce": True},
        "limitations": ["No corpus or reference-image input used", "No visual reconstruction or semantic fidelity evaluated",
                        "Model is an existing compatibility specimen, not an approved Astra inventory",
                        "Optional CPU backend execution does not imply native execution of arbitrary ONNX graphs",
                        "No inference of diffusion, video, complete transformer model or model-training support"],
        "ownerAcceptance": "not-established"}
    report_path = root / "qualification.json"
    report_path.write_text(json.dumps(report, indent=2, allow_nan=False) + "\n", encoding="utf-8")
    print(json.dumps({"status": "passed", "receipt": str(report_path), "receiptSha256": sha(report_path),
                      "runtime": report["runtime"], "packages": report["packages"],
                      "outputSha256": first_receipt["outputs"]["image_embeds"]["sha256"],
                      "variationMaxAbsoluteDifference": variation_delta, "checks": report["checks"]}, indent=2))


if __name__ == "__main__":
    main()
