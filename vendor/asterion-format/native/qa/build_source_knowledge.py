"""Build source-pinned private knowledge packages from an explicit local manifest.

No owner corpus, annotations, approval labels, or generated artwork is shipped in
this script. Inputs and outputs are supplied by the caller. Original bytes are
preserved in embedded asset packages; supported semantic operations run natively.
"""
import argparse
import ctypes
import hashlib
import json
import re
import subprocess
from pathlib import Path

from asterion.native_model import NativeModel


def sha(path):
    with Path(path).open("rb") as stream:return hashlib.file_digest(stream,"sha256").hexdigest()


def object_(name,kind,value,editable=False):
    return {"id":name,"type":kind,"refs":[],"authority":"editable" if editable else "fixed","value":value}


def new(runtime,path,name,profile):
    subprocess.run([runtime,"new",str(path),name,profile],check=True,capture_output=True)


def author(rpc,**fields):
    return rpc.ask("author",expected=rpc.ask("inspect")["revision"],**fields)


def compile_add(rpc,name,source):
    return rpc.ask("compileAdd",expected=rpc.ask("inspect")["revision"],source=f"asterion 2; package {name} knowledge; "+source)


def full_taxonomy(spec):
    """Preserve every legacy leaf in full and check the authored graph against it."""
    original=Path(spec["original"]).read_text(encoding="utf-8")
    overlay=json.loads(Path(spec["overlay"]).read_text(encoding="utf-8"))
    specialists=json.loads(Path(spec["specialists"]).read_text(encoding="utf-8"))
    roster=original.split("## 5. SELECTABLE CHARACTER CONCEPT ENTRIES",1)[1].split("## 6. VARIANT / SUBCONCEPT REGISTRY",1)[0]
    headings=list(re.finditer(r"(?m)^### (SC\d+) — (.+)$",roster))
    definitions={}
    for i,match in enumerate(headings):
        code,title=match.groups();section=roster[match.start():headings[i+1].start() if i+1<len(headings) else len(roster)]
        if code in definitions:raise ValueError("duplicate original concept identity")
        definitions[code]={"id":code,"name":title,"originalContract":section,"source":{"sha256":sha(spec["original"]),"heading":match.group(0)},"status":"original-canonical-contract; rendered competence not established"}
    if set(definitions)!={x["id"] for x in overlay["legacyContracts"]}:raise ValueError("legacy full-contract coverage mismatch")
    for entry in overlay["legacyContracts"]:
        if definitions[entry["id"]]["name"]!=entry["name"]:raise ValueError("legacy source identity mismatch")
        definitions[entry["id"]]["registrySource"]=entry
    for entry in overlay["newContracts"]:
        if entry["id"] in definitions:raise ValueError("new identity collides with original")
        definitions[entry["id"]]=entry
    for population in specialists["populations"]:
        for entry in population["records"]:
            if entry["id"] in definitions:raise ValueError("specialist identity collision")
            definitions[entry["id"]]={**entry,"population":population["code"],"sourceStatus":specialists["status"]}
    materialization={}
    matches=list(re.finditer(r"(?m)^### ((?:MK|T)\d+) — (.+)$",original))
    for i,match in enumerate(matches):
        code,title=match.groups();end=matches[i+1].start() if i+1<len(matches) else len(original)
        boundary=re.search(r"(?m)^## ",original[match.end():end])
        if boundary:end=match.end()+boundary.start()
        materialization[code]={"id":code,"name":title,"originalContract":original[match.start():end],"selectable":False,
            "role":"internal materialization" if code.startswith("MK") else "interaction topology", "sourceSha256":sha(spec["original"])}
    graph=overlay["graph"];variant=overlay["legacyVariantMap"];active=set(overlay["activeIds"])
    visited=set();ancestors={}
    def descend(key,path=()):
        if key in path:raise ValueError("taxonomy cycle")
        if key in definitions:return [key]
        node=graph["nodes"][key];visited.add(key);result=list(node["leaves"])
        for leaf in node["leaves"]:ancestors[leaf]=list(path)+[key]
        for child in node["children"]:result.extend(descend(child,path+(key,)))
        return result
    for root in graph["roots"]:descend(root)
    if visited!=set(graph["nodes"]):raise ValueError("unreachable taxonomy branch")
    raw_pools={key:descend(key) for key in graph["nodes"]}
    def active_pool(ids):
        out=[]
        for code in ids:
            mapped=variant.get(code,{}).get("activeIdentity",code)
            if mapped not in active:raise ValueError("unresolved active identity")
            if mapped not in out:out.append(mapped)
        return out
    pools={key:active_pool(ids) for key,ids in raw_pools.items()}
    exact={code:code for code in definitions};names={}
    for code,value in definitions.items():
        name=value["name"];population=value.get("population","SC")
        key=population+"/"+name
        if key in exact:raise ValueError("ambiguous name within one population")
        exact[key]=code;names.setdefault(name,[]).append(code)
    for name,codes in names.items():
        # Character is this importer's explicitly declared default population.
        # Other repeated names require an identity or population/name: never
        # silently choose one specialist by source ordering.
        character=[code for code in codes if not definitions[code].get("population")]
        if len(character)==1:exact[name]=character[0]
        elif len(codes)==1:exact[name]=codes[0]
        elif len(character)>1:raise ValueError("ambiguous character name")
    for alias in graph["aliases"]:
        pool=active_pool([leaf for target in alias["targets"] for leaf in raw_pools.get(target,[target])])
        for term in alias["terms"]:
            if term in pools and pools[term]!=pool:raise ValueError("ambiguous branch alias needs explicit resolution")
            pools[term]=pool
    for code,domain in graph["domains"].items():
        pools[code]=active_pool([leaf for target in domain["targets"] for leaf in raw_pools.get(target,[target])])
    for population in specialists["populations"]:
        pools[population["code"]]=[r["id"] for r in population["records"]]
        for record in population["records"]:
            for length in range(1,len(record["path"])+1):
                key=population["code"]+"/"+"/".join(record["path"][:length])
                pools.setdefault(key,[]).append(record["id"])
    pools["X"]=overlay["activeIds"]
    for ids in pools.values():
        if not ids or len(ids)!=len(set(ids)) or any(i not in definitions for i in ids):raise ValueError("invalid selection population")
    return {"definitions":definitions,"materialization":materialization,"exact":exact,"pools":pools,"overlay":overlay,"specialists":specialists,
        "resolutionPolicy":{"defaultPopulation":"SC","explicitForms":["identity","population/name"],
            "ambiguousSpecialistNamesRequirePopulation":True,"homonyms":{name:codes for name,codes in names.items() if len(codes)>1}},
        "counts":{"originalContracts":len(headings),"newContracts":len(overlay["newContracts"]),"activeCharacterIdentities":len(active),
            "specialistContracts":sum(len(p["records"]) for p in specialists["populations"]),"branches":len(graph["nodes"]),"aliases":len(graph["aliases"]),
            "materializationMechanisms":sum(k.startswith("MK") for k in materialization),"interactionTopologies":sum(k.startswith("T") for k in materialization)}}


