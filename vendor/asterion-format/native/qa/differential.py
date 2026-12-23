"""Semantic comparisons against the independent v0.2 reference implementations."""
import json,subprocess,tempfile
from pathlib import Path
from asterion.store import Package,canonical
from asterion.language import compile_source
from asterion.engine import Environment
from asterion.migrate import migrate
from asterion.model import infer
from asterion.rig import pose

ROOT=Path("samples/packages")
BIN=Path("native/target/debug/asterion-store").resolve()
def call(path,q,*args):
    raw=subprocess.check_output([BIN,"rpc",path,*args],input=json.dumps(q).encode()+b"\n")
    response=json.loads(raw)
    if "error" in response:raise RuntimeError(response)
    return response["ok"]
def main():
    report={}
    with tempfile.TemporaryDirectory() as work:
        d=Path(work);sha={}
        for src in Path("samples/source").glob("*.ast"):
            args=compile_source(src.read_text())
            with Package(d/(src.stem+".py"),create=True) as py: expected=py.commit(expected=None,**args)
            got=subprocess.check_output([BIN,"compile",src,d/src.stem],text=True).strip()
            assert got==expected;sha[src.name]=got
        report["sourceCompilation"]=sha
        files=list(Path("examples/kinetic").glob("*"))
        expected=migrate(files,d/"python")
        native=json.loads(subprocess.check_output([BIN,"migrate",d/"native",*files]))
        assert expected==native
        report["legacyMigration"]=native
    deps=[ROOT/"ConceptMechanics.astk",ROOT/"Ione.astk"]
    mesh=Path("samples/native/Cranial.asterion")
    with Package(mesh) as p, Package(deps[0]) as a, Package(deps[1]) as b:
        env=Environment(p,[a,b]);counts=[]
        for i in range(3):
            args=dict(strategy=i,expression=65,divergence=35)
            py=env.run("Cranial/construct",args,grants=["compute.wasm"])
            rs=call(mesh,dict(method="run",entry="Cranial/construct",inputs=args),"--wasm",*deps)
            assert canonical(py["result"])==canonical(rs["result"])
            counts.append([len(rs["result"]["vertices"]),len(rs["result"]["faces"])])
        report["independentWasmGeometry"]=counts
    path=ROOT/"Array.astk"
    with Package(path) as p:
        env=Environment(p)
        for t in range(32):
            assert pose(env,"Array/joints",t)==call(path,dict(method="pose",address="Array/joints",tick=t))
        report["comparedSkinnedPoses"]=32
    path=ROOT/"Projection.astmodel"
    with Package(path) as p:
        for adapter in (None,"adapter"):
            for values in [[2,1],[-1,3],[7,4],[0,0]]:
                c={"interface":"feature-pair/v1","values":values}
                py=infer(p,p.head(),"linear",c,adapter)
                rs=call(path,dict(method="infer",id="linear",adapter=adapter,conditioning=c))
                assert max(abs(a-b) for a,b in zip(py["values"],rs["values"]))<1e-5
        report["comparedModelOutputs"]=8
    print(json.dumps(report,indent=2,sort_keys=True))
if __name__=="__main__":main()
