"""Execute a manifest-authored native knowledge assessment over private packages.

Source-specific semantics, labels, expected results and presentation live in the
private scenario manifest. This generic harness checks temporary application,
negative cases, source preservation, persistence and portable replay.
"""
import argparse
import json
import subprocess
from pathlib import Path
from asterion.native_model import NativeModel
from build_source_knowledge import FrameHost,author,gate_rows,new,object_,sha


def at(value,pointer):
    for token in pointer.strip("/").split("/") if pointer else []:
        token=token.replace("~1","/").replace("~0","~")
        value=value[int(token)] if isinstance(value,list) else value[token]
    return value


def assertions(value,checks):
    for check in checks:
        actual=at(value,check["path"])
        if "equals" in check:assert actual==check["equals"],check
        if "length" in check:assert len(actual)==check["length"],check
        if "contains" in check:assert check["contains"] in actual,check
        if "excludes" in check:assert check["excludes"] not in actual,check


def main():
    if not __debug__:raise ValueError("qualification requires assertion checks; run without -O")
    qualifier_sha=sha(__file__)
    parser=argparse.ArgumentParser();parser.add_argument("scenario",type=Path);parser.add_argument("directory",type=Path)
    parser.add_argument("--runtime",required=True);parser.add_argument("--library",type=Path);args=parser.parse_args()
    scenario=json.loads(args.scenario.read_text(encoding="utf-8"));root=args.directory;runtime=args.runtime
    # This grant is host policy, chosen independently of any stored receipt.
    # Replaying an imported file must not grant the budget requested by that file.
    qualification_budget={"maxSteps":100000,"maxValueBytes":67108864}
    member_specs=scenario["members"];members={};originals={};bundles=[];bindings={};parameters={};references=[]
    for member,spec in member_specs.items():
        path=root/(spec["package"]+".astk")
        with NativeModel(runtime,path) as rpc:
            pin=rpc.initial["revision"];contract=rpc.ask("object",id="Contract")["value"]
            assert rpc.ask("verify")["verified"]
        originals[str(path)]={"revision":pin,"sha256":sha(path)}
        members[member]={"contract":spec["package"]+"/Contract"}
        bundles.append({"path":str(path),"revision":pin,"link":True})
        for facet,declaration in contract["facets"].items():
            chosen=facet==spec.get("valueFacet")
            parameter=spec["parameter"] if chosen else "pin_"+member+"_"+facet
            bindings[parameter]={"member":member,"facet":facet,"interface":declaration["interface"],"type":declaration["type"],"delivery":"value" if chosen else "reference"}
            parameters[parameter]="json"
            if not chosen:references.append(parameter)
    parameters.update(scenario["parameterTypes"])
    engine_name=scenario["id"]+"Method";engine=root/(engine_name+".asterion");new(runtime,engine,engine_name,"intelligence")
    imports=" ".join('use '+spec["package"]+' at "'+originals[str(root/(spec["package"]+".astk"))]["revision"]+'";' for spec in member_specs.values())
    body=scenario["expression"].replace("{{sourcePins}}","vector("+",".join(references)+")").replace("{{method}}",engine_name)
    declaration="export fn assess("+",".join(k+":"+v for k,v in sorted(parameters.items()))+") -> json = "+body+";"
    with NativeModel(runtime,engine,edit=True) as rpc:
        author(rpc,embedded=bundles)
        for helper in scenario.get("helpers",[]):
            rpc.ask("compileAdd",expected=rpc.ask("inspect")["revision"],source=f"asterion 2; package {engine_name} intelligence; "+imports+helper.replace("{{method}}",engine_name))
        rpc.ask("compileAdd",expected=rpc.ask("inspect")["revision"],source=f"asterion 2; package {engine_name} intelligence; "+imports+declaration)
        engine_pin=rpc.ask("inspect")["revision"]
    check_name=scenario["id"]+"Checks";checks_path=root/(check_name+".astmodel");new(runtime,checks_path,check_name,"model")
    with NativeModel(runtime,checks_path,edit=True) as rpc:
        author(rpc,embedded=bundles)
        rpc.ask("compileAdd",expected=rpc.ask("inspect")["revision"],source=f"asterion 2; package {check_name} model; "+imports+scenario["evaluator"])
        checks_pin=rpc.ask("inspect")["revision"]
    for p,pin in [(engine,engine_pin),(checks_path,checks_pin)]:originals[str(p)]={"revision":pin,"sha256":sha(p)}
    name=scenario["id"];path=root/(name+".asterion");new(runtime,path,name,"intelligence")
    checks=[{**c,"entry":check_name+"/"+c["entry"]} for c in scenario["checks"]]
    plan=object_("Composition","knowledge:composition",{"version":1,"members":members,"bindings":bindings,
        "execution":{"kind":"core","target":engine_name+"/assess"},"checks":checks})
    displays=[]
    for package in scenario.get("sourceDisplays",[]):
        p=root/(package+"Sources.asta")
        with NativeModel(runtime,p) as rpc:pin=rpc.initial["revision"]
        displays.append({"path":str(p),"revision":pin,"link":True});originals[str(p)]={"revision":pin,"sha256":sha(p)}
    replace=lambda value:json.loads(json.dumps(value).replace("{{app}}",name))
    with NativeModel(runtime,path,edit=True) as rpc:
        state=author(rpc,embedded=bundles+displays+[{"path":str(engine),"revision":engine_pin,"link":True},{"path":str(checks_path),"revision":checks_pin,"link":True}],
            home="Workspace",objects=[plan,object_("Query","core:data",scenario["inputs"],True),object_("Assessment","core:data",{},True),
                object_("Gates","core:data",gate_rows()),*replace(scenario["objects"])])
        revision=state["revision"]
        base={"address":name+"/Composition","expected":revision,"inputs":scenario["inputs"],"seed":scenario["seed"],"verifyResources":True,"executionBudget":qualification_budget}
        composed=rpc.ask("knowledgeCompose",**base)
        assert not composed["losses"] and composed["sourceAuthorityPreserved"]
        temporary=rpc.ask("knowledgeApply",**base);assert not temporary["committed"]
        assertions(temporary,scenario["assertions"])
        assert rpc.ask("knowledgeApply",**base)==temporary
        negative=[]
        for case in scenario["negativeCases"]:
            query={**base,"inputs":{**base["inputs"],**case["inputs"]},"id":"Rejected"}
            try:rpc.ask("knowledgeApply",**query)
            except ValueError as exc:
                assert case["error"] in str(exc);negative.append({"name":case["name"],"error":str(exc)})
            else:raise AssertionError("negative application accepted: "+case["name"])
            assert rpc.ask("inspect")["revision"]==revision
        # Exercise the same assessment through the ordinary native workspace tool.
        rpc.ask("presentation",mode="read")
        direct_tool=rpc.ask("knowledgeApply",address=base["address"],expected=revision,inputs=base["inputs"],seed=0)
        tool=rpc.ask("workspaceRun",expected=revision,node="AssessTool")
        assertions(tool,[c for c in scenario["assertions"] if c["path"].startswith("/result/")])
        # Workspaces deliberately use the ordinary host's default seed (0).
        # Compare with that exact direct invocation rather than pretending it
        # is the separately seeded application used for the replay receipt.
        assert tool["result"]==direct_tool["result"]
        assert tool["execution"]["computation"]["execution"]==direct_tool
        revision=rpc.ask("inspect")["revision"]
        saved=rpc.ask("knowledgeApply",**{**base,"expected":revision},id="SourceAssessment")
        assert saved["committed"]
        final=rpc.ask("inspect")["revision"]
    duplicate=root/(name+"Portable.asterion")
    subprocess.run([runtime,"duplicate",str(path),str(duplicate)],check=True,capture_output=True)
    with NativeModel(runtime,duplicate) as rpc:
        assert rpc.initial["revision"]==final and rpc.ask("verify")["verified"]
        replay=rpc.ask("knowledgeReplay",id="SourceAssessment",executionBudget=qualification_budget)
        assert replay["verified"] and rpc.ask("inspect")["revision"]==final
        persisted=rpc.ask("object",id="SourceAssessment")
        assertions(persisted["value"]["receipt"],scenario["assertions"])
    for filename,pin in originals.items():
        with NativeModel(runtime,filename) as rpc:assert rpc.initial["revision"]==pin["revision"]
        assert sha(filename)==pin["sha256"]
    receipt={"scenarioSha256":sha(args.scenario),"runtimeSha256":sha(runtime),"qualifierSha256":qualifier_sha,"sourceFilesUnchanged":originals,
        "temporary":temporary,"negativeCases":negative,"nativeWorkspaceTool":tool,"saved":saved,"portableReplay":replay,"portableReplayHostGrant":qualification_budget,
        "output":{"path":str(path),"sha256":sha(path),"revision":final},"gates":gate_rows()}
    if args.library:
        host=FrameHost(args.library);receipt["nativeLibrarySha256"]=sha(args.library)
        receipt["frames"]=[host.render(path,root/(name+"-desktop.png"),edit=True),host.render(path,root/(name+"-phone.png"),width=390,height=844,edit=True)]
    if sha(__file__)!=qualifier_sha:raise ValueError("qualifier changed while it was running")
    (root/(name+"-evidence.json")).write_text(json.dumps(receipt,ensure_ascii=False,indent=2)+"\n",encoding="utf-8")
    print(json.dumps({"passed":True,"id":name,"revision":final,"savedReceipt":"SourceAssessment","portableReplay":replay["verified"],"sourceFilesUnchanged":len(originals)}))


if __name__=="__main__":main()
