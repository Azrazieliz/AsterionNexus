"""External runtime integration test. No downloaded model or training corpus."""
import json
import numpy as np
import onnxruntime as ort
from asterion.model import infer
from asterion.onnx_backend import compile_projection
from asterion.store import Package
with Package("samples/packages/Projection.astmodel") as p:
    results=[]
    for rev in (p.head("initial"),p.head()):
        raw=compile_projection(p,rev,"linear","adapter")
        runtime=ort.InferenceSession(raw,providers=["CPUExecutionProvider"])
        inputs=[[2,1],[-3,7],[0,0],[.25,.875]]
        expected=[infer(p,rev,"linear",{"interface":"feature-pair/v1","values":x},"adapter")["values"] for x in inputs]
        output=runtime.run(None,{"input":np.array(inputs,dtype=np.float32)})[0]
        np.testing.assert_allclose(output,expected,rtol=1e-6,atol=1e-6)
        results.append(output[0].tolist())
    assert results[0]!=results[1]
    print(json.dumps({"runtime":ort.__version__,"provider":"CPUExecutionProvider","input":[2,1],"initial":results[0],"fitted":results[1],
                      "checkpoints":2,"casesPerCheckpoint":4,"opset":17}))
