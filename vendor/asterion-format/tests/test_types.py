from tempfile import TemporaryDirectory
from pathlib import Path
import unittest
from asterion.store import Package,Fault
from asterion.engine import Environment
class TypeSystem(unittest.TestCase):
    def test_inheritance_units_and_nary_roles(self):
        def obj(k,t,v,**fields):return dict(id=k,type=t,value=v,refs=[],**fields)
        with TemporaryDirectory() as d,Package(Path(d)/"types",create=True) as p:
            a=obj("Duration","schema:type",dict(name="time:duration",fields={"elapsed":{"type":"int","unit":"ms"}}))
            b=obj("Pulse","schema:type",dict(name="time:pulse",parents=["T/Duration"]))
            pulse=obj("event","time:pulse",{"elapsed":350},schema="T/Pulse",units={"elapsed":"ms"})
            rel=obj("coincidence","relation:coincidence",{"arity":3})
            rel["refs"]=[{"relation":role,"type":"time:duration","target":"T/event"} for role in ["start","peak","end"]]
            rev=p.commit(expected=None,package_id="T",profile="knowledge",objects=[a,b,pulse,rel])
            env=Environment(p)
            self.assertEqual(len(env.query(type="time:duration")),1)
            env.validate_edges("T",rel)
            p.commit(expected=rev,objects=[{**pulse,"units":{"elapsed":"s"}}])
            with self.assertRaises(Fault):Environment(p).inspect("T/event")
