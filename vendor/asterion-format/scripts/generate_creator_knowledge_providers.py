"""Generate E09's portable native Knowledge closure compilers, not weights.

The construction head and exact source evidence are bound at native lowering;
these are the same complete-file compiler programs used by the existing
advanced Creator, only packaged with the ordinary learned edition.
"""
import gzip
import json
from pathlib import Path
from asterion.owned.closure_native import full_file_program, compact_file_candidate_schema

PROFILES = tuple(f"K{i:02}" for i in range(1, 7))

def build(profile):
    program = full_file_program("@owner", {
        "derivative": profile,
        "entries": {"construction": "decoder"},
        "construction_asset_catalog": {},
        "mechanism_max_input_bytes": 64 << 20,
        "direct_reference_custody": profile in ("K01","K03","K04","K05"),
        "direct_context_projection": True,
    }, {"decoder": "@direct-construction-decoder"})
    # The acquired decoder proposes a typed connected record tree. Nothing
    # here prepopulates its answers or claims that the decoder has learned.
    schema = compact_file_candidate_schema(profile,blueprint=True)
    return {"profile": profile, "compiler": program, "value_schema": schema}

if __name__ == "__main__":
    out = Path(__file__).resolve().parents[1] / "native/src"
    for profile in PROFILES:
        raw = json.dumps(build(profile), ensure_ascii=False, sort_keys=True,
                         separators=(",", ":")).encode()
        target = out / f"creator_provider_{profile.lower()}.json.gz"
        target.write_bytes(gzip.compress(raw, compresslevel=9, mtime=0))
        print(profile, len(raw), target.stat().st_size)
