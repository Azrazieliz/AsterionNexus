#!/usr/bin/env python3
"""Restore the original Core subject detector and execute its actual ONNX graph."""
import hashlib
import json
from pathlib import Path
import urllib.request

import numpy as np
import onnxruntime as ort

ROOT = Path(__file__).resolve().parents[1]
ASSET = ROOT / "fusion/src/main/assets/bundled_anime_person_v11_n.onnx"
REPO = "deepghs/anime_person_detection"
REV = "c594ec7348c100540b46872866597f5247ad248a"
FILE = "person_detect_v1.1_n/model.onnx"
SHA = "6fcdfc6af18b3a26aca62aad0e00faffbeea23413abf868808d2d98d399999c9"
SIZE = 12102560

def verify(path):
    if not path.is_file() or path.stat().st_size != SIZE:
        return False
    with path.open("rb") as stream:
        return hashlib.file_digest(stream, "sha256").hexdigest() == SHA

def main():
    ASSET.parent.mkdir(parents=True, exist_ok=True)
    part = ASSET.with_suffix(".onnx.part")
    try:
        if not verify(ASSET):
            url = f"https://huggingface.co/{REPO}/resolve/{REV}/{FILE}"
            with urllib.request.urlopen(url, timeout=90) as source, part.open("wb") as target:
                count = 0
                while chunk := source.read(1024 * 1024):
                    count += len(chunk)
                    if count > SIZE:
                        raise ValueError("Detector payload exceeds pinned size")
                    target.write(chunk)
            if not verify(part):
                raise ValueError("Detector SHA-256 or size differs from original Core")
            part.replace(ASSET)
        opts = ort.SessionOptions()
        opts.intra_op_num_threads = 2
        session = ort.InferenceSession(str(ASSET), sess_options=opts, providers=["CPUExecutionProvider"])
        inputs, outputs = session.get_inputs(), session.get_outputs()
        assert len(inputs) == len(outputs) == 1
        assert inputs[0].shape == [1, 3, 640, 640] and inputs[0].type == "tensor(float)"
        blank = np.full((1, 3, 640, 640), 114 / 255, dtype=np.float32)
        pattern = blank.copy()
        pattern[:, :, 100:530, 180:460] = 0.9
        pattern[:, 0, 100:310, 180:460] = 0.1
        def infer(image):
            result, = session.run(None, {inputs[0].name: image})
            assert result.ndim == 3 and result.shape[0] == 1 and np.isfinite(result).all()
            assert result.shape[1] == 5 or result.shape[2] == 5
            values = result[0] if result.shape[1] == 5 else result[0].T
            assert 0 < values.shape[1] <= 100000
            assert values[4].min() >= -1e-6 and values[4].max() <= 1 + 1e-6
            return values
        a, b = infer(blank), infer(pattern)
        assert a.shape == b.shape
        delta = float(np.max(np.abs(a-b)))
        assert delta > 1e-6, "Detector output must depend on input pixels"
        receipt = {"status": "passed", "repository": REPO, "revision": REV,
                   "sha256": SHA, "bytes": SIZE, "output_shape": list(a.shape),
                   "max_pixel_response_delta": delta,
                   "scope": "CPU graph and synthetic input only; no real-image accuracy claim"}
        (ROOT / "nexus_subject_detector_smoke.json").write_text(json.dumps(receipt, indent=2))
        print(json.dumps(receipt, indent=2))
    finally:
        part.unlink(missing_ok=True)

if __name__ == "__main__":
    main()
