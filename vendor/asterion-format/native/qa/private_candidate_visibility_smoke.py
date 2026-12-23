"""Host smoke for the true signed writer, using the neutral E07 Genesis fixture.

Usage: private_candidate_visibility_smoke.py <native library> <neutral job directory>
The input directory is the disposable fixture containing request.json, plan.json,
and chunks.bin from initial_genesis_smoke.py. The writer never publishes.
"""
import json
import sys
import tempfile
from hashlib import sha256
from pathlib import Path

from asterion.native_host import NativeLibrary
from asterion.store import Fault
from cryptography.hazmat.primitives.asymmetric.ed25519 import Ed25519PrivateKey


def check(library, fixture):
    fixture = fixture.resolve(strict=True)
    acquired = json.loads((fixture / "request.json").read_bytes())
    plan = json.loads((fixture / "plan.json").read_bytes())
    assert plan["profile"] == acquired["profile"] == "E07"
    pack = fixture / "chunks.bin"
    with pack.open("rb") as source:
        for chunk in plan["chunks"]:
            assert chunk["offset"] == source.tell()
            assert sha256(source.read(chunk["length"])).hexdigest() == chunk["expectedSha256"]
            chunk["path"] = str(pack)
        assert not source.read(1)
    writer = NativeLibrary(library)
    with tempfile.TemporaryDirectory(prefix="asterion-private-stage-") as directory:
        root = Path(directory)
        key = Ed25519PrivateKey.generate()
        signer = root / "ephemeral.key"
        signer.touch(mode=0o600)
        signer.write_bytes(key.private_bytes_raw())
        target, baseline, next_stage = (root / f"{name}.asterion" for name in ("target", "baseline", "candidate"))
        envelope = dict(plan, construct=True, edit=True, maximumCandidateBytes=128 << 20,
                        path=str(target), stagingPath=str(baseline), signingKeyFile=str(signer),
                        trustedKeys={plan["namespace"]: [key.public_key().public_bytes_raw().hex()]},
                        revokedKeys=[], minimumEpochs={}, budget={
                            "work": 4_000_000_000, "read_bytes": 512 << 20, "output_bytes": 128 << 20,
                            "memory_bytes": 1 << 30, "depth": 128, "branches": 500_000,
                        })
        receipt = writer.stage_candidate(envelope)
        assert receipt["candidateFile"] == str(baseline) and receipt["path"] == str(baseline)
        assert receipt["published"] is False
        digest = sha256(baseline.read_bytes()).hexdigest()
        assert digest == receipt["candidateSha256"]
        faulty = dict(envelope, expectedRevision=receipt["revision"], baseFile=str(baseline),
                      stagingPath=str(next_stage), chunks=[dict(plan["chunks"][0], expectedSha256="0" * 64)])
        try:
            writer.stage_candidate(faulty)
        except Fault as problem:
            assert "acquired chunk changed" in str(problem), problem
        else:
            raise AssertionError("Corrupt chunk reached staged candidate")
        assert not next_stage.exists(), "A failed revision exposed the materialized parent"
        assert not target.exists(), "Private stage touched publication target"
        assert sha256(baseline.read_bytes()).hexdigest() == digest, "Retained baseline changed"
        assert not list(root.glob(".asterion-stage-*")), "Scratch candidate was left behind"
    print("Verified native signed baseline, rejected corrupt successor, no stage or target exposed.")


if __name__ == "__main__":
    if len(sys.argv) != 3:
        raise SystemExit(__doc__)
    check(Path(sys.argv[1]), Path(sys.argv[2]))
