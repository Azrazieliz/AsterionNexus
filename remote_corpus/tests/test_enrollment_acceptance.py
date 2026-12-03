import hashlib
import json
import os
import struct
import tempfile
import time
import unittest
from pathlib import Path
from remote_corpus import securefs
from remote_corpus.acceptance import dimensions,verify_original,verify,confirm_revocation
from remote_corpus.bootstrap import initialize
from remote_corpus.client import _checkpoint
from remote_corpus.enroll import enroll,refresh
from remote_corpus.grants import revoke
from remote_corpus.provider import CorpusError,entry,private_file
from remote_corpus.tests.test_gateway import Fake,SCOPE,ROOT
from remote_corpus.service import Gateway

class EnrollmentTest(unittest.TestCase):
    def setUp(self):
        self.temp=tempfile.TemporaryDirectory()
        self.root=Path(self.temp.name)/"private"
        initialize(self.root)
        self.cfg=self.root/"nexus-corpus.json"
        self.token=self.root/"token"
        self.credential=self.root/"provider"
        fd=securefs.safe_fd(self.credential,os.O_CREAT|os.O_EXCL|os.O_WRONLY)
        with os.fdopen(fd,"wb") as file:file.write(b"synthetic-only-provider-credential")
        self.request=dict(account=SCOPE,credential_file=str(self.credential),token_file=str(self.token),
            roots=[dict(path=ROOT,provider_directory_id="terabox:"+SCOPE+":111",permissions=["read","knowledge"])])
    def tearDown(self):
        self.temp.cleanup()
    def test_explicit_canonical_identity_and_refresh(self):
        wrong=dict(self.request)
        wrong["roots"]=[dict(self.request["roots"][0],provider_directory_id="terabox:"+SCOPE+":112")]
        with self.assertRaises(CorpusError):
            enroll(self.cfg,wrong,Fake)
        self.assertFalse(self.token.exists())
        self.assertEqual(json.loads(private_file(self.cfg))["accounts"],{})
        result=enroll(self.cfg,self.request,Fake)
        token=private_file(self.token).decode().strip()
        gateway=Gateway(self.cfg,Fake)
        self.assertEqual(gateway.run(token,"/v1/scopes",{})["grant_id"],result["grant_id"])
        before=json.loads(private_file(self.cfg))["grants"]
        updated=self.root/"new-provider"
        fd=securefs.safe_fd(updated,os.O_CREAT|os.O_EXCL|os.O_WRONLY)
        with os.fdopen(fd,"wb") as file:file.write(b"synthetic-refreshed-provider-credential")
        receipt=refresh(self.cfg,dict(account=SCOPE,credential_file=str(updated)),Fake)
        self.assertTrue(receipt["provider_session_refreshed"])
        self.assertEqual(json.loads(private_file(self.cfg))["grants"],before)
        self.assertNotIn("synthetic-refreshed-provider-credential",self.cfg.read_text())

DATA=b"\x89PNG\r\n\x1a\n"+struct.pack(">I",13)+b"IHDR"+struct.pack(">II",64,96)+b"\x08\x02\x00\x00\x00"+b"fixture-payload"
GRANT="00000000-0000-4000-8000-000000000003"
REV="a"*64
OWNER=dict(score=0,source="fixture.manual",manual=True,revision=10)

def image(path,oid):
    value=entry(SCOPE,dict(path=path,server_filename=path.rsplit("/",1)[-1],
        fs_id=oid,size=len(DATA),server_mtime=1700000000,md5=hashlib.md5(DATA).hexdigest(),isdir=0))
    value["knowledge"]=dict(knowledge_status="indexed_binding",width=64,height=96,
        canonical_tags=[dict(tag_id="T1")],ratings=dict(status="rated",owner=OWNER))
    return value

