#!/usr/bin/env python3
"""Pin the upstream-equivalent TransNetV2 ONNX release and run actual inference."""
import hashlib
import json
import pathlib
import urllib.request
import numpy as np
import onnx
import onnxruntime as ort

ROOT=pathlib.Path(__file__).resolve().parents[1]
OUT=ROOT/"app/src/main/assets/video-models/transnetv2.onnx"
URL="https://github.com/compilons/videosteno-models/releases/download/transnetv2-v1/transnetv2.onnx"
SHA="43d4e5c404c8ae06f8cb5a196c13bebf739381d432ddb6bd2d9d3a488e77b436"
SIZE=31254511

def verify(p):
    if not p.is_file() or p.stat().st_size!=SIZE:
        return False
    with p.open("rb") as f:
        return hashlib.file_digest(f,"sha256").hexdigest()==SHA

def main():
    OUT.parent.mkdir(parents=True,exist_ok=True)
    part=OUT.with_suffix(".part")
    try:
        if not verify(OUT):
            request=urllib.request.Request(URL,headers={"User-Agent":"AsterionNexus-model-preparation"})
            with urllib.request.urlopen(request,timeout=120) as src,part.open("wb") as dst:
                total=0
                while chunk:=src.read(1024*1024):
                    total+=len(chunk)
                    assert total<=SIZE
                    dst.write(chunk)
            assert verify(part),"TransNetV2 upstream checksum mismatch"
            part.replace(OUT)
        onnx.checker.check_model(str(OUT))
        options=ort.SessionOptions()
        options.intra_op_num_threads=2
        session=ort.InferenceSession(str(OUT),sess_options=options,providers=["CPUExecutionProvider"])
        inputs=session.get_inputs()
        assert len(inputs)==1 and inputs[0].name=="frames"
        assert inputs[0].type=="tensor(uint8)" and inputs[0].shape==[1,100,27,48,3]
        names=["single_frame_predictions","all_frame_predictions"]
        assert {o.name for o in session.get_outputs()}==set(names)
        rng=np.random.default_rng(42)
        image=rng.integers(0,256,(27,48,3),dtype=np.uint8)
        static=np.broadcast_to(image,(1,100,27,48,3)).copy()
        cut=static.copy()
        cut[:,50:]=255-image
        def infer(frames):
            values=session.run(names,{"frames":frames})
            assert all(x.shape==(1,100,1) and np.isfinite(x).all() for x in values)
            return [1/(1+np.exp(-np.clip(x.reshape(-1),-80,80))) for x in values]
        base,transition=infer(static),infer(cut)
        peak=int(np.argmax(transition[0][25:75]))+25
        assert abs(peak-49)<=2 and transition[0][peak]>.5, (peak,float(transition[0][peak]))
        assert float(np.max(base[0][25:75]))<float(transition[0][peak])
        metadata={"model_id":"asterion-nexus-transnetv2","sha256":SHA,"bytes":SIZE,
                  "source":"https://github.com/soCzech/TransNetV2",
                  "source_commit":"85cef72af9a916bdfd7cc94a670c9cdfbf12d1ed",
                  "export":"compilons/videosteno-models/transnetv2-v1","license":"MIT",
                  "reference_smoke_passed":True,"hard_cut_frame":peak,"hard_cut_probability":float(transition[0][peak]),
                  "static_max_probability":float(np.max(base[0][25:75])),"device_certified":False}
        (OUT.parent/"transnetv2.json").write_text(json.dumps(metadata,indent=2))
        (ROOT/"nexus_transnetv2_smoke.json").write_text(json.dumps(metadata,indent=2))
        print(json.dumps(metadata,indent=2))
    finally:
        part.unlink(missing_ok=True)

if __name__=="__main__":
    main()
