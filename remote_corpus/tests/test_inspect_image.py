import hashlib
import importlib.util
import struct
import unittest
import zlib

from remote_corpus.inspect_image import decode_image, load_selected
from remote_corpus.provider import CorpusError, entry
from remote_corpus.tests.test_enrollment_acceptance import GRANT, OWNER, REV
from remote_corpus.tests.test_gateway import ROOT, SCOPE


def png():
    def frame(kind, value):
        return struct.pack(">I", len(value)) + kind + value + struct.pack(">I", zlib.crc32(kind + value))
    return (b"\x89PNG\r\n\x1a\n" +
            frame(b"IHDR", struct.pack(">IIBBBBB", 3, 2, 8, 2, 0, 0, 0)) +
            frame(b"IDAT", zlib.compress((b"\x00" + b"\xe0\x20\x10"*3)*2)) +
            frame(b"IEND", b""))


class InspectorClient:
    def __init__(self):
        self.data = png()
        self.selected = entry(SCOPE, dict(path=ROOT+"/image.png", server_filename="image.png",
            fs_id=9, size=len(self.data), server_mtime=1700000000,
            md5=hashlib.md5(self.data).hexdigest(), isdir=0))
        self.request = dict(account=SCOPE, asset_id=self.selected["asset_id"],
                            revision=self.selected["revision"], grant_id=GRANT)
        self.permissions = ["read", "knowledge"]
        self.revision = REV
        self.knowledge_requests = []
        self.scopes_calls = 0
        self.revoked = False

    def scopes(self):
        self.scopes_calls += 1
        if self.revoked and self.scopes_calls > 1:
            raise CorpusError("authentication_revoked_or_expired", 401)
        return dict(grant_id=GRANT, knowledge_revision=self.revision,
                    roots=[dict(account=SCOPE, path=ROOT, permissions=self.permissions)])

    def asset(self, *_args, **_kwargs):
        return self.selected

    def range(self, _asset, offset, length):
        return self.data[offset:offset+length]

    def iter_original(self, _asset, offset=0):
        yield self.data[offset:]

    def json(self, route, body):
        self.knowledge_requests.append((route, body))
        return dict(knowledge_revision=body["knowledge_revision"], items=[
            dict(**body["assets"][0], state="changed", knowledge=dict(
                knowledge_status="indexed_binding", canonical_tags=["fixture"],
                ratings=dict(status="rated", owner=OWNER)))])


class InspectorTest(unittest.TestCase):
    def test_denial_and_unpublished_knowledge_do_not_claim_missing_tags(self):
        class Raster:
            def close(self):
                pass
        client = InspectorClient()
        client.permissions = ["read"]
        decode = lambda stream, bounds: Raster()
        self.assertEqual(load_selected(client, client.request, decode)[1],
                         ("knowledge_scope_denied", None))
        client.permissions = ["read", "knowledge"]
        client.revision = None
        self.assertEqual(load_selected(client, client.request, decode)[1],
                         ("knowledge_snapshot_unavailable", None))
        self.assertEqual(client.knowledge_requests, [])

    def test_rechecks_revoked_grant_before_exposing_pixels(self):
        client = InspectorClient()
        client.revoked = True
        closed = []
        class Raster:
            def close(self):
                closed.append(True)
        with self.assertRaises(CorpusError):
            load_selected(client, client.request, lambda stream, bounds: Raster())
        self.assertEqual(closed, [True])

    @unittest.skipUnless(importlib.util.find_spec("PIL"), "Pillow client decoder is unavailable")
    def test_decodes_verified_png_and_preserves_explicit_zero_rating(self):
        client = InspectorClient()
        decoded, knowledge, grant = load_selected(client, client.request, decode_image)
        with decoded:
            self.assertEqual(decoded.getpixel((1, 0)), (224, 32, 16))
        self.assertEqual(grant, GRANT)
        status, snapshot = knowledge
        self.assertEqual(status, "available")
        self.assertEqual(snapshot["revision"], REV)
        self.assertEqual(snapshot["value"]["ratings"]["owner"]["score"], 0)
        self.assertEqual(client.knowledge_requests[0][1]["assets"][0]["revision"],
                         client.selected["revision"])
