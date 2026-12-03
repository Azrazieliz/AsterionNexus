import hashlib
import json
import os
import tempfile
import time
import unittest
from pathlib import Path
from remote_corpus.provider import CorpusError, entry, cloud_path, within, TeraBoxReader
from remote_corpus.service import Gateway

SCOPE="00000000-0000-4000-8000-000000000001"
TOKEN="synthetic-"+("x"*48)
ROOT="/Fixture/Art"
DATA=b"synthetic-original-bytes"
def metadata(path=ROOT+"/image.png",oid=9):
    return entry(SCOPE,dict(path=path,server_filename=path.rsplit("/",1)[-1],
                      fs_id=oid,size=len(DATA),server_mtime=1700000000,
                      isdir=0,md5=hashlib.md5(DATA).hexdigest()))
class Fake:
    def __init__(self,scope,config):
        self.scope=scope
    def list_page(self,path,page):
        return [metadata()] if page==1 else []
    def directory_identity(self,path):
        value=metadata(path,111);value.update(folder=True,mime=None)
        return value
    def details(self,path):
        return metadata(path),"https://not-returned.example/original"
    def read(self,asset,path,offset,length,check,resolved=None):
        check()
        return DATA[offset:offset+length]
class TestGateway(unittest.TestCase):
    def setUp(self):
        self.temp=tempfile.TemporaryDirectory()
        self.dir=Path(self.temp.name)
        self.cfg=self.dir/"config.json"
        key=self.dir/"cursor"
        key.write_bytes(b"x"*32);key.chmod(0o600)
        self.config=dict(accounts={SCOPE:{}},cursor_key_file=str(key),
            grants=[dict(token_sha256=hashlib.sha256(TOKEN.encode()).hexdigest(),
                         expires_at=int(time.time())+600,roots=[
                             dict(account=SCOPE,path=ROOT,permissions=["read","knowledge"])])])
        self.save()
        self.gateway=Gateway(self.cfg,Fake)
    def tearDown(self):
        self.temp.cleanup()
    def save(self):
        self.cfg.write_text(json.dumps(self.config));self.cfg.chmod(0o600)
    def call(self,route,body):
        return self.gateway.run(TOKEN,route,dict(account=SCOPE,**body))
    def test_scoped_live_list_and_revision_bound_original(self):
        response=self.call("/v1/list",dict(root=ROOT,limit=1))
        asset=response["items"][0]
        self.assertEqual(asset["knowledge"]["knowledge_status"],"store_unavailable")
        self.assertNotIn("dlink",asset)
        self.assertIsNotNone(response["next_cursor"])
        self.assertEqual(self.call("/v1/list",dict(root=ROOT,limit=1,cursor=response["next_cursor"]))["items"],[])
        request=dict(path=asset["path"],asset_id=asset["asset_id"],revision=asset["revision"])
        first=self.call("/v1/original",dict(request,offset=0,length=5))[0]
        second=self.call("/v1/original",dict(request,offset=5,length=len(DATA)-5))[0]
        self.assertEqual(first+second,DATA)
        with self.assertRaises(CorpusError) as c:
            self.call("/v1/original",dict(request,revision="wrong",offset=0,length=5))
        self.assertEqual(c.exception.code,"original_revision_changed")
    def test_scope_and_revocation(self):
        for path in ("/Fixture/ArtOther/image.png","/Fixture/Art/../Private/image.png","/"):
            with self.assertRaises(CorpusError):
                self.call("/v1/asset",dict(path=path))
        self.config["grants"][0]["revoked"]=True
        self.save()
        with self.assertRaises(CorpusError) as c:
            self.call("/v1/scopes",{})
        self.assertEqual(c.exception.status,401)
    def test_expired_cursor_after_grant_change(self):
        result=self.call("/v1/list",dict(root=ROOT,limit=1))
        self.config["grants"][0]["expires_at"]+=1;self.save()
        with self.assertRaises(CorpusError):
            self.call("/v1/list",dict(root=ROOT,limit=1,cursor=result["next_cursor"]))
    def test_identity_survives_rename(self):
        self.assertEqual(metadata()["asset_id"],metadata(ROOT+"/renamed.png")["asset_id"])
        self.assertEqual(metadata()["revision"],metadata(ROOT+"/renamed.png")["revision"])
    def test_no_account_wide_scope(self):
        self.config["grants"][0]["roots"][0]["path"]="/";self.save()
        with self.assertRaises(CorpusError):
            self.call("/v1/list",dict(root="/"))
    def test_no_unapproved_credential_destination(self):
        with self.assertRaises(CorpusError):
            TeraBoxReader(SCOPE,{"media_hosts":["unrelated.example"],
                                "cookie_hosts":["unrelated.example"]})
    def test_live_id_resolution_without_catalogue(self):
        target=metadata()
        result=self.call("/v1/resolve",dict(root=ROOT,asset_id=target["asset_id"]))
        self.assertEqual(result["state"],"resolved")
        self.assertEqual(result["items"][0]["asset_id"],target["asset_id"])
        self.assertIsNone(result["next_cursor"])
        self.assertEqual(self.call("/v1/resolve",dict(root=ROOT,asset_id=metadata(oid=80)["asset_id"]))["state"],
                         "not_found_in_live_traversal")
        with self.assertRaises(CorpusError):
            self.call("/v1/resolve",dict(root="/Unapproved",asset_id=target["asset_id"]))

    def test_machine_root_replacement_denies_live_access(self):
        root=self.config["grants"][0]["roots"][0]
        root["provider_directory_id"]="terabox:"+SCOPE+":111"
        self.save()
        self.call("/v1/asset",dict(path=metadata()["path"]))
        root["provider_directory_id"]="terabox:"+SCOPE+":112"
        self.save()
        with self.assertRaises(CorpusError) as changed:
            self.call("/v1/asset",dict(path=metadata()["path"]))
        self.assertEqual(changed.exception.code,"authorized_root_identity_changed")
    def test_private_file_permissions(self):
        self.cfg.chmod(0o644)
        with self.assertRaises(CorpusError):
            self.call("/v1/scopes",{})
if __name__=="__main__":
    unittest.main()
