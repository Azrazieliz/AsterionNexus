"""Cross-check independent writers/readers, including Unicode order and compressed range reads."""
from pathlib import Path
import tempfile,subprocess,json
from asterion.store import Package,canonical,CHUNK
from asterion.engine import Environment
from asterion.migrate import migrate
NATIVE=Path("native/target/debug/asterion-store").resolve()
JS=Path("reference/v2.mjs").resolve().as_uri()
def node(source,*args):
    return subprocess.check_output(["node","--no-warnings","--input-type=module","-e",f"import {{openPackage,writePackage}} from '{JS}';"+source,*map(str,args)])
def run():
    with tempfile.TemporaryDirectory() as d:
        a,b=Path(d)/"a.astk",Path(d)/"b.astk"
        obj={"id":"Meaning","type":"core:data","value":{"\U00010001":"é","\ue001":True,"test":"\x7f"},"refs":[]}
        with Package(a,create=True) as p:
            initial=p.commit(expected=None,package_id="K",profile="knowledge",objects=[obj])
            other=node("console.log(writePackage(process.argv[1],'K',[JSON.parse(process.argv[2])]))",b,canonical(obj).decode()).decode().strip()
            assert initial==other
            p.commit(expected=initial,resources={"bytes":b"x"*CHUNK+b"ending"})
        with Package(b) as p:
            assert p.object("Meaning")==obj and p.verify()==1
        for path in [a,b]:
            assert json.loads(subprocess.check_output([NATIVE,"object",path,"Meaning"]))==obj
            assert json.loads(node("const p=openPackage(process.argv[1]);console.log(JSON.stringify(p.object('Meaning')));p.close()",path))==obj
        assert subprocess.check_output([NATIVE,"range",a,"bytes",str(CHUNK-2),str(CHUNK+3)])==b"xxend"
        roots=Path("samples/packages")
        for name,entry,params in [("FieldNotes","deeper",{"limit":60}),("Waves","frame",{"tick":21}),("Cells","step",{"tick":1,"state":[1]*32})]:
            path=roots/(name+".asterion")
            with Package(path) as p:
                addr=f"{name}/{entry}"
                python=Environment(p).run(addr,params)
                rust=json.loads(subprocess.check_output([NATIVE,"run",path,addr,json.dumps(params)]))
                assert rust==python,(entry,rust,python)
        migrated=Path(d)/"migrated"
        v1=Path("examples/kinetic")
        migrate(v1.glob("*"),migrated)
        js=Path("reference/runtime.mjs").resolve().as_uri()
        legacy=json.loads(subprocess.check_output(["node","--input-type=module","-e",f"import {{runtime}} from '{js}';"
            +"import fs from 'node:fs';const packages=fs.readdirSync('examples/kinetic').map(p=>fs.readFileSync('examples/kinetic/'+p));"
            +"const env=runtime.compose('Aperture',packages);console.log(JSON.stringify(Array.from({length:21},(_,tick)=>env.run('Aperture/frame',{tick}).result)))"]))
        path=migrated/"Aperture.asterion";deps=[migrated/"Motion.astk",migrated/"Mechanism.astk"]
        with Package(path) as root,Package(deps[0]) as m,Package(deps[1]) as k:
            env=Environment(root,[m,k])
            for tick,result in enumerate(legacy):
                params={"tick":tick}
                python=env.run("Aperture/frame",params)
                rust=json.loads(subprocess.check_output([NATIVE,"run",path,"Aperture/frame",json.dumps(params),*deps]))
                assert rust==python and rust["result"]==result
        return {"identicalNativeAndPythonReceipts":24,"comparedLegacyOracleFrames":21,"writers":["python","javascript"],"readers":["rust","javascript","python"],"identicalSnapshot":initial}
if __name__=="__main__": print(json.dumps(run()))
