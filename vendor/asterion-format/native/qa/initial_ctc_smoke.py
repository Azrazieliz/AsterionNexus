"""Run a neutral three-frame CTC case through the real signed Files JNI ABI.

Usage: python native/qa/initial_ctc_smoke.py <directory holding libasterion_store>
No audio, package materialization, owner corpus, or production trust is used.
"""
from pathlib import Path
import math
import shutil
import subprocess
import sys
import tempfile
import json
from initial_acquisition_smoke import fixture, retain, reopen, run, ROOT


def request():
    value = fixture("E06", steps=4, checkpoint=1)
    prop = value["proposal"]
    arch = prop["architecture"]
    arch["limits"].update(maximum_tensor_elements=16, maximum_parameters=3, maximum_total_elements=64)
    arch["parameters"]["weight"]["shape"] = [3, 1]
    model = arch["programs"]["fit"]
    model["parameters"]["weight"]["shape"] = [3, 1]
    model["inputs"]["x"]["shape"] = [1, 3, 1]
    model["nodes"][0]["shape"] = [1, 3, 3]
    stage = prop["acquisition"]["stages"][0]
    stage["objectives"][0] = dict(kind="ctc", output="prediction", target="target", weight=1)
    value["samples"][0]["fields"].update(
        input=dict(dtype="f32le", shape=[1, 3, 1], values=[1, 1, 1]),
        target=dict(dtype="f32le", shape=[1, 4], values=[3, 2, 1, 1]),
    )
    return value


def main():
    library = Path(sys.argv[1]).resolve(strict=True)
    source = Path(__file__).resolve().parents[1]
    with tempfile.TemporaryDirectory() as work:
        root = Path(work)
        compiler = ["javac"] if shutil.which("javac") else ["java", "-m", "jdk.compiler/com.sun.tools.javac.Main"]
        subprocess.run(compiler + ["-source", "8", "-target", "8", "-d", str(root),
                        str(source / "android/src/org/asterion/runtime/InitialAcquisition.java"),
                        str(source / "qa/InitialAcquisitionSmoke.java")], check=True)

        def encode(value):
            return json.dumps(value, separators=(",", ":"), sort_keys=True).encode()

        inline = run(root, library, encode(request()), "ctc-inline", 4)
        stored_request = request()
        stored = retain(root, stored_request)
        paged = run(root, library, encode(stored_request), "ctc-stored", 4, stored)
        # With zero logits, only [1, blank, 1] collapses to [1,1] at T=3.
        # PyTorch's reference mean normalizes by the two actual phones.
        for records in [inline, paged]:
            losses = [item["last"]["loss"] for item in records]
            assert math.isclose(losses[0], 1.5 * math.log(3), rel_tol=1e-8), losses
            assert all(a > b > 0 for a, b in zip(losses, losses[1:])), losses
            for index, result in enumerate(records):
                assert result["last"]["sample"] == 0 and result["last"]["evidence"] == [ROOT]
                assert result["checkpoint"]["cursors"] == {"stage-0": index + 1}
                assert result["movedParameters"] == ["weight"]
        for direct, native in zip(inline, paged):
            parameter = native["checkpoint"]["parameters"]["weight"]
            assert native["tensorSha256"] == direct["tensorSha256"]
            for field in ("tensor", "first", "second"):
                retained = reopen(stored, parameter[field])
                expected = bytes(direct["checkpoint"]["parameters"]["weight"][field]["bytes"]["nativeBytes"])
                assert retained == expected, field
        print("PASS E06 neutral CTC: analytic loss, four signed inline + four stored checkpoints, exact readback")


if __name__ == "__main__":
    main()
