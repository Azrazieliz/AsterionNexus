#!/usr/bin/env python3
"""Nexus-only Korean recognizer: retain Core models and CJK OCR unchanged."""
import json
import pathlib
import tempfile
import zipfile
import math
import numpy as np
import onnxruntime as ort
from PIL import Image, ImageDraw, ImageFont
from huggingface_hub import HfApi
from prepare_nexus_ocr import ROOT, REPO, REV, FONT, digest, verified_download, normalize_graph, tensor

FILES = {"det.onnx": "ch_PP-OCRv5_mobile_det.onnx",
         "rec.onnx": "korean_PP-OCRv5_rec_mobile_infer.onnx",
         "dict.txt": "ppocrv5_korean_dict.txt"}
OUT = ROOT / "fusion/src/main/assets/bundled_ppocrv5_korean.zip"

def recognize(rec, image, labels, height):
    width = min(320, max(1, math.ceil(image.width * height / image.height)))
    x = np.zeros((1, 3, height, 320), dtype=np.float32)
    x[:, :, :, :width] = tensor(image.resize((width, height), Image.Resampling.BILINEAR), [.5]*3, [.5]*3)
    y = rec.run(None, {"x": x})[0]
    assert y.ndim == 3 and y.shape[-1] == len(labels) and np.isfinite(y).all()
    result, previous = [], 0
    for i in np.argmax(y[0], axis=-1):
        if i and i != previous:
            result.append(labels[i])
        previous = i
    return "".join(result)

def main():
    info = HfApi().model_info(REPO, revision=REV, files_metadata=True)
    assert info.sha == REV
    remote = {x.rfilename: x for x in info.siblings}
    with tempfile.TemporaryDirectory() as work:
        work = pathlib.Path(work)
        source_hashes = {}
        for local, name in FILES.items():
            source = verified_download(name, remote[name])
            source_hashes[name] = digest(source)
            if local.endswith(".onnx"):
                normalize_graph(source, work / local)
            else:
                (work / local).write_bytes(source.read_bytes())
        chars = (work / "dict.txt").read_text(encoding="utf-8-sig").splitlines()
        assert 1000 < len(chars) < 20000 and all(chars)
        opts = ort.SessionOptions()
        opts.intra_op_num_threads = 2
        det = ort.InferenceSession(str(work / "det.onnx"), sess_options=opts, providers=["CPUExecutionProvider"])
        rec = ort.InferenceSession(str(work / "rec.onnx"), sess_options=opts, providers=["CPUExecutionProvider"])
        shape = rec.get_inputs()[0].shape
        assert len(shape) == 4 and shape[1] == 3
        height = shape[2] if isinstance(shape[2], int) else 48
        assert height in (32, 48, 64)
        labels = [""] + chars + [" "]
        evidence = []
        for expected in ("오늘은 비가 옵니다", "나는 책을 읽습니다"):
            im = Image.new("RGB", (480, 96), "white")
            ImageDraw.Draw(im).text((12, 14), expected, font=ImageFont.truetype(FONT, 40, index=1), fill="black")
            d = det.run(None, {"x": tensor(im, [.485,.456,.406], [.229,.224,.225])})[0]
            assert d.ndim == 4 and d.shape[1] == 1 and np.isfinite(d).all()
            ys,xs = np.where(d[0,0] > .3)
            assert len(xs) > 0
            h,w = d.shape[-2:]
            box = (max(0,int(xs.min()*480/w)-8),max(0,int(ys.min()*96/h)-8),
                   min(480,int((xs.max()+1)*480/w)+8),min(96,int((ys.max()+1)*96/h)+8))
            actual = recognize(rec, im.crop(box), labels, height)
            print(expected, repr(actual), flush=True)
            assert actual.replace(" ","") == expected.replace(" ",""), (expected, actual)
            evidence.append({"expected":expected,"actual":actual,"detected_bounds":box})
        metadata = {"model_id":"asterion-ppocrv5-korean","source_repository":REPO,
                    "source_revision":REV,"license":"Apache-2.0","source_sha256":source_hashes,
                    "height":height,"class_count":len(labels),"reference_smoke":evidence,
                    "device_certified":False,"artifact_sha256":{n:digest(work/n) for n in FILES}}
        (work/"metadata.json").write_text(json.dumps(metadata,ensure_ascii=False,indent=2))
        OUT.parent.mkdir(parents=True,exist_ok=True)
        with zipfile.ZipFile(OUT,"w",compression=zipfile.ZIP_DEFLATED) as z:
            for n in (*FILES,"metadata.json"):
                z.write(work/n,n)
        (ROOT/"nexus_korean_ocr_smoke.json").write_text(json.dumps({**metadata,"bundle_sha256":digest(OUT)},ensure_ascii=False,indent=2))

if __name__ == "__main__":
    main()
