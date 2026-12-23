"""Numerical and signature regression over the actual JNI library, no package or owner inputs.

Run after cargo build --locked --lib; pass the directory containing the native
library. Only an ephemeral key and artificial scalar observations are used.
"""
from pathlib import Path
from copy import deepcopy
import hashlib
import json
import math
import shutil
import struct
import subprocess
import sys
import tempfile


NATIVE = Path(__file__).resolve().parents[1]
ROOT = hashlib.sha256(b"synthetic-regression-data-only").hexdigest()


def fixture(profile, steps=4, checkpoint=2):
    parameter = dict(shape=[1, 1], trainable=True, dtype="f32le", initializer=dict(kind="constant", value=0))
    graph = dict(version=1, origin="asterion-developed", parameters={"weight": {"shape": [1, 1]}},
                 inputs={"x": {"shape": [1, 1], "dtype": "f32le"}},
                 nodes=[dict(id="out", op="linear", inputs=["x", "weight"], shape=[1, 1], attrs={})],
                 outputs={"prediction": "out"})
    port = dict(semantic_id="regression", native_type="tensor", schema_revision="1")
    boundary = dict(owner_revision="self", numeric_policy="strict-reference-v1", effects=[],
                    inputs={"x": port}, outputs={"prediction": port})
    topology = dict(version=1, kind="native-graph", profile=profile, source={"scope": "regression"},
                    limits=dict(maximum_nodes=2, maximum_parameters=2,
                                maximum_tensor_elements=8, maximum_total_elements=32),
                    parameters={"weight": parameter}, programs={"fit": graph}, boundaries={"fit": boundary})
    objective = dict(kind="mse", output="prediction", target="target", weight=1)
    stage = dict(corpus="synthetic", weight=1, entry="fit", inputs={"x": "input"}, objectives=[objective])
    policy = dict(seed=7, steps=steps, checkpoint_every=checkpoint, learning_rate=0.01,
                  weight_decay=0, gradient_clip=1, stages=[stage], device="cpu", maximum_sample_bytes=1024)
    sample = dict(stage="stage-0", evidence=[ROOT],
                  fields={"input": dict(dtype="f32le", shape=[1, 1], values=[1]),
                          "target": dict(dtype="f32le", shape=[1, 1], values=[2])})
    return dict(schema="asterion.initial-native-acquisition/1", job="47a63cb3-cc8b-467f-af65-5dc9132ec5b9",
                profile=profile, authority=dict(partition="construction", learningAllowed=True,
                                               sealedTruth=False, originals=[ROOT]),
                proposal=dict(architecture=topology, acquisition=policy), samples=[sample])


def run(root, library, request, name, slices, store=None):
    path = root / (name + ".json")
    path.write_bytes(request)
    output = root / name
    subprocess.run(["java", "-Djava.library.path=" + str(library), "-cp", str(root),
                    "InitialAcquisitionSmoke", str(path), str(output), str(slices)] +
                   ([str(store), str(json.loads(request)["authority"]["maximumStorageBytes"])]
                    if store else []), check=True)
    prior = None
    results = []
    for index in range(slices):
        body = (output / (str(index) + ".json")).read_bytes()
        result = json.loads(body)
        assert result["schema"] == "asterion.initial-native-progress/" + ("2" if store else "1")
        if store:
            assert result["storage"] == "native-spans"
            assert result["bytesRead"] > 0 and result["bytesWritten"] >= 0
        assert result["requestSha256"] == hashlib.sha256(request).hexdigest()
        assert result["previousSha256"] == prior
        assert result["complete"] is (index + 1 == slices)
        assert result["acquisitionPerformed"] and result["phase"] == "private-component-acquisition"
        assert not any(result[k] for k in ("qualityVerified", "sealedTruthConsumed", "accepted",
                                           "packageCreated", "canonicalWrite"))
        prior = hashlib.sha256(body).hexdigest()
        results.append(result)
    return results


