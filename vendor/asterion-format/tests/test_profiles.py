from pathlib import Path
from unittest import TestCase
from tempfile import TemporaryDirectory
import hashlib,shutil,random,subprocess,sys
from asterion.store import *
from asterion.sdk import Session
from asterion.nexus import freeze_original
from asterion.evolution import replay
from asterion.engine import Environment
from asterion.migrate import migrate
import sqlite3

PKG=Path("samples/packages")
class Profiles(TestCase):
    def test_adapter(self):
        with Package(PKG/"Projection.astmodel") as p:
            s=Session(p)
            req=dict(method="model",params=dict(address="Projection/linear",adapter="adapter",conditioning={"interface":"feature-pair/v1","values":[2,1]}))
            self.assertLess(max(abs(x-y) for x,y in zip(s.request(req)["values"],[4,0])),.00001)
            self.assertNotEqual(p.head(),p.head("initial"))
            req["params"]["conditioning"]["interface"]="unregistered"
            with self.assertRaises(Fault): s.request(req)
    def test_training_split(self):
        with Package(PKG/"Evaluator.asterion") as p:
            s=Session(p)
            data=[s.request(dict(method="example",params={"entry":"Evaluator/dataset","index":i})) for i in range(24)]
            self.assertEqual(len({x["id"] for x in data}),24)
            self.assertEqual({x["split"] for x in data},{"train","holdout"})
            self.assertEqual(data[6],s.request(dict(method="example",params={"entry":"Evaluator/dataset","index":6})))
    def test_evolution_fixture(self):
        with Package(PKG/"Calibration.astmodel") as p, Package(PKG/"Evaluator.asterion") as e:
            log=next(x for x in p.manifest()["objects"] if x.startswith("Experiment."))
            self.assertEqual(replay(p,p.head(),log,Environment(e))["selected"],3)
    def test_nested_and_composed_document(self):
        with Package(PKG/"FieldNotes.asterion") as p:
            s=Session(p)
            self.assertEqual(len(s.request({"method":"run","params":{"entry":"FieldNotes/deeper","inputs":{"limit":60}}})["result"]),2)
            self.assertEqual(s.env.inspect("Echo/waveform")["value"]["resource"],"sound")
    def test_character_mesh(self):
        with Package(PKG/"Cranial.asterion") as p, Package(PKG/"Ione.astk") as i, Package(PKG/"ConceptMechanics.astk") as c:
            s=Session(p,[i,c],grants=["compute.wasm"])
            inputs={"strategy":0,"expression":65,"divergence":35}
            run=lambda:s.request({"method":"run","params":{"entry":"Cranial/construct","inputs":inputs}})["result"]
            counts=[]
            for strategy in range(3):
                inputs["strategy"]=strategy
                a=run()
                self.assertEqual(a,run())
                self.assertTrue(all(len(set(face))==3 and max(face)<len(a["vertices"]) for face in a["faces"]))
                counts.append((len(a["vertices"]),len(a["faces"])))
            self.assertEqual(len(set(counts)),3)
    def test_nexus_contract(self):
        data=b"original-content"*100
        class RangeClient:
            def range(self,asset,start,length):return data[start:start+length]
        with TemporaryDirectory() as d,Package(Path(d)/"e.astk",create=True) as p:
            rev=p.commit(expected=None,package_id="Evidence",profile="knowledge")
            asset=dict(revision="sample",size_bytes=len(data),asset_id="local-contract-fixture",provider_md5=hashlib.md5(data).hexdigest())
            freeze_original(p,rev,RangeClient(),asset,object_id="Original",authorized_revision="sample")
            self.assertEqual(b"".join(p.stream("Original")),data)
    def test_seeded_canonical_property(self):
        rng=random.Random(18)
        for _ in range(200):
            value={chr(rng.randrange(1,0x10000)):rng.randrange(-999,999) for _ in range(15)}
            self.assertEqual(parse(canonical(value)),value)
    def test_interrupted_writer_and_two_handles(self):
        with TemporaryDirectory() as d:
            path=Path(d)/"x"
            shutil.copyfile(PKG/"Waves.asterion",path)
            with Package(path,writable=True) as a,Package(path,writable=True) as b:
                first=a.head()
                subprocess.run([sys.executable,"-c","import sqlite3,os,sys; c=sqlite3.connect(sys.argv[1]); c.execute('BEGIN IMMEDIATE');c.execute('DELETE FROM heads');os._exit(17)",str(path)],check=False)
                self.assertEqual(a.head(),first)
                a.commit(expected=first,reason="a")
                with self.assertRaises(Fault): b.commit(expected=first,reason="b")
    def test_legacy_state(self):
        with TemporaryDirectory() as d:
            path=Path(d)/"history.aststate"
            subprocess.run(["node","--input-type=module","-e","import {runtime as r} from './reference/runtime.mjs';import{writeFileSync}from'node:fs';writeFileSync(process.argv[1],r.pack({id:'History',profile:'state',objects:[]}));",str(path)],check=True)
            out=Path(d)/"new"
            migrate([path],out)
            with Package(out/"History.astmodel") as p:
                self.assertEqual(p.manifest()["metadata"]["org.asterion.migration"]["profile"],"state")
