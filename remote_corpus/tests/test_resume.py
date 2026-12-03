import hashlib
import json
import os
import tempfile
import unittest
from contextlib import contextmanager
from pathlib import Path
from unittest.mock import patch
from remote_corpus.provider import CorpusError,ProviderRateGate,TeraBoxReader,retry_seconds
from remote_corpus.client import Client,retrieve
from remote_corpus.tests.test_gateway import TestGateway,Fake,SCOPE,ROOT,DATA,metadata,TOKEN
from remote_corpus.service import Gateway

class Clock:
    def __init__(self):
        self.now=100.
    def __call__(self):
        return self.now
    def sleep(self,delay):
        self.now+=delay

class RateGateTest(unittest.TestCase):
    def test_shared_cooldown_does_not_issue_new_requests(self):
        clock=Clock()
        gate=ProviderRateGate(clock=clock,sleep=clock.sleep)
        gate.acquire();gate.release()
        self.assertEqual(gate.throttle("120"),120)
        with self.assertRaises(CorpusError) as limited:
            gate.acquire()
        self.assertEqual(limited.exception.status,429)
        self.assertEqual(limited.exception.retry_after,120)
        clock.sleep(120)
        gate.acquire();gate.release()
        self.assertGreaterEqual(gate.throttle(),60)

    def test_http_date(self):
        self.assertEqual(retry_seconds("Thu, 01 Jan 1970 00:01:00 GMT",now=0),60)

    def test_real_transport_429_is_shared_without_retry(self):
        clock=Clock()
        gate=ProviderRateGate(clock=clock,sleep=clock.sleep)
        reader=TeraBoxReader(SCOPE,{},rate_gate=gate)
        with patch("remote_corpus.provider.http.client.HTTPSConnection") as factory:
            response=factory.return_value.getresponse.return_value
            response.status=429
            response.getheader.return_value="75"
            for attempt in range(2):
                with self.assertRaises(CorpusError) as err:
                    reader.request("https://www.terabox.com/api/list",{},{"www.terabox.com"})
                self.assertEqual(err.exception.retry_after,75)
            self.assertEqual(factory.call_count,1)
            response.close.assert_called_once()

class PartialListingTest(TestGateway):
    def test_resume_after_mid_recursive_listing_429(self):
        folder=metadata(ROOT+"/child",10)
        folder["folder"]=True;folder["mime"]=None
        child=metadata(ROOT+"/child/next.png",11)
        class Throttled(Fake):
            limited=True
            def list_page(self,path,page):
                if page!=1:
                    return []
                if path==ROOT:
                    return [metadata(),folder]
                if Throttled.limited:
                    raise CorpusError("provider_rate_limited",429,93)
                return [child]
        self.gateway=Gateway(self.cfg,Throttled)
        first=self.call("/v1/list",dict(root=ROOT,media="image",limit=50))
        self.assertEqual(first["state"],"rate_limited")
        self.assertEqual(first["retry_after_seconds"],93)
        self.assertEqual([x["asset_id"] for x in first["items"]],[metadata()["asset_id"]])
        Throttled.limited=False
        second=self.call("/v1/list",dict(root=ROOT,media="image",limit=50,cursor=first["next_cursor"]))
        self.assertEqual([x["asset_id"] for x in second["items"]],[child["asset_id"]])
        self.assertIsNone(second["next_cursor"])

    def test_missing_knowledge_never_blocks_original(self):
        self.config["knowledge"]={"snapshot_id":"missing","fusion":str(self.dir/"missing.db")}
        self.save()
        self.assertIsNone(self.call("/v1/scopes",{})["knowledge_revision"])
        value=self.call("/v1/list",dict(root=ROOT))["items"][0]
        self.assertEqual(value["knowledge"]["knowledge_status"],"knowledge_store_unavailable")
        result=self.call("/v1/original",dict(path=value["path"],asset_id=value["asset_id"],
            revision=value["revision"],offset=0,length=len(DATA)))
        self.assertEqual(result[0],DATA)

