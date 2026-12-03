"""Machine grant renewal without provider re-authentication; fixture roots only."""
import json
import time
from remote_corpus.grants import create,rotate,revoke
from remote_corpus.provider import CorpusError
from remote_corpus.tests.test_gateway import TestGateway,Fake,SCOPE,ROOT,metadata

class GrantReader(Fake):
    calls=[]
    def directory_identity(self,path):
        self.calls.append(path)
        result=metadata(path,111);result["folder"]=True;result["mime"]=None
        return result

class MachineGrantTest(TestGateway):
    def setUp(self):
        super().setUp()
        self.token_file=self.dir/"machine.token"
        GrantReader.calls=[]
        self.receipt=create(self.cfg,dict(token_file=str(self.token_file),
            roots=[dict(account=SCOPE,path=ROOT,permissions=["read","knowledge"])]),GrantReader)
        self.token=self.token_file.read_text().strip()
    def machine_call(self,route,body,token=None):
        return self.gateway.run(token or self.token,route,dict(account=SCOPE,**body))
    def test_rotate_preserves_scoped_cursor_without_provider_authorization(self):
        first=self.machine_call("/v1/list",dict(root=ROOT,limit=1))
        old=self.token
        rotate(self.cfg,dict(grant_id=self.receipt["grant_id"],token_file=str(self.token_file),grace_seconds=0))
        self.token=self.token_file.read_text().strip()
        self.assertNotEqual(old,self.token)
        self.assertEqual(self.token_file.stat().st_mode&0o777,0o600)
        self.assertEqual(GrantReader.calls,[ROOT])
        with self.assertRaises(CorpusError):
            self.machine_call("/v1/scopes",{},old)
        self.assertEqual(self.machine_call("/v1/list",dict(root=ROOT,limit=1,
            cursor=first["next_cursor"]))["items"],[])
        with self.assertRaises(CorpusError):
            self.machine_call("/v1/list",dict(root="/Unapproved"))
        self.assertNotIn(self.token,self.cfg.read_text())
        revoke(self.cfg,dict(grant_id=self.receipt["grant_id"]))
        with self.assertRaises(CorpusError):
            self.machine_call("/v1/scopes",{})
        with self.assertRaises(CorpusError):
            rotate(self.cfg,dict(grant_id=self.receipt["grant_id"],token_file=str(self.token_file)))

    def test_rotation_recovers_after_interrupted_delivery_without_old_access(self):
        from unittest.mock import patch
        old=self.token
        request=dict(grant_id=self.receipt["grant_id"],token_file=str(self.token_file),grace_seconds=0)
        with patch("remote_corpus.grants._secret_file",side_effect=OSError("interrupted delivery")):
            with self.assertRaises(OSError):
                rotate(self.cfg,request)
        self.assertEqual(self.token_file.read_text().strip(),old)
        with self.assertRaises(CorpusError):
            self.machine_call("/v1/scopes",{},old)
        rotate(self.cfg,request)
        self.token=self.token_file.read_text().strip()
        self.assertNotEqual(self.token,old)
        self.machine_call("/v1/scopes",{})
        with self.assertRaises(CorpusError):
            self.machine_call("/v1/scopes",{},old)

    def test_scope_edit_invalidates_machine_cursor(self):
        first=self.machine_call("/v1/list",dict(root=ROOT,limit=1))
        config=json.loads(self.cfg.read_text())
        config["grants"][-1]["roots"][0]["permissions"]=["read"]
        self.cfg.write_text(json.dumps(config))
        with self.assertRaises(CorpusError) as changed:
            self.machine_call("/v1/list",dict(root=ROOT,limit=1,cursor=first["next_cursor"]))
        self.assertEqual(changed.exception.code,"cursor_scope_or_revision_changed")

    def test_reject_account_wide_root_without_new_credential(self):
        other=self.dir/"other.token"
        with self.assertRaises(CorpusError):
            create(self.cfg,dict(token_file=str(other),roots=[
                dict(account=SCOPE,path="/",permissions=["read"])]),GrantReader)
        self.assertFalse(other.exists())
        self.assertEqual(GrantReader.calls,[ROOT])

for _name in tuple(dir(TestGateway)):
    if _name.startswith("test_"):
        setattr(MachineGrantTest,_name,None)