def asset_package(runtime,root,spec):
    name=spec["id"]+"Sources";path=root/(name+".asta");new(runtime,path,name,"asset")
    objects=[];resources=[];inventory=[]
    for i,source in enumerate(spec["sources"]):
        original=Path(source["path"]);content_sha=sha(original)
        if source.get("sha256")!=content_sha:raise ValueError("source pin mismatch: "+str(original))
        entry={k:v for k,v in source.items() if k!="path"};entry.update(byteLength=original.stat().st_size,object=f"{name}/Source{i}")
        inventory.append(entry)
        resources.append({"name":f"source{i}","path":str(original)})
        objects.append(object_(f"Source{i}","core:binary",{"version":1,"resource":f"source{i}","byteLength":entry["byteLength"],
            "sha256":content_sha,"interface":"source/original-bytes-v1","contract":{"mime":source["mime"],"label":source["label"],"provenance":source.get("provenance",{})}}))
        if source["mime"]=="image/png":objects.append(object_(f"Image{i}","media:image",{"mime":"image/png","resource":f"source{i}"}))
    with NativeModel(runtime,path,edit=True) as rpc:
        state=author(rpc,resources=resources,objects=objects+[object_("Inventory","core:data",inventory)])
        assert rpc.ask("verify")["verified"]
    return {"id":name,"path":path,"revision":state["revision"],"inventory":inventory}


def gate_rows():
    return [
        {"Gate":"A","Scope":"Storage","Status":"Exact source bytes and complete declarations verified"},
        {"Gate":"B","Scope":"Operational knowledge","Status":"Explicit lookup, relations and selection only; perceptual competence unresolved"},
        {"Gate":"C","Scope":"Reconstruction","Status":"Unresolved: no source-faithful visual reconstruction mechanism qualified"},
        {"Gate":"D","Scope":"Generalization","Status":"Unresolved: no held-out artistic transfer qualified"},
        {"Gate":"E","Scope":"Modification","Status":"Exact source preservation and application revisions; visual modifications unresolved"},
        {"Gate":"F","Scope":"Composition","Status":"Typed application and replay; domain conflicts retained; no rendered fusion qualification"},
        {"Gate":"G","Scope":"Quality","Status":"Owner artistic acceptance not established"}]


