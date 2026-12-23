from argparse import ArgumentParser
from contextlib import ExitStack
from pathlib import Path
import json,sys,sqlite3
from .store import Package,Fault

def main():
    parser=ArgumentParser(prog="python -m asterion")
    cmds=parser.add_subparsers(dest="cmd",required=True)
    for name in ["inspect","verify","rpc","studio"]:
        cmd=cmds.add_parser(name);cmd.add_argument("file",type=Path)
        cmd.add_argument("--native-library",type=Path,help="explicitly installed native shared library")
        cmd.add_argument("--native-options",type=Path,help="host trust, publication and native resource capabilities")
        if name in ("rpc","studio"):
            cmd.add_argument("--dep",type=Path,action="append",default=[])
            cmd.add_argument("--edit",action="store_true")
            cmd.add_argument("--policy",type=Path,help="host-approved independent experiment policy")
            cmd.add_argument("--wasm",action="store_true")
        if name=="rpc": cmd.add_argument("request",help="JSON session request")
        if name=="studio": cmd.add_argument("--port",default=0,type=int)
    c=cmds.add_parser("compile");c.add_argument("source",type=Path);c.add_argument("output",type=Path);c.add_argument("--dep",type=Path,action="append",default=[])
    c=cmds.add_parser("migrate");c.add_argument("directory",type=Path);c.add_argument("files",type=Path,nargs="+")
    a=parser.parse_args()
    with ExitStack() as stack:
        if a.cmd in ("inspect","verify","rpc","studio"):
            from .native_host import is_neutral
            if is_neutral(a.file):
                from .native_host import NativeLibrary
                options=json.loads(a.native_options.read_text()) if a.native_options else {}
                options={**options,"dependencies":[str(p) for p in getattr(a,"dep",[])],
                    "edit":getattr(a,"edit",False),"compute":getattr(a,"wasm",False),
                    "inspectUntrusted":options.get("inspectUntrusted",not bool(options.get("trustedKeys")))}
                session=stack.enter_context(NativeLibrary(a.native_library).open(a.file,**options))
                if a.cmd=="studio":
                    from .studio import serve
                    serve(session,a.port)
                    return
                request={"method":"inspect"} if a.cmd=="inspect" else ({"method":"verifyClosure","history":True} if a.cmd=="verify" else json.loads(a.request))
                print(json.dumps(session.request(request),indent=2))
                return
        deps=[stack.enter_context(Package(p)) for p in getattr(a,"dep",[])]
        if a.cmd=="compile":
            from .language import compile_source
            src=compile_source(a.source.read_text(),{p.manifest()["id"]:p for p in deps})
            p=stack.enter_context(Package(a.output,create=True))
            result={"revision":p.commit(expected=None,**src)}
        elif a.cmd=="migrate":
            from .migrate import migrate
            result=migrate(a.files,a.directory)
        else:
            p=stack.enter_context(Package(a.file,writable=getattr(a,"edit",False)))
            if a.cmd=="inspect": result=p.manifest()
            elif a.cmd=="verify": result={"revision":p.head(),"verifiedSnapshots":p.verify()}
            else:
                from .sdk import Session
                session=Session(p,deps,edit=a.edit,policy=json.loads(a.policy.read_text()) if a.policy else None,grants=["compute.wasm"] if a.wasm else [])
                if a.cmd=="studio":
                    from .studio import serve
                    serve(session,a.port)
                    return
                result=session.request(json.loads(a.request))
        print(json.dumps(result,indent=2))
if __name__=="__main__":
    try: main()
    except (Fault,OSError,sqlite3.Error,ValueError,KeyError,TypeError) as e:
        print(json.dumps({"code":getattr(e,"code","E_FORMAT"),"message":str(e),"context":getattr(e,"context",{})}),file=sys.stderr)
        sys.exit(1)
