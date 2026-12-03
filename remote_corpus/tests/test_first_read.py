import unittest
from remote_corpus.provider import CorpusError,session_value
from remote_corpus.tests.test_enrollment_acceptance import image,DATA
from remote_corpus.tests.test_gateway import ROOT,SCOPE
from remote_corpus.first_read import verify

class FirstReadTest(unittest.TestCase):
    def test_existing_native_padded_session_syntax(self):
        for value in ("synthetic-session-padding==","ndus=synthetic-session-padding=="):
            self.assertEqual(session_value(value),"synthetic-session-padding==")
        self.assertEqual(session_value("Cookie: other=not-retained; NDUS=synthetic-session-padding==; another=x"),"synthetic-session-padding==")
        self.assertEqual(session_value('NDUS="synthetic-session-padding=="'),"synthetic-session-padding==")
        self.assertEqual(session_value("abcdefgh"),"abcdefgh")
        for value in ("Cookie: other=value","ndus=synthetic-credential; NDUS=different-credential","synthetic\ncredential",
                      'synthetic"credential',"synthetic\\credential"):
            with self.assertRaises(CorpusError):
                session_value(value)

    def test_original_smoke_without_knowledge(self):
        class Gateway:
            wide=False
            def run(self,token,route,body):
                if route=="/v1/scopes":
                    if self.wide:
                        return dict(roots=[dict(account=SCOPE,path="/",account_wide_read=True,permissions=["read"])])
                    return dict(roots=[dict(account=SCOPE,path=ROOT,
                        provider_directory_id="terabox:"+SCOPE+":111",permissions=["read"])])
                asset=image((body.get("root") or ROOT).rstrip("/")+"/fixture.png",9)
                if "path" in body:asset=image(body["path"],9)
                asset.pop("knowledge")
                if route=="/v1/list":
                    return dict(state="page",items=[asset],next_cursor=None)
                if route=="/v1/asset":return asset
                if route=="/v1/original":
                    offset=body["offset"]
                    return DATA[offset:offset+body["length"]],asset,offset
                raise AssertionError(route)
        proof=verify(Gateway(),"fixture-only-token",ROOT)
        self.assertEqual(proof["original_bytes_retrieved"],len(DATA))
        self.assertTrue(proof["provider_checksum_verified"])
        self.assertEqual(proof["width"],64)
        self.assertEqual(proof["height"],96)
        self.assertNotIn("asset_id",proof)
        with self.assertRaises(CorpusError):
            verify(Gateway(),"fixture-only-token","/Other")
        wide=Gateway()
        wide.wide=True
        for root in ("/","/Other"):
            self.assertTrue(verify(wide,"fixture-only-token",root,account=SCOPE)["provider_checksum_verified"])
        with self.assertRaises(CorpusError):
            verify(wide,"fixture-only-token","/Other",account="wrong-account")