class FixtureClient:
    base="https://fixture.invalid"
    revoked=False
    def __init__(self,*args):pass
    def scopes(self):
        if self.revoked:
            raise CorpusError("authentication_revoked_or_expired",401)
        return dict(grant_id=GRANT,grant_expires_at=int(time.time())+3600,knowledge_revision=REV,
            roots=[dict(account=SCOPE,path=root,provider_directory_id="terabox:"+SCOPE+":"+str(111+i),permissions=["read","knowledge"])
            for i,root in enumerate((ROOT,"/Fixture/Cosplay"))])
    def list_page(self,account,root,cursor=None,**kwargs):
        if root not in (ROOT,"/Fixture/Cosplay"):
            raise CorpusError("folder_not_authorized",403)
        oid=(9 if root==ROOT else 19)+(1 if cursor else 0)
        return dict(items=[image(root+("/second.png" if cursor else "/first.png"),oid)],state="page",next_cursor=None if cursor else "fixture-cursor")
    def resolve(self,account,root,asset_id):
        return dict(state="resolved",items=[image(root+"/first.png",int(asset_id.rsplit(":",1)[1]))])
    def asset(self,account,asset_id,path,revision):
        return image(path,int(asset_id.rsplit(":",1)[1]))
    def range(self,asset,offset,length):return DATA[offset:offset+length]
    def iter_original(self,asset,offset=0):
        yield DATA[offset:]
    def json(self,route,body):
        return dict(items=[dict(state="unchanged") if body["assets"][0].get("knowledge_etag") else
            dict(state="changed",knowledge_etag="b"*64,knowledge=dict(ratings=dict(owner=OWNER)))])
    def concepts(self,*args,**kwargs):
        return dict(knowledge_revision=REV,concept_revision="1",items=[dict(id="T1")])

class AcceptanceTest(unittest.TestCase):
    def test_private_receipt_requires_actual_revocation_and_attestation(self):
        with tempfile.TemporaryDirectory() as temp:
            root=Path(temp)/"private";securefs.create_private_directory(root)
            token=root/"token";fd=securefs.safe_fd(token,os.O_CREAT|os.O_EXCL|os.O_WRONLY)
            with os.fdopen(fd,"wb") as file:file.write(b"synthetic-acceptance-token")
            request=dict(origin=FixtureClient.base,token_file=str(token),grant_id=GRANT,
                selected=[dict(collection=collection,account=SCOPE,root=folder,path=value["path"],
                               asset_id=value["asset_id"],revision=value["revision"])
                          for collection,folder,value in (("artwork",ROOT,image(ROOT+"/first.png",9)),
                           ("cosplay","/Fixture/Cosplay",image("/Fixture/Cosplay/first.png",19)))],
                denied_root=dict(account=SCOPE,path="/Unapproved"),phone_unavailable_attestation="fixture operator")
            result=verify(request,FixtureClient)
            self.assertFalse(result["rc08_complete"])
            self.assertEqual(result["owner_rating_evidence"]["rating"]["score"],0)
            self.assertEqual([x["width"] for x in result["originals"]],[64,64])
            admin=root/"revoked.json"
            _checkpoint(admin,dict(grant_id=GRANT,revoked=True,revoked_at=int(time.time())))
            request["revocation_receipt_file"]=str(admin)
            with self.assertRaises(CorpusError):
                confirm_revocation(request,result,FixtureClient)
            class Revoked(FixtureClient):revoked=True
            self.assertTrue(confirm_revocation(request,result,Revoked)["rc08_complete"])
            result["phone_unavailable_operator_attestation"]=None
            self.assertFalse(confirm_revocation(request,result,Revoked)["rc08_complete"])
    def test_unknown_checksum_and_bad_header_fail(self):
        value=image(ROOT+"/first.png",9);value["provider_md5"]=None
        with self.assertRaises(CorpusError):
            verify_original(FixtureClient(),value,1024)
        with self.assertRaises(CorpusError):
            dimensions(b"not an image")
