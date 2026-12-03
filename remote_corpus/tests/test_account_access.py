"""Explicit account read upgrade: no implicit account scope or mutations."""
import json
import tempfile
import unittest
from pathlib import Path
from remote_corpus.bootstrap import initialize
from remote_corpus.client import _checkpoint
from remote_corpus.grants import create,authorize_account_read,revoke
from remote_corpus.provider import CorpusError,private_file,entry
from remote_corpus.service import Gateway
from remote_corpus.tests.test_gateway import Fake,SCOPE,ROOT,DATA,metadata

OTHER="/Other/image.png"
OTHER_ACCOUNT="00000000-0000-4000-8000-000000000022"
class Reader(Fake):
    calls=[]
    anchor_available=True
    def check_login(self):
        Reader.calls.append("login")
        return True
    def directory_identity(self,path):
        Reader.calls.append("folder")
        if not Reader.anchor_available:
            raise CorpusError("directory_missing",404)
        return super().directory_identity(path)
    def list_page(self,path,page):
        Reader.calls.append("list")
        if page>1:return []
        if path=="/":
            return [entry(SCOPE,dict(path="/Other",fs_id=33,server_filename="Other",
                isdir=1,size=0,server_mtime=1700000000))]
        if path=="/Other":
            return [metadata(OTHER,55)]
        return super().list_page(path,page)
    def details(self,path):
        Reader.calls.append("details")
        return metadata(path,55 if path==OTHER else 9),"https://fixture.invalid/original"

class AccountReadTest(unittest.TestCase):
    def setUp(self):
        self.temp=tempfile.TemporaryDirectory()
        self.root=Path(self.temp.name)/"private"
        initialize(self.root)
        self.cfg=self.root/"nexus-corpus.json"
        config=json.loads(private_file(self.cfg))
        config["accounts"]={SCOPE:{},OTHER_ACCOUNT:{}}
        _checkpoint(self.cfg,config)
        self.token=self.root/"machine.token"
        Reader.calls=[]
        Reader.anchor_available=True
        self.grant=create(self.cfg,dict(token_file=str(self.token),
                         roots=[dict(account=SCOPE,path=ROOT,permissions=["read"])]),Reader)
        self.gateway=Gateway(self.cfg,Reader)
        self.value=private_file(self.token,512).decode().strip()
        self.request=dict(grant_id=self.grant["grant_id"],account=SCOPE,
                          authorization="owner_explicit_account_read_only")
    def tearDown(self):
        Reader.anchor_available=True
        self.temp.cleanup()
    def call(self,route,body):
        return self.gateway.run(self.value,route,dict(account=SCOPE,**body))
    def test_explicit_upgrade_and_revocation(self):
        with self.assertRaises(CorpusError):
            self.call("/v1/list",dict(root="/"))
        old=self.call("/v1/list",dict(root=ROOT,limit=1))
        with self.assertRaises(CorpusError):
            authorize_account_read(self.cfg,dict(self.request,authorization=""),Reader)
        with self.assertRaises(CorpusError):
            authorize_account_read(self.cfg,dict(self.request,account=OTHER_ACCOUNT),Reader)
        result=authorize_account_read(self.cfg,self.request,Reader)
        self.assertTrue(result["account_read_enabled"])
        self.assertEqual(result["provider_mutations_performed"],0)
        self.assertFalse(authorize_account_read(self.cfg,self.request,Reader)["changed"])
        # Account scope is independent of the original enrollment folder.
        Reader.anchor_available=False
        with self.assertRaises(CorpusError) as changed:
            self.call("/v1/list",dict(root=ROOT,limit=1,cursor=old["next_cursor"]))
        self.assertEqual(changed.exception.code,"cursor_scope_or_revision_changed")
        scopes=self.call("/v1/scopes",{})
        self.assertTrue(any(r.get("account_wide_read") and r["path"]=="/" for r in scopes["roots"]))
        self.assertEqual(self.call("/v1/list",dict(root="/",recursive=False))["items"][0]["path"],"/Other")
        asset=self.call("/v1/asset",dict(path=OTHER))
        data=self.call("/v1/original",dict(path=OTHER,asset_id=asset["asset_id"],
             revision=asset["revision"],offset=0,length=len(DATA)))[0]
        self.assertEqual(data,DATA)
        self.assertEqual(asset["knowledge"]["knowledge_status"],"not_authorized")
        with self.assertRaises(CorpusError):
            self.call("/v1/population",dict(root="/"))
        with self.assertRaises(CorpusError):
            self.gateway.run(self.value,"/v1/list",dict(account=OTHER_ACCOUNT,root="/"))
        before=list(Reader.calls)
        for action in ("add","upload","copy","delete","move","rename","share","mkdir","overwrite"):
            with self.assertRaises(CorpusError) as denied:
                self.call("/v1/"+action,dict(approved=True,path=OTHER))
            self.assertEqual(denied.exception.status,403)
        self.assertEqual(before,Reader.calls)
        revoke(self.cfg,dict(grant_id=self.grant["grant_id"]))
        with self.assertRaises(CorpusError):
            self.call("/v1/list",dict(root="/"))
    def test_no_scope_upgrade_on_account_binding_failure(self):
        Reader.anchor_available=False
        with self.assertRaises(CorpusError):
            authorize_account_read(self.cfg,self.request,Reader)
        with self.assertRaises(CorpusError):
            self.call("/v1/list",dict(root="/"))
