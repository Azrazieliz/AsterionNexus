"""Reproduce the neutral dispatch and resolver source constants used on device.

This is a build-time parity check only. No package plan, weights, owner data,
permission or application runtime is obtained here.
"""
import json
from pathlib import Path
import sys

ROOT = Path(__file__).resolve().parents[2]
sys.path.insert(0, str(ROOT))

from asterion.owned.package import native_dispatch_relocation
from asterion.owned.resolver_native import request_program, resolver_contract
from asterion.owned.portable_acquisition import contract, policy
from asterion.knowledge_providers import ordinary_contract


def compiled():
    result = {
        "resolver": request_program("@owner", "@catalog", "@decoder"),
        "resolverContract": resolver_contract(),
        "decoderContract": resolver_contract(decoder=True),
        "profileContract": ordinary_contract("e07", "profile", [], ["native"]),
        "documentContract": ordinary_contract("e07", "document", ["captured_context"],
                                               ["complete", "values", "decode_policy", "bounded_search"]),
        "acquireContract": contract(),
        "acquirePolicy": policy(),
    }
    for kernel in ("native.program", "tensor.program", "tensor.acquire", "sequence.decode"):
        body = native_dispatch_relocation(max_input_bytes=4 << 20, kernel=kernel)
        result[kernel] = [body[k].hex() for k in ("prefix", "suffix")]
    return (json.dumps(result, sort_keys=True, separators=(",", ":"), ensure_ascii=False) + "\n").encode()


if __name__ == "__main__":
    path = ROOT / "native/src/bootstrap_emitter.json"
    if sys.argv[1:] == ["--write"]:
        path.write_bytes(compiled())
    elif sys.argv[1:] or path.read_bytes() != compiled():
        raise SystemExit("Regenerate the reviewed emitter constants using --write")
    else:
        print("PASS exact portable Wasm dispatch, resolver AST, acquisition contract and policy")