def workspace(spec,assets,records_source,lookup=False):
    name=spec["id"];image_index=next((i for i,s in enumerate(spec["sources"]) if s["mime"]=="image/png"),None)
    children=[]
    if image_index is not None:
        header=Path(spec["sources"][image_index]["path"]).read_bytes()[:24]
        width=int.from_bytes(header[16:20],"big");height=int.from_bytes(header[20:24],"big")
        children.append({"id":"sourceImage","type":"image","title":"Original source sheet","source":f"{assets['id']}/Image{image_index}","weight":3,"aspectRatio":[width,height],"maxHeight":800})
    else:children.append({"id":"sourceRecords","type":"viewport","projection":"records","source":records_source,"title":"Source knowledge","columns":spec.get("columns",["id","name","role"]),"weight":3,"minHeight":600})
    children.append({"id":"scope","type":"text","title":spec["title"],"text":spec["summary"],"weight":2,"minHeight":400})
    sections=[{"id":"source","title":"Source","layout":{"id":"sourceRoot","type":"row","breakpoint":850,"children":children}},
        {"id":"knowledge","title":"Knowledge","layout":{"id":"knowledgeRoot","type":"column","children":[
            {"id":"records","type":"viewport","projection":"records","source":records_source,"title":"Authoritative source relations","columns":spec.get("columns",["id","name","role"]),"minHeight":550},
            {"id":"distinctions","type":"text","title":"Source and interpretation","text":spec["boundary"],"minHeight":220}]}},
        {"id":"qualification","title":"Qualification","layout":{"id":"qualificationRoot","type":"column","children":[
            {"id":"gate"+g["Gate"],"type":"text","title":g["Gate"]+" — "+g["Scope"],"text":g["Status"],"minHeight":120} for g in gate_rows()]}}]
    if lookup:
        sections.insert(2,{"id":"lookup","title":"Resolve identity","layout":{"id":"lookupRoot","type":"column","children":[
            {"id":"queryEditor","type":"editor","source":name+"/QueryEditor","title":"Exact identity or branch query"},
            {"id":"contractPage","type":"binding","source":name+"/Query","path":"/value/page","title":"Contract page (zero based)","editable":True,"range":{"min":0,"max":spec.get("maximumContractPage",0),"step":1}},
            {"id":"resolve","type":"tool","source":name+"/LookupTool","title":"Read complete concept contract","label":"Resolve identity / read page","bindings":{"query":{"source":name+"/Query","path":"/value/query"},"page":{"source":name+"/Query","path":"/value/page"}},"output":{"source":name+"/Selected"}},
            {"id":"completeContract","type":"viewport","projection":"text","source":name+"/Selected","title":"Full selected contract","minHeight":650}]}})
    return object_("Workspace","core:representation",{"kind":"workspace","version":1,"title":spec["title"],"navigation":"tabs","sections":sections})


