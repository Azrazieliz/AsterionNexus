"""Fresh signed application-private E05 + E07 JNI proof, never product data.

Run after the integrated native build: python3 native/qa/initial_resolver_binding_smoke.py
<directory containing libasterion_store> <org.json host jar>. Uses the signed
job path and native training kernels, but only tiny engineering observations
and ephemeral keys. Nothing from this run is eligible for delivery.
"""
from hashlib import sha256
from pathlib import Path
from tempfile import TemporaryDirectory
from uuid import uuid4
import math
import os
import shutil
import subprocess
import sys

import numpy as np

NATIVE = Path(__file__).resolve().parents[1]
ROOT = NATIVE.parent
sys.path[:0] = [str(ROOT), str(ROOT / "tests")]
from asterion.owned.bootstrap_writing import writing_proposal, writing_samples
from asterion.owned.contracts import canonical
from asterion.owned.flow_objective import flow_training_coordinates
from test_bootstrap_sound import SoundBootstrapTest
from test_bootstrap_writing import selected


def materialize(root, role, proposal, originals, samples):
    job = str(uuid4())
    spans = root / "nexus-creator-components" / job / "spans"
    spans.mkdir(parents=True)
    index = []
    for sample in samples:
        raw = canonical(sample)
        digest = sha256(raw).hexdigest()
        (spans / f"sample-{digest}.json").write_bytes(raw)
        index.append(dict(stage=sample["stage"], evidence=sample["evidence"],
                          sampleSha256=digest, sampleBytes=len(raw)))
    authority = dict(partition="construction", learningAllowed=True, sealedTruth=False,
                     originals=originals, maximumStorageBytes=512 << 20)
    request = dict(schema="asterion.initial-native-acquisition/2", job=job, profile=role,
                   authority=authority, proposal=proposal, samples=index)
    (spans.parent / "request.json").write_bytes(canonical(request))
    return spans


def field(values, *, index=False):
    arr = np.asarray(values, dtype="<i4" if index else "<f4")
    return dict(shape=list(arr.shape), dtype="int32" if index else "f32le", values=arr.flatten().tolist())


def synthetic_sound(proposal, wave, source):
    for ordinal, stage in enumerate(proposal["acquisition"]["stages"]):
        graph = proposal["architecture"]["programs"][stage["entry"]]
        fields = {}
        for key, desc in graph["inputs"].items():
            shape = desc["shape"]
            if key in {"brief_tokens", "score_tokens", "tokens", "form", "labels"}:
                fields[key] = field((np.arange(math.prod(shape)) % 32 + 16).reshape(shape), index=True)
            elif key == "media":
                fields[key] = field(wave)
            elif key == "time":
                fields[key] = field([.35])
            elif key == "state":
                # Numerical coordinates for an engineering probe, not an acquired codec.
                state, velocity = flow_training_coordinates(wave[:, :, ::2], wave[:, :, 1::2], np.float32(.35))
                fields[key], fields["target_velocity"] = field(state), field(velocity)
            elif key == "adjacency":
                fields[key] = field([[[.7, .3], [.1, .9]]])
            elif key == "fields":
                fields[key] = field(wave.reshape(shape))
            elif key == "valid":
                fields[key] = field([[1, 1]])
        if graph["entry"] == "sequence":
            fields["targets"] = field([[17, 18, 19, 20, 21, 22, 23, 2]])
        if stage["corpus"] == "audio-continuation":
            fields["prefix"] = field(wave[:, :, :4])
            fields["boundary_delta"] = field(np.diff(wave[:, :, 2:6], axis=2))
        yield dict(stage=f"stage-{ordinal}", evidence=[source], fields=fields)


def prepare(root):
    sound = SoundBootstrapTest()
    sound.setUp()
    wave = np.array([[[math.sin(i * .25 + c) * .5 for i in range(16)] for c in range(2)]], "<f4")
    digest = sha256(wave.tobytes()).hexdigest()
    target = materialize(root, "E05", sound.proposal, [digest], synthetic_sound(sound.proposal, wave, digest))
    spec, args, assets, originals, examples = selected()
    writing = writing_proposal(spec, assets, **args)
    pages = writing_samples(writing, originals, examples, approval_binding=args["approval_binding"])
    resolver = materialize(root, "E07", writing, [sha256(v).hexdigest() for v in originals.values()], pages)
    return target, resolver


def main():
    if len(sys.argv) != 3:
        raise SystemExit("Pass the integrated JNI library directory and the org.json host jar")
    library, jar = map(lambda value: Path(value).resolve(strict=True), sys.argv[1:])
    src = NATIVE / "android/src/org/asterion/runtime"
    with TemporaryDirectory(prefix="initial-resolver-") as directory:
        root = Path(directory).resolve()
        target, resolver = prepare(root)
        javac = ["javac"] if shutil.which("javac") else ["java", "-m", "jdk.compiler/com.sun.tools.javac.Main"]
        subprocess.run([*javac, "-source", "8", "-target", "8", "-classpath", jar, "-d", root,
                        src / "InitialAcquisition.java", src / "InitialResolverBinding.java",
                        NATIVE / "qa/InitialResolverBindingSmoke.java"], check=True)
        subprocess.run(["java", "-Xmx220m", f"-Djava.library.path={library}", "-cp", f"{root}{os.pathsep}{jar}",
                        "InitialResolverBindingSmoke", "--synthetic", target, resolver], check=True)


if __name__ == "__main__":
    main()
