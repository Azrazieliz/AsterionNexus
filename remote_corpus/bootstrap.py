"""Local-only secure host bootstrap; creates no grants, provider sessions or
public listener. The operator supplies legitimate provider credentials through
the existing approved authorization route, never GitHub or this CLI's stdout.
"""
import argparse
import json
import os
import secrets
from pathlib import Path
from . import securefs
from .provider import CorpusError, canonical_json

def _write(path,data):
    fd=securefs.safe_fd(path,os.O_CREAT|os.O_EXCL|os.O_WRONLY)
    with os.fdopen(fd,"wb") as file:
        file.write(data)
        file.flush();os.fsync(file.fileno())
    securefs.sync_directory(Path(path).parent)

def initialize(path):
    # Explicit new owner-only root. Never re-ACL a preexisting directory.
    root=securefs.create_private_directory(path)
    snapshots=securefs.create_private_directory(root/"snapshots")
    key=root/"cursor.key"
    _write(key,secrets.token_bytes(64))
    cfg=dict(accounts={},grants=[],cursor_key_file=str(key),
             snapshot_directory=str(snapshots),
             knowledge_publication_file=str(root/"knowledge-publication.json"),
             mapping_store=str(root/"mapping.db"),source_knowledge={},
             retain_publications=8,cursor_ttl_seconds=604800)
    _write(root/"nexus-corpus.json",canonical_json(cfg))
    return dict(initialized=True,configured_accounts=0,configured_grants=0,
                provider_authorization_present=False,live_corpus_ready=False)

def main():
    parser=argparse.ArgumentParser(description="Initialize a new private Nexus host directory")
    parser.add_argument("--directory",required=True)
    args=parser.parse_args()
    try:
        print(json.dumps(initialize(args.directory)))
    except (OSError,CorpusError,ValueError,TypeError):
        print(json.dumps({"error":"private_host_initialization_failed"}),file=__import__("sys").stderr)
        raise SystemExit(2)
if __name__=="__main__":
    main()
