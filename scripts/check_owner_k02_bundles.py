#!/usr/bin/env python3
"""Verify the bundled owner-source writer inputs; optionally sign/reopen via actual FFI.

The structural and selection checks do not certify visual production.
An actual native check requires an explicit library path.
"""
from __future__ import annotations
import argparse
import gzip
import hashlib
import json
from pathlib import Path
import tempfile
import subprocess
import sys
import os
import shutil
from compile_owner_k02 import ASSETS, NAMESPACES, authored_method, compile_method


def bundle(which):
    manifest=json.loads((ASSETS/"manifest.json").read_text())
    row=next(row for row in manifest["packages"] if row["source"]==which)
    compressed=bytearray()
    for i,chunk in enumerate(row["chunks"]):
        assert chunk["asset"]==f"{which}.json.gz.{i:04d}"
        data=(ASSETS/chunk["asset"]).read_bytes()
        assert 0<len(data)<=128<<10 and len(data)==chunk["bytes"]
        assert hashlib.sha256(data).hexdigest()==chunk["sha256"]
        compressed.extend(data)
    assert len(compressed)==row["compressedBytes"]
    assert hashlib.sha256(compressed).hexdigest()==row["compressedSha256"]
    raw=gzip.decompress(compressed)
    assert len(raw)==row["bytes"] and hashlib.sha256(raw).hexdigest()==row["sha256"]
    literal=json.loads(raw)
    assert literal["namespace"]==NAMESPACES[which] and literal["profile"]=="K02"
    assert literal==compile_method(which)
    print(which, "exact reproducible owner-source bundle", len(raw), flush=True)
    return literal


def sign_reopen(library, which, literal):
    from asterion.native_host import NativeLibrary
    provider=NativeLibrary(library)
    with tempfile.TemporaryDirectory() as d:
        path=Path(d)/"authored.asterion"
        key=Path(d)/"temporary-test-seed"
        seed=os.urandom(32)
        key.write_bytes(seed)
        # Standard ephemeral Ed25519 PKCS#8 private material, never committed.
        private=bytes.fromhex("302e020100300506032b657004220420")+seed
        public=subprocess.check_output(["openssl","pkey","-inform","DER","-pubout","-outform","DER"],input=private)[-32:].hex()
        trust={literal["namespace"]:[public]}
        # Mirror Android's real resource admission: reserve storage and
        # at least three quarters of machine memory for other work. No
        # concept-count-derived cap or tiny fixture-only query budget.
        usable=shutil.disk_usage(d).free
        storage=max(0,usable-max(64<<20,usable//20))
        total=os.sysconf("SC_PHYS_PAGES")*os.sysconf("SC_PAGE_SIZE")
        available=os.sysconf("SC_AVPHYS_PAGES")*os.sysconf("SC_PAGE_SIZE")
        memory=min(total//4,available)
        budget={"work":storage*256,"read_bytes":storage*4,"output_bytes":min(storage,memory),
            "memory_bytes":memory,"depth":128,"branches":storage*256}
        # Android uses the private staging writer and verifies the retained
        # exact carrier before admission. Its parser is sized from the actual
        # envelope and host lease rather than the tiny ordinary query default.
        receipt=provider.stage_candidate({**literal,"construct":True,"edit":True,
            "path":str(Path(d)/"unpublished.asterion"),"stagingPath":str(path),
            "signingKeyFile":str(key),"trustedKeys":trust,"budget":budget,
            "maximumCandidateBytes":budget["output_bytes"]})
        assert receipt["nativeProfileValid"] and receipt["closureVerified"] and not receipt["published"]
        assert receipt["candidateFile"]==str(path) and receipt["candidateBytes"]==path.stat().st_size
        assert hashlib.sha256(path.read_bytes()).hexdigest()==receipt["candidateSha256"]
        print(which,"native staging resource receipt",json.dumps(receipt["budget"],sort_keys=True),flush=True)
        last=None
        for _ in range(2):
            with provider.open(path,trustedKeys=trust,compute=True,budget=budget) as session:
                assert session.request({"method":"derivativeValidate"})["state"]=="structurally-admissible"
                if which=="character":
                    method=authored_method(which)
                    active=method["taxonomy"]["nodes"][method["taxonomy"]["roots"][0]]["leaves"]
                    if not active:
                        active=[entry for entry,data in method["taxonomy"]["entries"].items()
                            if data.get("delegatedEligible",True)]
                    selections=[{"kind":"fixed","value":active[0]},{"kind":"fixed","value":active[1]}]
                    inputs={"selections":selections,"count":5,"seed":"owner-source-reopen-test"}
                else:
                    inputs={"selections":[],"count":5,"seed":"owner-source-reopen-test"}
                selected=session.request({"method":"nativeInvoke","operation":"methodology.select","inputs":inputs})["result"]
                assert len(selected["candidates"])==5
                observed=[]
                for index,row in enumerate(selected["candidates"]):
                    assert row["index"]==index and row["frozen"]
                    ids=[binding["identity"] for binding in row["bindings"]]
                    if which=="character":
                        assert ids==[choice["value"] for choice in selections]
                    else:
                        assert 6<=len(ids)<=15 and len(set(ids))==len(ids)
                    observed.append(ids)
                if which=="theme":assert len({tuple(ids) for ids in observed})==5
                if last is not None:assert last==selected
                last=selected
        print(which,"native signed structure and selection reopen",path.stat().st_size,flush=True)


def main():
    parser=argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--native-library",help="Optional actual signed native runtime; without this only source/bundle integrity is checked.")
    args=parser.parse_args()
    for which in NAMESPACES:
        literal=bundle(which)
        if args.native_library:sign_reopen(args.native_library,which,literal)


if __name__=="__main__":
    main()