def knowledge_package(runtime,root,spec):
    assets=asset_package(runtime,root,spec);name=spec["id"];path=root/(name+".astk");new(runtime,path,name,"knowledge")
    data=spec["knowledge"];taxonomy=full_taxonomy(spec["taxonomy"]) if "taxonomy" in spec else None
    facets={"knowledge":{"target":name+"/KnowledgeData","type":"core:data","interface":spec["interface"]},
        "provenance":{"target":name+"/Provenance","type":"core:data","interface":"source/provenance-v1"},
        "unresolved":{"target":name+"/Unresolved","type":"core:gap","interface":"knowledge/unresolved-v1"}}
    for i in range(len(spec["sources"])):facets[f"source{i}"]={"target":f"{assets['id']}/Source{i}","type":"core:binary","interface":"source/original-bytes-v1"}
    objects=[object_("KnowledgeData","core:data",data),object_("Provenance","core:data",{"sources":assets["inventory"],"annotations":spec["annotationAuthority"]}),
        object_("Unresolved","core:gap",{"reason":spec["boundary"],"gates":gate_rows()}),object_("Gates","core:data",gate_rows()),
        object_("Records","core:data",spec["records"])]
    operations={"lookup":{"target":name+"/lookup","interface":spec["interface"]+"/lookup"}}
    if taxonomy:
        for key in ("definitions","materialization","exact","pools","overlay","specialists","counts","resolutionPolicy"):objects.append(object_(key,"core:data",taxonomy[key]))
        facets["taxonomy"]={"target":name+"/overlay","type":"core:data","interface":"taxonomy/full-authored-overlay-v1"}
        facets["specialists"]={"target":name+"/specialists","type":"core:data","interface":"taxonomy/full-specialists-v1"}
        facets["definitions"]={"target":name+"/definitions","type":"core:data","interface":"taxonomy/full-definitions-v1"}
        facets["pools"]={"target":name+"/pools","type":"core:data","interface":"taxonomy/selection-pools-v1"}
        facets["exact"]={"target":name+"/exact","type":"core:data","interface":"taxonomy/exact-identities-v1"}
        facets["materialization"]={"target":name+"/materialization","type":"core:data","interface":"taxonomy/nonselectable-materialization-v1"}
        facets["resolutionPolicy"]={"target":name+"/resolutionPolicy","type":"core:data","interface":"taxonomy/identity-resolution-policy-v1"}
        operations.update(sample={"target":name+"/sample","interface":"taxonomy/seeded-branch-selection-v1"},pool={"target":name+"/pool","interface":"taxonomy/selection-pools-v1"},materialization={"target":name+"/materializationLookup","interface":"taxonomy/nonselectable-materialization-v1"})
        # A text viewport consumes an actual string. Preserve the structured
        # contract independently and expose its complete lossless JSON text as
        # a derived presentation; do not feed a record to a text-only widget.
        texts={key:json.dumps(value,ensure_ascii=False,indent=2) for key,value in taxonomy["definitions"].items()}
        pages={key:[value[i:i+1000] for i in range(0,len(value),1000)] for key,value in texts.items()}
        spec={**spec,"maximumContractPage":max(len(v) for v in pages.values())-1}
        objects.extend([object_("definitionTexts","core:data",texts),object_("definitionPages","core:data",pages),object_("Query","core:data",{"query":spec["initialQuery"],"page":0},True),object_("Selected","core:data",pages[taxonomy["exact"][spec["initialQuery"]]][0],True),
            object_("QueryEditor","core:editor",{"version":1,"title":"Identity or branch","fields":[{"name":"query","label":"Exact identity or name","kind":"text","source":name+"/Query","path":"/value/query"}]}),
            object_("LookupTool","core:tool",{"version":1,"capability":"compute.core","title":"Read complete source contract","entry":name+"/lookupPage"})])
    contract=object_("Contract","knowledge:contract",{"version":1,"subject":{"title":spec["title"],"domain":spec["domain"]},"facets":facets,"operations":operations,"qualificationBoundary":spec["boundary"]})
    with NativeModel(runtime,path,edit=True) as rpc:
        # Native authoring batches remain bounded; no corpus text enters source control.
        batch=[];size=0
        for obj in objects:
            extent=len(json.dumps(obj,ensure_ascii=False,separators=(",",":")).encode())
            if batch and size+extent>3*1024*1024:author(rpc,objects=batch);batch=[];size=0
            batch.append(obj);size+=extent
        if batch:author(rpc,objects=batch)
        author(rpc,embedded=[{"path":str(assets["path"]),"revision":assets["revision"],"link":True}])
        if taxonomy:
            source=f'''export fn lookup(query:string) -> json = at(read({name}/definitions),at(read({name}/exact),query));
export fn lookupText(query:string) -> string = at(read({name}/definitionTexts),at(read({name}/exact),query));
export fn lookupPage(query:string,page:int) -> string = at(at(read({name}/definitionPages),at(read({name}/exact),query)),page);
export fn materializationLookup(query:string) -> json = at(read({name}/materialization),query);
export fn pool(query:string) -> list = at(read({name}/pools),query);
export fn accept(pool:list,draw:int) -> string = if draw < quot(4294967296,length(pool))*length(pool) then at(pool,draw % length(pool)) else call({name}/pick,pool=pool);
export fn pick(pool:list) -> string = call({name}/accept,pool=pool,draw=random32());
export fn sample(query:string,candidates:list) -> list = map(candidates,candidate => struct(candidate=candidate,identity=call({name}/pick,pool=call({name}/pool,query=query))));'''
        else:source=f'export fn lookup(query:string) -> json = at(read({name}/KnowledgeData),query);'
        compile_add(rpc,name,source)
        state=author(rpc,objects=[contract,workspace(spec,assets,name+"/Records",bool(taxonomy))],home="Workspace")
        desc=rpc.ask("knowledgeDescribe",address=name+"/Contract",verifyResources=True)
        assert all(x["storage"].get("wholeSpanDigestVerified",True) for x in desc["facets"].values())
        assert rpc.ask("verify")["verified"]
    return {"id":name,"path":path,"revision":state["revision"],"contract":contract,"assets":assets,"taxonomy":taxonomy}


