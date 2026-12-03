import json
import unittest
from contextlib import contextmanager
from urllib.parse import urlsplit,parse_qs
from remote_corpus.provider import TeraBoxReader,CorpusError
from remote_corpus.tests.test_gateway import ROOT,SCOPE

class Reply:
    status=200
    def __init__(self,data):
        self.data=json.dumps(data).encode()
    def read(self,limit):
        return self.data[:limit]

class Reader(TeraBoxReader):
    def __init__(self,replies):
        super().__init__(SCOPE,{})
        self.replies=list(replies)
        self.calls=[]
    @contextmanager
    def request(self,url,headers,allowed,credential=False):
        self.calls.append((urlsplit(url).path,parse_qs(urlsplit(url).query),headers))
        yield Reply(self.replies.pop(0))

def folder(path=ROOT,oid=111):
    return dict(path=path,server_filename=path.rsplit("/",1)[1],
                isdir=1,fs_id=oid,size=0,server_mtime=1700000000)

class ProviderCompatibilityTest(unittest.TestCase):
    def test_exact_native_login_and_metadata(self):
        reader=Reader([{"errno":0},{"info":[folder()]}])
        self.assertTrue(reader.check_login())
        self.assertEqual(reader.directory_identity(ROOT)["object_id"],"111")
        self.assertEqual(reader.calls[0][0],"/api/check/login")
        self.assertEqual(reader.calls[0][1]["web"],["1"])
        self.assertEqual(reader.calls[1][1]["dlink"],["1"])
    def test_folder_lookup_via_parent_when_filemetas_rejected(self):
        reader=Reader([{"errno":-7},{"errno":0,"list":[folder(),folder("/Fixture/Other",222)]}])
        self.assertEqual(reader.directory_identity(ROOT)["object_id"],"111")
        self.assertEqual(reader.calls[1][0],"/api/list")
        self.assertEqual(reader.calls[1][1]["dir"],["/Fixture"])
        self.assertNotIn("order",reader.calls[1][1])
    def test_no_fallback_for_expired_session(self):
        reader=Reader([{"errno":-6}])
        with self.assertRaises(CorpusError) as error:
            reader.directory_identity(ROOT)
        self.assertEqual(error.exception.code,"provider_session_expired")
        self.assertEqual(error.exception.provider_errno,-6)
        self.assertEqual(len(reader.calls),1)
    def test_missing_folder_not_granted(self):
        reader=Reader([{"errno":-7},{"errno":0,"list":[folder("/Fixture/Other",222)]}])
        with self.assertRaises(CorpusError) as error:
            reader.directory_identity(ROOT)
        self.assertEqual(error.exception.code,"directory_missing")
    def test_root_parent_not_enumerated_and_errno_retained(self):
        reader=Reader([{"errno":-7}])
        with self.assertRaises(CorpusError) as error:
            reader.directory_identity("/Artwork")
        self.assertEqual(error.exception.provider_errno,-7)
        self.assertEqual(error.exception.provider_operation,"filemetas")
        self.assertEqual(len(reader.calls),1)
    def test_missing_login_errno_not_accepted(self):
        reader=Reader([{}])
        with self.assertRaises(CorpusError):
            reader.check_login()

    def test_native_media_boundary(self):
        reader=TeraBoxReader(SCOPE,{"native_media_hosts":True})
        self.assertTrue(reader.permitted_destination("media.terabox.com",reader.media_hosts))
        self.assertTrue(reader.permitted_destination("dubox.com",reader.media_hosts))
        self.assertFalse(reader.permitted_destination("terabox.com.evil.example",reader.media_hosts))
        self.assertFalse(reader.permitted_destination("unrelated.example",reader.media_hosts))
        self.assertFalse(reader.permitted_destination("media.terabox.com",{"www.terabox.com"}))
        strict=TeraBoxReader(SCOPE,{})
        self.assertFalse(strict.permitted_destination("media.terabox.com",strict.media_hosts))
