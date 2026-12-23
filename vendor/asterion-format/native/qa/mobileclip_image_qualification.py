#!/usr/bin/env python3
"""Qualify explicit publisher-image preprocessing and an existing .astmodel.

No image/model download occurs. The exact existing image, previous native model
qualification receipt and clean runtime must be supplied with their hashes.
Only a new independent result document is created; model/source bytes remain
unchanged. This is inference compatibility, not artistic or owner acceptance.
"""
import argparse
import json
from pathlib import Path
import sys
import tempfile

from mobileclip_qualification import (
    ExternalONNX, INPUT_INTERFACE, MODEL_BYTES, MODEL_SHA256, NativeModel,
    OUTPUT_INTERFACE, SOURCE_REVISION, array_for_tensor, create, package_record,
    record, require, sha, typed,
)


def preprocess(path):
    """The pinned converter maintainer's README recipe, including precision."""
    import numpy as np
    from PIL import Image
    with Image.open(path) as source:
        source_size = source.size
        image = source.convert("RGB")
    w, h = image.size
    scale = 256.0 / min(w, h)
    resized = (int(w * scale), int(h * scale))
    image = image.resize(resized, Image.Resampling.BILINEAR)
    w, h = image.size
    left, top = (w - 256) // 2, (h - 256) // 2
    image = image.crop((left, top, left + 256, top + 256))
    # Keep the maintainer's order: divide float32 pixels first, normalize with
    # Python-list constants (NumPy promotes to float64), then cast to float32.
    values = np.array(image, dtype=np.float32) / 255.0
    values = (values - [0.48145466, 0.4578275, 0.40821073]) / [0.26862954, 0.26130258, 0.27577711]
    values = np.ascontiguousarray(values.transpose(2, 0, 1)[None, ...].astype(np.float32))
    return values, {"sourceSize": list(source_size), "resizedSize": list(resized),
                    "crop": [left, top, left + 256, top + 256], "mode": "RGB",
                    "interpolation": "Pillow Image.Resampling.BILINEAR",
                    "resize": "aspect-preserving shortest edge 256; integer truncation",
                    # Preserve exact decimal constants in structural metadata;
                    # numerical model values travel through typed binary tensors.
                    "normalizationMean": ["0.48145466", "0.4578275", "0.40821073"],
                    "normalizationStd": ["0.26862954", "0.26130258", "0.27577711"],
                    "numericOrder": "float32 pixels / 255; float64 normalization; final float32 NCHW",
                    "source": "https://huggingface.co/felixhrdyn/mobileclip2-s0-onnx/tree/" + SOURCE_REVISION,
                    "readmeSha256": "6a92530ec3ce57ec2fc63a33bf4f0ca4438d52009ae3f7a83d9881c74216cc2d",
                    "embeddingL2Normalization": "not applied; raw model result is preserved"}