class RealRangeTest(unittest.TestCase):
    def test_bounded_read_releases_slot_before_post_identity(self):
        gate=ProviderRateGate(spacing=0,concurrency=1)
        reader=TeraBoxReader(SCOPE,{},rate_gate=gate)
        asset=metadata()
        calls=[]
        class Response:
            status=206
            def getheader(self,k,default=None):
                return {"Content-Range":f"bytes 0-{len(DATA)-1}/{len(DATA)}",
                        "Content-Type":"image/png"}.get(k,default)
            def read(self,n):
                return DATA
        @contextmanager
        def request(*args):
            gate.acquire()
            try:
                yield Response()
            finally:
                gate.release()
        def details(path):
            gate.acquire()
            try:
                calls.append(path)
                return asset,"https://www.terabox.com/file"
            finally:
                gate.release()
        reader.request=request;reader.details=details
        result=reader.read(asset,asset["path"],0,len(DATA),lambda:None,
                           resolved=(asset,"https://www.terabox.com/file"))
        self.assertEqual(result,DATA)
        self.assertEqual(calls,[asset["path"]])

class ResumeTest(unittest.TestCase):
    def test_partial_bytes_survive_throttle_and_resume_exact_offset(self):
        class Interrupted:
            offsets=[]
            limited=True
            def range(self,asset,offset,length):
                self.offsets.append(offset)
                if offset>0 and self.limited:
                    raise CorpusError("provider_rate_limited",429,90)
                return DATA[offset:offset+length]
        with tempfile.TemporaryDirectory() as temp:
            path=Path(temp)/"selected.png"
            client=Interrupted()
            with self.assertRaises(CorpusError):
                retrieve(client,metadata(),path,5)
            state_path=path.with_name(path.name+".nexus-resume.json")
            state=json.loads(state_path.read_text())
            self.assertEqual(state["offset"],5)
            self.assertFalse(path.exists())
            self.assertEqual(path.with_name(path.name+".nexus-part").read_bytes(),DATA[:5])
            with self.assertRaises(CorpusError) as waiting:
                retrieve(client,metadata(),path,5)
            self.assertEqual(waiting.exception.status,429)
            state["retry_not_before"]=0
            state_path.write_text(json.dumps(state))
            client.limited=False;client.offsets=[]
            receipt=retrieve(client,metadata(),path,5)
            self.assertEqual(client.offsets[0],5)
            self.assertEqual(path.read_bytes(),DATA)
            self.assertTrue(receipt["provider_checksum_verified"])
            self.assertEqual(receipt["sha256"],hashlib.sha256(DATA).hexdigest())
            self.assertFalse(state_path.exists())

    def test_rejects_bad_range_hash(self):
        client=Client("https://fixture.example","not-read",retry_budget=0)
        asset=metadata()
        client.request=lambda *args,**kwargs:(206,{"content-range":f"bytes 0-4/{len(DATA)}",
            "etag":'"'+asset["revision"]+'"',"content-type":"application/octet-stream",
            "content-length":"5","x-nexus-chunk-sha256":"0"*64},DATA[:5])
        with self.assertRaises(CorpusError) as bad:
            client.range(asset,0,5)
        self.assertEqual(bad.exception.code,"gateway_range_integrity_failed")

    def test_client_honors_retry_after_without_retrying_revocation(self):
        clock=Clock()
        client=Client("https://fixture.example","not-read",retry_budget=120,
                      clock=clock,sleep=clock.sleep)
        calls=[]
        def once(*args):
            calls.append(clock.now)
            if len(calls)==1:
                raise CorpusError("provider_rate_limited",429,60)
            raise CorpusError("authentication_revoked_or_invalid",401)
        client._once=once
        with self.assertRaises(CorpusError) as denied:
            client.request("/v1/original",{})
        self.assertEqual(denied.exception.status,401)
        self.assertEqual(calls,[100.,160.])
