from tempfile import TemporaryDirectory
import unittest
from pathlib import Path
from asterion.store import *
from asterion.engine import Environment
from asterion.language import compile_source
from asterion.migrate import migrate
from asterion.reason import check_formula,verify_derivation
from asterion.evolution import evolve,replay
from asterion.components import execute
import wasmtime

SOURCE="""asterion 2; package Lab intelligence;
data points : core:data = [1,2,3,4];
export fn select(c:int) -> list = filter(read(Lab/points), x => c < x);
export fn estimate(candidate:int,sample:int) -> int = candidate * sample;
gap quality "Owner assessment required";
export fn assess() -> json = read(Lab/quality);
"""
class Execution(unittest.TestCase):
    def setUp(self):
        d=TemporaryDirectory()
        self.addCleanup(d.cleanup)
        self.root=Path(d.name)
        self.lab=Package(self.root/"lab",create=True)
        self.addCleanup(self.lab.close)
        self.lab.commit(expected=None,**compile_source(SOURCE))
        self.env=Environment(self.lab)
    def test_typed_source(self):
        self.assertEqual(self.env.run("Lab/select",{"c":2})["result"],[3,4])
        with self.assertRaises(Fault) as caught: self.env.run("Lab/assess")
        self.assertEqual(caught.exception.code,"E_SEMANTIC")
        with self.assertRaises(Fault) as caught: compile_source(SOURCE.replace("candidate * sample","false * sample"))
        self.assertEqual(caught.exception.context["object"],"estimate")
    def test_old_graph_equivalence(self):
        migrate(Path("examples/kinetic").glob("*"),self.root)
        with Package(self.root/"Aperture.asterion") as p, Package(self.root/"Motion.astk") as m, Package(self.root/"Mechanism.astk") as k:
            env=Environment(p,[m,k])
            self.assertEqual(env.run("Aperture/frame",{"tick":10})["result"]["openingArea"],10560)
    def test_proof(self):
        p={"implies":["Solid","Occupied"]}
        self.assertEqual(verify_derivation([p,"Solid"],[{"rule":"premise","index":0},{"rule":"premise","index":1},
                         {"rule":"modus_ponens","implication":0,"antecedent":1}],"Occupied")["state"],"proven")
        x=dict(op="input",name="x")
        neg=dict(op="lt",args=[x,dict(op="lit",value=0)])
        v={"variables":{"x":"int"},"assumptions":[neg],"claim":neg}
        self.assertEqual(check_formula(v)["state"],"computationally_verified")
        self.assertEqual(check_formula({**v,"assumptions":[]})["state"],"refuted")
        self.assertEqual(check_formula({**v,"assumptions":[neg,dict(op="not",args=[neg])]})["state"],"contradictory")
    def test_evolution(self):
        with Package(self.root/"state",create=True) as state:
            initial=state.commit(expected=None,package_id="State",profile="model",objects=[
                dict(id="slope",type="model:parameter",value=1,authority="evolvable",refs=[])])
            policy=dict(evaluator=self.lab.head(),entry="Lab/estimate",target="slope",package="State",candidates=[0,2,3],
                        train=[{"input":2,"target":6}],holdout=[{"input":4,"target":12}])
            report=evolve(state,"main",initial,self.env,policy,authorize=digest(canonical(policy)))
            self.assertEqual(report["selected"],3)
            self.assertEqual(replay(state,state.head(),report["experiment"],self.env)["selected"],3)
            state.restore("main",state.head(),initial)
            self.assertEqual(state.object("slope")["value"],1)
    def test_component(self):
        raw=wasmtime.wat2wasm('(module (func (export "double") (param i32) (result i32) local.get 0 i32.const 2 i32.mul))')
        from importlib.metadata import version
        desc=dict(abi="wasm/i32-v1",backend="wasmtime/"+version("wasmtime"),inputs={"x":"int"},output="int",
                  parameters=["x"],capabilities=["compute.wasm"],fuel=500,memory=65536,export="double",resource="code",sha256=digest(raw))
        rev=self.lab.commit(expected=self.lab.head(),objects=[dict(id="double",type="component:wasm",value=desc,refs=[])],
                            resources={"code":bytes(raw)},entrypoints=["double"])
        env=Environment(self.lab)
        with self.assertRaises(Fault): env.run("Lab/double",{"x":3})
        self.assertEqual(env.run("Lab/double",{"x":3},grants=["compute.wasm"])["result"],6)
        with self.assertRaises(Fault) as caught:
            execute(self.lab,rev,{**desc,"fuel":1},{"x":3},{"compute.wasm"})
        self.assertEqual(caught.exception.code,"E_LIMIT")
