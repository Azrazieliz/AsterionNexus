"""End-to-end native Windows/POSIX operations in an isolated synthetic host.

Do not use the owner's filesystem or actual provider account. This test
exercises the same secure storage, SQLite publication, real grant workflow,
and scoped read path used in deployment; the provider is deliberately fake.
"""
import json
from contextlib import closing
import os
import sqlite3
import tempfile
import unittest
from pathlib import Path
from remote_corpus import securefs
from remote_corpus.bootstrap import initialize
from remote_corpus.client import _checkpoint,retrieve
from remote_corpus.grants import create,rotate,revoke
from remote_corpus.mapping import MappingLedger
from remote_corpus.provider import private_file,CorpusError
from remote_corpus.publication import publish
from remote_corpus.service import Gateway
from remote_corpus.tests.test_gateway import Fake,SCOPE,ROOT,DATA,metadata

def empty_db(path):
    fd=securefs.safe_fd(path,os.O_CREAT|os.O_EXCL|os.O_WRONLY)
    os.close(fd)

class SyntheticHostTest(unittest.TestCase):
    def setUp(self):
        self.temp=tempfile.TemporaryDirectory()
        self.root=Path(self.temp.name)/"private-host"
        initialize(self.root)
        self.cfg=self.root/"nexus-corpus.json"
        config=json.loads(private_file(self.cfg))
        config["accounts"]={SCOPE:{}}
        _checkpoint(self.cfg,config)
        self.token=self.root/"machine.token"
        self.grant=create(self.cfg,dict(token_file=str(self.token),
                         roots=[dict(account=SCOPE,path=ROOT,permissions=["read","knowledge"])],
                         taxonomy=True,taxonomy_mappings=True),Fake)
        self.gateway=Gateway(self.cfg,Fake)
    def tearDown(self):
        self.temp.cleanup()
    def call(self,route,body):
        token=private_file(self.token,512).decode("ascii").strip()
        return self.gateway.run(token,route,dict(account=SCOPE,**body))
    def test_native_host_grant_snapshot_and_selected_original(self):
        source=securefs.create_private_directory(self.root/"source")
        registry=source/"registry.db"
        empty_db(registry)
        with closing(sqlite3.connect(registry)) as db, db:
            db.executescript("CREATE TABLE originals(sha256 TEXT,byte_length INTEGER); CREATE TABLE remote_content_proofs(account TEXT,fs_id INTEGER,sha256 TEXT,bytes INTEGER,md5 TEXT,verified_at INTEGER); CREATE TABLE file_ratings(sha256 TEXT,score INTEGER,updated_at INTEGER);")
            import hashlib
            a=metadata();sha=hashlib.sha256(DATA).hexdigest()
            db.execute("INSERT INTO originals VALUES(?,?)",(sha,len(DATA)))
            db.execute("INSERT INTO remote_content_proofs VALUES(?,?,?,?,?,10)",(SCOPE,int(a["object_id"]),sha,len(DATA),a["provider_md5"]))
            db.execute("INSERT INTO file_ratings VALUES(?,0,11)",(sha,))
        config=json.loads(private_file(self.cfg))
        config["source_knowledge"]={"registry":str(registry)}
        _checkpoint(self.cfg,config)
        result=publish(config)
        self.assertTrue(result["knowledge_revision"])
        asset=self.call("/v1/asset",dict(path=metadata()["path"]))
        self.assertEqual(asset["knowledge"]["ratings"]["owner"]["score"],0)
        self.assertEqual(asset["sha256"],sha)
        self.assertEqual(asset["verification"],"existing_verified_remote_sha256")
        class LocalClient:
            def range(inner,asset,offset,length):
                request={k:asset[k] for k in ("asset_id","revision","path")}
                return self.call("/v1/original",dict(request,offset=offset,length=length))[0]
        dest=self.root/"selected.bin"
        receipt=retrieve(LocalClient(),asset,dest,chunk_size=5)
        self.assertEqual(dest.read_bytes(),DATA)
        self.assertTrue(receipt["registry_sha256_verified"])
        self.assertEqual(receipt["sha256"],sha)
        # Rotation and revocation update the actual native private config,
        # not a mocked permission layer.
        old=private_file(self.token).decode().strip()
        rotate(self.cfg,dict(grant_id=self.grant["grant_id"],token_file=str(self.token),grace_seconds=0))
        with self.assertRaises(CorpusError):
            self.gateway.run(old,"/v1/scopes",{})
        self.call("/v1/scopes",{})
        with self.assertRaises(CorpusError):
            self.call("/v1/asset",dict(path="/Unapproved/hidden.png"))
        ledger=MappingLedger.initialize(config["mapping_store"])
        self.assertEqual(ledger.head()[1],0)
        revoke(self.cfg,dict(grant_id=self.grant["grant_id"]))
        with self.assertRaises(CorpusError):
            self.call("/v1/scopes",{})