def load_tensor(runtime, path, address, model):
    with NativeModel(runtime, path, dependencies=[model]) as rpc:
        return array_for_tensor(rpc, rpc.ask("tensorDescribe", address=address))


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    for name in ("runtime", "platform-receipt", "prior-receipt", "model", "image", "output"):
        parser.add_argument("--" + name, required=True, type=Path)
    parser.add_argument("--prior-receipt-sha256", required=True)
    parser.add_argument("--image-sha256", required=True)
    parser.add_argument("--image-authority", required=True)
    args = parser.parse_args()
    runtime, original, source, prior_path = [p.resolve() for p in
        (args.runtime, args.model, args.image, args.prior_receipt)]
    require(sha(prior_path) == args.prior_receipt_sha256, "prior receipt pin")
    prior = json.loads(prior_path.read_text(encoding="utf-8"))
    require(prior["schema"] == "asterion/pretrained-native-model-qualification/v1", "prior receipt schema")
    model = prior_path.parent / prior["packages"]["model"]["file"]
    previous_document = prior_path.parent / prior["packages"]["result"]["file"]
    require(package_record(runtime, model) == prior["packages"]["model"], "existing model package pin")
    require(package_record(runtime, previous_document) == prior["packages"]["result"], "existing result document pin")
    require(sha(original) == MODEL_SHA256 and original.stat().st_size == MODEL_BYTES, "original model pin")
    require(sha(source) == args.image_sha256, "exact existing reference image pin")
    release = json.loads(args.platform_receipt.read_text(encoding="utf-8"))
    artifacts = [a for a in release["artifacts"] if a["name"] == runtime.name]
    require(release["schema"] == "asterion/native-platform-receipt/v1" and release["source_dirty"] is False
            and len(artifacts) == 1 and artifacts[0]["sha256"] == sha(runtime)
            and artifacts[0]["bytes"] == runtime.stat().st_size, "exact clean native release")
    files = [Path(__file__).resolve(), Path(sys.modules[NativeModel.__module__].__file__),
             Path(sys.modules[ExternalONNX.__module__].__file__),
             Path(sys.modules[create.__module__].__file__)]
    source_hashes = {p.name: sha(p) for p in files}
    output = args.output.resolve()
    require(not output.exists(), "image qualification output must be new")
    output.mkdir(parents=True)

    import numpy as np
    import onnxruntime as ort
    import PIL
    # Also close the previous synthetic qualification's final-head replay gate:
    # load its final persisted input and output, then reopen its model adapter.
    previous_input = load_tensor(runtime, previous_document, "MobileClipQualification/Input", model)
    previous_output = load_tensor(runtime, previous_document, "MobileClipQualification/ImageEmbeds", model)
    old_backend = ExternalONNX(runtime, previous_document, "MobileClip2/Model", dependencies=[model])
    old_out, old_receipt = old_backend.run({"pixel_values": typed(previous_input)})
    require(np.array_equal(old_out["image_embeds"], previous_output), "prior final-document-head replay")

    tensor, preprocessing = preprocess(source)
    require(tensor.shape == (1, 3, 256, 256) and tensor.dtype == np.dtype("<f4")
            and np.isfinite(tensor).all(), "preprocessed image tensor")
    options = ort.SessionOptions()
    options.intra_op_num_threads = options.inter_op_num_threads = 1
    options.execution_mode = ort.ExecutionMode.ORT_SEQUENTIAL
    direct = ort.InferenceSession(str(original), sess_options=options, providers=["CPUExecutionProvider"])
    direct.disable_fallback()
    require(direct.get_providers() == ["CPUExecutionProvider"], "direct CPU provider")
    expected = direct.run(["image_embeds"], {"pixel_values": tensor})[0]
    require(expected.shape == (1, 512) and expected.dtype == np.dtype("<f4")
            and np.isfinite(expected).all(), "direct image output")
    document = output / "MobileClipImageQualification.asterion"
    identity = "MobileClipImageQualification"
    create(runtime, document, identity, "intelligence")
    image_record = {"sha256": args.image_sha256, "bytes": source.stat().st_size,
                    "authority": args.image_authority, "preprocessing": preprocessing}
    with tempfile.TemporaryDirectory(prefix="asterion-image-input-") as temp:
        raw = Path(temp) / "input.f32"
        raw.write_bytes(tensor.tobytes())
        with NativeModel(runtime, document, edit=True, dependencies=[model]) as rpc:
            initial = rpc.ask("author", expected=rpc.initial["revision"],
                dependencies={"MobileClip2": prior["packages"]["model"]["revision"]},
                resources=[{"name": "input", "path": str(raw)}], objects=[
                    record("Input", "model:tensor", {"version": 1, "resource": "input", "shape": [1, 3, 256, 256],
                        "dtype": "f32le", "interface": INPUT_INTERFACE, "sha256": sha(raw)}),
                    record("ImageSource", "core:record", image_record)])
    loaded = load_tensor(runtime, document, identity + "/Input", model)
    require(np.array_equal(loaded, tensor), "native image tensor roundtrip")
    backend = ExternalONNX(runtime, document, "MobileClip2/Model", dependencies=[model])
    actual, first = backend.run({"pixel_values": typed(loaded)})
    repeated, second = backend.run({"pixel_values": typed(loaded)})
    require(np.array_equal(actual["image_embeds"], expected), "image native-export/direct original equality")
    require(np.array_equal(repeated["image_embeds"], expected), "image deterministic repeat")
    changed, changed_receipt = backend.run({"pixel_values": typed(loaded[..., ::-1].copy())})
    delta = float(np.max(np.abs(actual["image_embeds"] - changed["image_embeds"])))
    require(delta > 0, "real image conditioning sensitivity")
    with tempfile.TemporaryDirectory(prefix="asterion-image-output-") as temp:
        raw = Path(temp) / "output.f32"
        raw.write_bytes(actual["image_embeds"].tobytes())
        with NativeModel(runtime, document, edit=True, dependencies=[model]) as rpc:
            final = rpc.ask("author", expected=initial["revision"],
                resources=[{"name": "output", "path": str(raw)}], objects=[
                    record("ImageEmbeds", "model:tensor", {"version": 1, "resource": "output", "shape": [1, 512],
                        "dtype": "f32le", "interface": OUTPUT_INTERFACE, "sha256": sha(raw)}),
                    record("Execution", "core:record", {"receipt": first, "inputRevision": initial["revision"],
                        "input": identity + "/Input", "output": identity + "/ImageEmbeds",
                        "scope": "explicit publisher-image preprocessing and model interoperability"})])
    saved = load_tensor(runtime, document, identity + "/ImageEmbeds", model)
    final_input = load_tensor(runtime, document, identity + "/Input", model)
    final_backend = ExternalONNX(runtime, document, "MobileClip2/Model", dependencies=[model])
    final_output, final_receipt = final_backend.run({"pixel_values": typed(final_input)})
    require(np.array_equal(saved, expected) and np.array_equal(final_output["image_embeds"], saved),
            "final document reloaded input/output and actual reopened inference")
    with NativeModel(runtime, document, dependencies=[model]) as rpc:
        require(rpc.initial["revision"] == final["revision"] and not rpc.initial["manifest"]["embedded"],
                "final independent composition revision")
        require(rpc.ask("object", id="Execution")["value"]["receipt"] == first, "persisted execution provenance")
    require(package_record(runtime, model) == prior["packages"]["model"], "source model package preserved")
    require(package_record(runtime, previous_document) == prior["packages"]["result"], "prior result preserved")
    require(sha(source) == args.image_sha256 and sha(original) == MODEL_SHA256, "original image/model preserved")
    require(sha(runtime) == artifacts[0]["sha256"] and {p.name: sha(p) for p in files} == source_hashes,
            "runtime and qualification sources preserved")
    report = {"schema": "asterion/pretrained-image-qualification/v1", "status": "passed",
        "runtime": {"sourceRevision": release["source_revision"], "sha256": sha(runtime),
                    "releaseReceiptSha256": sha(args.platform_receipt), "sourceDirty": False},
        "qualificationSources": source_hashes, "priorReceiptSha256": args.prior_receipt_sha256,
        "image": image_record, "optionalBackend": {"onnxruntimeVersion": ort.__version__,
            "numpyVersion": np.__version__, "pillowVersion": PIL.__version__, "provider": "CPUExecutionProvider", "threads": 1},
        "packages": {"model": prior["packages"]["model"], "result": package_record(runtime, document)},
        "first": first, "repeated": second, "finalHeadReplay": final_receipt, "priorFinalHeadReplay": old_receipt,
        "variation": {"operation": "horizontal preprocessed image flip", "maxAbsoluteOutputDifference": delta,
                      "inputs": changed_receipt["inputs"], "outputs": changed_receipt["outputs"]},
        "checks": {"explicitPinnedPreprocessing": True, "nativeInputRoundtripBitwiseEqual": True,
            "originalONNXBitwiseEqual": True, "repeatBitwiseEqual": True, "finalHeadReplayBitwiseEqual": True,
            "priorFinalHeadReplayBitwiseEqual": True, "persistedExecutionReceiptEqual": True,
            "sourceImagePreserved": True, "sourceModelPackagePreserved": True, "priorResultPreserved": True,
            "independentModelComposition": True, "noModelDuplication": True},
        "limitations": ["Image embedding compatibility only; no artistic or semantic fidelity judgment",
            "Existing model remains a compatibility specimen, not an approved Astra inventory",
            "Actual image pixels and model weights remain on the authorized PC; no new dataset acquired",
            "No native arbitrary-ONNX execution claim; the backend is explicitly optional CPU ONNX Runtime"],
        "ownerAcceptance": "not-established"}
    report_path = output / "qualification.json"
    report_path.write_text(json.dumps(report, indent=2, allow_nan=False) + "\n", encoding="utf-8")
    print(json.dumps({"status": "passed", "receipt": str(report_path), "receiptSha256": sha(report_path),
        "runtime": report["runtime"], "inputSha256": first["inputs"]["pixel_values"]["sha256"],
        "outputSha256": first["outputs"]["image_embeds"]["sha256"], "checks": report["checks"]}))


if __name__ == "__main__":
    main()
