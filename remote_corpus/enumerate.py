"""Durable, opt-in selected-asset manifest enumeration.

A local JSONL manifest is an experiment input, not a second recognition index.
Only original identities and paths are retained; existing knowledge stays in
Nexus. The output is append-only until a crash recovery discards bytes beyond
the last committed checkpoint. No originals are downloaded by this operation.
"""
import argparse
import fcntl
import hashlib
import json
import os
import time
from pathlib import Path
from .client import Client, _safe_fd, _checkpoint, _sync_directory
from .provider import (CorpusError, canonical_json, checked_scope, cloud_path,
                       integer, private_file)

FIELDS = ("account", "asset_id", "object_id", "path", "filename", "provider",
          "revision", "size_bytes", "mime", "modified_at_ms", "provider_md5",
          "sha256", "verification", "folder")

def scan(client, account, root, target, media="all", max_pages=100, limit=50):
    """Continue an explicitly selected root. A provider throttle is returned
    only AFTER the received page and its exact next cursor are durably saved.
    A later invocation resumes without re-enumerating committed pages.
    """
    account, root = checked_scope(account), cloud_path(root)
    if root == "/" or media not in ("all", "image", "video"):
        raise CorpusError("invalid_manifest_scope")
    max_pages = integer(max_pages, "max_pages", 1)
    limit = integer(limit, "limit", 1)
    if limit > 100:
        raise CorpusError("invalid_manifest_page_limit")
    target = Path(target).absolute()
    state_path = target.with_name(target.name + ".nexus-enumeration.json")
    lock_path = target.with_name(target.name + ".nexus-enumeration.lock")
    identity = dict(origin=client.base, account=account, root=root, media=media,
                    limit=limit, recursive=True, mode="live")
    lock = _safe_fd(lock_path, os.O_RDWR | os.O_CREAT)
    try:
        try:
            fcntl.flock(lock, fcntl.LOCK_EX | fcntl.LOCK_NB)
        except BlockingIOError:
            raise CorpusError("manifest_enumeration_active", 409) from None
        if os.path.lexists(state_path):
            try:
                state = json.loads(private_file(state_path))
            except (ValueError, TypeError):
                raise CorpusError("manifest_checkpoint_invalid", 409) from None
            if (not isinstance(state, dict) or state.get("identity") != identity
                    or type(state.get("done")) is not bool):
                raise CorpusError("manifest_scope_changed", 409)
            offset = integer(state.get("offset"), "manifest_offset")
            count = integer(state.get("count"), "manifest_count")
            pages = integer(state.get("pages"), "manifest_pages")
            fd = _safe_fd(target, os.O_RDWR)
        else:
            if os.path.lexists(target):
                raise CorpusError("unowned_manifest_preserved", 409)
            fd = _safe_fd(target, os.O_RDWR | os.O_CREAT | os.O_EXCL)
            offset = count = pages = 0
            state = dict(identity=identity, offset=0, count=0, pages=0,
                         cursor=None, done=False, retry_not_before=0,
                         prefix_sha256=hashlib.sha256(b"").hexdigest())
        sha = hashlib.sha256()
        with os.fdopen(fd, "r+b") as output:
            remaining = offset
            while remaining:
                data = output.read(min(1024 * 1024, remaining))
                if not data:
                    raise CorpusError("manifest_prefix_missing", 409)
                sha.update(data)
                remaining -= len(data)
            if sha.hexdigest() != state.get("prefix_sha256"):
                raise CorpusError("manifest_prefix_integrity_failed", 409)
            # A crash between page flush and checkpoint replacement leaves an
            # uncommitted suffix. It must not be emitted or counted twice.
            output.truncate(offset)
            output.flush()
            os.fsync(output.fileno())
            _checkpoint(state_path, state)
            if state["done"]:
                return summary(state)
            deadline = state.get("retry_not_before")
            if type(deadline) not in (int, float) or not 0 <= deadline < 1e15:
                raise CorpusError("manifest_checkpoint_invalid", 409)
            delay = deadline - time.time()
            if delay > 0:
                raise CorpusError("manifest_waiting_for_provider", 429, int(delay)+1)
            for _ in range(max_pages):
                previous = state["cursor"]
                try:
                    page = client.list_page(account, root, previous, media=media,
                                            recursive=True, mode="live", limit=limit)
                except CorpusError as error:
                    if error.status == 429 or error.retry_after is not None:
                        state["retry_not_before"] = time.time() + max(1, error.retry_after or 30)
                        _checkpoint(state_path, state)
                    raise
                items, cursor = page.get("items"), page.get("next_cursor")
                if (not isinstance(items, list) or len(items) > limit
                        or (cursor is not None and (not isinstance(cursor, str) or not cursor))):
                    raise CorpusError("manifest_page_invalid", 502)
                throttled = page.get("state") == "rate_limited"
                if throttled and cursor is None:
                    raise CorpusError("manifest_cursor_missing", 502)
                if cursor is not None and cursor == previous and not throttled:
                    raise CorpusError("manifest_cursor_not_advancing", 502)
                lines = []
                for item in items:
                    if (not isinstance(item, dict) or item.get("account") != account
                            or not isinstance(item.get("asset_id"), str)
                            or not isinstance(item.get("revision"), str)):
                        raise CorpusError("manifest_item_invalid", 502)
                    path = cloud_path(item.get("path"))
                    if path != root and not path.startswith(root + "/"):
                        raise CorpusError("manifest_item_outside_scope", 502)
                    if item.get("folder") is True:
                        continue
                    lines.append(canonical_json({k: item.get(k) for k in FIELDS}) + b"\n")
                data = b"".join(lines)
                output.write(data)
                output.flush()
                os.fsync(output.fileno())
                sha.update(data)
                offset += len(data)
                count += len(lines)
                pages += 1
                wait = 0
                if throttled:
                    delay = page.get("retry_after_seconds")
                    if type(delay) is not int or delay < 1:
                        delay = 30
                    wait = time.time() + delay
                state.update(offset=offset, count=count, pages=pages, cursor=cursor,
                             done=cursor is None, retry_not_before=wait,
                             prefix_sha256=sha.hexdigest())
                _checkpoint(state_path, state)
                if throttled or state["done"]:
                    return summary(state)
            return summary(state)
    finally:
        os.close(lock)

def summary(state):
    return dict(count=state["count"], committed_pages=state["pages"],
                committed_bytes=state["offset"], done=state["done"],
                manifest_sha256=state["prefix_sha256"],
                retry_not_before=state["retry_not_before"],
                consistency="live_page_checked_not_global_snapshot")

def main():
    parser = argparse.ArgumentParser(description="Resume a private Nexus selected-asset manifest")
    parser.add_argument("--origin", required=True)
    parser.add_argument("--token-file", required=True)
    parser.add_argument("--ca-file")
    parser.add_argument("--account", required=True)
    parser.add_argument("--root", required=True)
    parser.add_argument("--output", required=True)
    parser.add_argument("--media", choices=["all", "image", "video"], default="all")
    parser.add_argument("--max-pages", type=int, default=100)
    parser.add_argument("--limit", type=int, default=50)
    args = parser.parse_args()
    try:
        client = Client(args.origin, args.token_file, args.ca_file, retry_budget=0)
        print(json.dumps(scan(client, args.account, args.root, args.output, args.media,
                              args.max_pages, args.limit)))
    except CorpusError as error:
        print(json.dumps({"error": error.code, "retry_after_seconds": error.retry_after}),
              file=__import__("sys").stderr)
        raise SystemExit(2)

if __name__ == "__main__":
    main()