def retain(root, request):
    store = root / "nexus-creator-components" / request["job"] / "spans"
    store.mkdir(parents=True)
    request["schema"] = "asterion.initial-native-acquisition/2"
    request["authority"]["maximumStorageBytes"] = 128 << 20
    index = []
    for row in request["samples"]:
        raw = json.dumps(row, separators=(",", ":"), sort_keys=True).encode()
        digest = hashlib.sha256(raw).hexdigest()
        (store / ("sample-" + digest + ".json")).write_bytes(raw)
        index.append(dict(stage=row["stage"], evidence=row["evidence"], sampleSha256=digest, sampleBytes=len(raw)))
    request["samples"] = index
    return store


def reopen(store, descriptor):
    parts = []
    for part in descriptor["nativeSpans"]:
        raw = (store / ("acquisition-span-" + part["sha256"])).read_bytes()
        assert len(raw) == part["bytes"] and hashlib.sha256(raw).hexdigest() == part["sha256"]
        parts.append(raw)
    combined = b"".join(parts)
    assert len(combined) == descriptor["bytes"] and hashlib.sha256(combined).hexdigest() == descriptor["sha256"]
    return combined


def main():
    if not __debug__:
        raise RuntimeError("Run numerical checks without -O")
    library = Path(sys.argv[1]).resolve(strict=True)
    with tempfile.TemporaryDirectory() as work:
        root = Path(work)
        compiler = ["javac"] if shutil.which("javac") else ["java", "-m", "jdk.compiler/com.sun.tools.javac.Main"]
        subprocess.run(compiler + ["-source", "8", "-target", "8", "-d", str(root),
                        str(NATIVE / "android/src/org/asterion/runtime/InitialAcquisition.java"),
                        str(NATIVE / "qa/InitialAcquisitionSmoke.java")], check=True)

        def encode(request):
            return json.dumps(request, separators=(",", ":"), sort_keys=True).encode()

        for profile in ("E01", "E09"):
            first, final = run(root, library, encode(fixture(profile)), profile, 2)
            direct, = run(root, library, encode(fixture(profile, checkpoint=4)), profile + "direct", 1)
            assert first["profile"] == final["profile"] == profile
            assert first["checkpoint"]["step"] == 2 and final["checkpoint"]["step"] == 4
            assert first["last"]["loss"] > final["last"]["loss"] > 0
            assert final["gradientMovement"] and final["movedParameters"] == ["weight"]
            assert final["checkpoint"]["parameters"] == direct["checkpoint"]["parameters"]
            row = final["checkpoint"]["parameters"]["weight"]
            assert row["acquisition"]["updates"] == 4 and row["acquisition"]["evidence"] == [ROOT]
            assert row["acquisition"]["objectives"]
            raw = bytes(row["tensor"]["bytes"]["nativeBytes"])
            assert hashlib.sha256(raw).hexdigest() == final["tensorSha256"]["weight"]
            # With unit clipping, each gradient is -1. Bias-corrected AdamW
            # with zero decay advances by 0.01/(1+epsilon) per update.
            assert math.isclose(struct.unpack("<f", raw)[0], 4 * 0.01 / (1 + 1e-8), rel_tol=1e-6)

        stored = fixture("E09")
        journal = retain(root / "stored", stored)
        _, disk = run(root, library, encode(stored), "stored-results", 2, journal)
        for key in ("tensor", "first", "second"):
            assert reopen(journal, disk["checkpoint"]["parameters"]["weight"][key]) == bytes(row[key]["bytes"]["nativeBytes"])

        # A streamed receipt names the zero-based stage-local sample,
        # not an edge index, the absolute optimizer step, or a ZIP row.
        # Interleaved rows, distinct evidence, unequal weights and wrapping
        # exercise partial, resumed and final short checkpoint windows.
        for profile in ("E07", "E09"):
            weighted = fixture(profile, steps=9, checkpoint=2)
            stages = weighted["proposal"]["acquisition"]["stages"]
            stages.append(deepcopy(stages[0]))
            stages[0]["weight"] = 2
            row = weighted["samples"].pop()
            evidence = [hashlib.sha256(f"synthetic-{profile}-{i}".encode()).hexdigest() for i in range(5)]
            weighted["authority"]["originals"] = evidence
            for i, original in enumerate(evidence):
                sample = deepcopy(row)
                sample["stage"] = f"stage-{i % 2}"
                sample["evidence"] = [original]
                sample["fields"]["target"]["values"] = [i + 1]
                weighted["samples"].append(sample)
            direct = run(root, library, encode(weighted), profile + "-direct", 5)
            journal = retain(root / (profile + "-pages"), weighted)
            streamed = run(root, library, encode(weighted), profile + "-streamed", 5, journal)
            expected = [(2, 0, 1, 2), (3, 1, 2, 4), (4, 2, 1, 3), (6, 2, 2, 4), (6, 3, 0, 1)]
            for inline, retained, (a, b, ordinal, index) in zip(direct, streamed, expected):
                assert inline["last"] == retained["last"]
                assert inline["tensorSha256"] == retained["tensorSha256"]
                assert retained["checkpoint"]["cursors"] == {"stage-0": a, "stage-1": b}
                assert retained["last"]["stage"] == f"stage-{index % 2}"
                assert retained["last"]["sample"] == ordinal
                assert retained["last"]["evidence"] == [evidence[index]]

        # Larger than both inline limits: the signed index and proof stay
        # small while exact optimizer bytes and original samples live outside.
        large = fixture("E03", steps=2, checkpoint=1)
        plan = large["proposal"]
        topology = plan["architecture"]
        topology["limits"].update(maximum_tensor_elements=100000, maximum_total_elements=110000)
        topology["parameters"]["weight"]["shape"] = [96, 1024]
        graph = topology["programs"]["fit"]
        graph["parameters"]["weight"]["shape"] = [96, 1024]
        graph["inputs"]["x"]["shape"] = [1, 1024]
        graph["nodes"][0]["shape"] = [1, 96]
        plan["acquisition"]["maximum_sample_bytes"] = 8192
        large["samples"] = [dict(stage="stage-0", evidence=[ROOT], fields={
            "input": dict(dtype="f32le", shape=[1, 1024], values=[1 / (2 + i)] * 1024),
            "target": dict(dtype="f32le", shape=[1, 96], values=[2] * 96)}) for i in range(80)]
        journal = retain(root / "large", large)
        assert sum(ref["sampleBytes"] for ref in large["samples"]) > 1 << 20
        first, disk = run(root, library, encode(large), "large-results", 2, journal)
        assert first["checkpoint"]["step"] == 1 and disk["checkpoint"]["step"] == 2
        assert disk["parameterElements"] == 96 * 1024 and disk["gradientMovement"]
        assert len(json.dumps(disk)) < 1 << 16
        for key, width in (("tensor", 4), ("first", 8), ("second", 8)):
            raw = reopen(journal, disk["checkpoint"]["parameters"]["weight"][key])
            assert len(raw) == width * disk["parameterElements"]

        zero = fixture("E05", checkpoint=4)
        zero["samples"][0]["fields"]["target"]["values"] = [0]
        result, = run(root, library, encode(zero), "stationary", 1)
        assert not result["movedParameters"] and result["gradientMovement"] is False
        for key, value in (("learningAllowed", False), ("sealedTruth", True), ("partition", "evaluation"),
                           ("originals", ["a" * 64])):
            bad = fixture("E01")
            bad["authority"][key] = value
            run(root, library, encode(bad), key, 0)
        run(root, library, encode(fixture("K06")), "wrong-family", 0)
        imported = fixture("E07")
        imported["proposal"]["architecture"]["parameters"]["weight"]["acquisition"] = {"updates": 99}
        run(root, library, encode(imported), "invented-lineage", 0)
        duplicate = encode(fixture("E02")).replace(b'"learningAllowed":true', b'"learningAllowed":false,"learningAllowed":true')
        run(root, library, duplicate, "duplicate-key", 0)
        print("PASS: actual signed JNI acquisition, resume, numerical movement and refusal boundaries; no product qualification.")


if __name__ == "__main__":
    main()
