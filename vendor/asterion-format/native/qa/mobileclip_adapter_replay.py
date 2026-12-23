#!/usr/bin/env python3
"""Replay existing immutable image/synthetic documents with the bounded adapter.

No package or model is created or changed. This records raw numerical scale and
direct-original ONNX parity; it does not normalize or judge image semantics.
"""
import argparse
import hashlib
import importlib.util
import json
from pathlib import Path
import sys

from asterion.native_model import NativeModel, array_for_tensor


def sha(path):
    with Path(path).open("rb") as stream:
        return hashlib.file_digest(stream, "sha256").hexdigest()


def require(value, message):
    if not value:
        raise ValueError(message)


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    for name in ("runtime", "platform-receipt", "adapter", "model", "synthetic", "image", "output"):
        parser.add_argument("--" + name, required=True, type=Path)
    args = parser.parse_args()
    expected_adapter = "00c6f713e57ea3e71cfce269e1b449fd7a0c0058160a17fd55d88f49a2f07930"
    require(sha(args.adapter) == expected_adapter, "exact corrected output-bound adapter")
    require(not args.output.exists(), "replay receipt must be new")
    release = json.loads(args.platform_receipt.read_text())
    runtime = args.runtime.resolve()
    artifact = next(a for a in release["artifacts"] if a["name"] == runtime.name)
    require(release["source_dirty"] is False and sha(runtime) == artifact["sha256"]
            and runtime.stat().st_size == artifact["bytes"], "exact native release")
    model = args.synthetic / "MobileClip2.astmodel"
    old = json.loads((args.synthetic / "qualification.json").read_text())
    image = json.loads((args.image / "qualification.json").read_text())
    require(sha(model) == old["packages"]["model"]["sha256"] == image["packages"]["model"]["sha256"],
            "single existing model package")
    require(sha(args.model) == "13d20ebfa8a8f63890eb2727fe4dc63009ff970f43e0f7d9d2ed999659f70c8a",
            "exact original ONNX model")
    spec = importlib.util.spec_from_file_location("asterion.external_onnx_qualified", args.adapter)
    module = importlib.util.module_from_spec(spec)
    sys.modules[spec.name] = module
    spec.loader.exec_module(module)
    import numpy as np
    import onnxruntime as ort
    options = ort.SessionOptions()
    options.intra_op_num_threads = options.inter_op_num_threads = 1
    options.execution_mode = ort.ExecutionMode.ORT_SEQUENTIAL
    direct = ort.InferenceSession(str(args.model), sess_options=options, providers=["CPUExecutionProvider"])
    direct.disable_fallback()
    require(direct.get_providers() == ["CPUExecutionProvider"], "exact original CPU provider")

    def stats(array):
        require(np.isfinite(array).all(), "finite observed tensor")
        return {"min": float(array.min()), "max": float(array.max()),
                "l2Norm": float(np.linalg.norm(array.astype(np.float64))),
                "shape": list(array.shape), "dtype": str(array.dtype),
                "sha256": hashlib.sha256(array.tobytes()).hexdigest()}

    checks = {}
    preserved = {str(model): sha(model), str(args.model): sha(args.model),
                 str(runtime): sha(runtime), str(args.adapter): sha(args.adapter)}
    for name, folder, report in (("synthetic", args.synthetic, old), ("publisherImage", args.image, image)):
        document = folder / report["packages"]["result"]["file"]
        identity = report["packages"]["result"]["id"]
        require(sha(document) == report["packages"]["result"]["sha256"], "existing result document pin")
        preserved[str(document)] = sha(document)
        with NativeModel(runtime, document, dependencies=[model]) as rpc:
            require(rpc.initial["revision"] == report["packages"]["result"]["revision"], "final head pin")
            values = array_for_tensor(rpc, rpc.ask("tensorDescribe", address=identity + "/Input"))
            saved = array_for_tensor(rpc, rpc.ask("tensorDescribe", address=identity + "/ImageEmbeds"))
        typed = {"values": values, "shape": list(values.shape), "dtype": "f32le",
                 "interface": "vision/mobileclip2-pixel-values-v1"}
        expected = direct.run(["image_embeds"], {"pixel_values": values})[0]
        backend = module.ExternalONNX(runtime, document, "MobileClip2/Model", dependencies=[model])
        actual, first = backend.run({"pixel_values": typed})
        reopened = module.ExternalONNX(runtime, document, "MobileClip2/Model", dependencies=[model])
        replay, replay_receipt = reopened.run({"pixel_values": typed})
        require(np.array_equal(expected, saved) and np.array_equal(actual["image_embeds"], saved)
                and np.array_equal(replay["image_embeds"], saved), "corrected adapter/direct/saved/reopen parity")
        result = {"documentSha256": preserved[str(document)], "documentRevision": report["packages"]["result"]["revision"],
                  "input": stats(values), "rawOutput": stats(saved), "first": first, "reopened": replay_receipt,
                  "originalDirectAndPersistedBitwiseEqual": True, "finalHeadReopenBitwiseEqual": True}
        if name == "publisherImage":
            changed = values[..., ::-1].copy()
            typed = dict(typed, values=changed)
            expected_flip = direct.run(["image_embeds"], {"pixel_values": changed})[0]
            flipped, flip_receipt = backend.run({"pixel_values": typed})
            require(np.array_equal(flipped["image_embeds"], expected_flip), "corrected flipped-input original parity")
            result["horizontalFlip"] = {"input": stats(changed), "rawOutput": stats(expected_flip),
                "maxAbsoluteOutputDifference": float(np.max(np.abs(saved - expected_flip))),
                "originalDirectBitwiseEqual": True, "receipt": flip_receipt}
        checks[name] = result
    require(all(sha(path) == digest for path, digest in preserved.items()), "immutable source preservation")
    result = {"schema": "asterion/pretrained-bounded-adapter-replay/v1", "status": "passed",
        "runtime": {"sourceRevision": release["source_revision"], "sha256": sha(runtime), "sourceDirty": False},
        "adapter": {"sourceCommit": "60512157e8d9a05cea50aeff4d2d40dfad0770bc", "sha256": expected_adapter,
                    "outputAllocation": "native-contract bound ORT IO binding"},
        "harnessSha256": sha(__file__), "nativeModelAdapterSha256": sha(sys.modules[NativeModel.__module__].__file__),
        "optionalBackend": {"onnxruntimeVersion": ort.__version__, "numpyVersion": np.__version__,
                            "provider": "CPUExecutionProvider", "threads": 1},
        "modelPackageSha256": sha(model), "checks": checks, "allSourcesUnchanged": True,
        "modelPackagesCreated": 0, "resultDocumentsCreated": 0, "embeddingNormalizationApplied": False,
        "scope": "raw numerical compatibility and corrected allocation behavior; no semantic or artistic quality judgment",
        "approvedAstraModelInventory": False, "ownerAcceptance": "not-established"}
    args.output.write_text(json.dumps(result, indent=2, allow_nan=False) + "\n")
    print(json.dumps({"status": "passed", "receipt": str(args.output), "receiptSha256": sha(args.output),
        "adapter": result["adapter"], "stats": {k: {"input": v["input"], "rawOutput": v["rawOutput"]} for k,v in checks.items()},
        "allSourcesUnchanged": True, "modelPackagesCreated": 0}))


if __name__ == "__main__":
    main()