class FrameHost:
    class Buffer(ctypes.Structure):_fields_=[("data",ctypes.c_void_p),("len",ctypes.c_size_t),("status",ctypes.c_int32)]
    def __init__(self,library):
        self.lib=ctypes.CDLL(str(library));b=self.Buffer
        self.lib.ast_open.argtypes=[ctypes.c_char_p,ctypes.c_size_t];self.lib.ast_open.restype=b
        self.lib.ast_request.argtypes=[ctypes.c_uint64,ctypes.c_char_p,ctypes.c_size_t];self.lib.ast_request.restype=b
        self.lib.ast_frame.argtypes=[ctypes.c_uint64,ctypes.c_uint32,ctypes.c_uint32];self.lib.ast_frame.restype=b
        self.lib.ast_free.argtypes=[ctypes.c_void_p,ctypes.c_size_t];self.lib.ast_close.argtypes=[ctypes.c_uint64]
    def consume(self,b):
        raw=ctypes.string_at(b.data,b.len);self.lib.ast_free(b.data,b.len)
        if b.status:raise ValueError(raw.decode())
        return raw
    def render(self,path,output,section=0,width=1200,height=1000,edit=False,offset=0):
        from PIL import Image
        raw=json.dumps({"path":str(path),"edit":edit}).encode();opened=json.loads(self.consume(self.lib.ast_open(raw,len(raw))))
        handle=opened["handle"]
        def ask(method,**fields):
            q=json.dumps({"method":method,**fields}).encode();return json.loads(self.consume(self.lib.ast_request(handle,q,len(q))))
        try:
            state=ask("inspect");ask("workspaceSection",expected=state["revision"],section=section)
            if offset:ask("workspaceScroll",expected=state["revision"],offset=offset)
            rgba=self.consume(self.lib.ast_frame(handle,width,height));Image.frombytes("RGBA",(width,height),rgba).save(output)
            tree=ask("accessibilityTree")
            if ask("inspect")["revision"]!=state["revision"]:raise ValueError("rendering changed document revision")
            return {"image":str(output),"width":width,"height":height,"semanticNodes":len(tree["nodes"]),"section":section,"editMode":edit,"offset":offset,"revisionUnchanged":True}
        finally:self.lib.ast_close(handle)


def main():
    if not __debug__:raise ValueError("qualification requires assertion checks; run without -O")
    builder_sha=sha(__file__)
    p=argparse.ArgumentParser();p.add_argument("manifest",type=Path);p.add_argument("output",type=Path);p.add_argument("--runtime",required=True);p.add_argument("--library",type=Path);args=p.parse_args()
    manifest=json.loads(args.manifest.read_text(encoding="utf-8"));args.output.mkdir(parents=True,exist_ok=True)
    built=[];receipts=[]
    for spec in manifest["packages"]:
        item=knowledge_package(args.runtime,args.output,spec);built.append(item)
        receipts.append({"id":item["id"],"revision":item["revision"],"file":str(item["path"]),"sha256":sha(item["path"]),"sources":item["assets"]["inventory"],"gates":gate_rows()})
        print(json.dumps({"built":item["id"],"revision":item["revision"]}),flush=True)
    if args.library:
        host=FrameHost(args.library)
        for item,receipt in zip(built,receipts):
            receipt["frames"]=[host.render(item["path"],args.output/(item["id"]+"-desktop.png")),host.render(item["path"],args.output/(item["id"]+"-phone.png"),width=390,height=844)]
    if sha(__file__)!=builder_sha:raise ValueError("builder changed while qualification was running")
    receipt={"manifestSha256":sha(args.manifest),"runtimeSha256":sha(args.runtime),"builderSha256":builder_sha,"packages":receipts}
    if args.library:receipt["nativeLibrarySha256"]=sha(args.library)
    (args.output/"package-receipts.json").write_text(json.dumps(receipt,ensure_ascii=False,indent=2)+"\n",encoding="utf-8")


if __name__=="__main__":main()
