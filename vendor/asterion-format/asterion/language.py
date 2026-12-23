"""Dedicated syntax -> parse tree -> canonical typed operators. No runtime source interpreter."""
from pathlib import Path
import json
from .store import Fault, require, canonical, valid_hash, PROFILES
from .engine import matches
from lark import Lark, Tree, UnexpectedInput

PARSER=Lark.open(str(Path(__file__).with_name("language.lark")),parser="lalr",propagate_positions=True,maybe_placeholders=False)
TYPES={"bool","int","string","list","record","json"}

def ast(source):
    try:
        return PARSER.parse(source)
    except UnexpectedInput as e:
        raise Fault("E_SYNTAX","Invalid Asterion syntax",line=e.line,column=e.column) from e

def unique(pairs):
    out={}
    for k,v in pairs:
        require(k not in out,"E_COLLISION","Duplicate declaration",name=k)
        out[k]=v
    return out

def lower(t):
    if not isinstance(t,Tree):
        return str(t)
    kind=str(t.data)
    xs=[lower(x) for x in t.children]
    if kind=="integer": return int(xs[0])
    if kind=="string": return json.loads(xs[0])
    if kind in {"true","false","null"}: return {"true":True,"false":False,"null":None}[kind]
    if kind=="array_literal": return xs
    if kind=="record_literal": return unique(xs)
    if kind=="pair": return json.loads(xs[0]),xs[1]
    if kind=="path": return json.loads(xs[0])
    if kind=="lit": return {"op":"lit","value":xs[0]}
    if kind=="structure": return {"op":"record","items":unique(xs)}
    if kind=="vector": return {"op":"array","items":xs}
    if kind=="input": return {"op":"input","name":xs[0]}
    if kind=="conditional": return dict(op="if",cond=xs[0],then=xs[1],**{"else":xs[2]})
    if kind=="read": return dict(op=kind,target=xs[0],path=xs[1:])
    if kind=="field": return dict(op=kind,value=xs[0],path=xs[1:])
    if kind=="call": return dict(op=kind,target=xs[0],inputs=unique(xs[1:]))
    if kind in ("map_","filter_"): return dict(op=kind[:-1],source=xs[0],name=xs[1],body=xs[2])
    if kind=="random32": return {"op":kind}
    if kind in ("param","binding"): return tuple(xs)
    if kind=="params": return unique(xs)
    if kind in ("requires","ensures"): return kind,xs[0]
    return {"op":kind.rstrip("_"),"args":xs}

def infer(e,scope,resolve):
    op=e["op"]
    def typ(x): return infer(x,scope,resolve)
    def expect(actual,needed):
        require(actual==needed or "json" in (actual,needed),"E_TYPE",f"Expected {needed}, got {actual}")
    if op=="input":
        require(e["name"] in scope,"E_DEFINITION","Unknown input",name=e["name"])
        return scope[e["name"]]
    if op=="lit":
        return next((t for t in ("bool","int","string","list","record") if matches(e["value"],t)),"json")
    if op=="read":
        obj=resolve(e["target"])
        if obj["type"]=="core:gap": return "json"
        x=obj["value"]
        for k in e["path"]:
            require((type(x) is dict and type(k) is str and k in x) or (type(x) is list and type(k) is int and 0<=k<len(x)),"E_DEFINITION","Unknown property",key=k)
            x=x[k]
        return typ({"op":"lit","value":x})
    if op=="field":
        typ(e["value"])
        return "json"
    if op=="call":
        callee=resolve(e["target"])
        require(callee["type"] in ("core:operator","component:wasm"),"E_OPERATOR","Not callable")
        v=callee["value"]
        require(v["inputs"].keys()==e["inputs"].keys(),"E_TYPE","Call signature mismatch")
        for k,x in e["inputs"].items(): expect(typ(x),v["inputs"][k])
        return v["output"]
    if op=="if":
        expect(typ(e["cond"]),"bool")
        a,b=typ(e["then"]),typ(e["else"])
        expect(a,b)
        return b if a=="json" else a
    if op in ("map","filter"):
        expect(typ(e["source"]),"list")
        item=infer(e["body"],{**scope,e["name"]:"json"},resolve)
        if op=="filter": expect(item,"bool")
        return "list"
    if op=="record":
        for x in e["items"].values():typ(x)
        return "record"
    if op=="array":
        for x in e["items"]:typ(x)
        return "list"
    if op=="random32": return "int"
    ts=[typ(x) for x in e["args"]]
    if op=="at":
        require(ts[0] in ("list","record","json") and ts[1] in ("int","string","json"),"E_TYPE","Invalid collection lookup")
        return "json"
    if op=="length":
        require(ts[0] in ("list","record","string","json"),"E_TYPE","Expected collection")
        return "int"
    if op=="eq": return "bool"
    for t in ts: expect(t,"bool" if op in ("and","or","not") else "int")
    return "bool" if op in ("and","or","not","lt") else "int"

def compile_source(source, imports=None):
    tree=ast(source)
    name,profile=map(str,tree.children[:2])
    require(profile in PROFILES,"E_TYPE","Unknown package profile")
    objects,locations,deps={}, {}, {}
    entries,edges=[],[]
    for t in tree.children[2:]:
        kind=str(t.data)
        args=[lower(c) for c in t.children]
        key=args[0]
        if kind=="dependency":
            pin=json.loads(args[1])
            require(key!=name and key not in deps and valid_hash(pin),"E_DEP","Invalid dependency")
            deps[key]=pin
            continue
        if kind=="edge":
            edges.append(args)
            continue
        require(key not in objects,"E_COLLISION","Duplicate object",line=t.meta.line)
        if kind=="function":
            inputs,output=args[1:3]
            require(set(inputs.values())<=TYPES and output in TYPES and "result" not in inputs,"E_TYPE","Invalid function signature")
            value=dict(inputs=inputs,output=output,body=args[-1],requires=[],ensures=[])
            for contract,e in args[3:-1]: value[contract].append(e)
            ty="core:operator"
            entries.append(key)
        elif kind=="gap_decl":
            ty,value="core:gap",{"reason":json.loads(args[1])}
        else:
            ty,value=args[1:]
        objects[key]=dict(id=key,type=ty,value=value,refs=[])
        locations[key]=t.meta.line
    def resolve(target):
        pkg,key=target.split("/")
        if pkg==name:
            require(key in objects,"E_DEFINITION","Missing local object",address=target)
            return objects[key]
        require(pkg in deps,"E_SCOPE","Undeclared dependency",address=target)
        require(imports and pkg in imports,"E_DEP","Compiler requires pinned import",package=pkg)
        p=imports[pkg]
        require(p.manifest(deps[pkg])["id"]==pkg,"E_INTEGRITY","Incorrect pinned import")
        return p.object(key,deps[pkg])
    for key,role,target,ty in edges:
        require(key in objects,"E_DEFINITION","Unknown relation owner")
        o=resolve(target)
        require(ty==o["type"] or ty in o.get("supertypes",[]),"E_TYPE","Relation type mismatch")
        objects[key]["refs"].append(dict(relation=role,target=target,type=ty))
    for key in entries:
        v=objects[key]["value"]
        try:
            t=infer(v["body"],v["inputs"],resolve)
            require(t==v["output"] or "json" in (t,v["output"]),"E_TYPE","Return type mismatch")
            for c in v["requires"]:
                require(infer(c,v["inputs"],resolve) in ("bool","json"),"E_TYPE","Nonboolean precondition")
            for c in v["ensures"]:
                require(infer(c,{**v["inputs"],"result":v["output"]},resolve) in ("bool","json"),"E_TYPE","Nonboolean postcondition")
        except Fault as e:
            e.context.update(object=key,line=locations[key])
            raise
    out=dict(package_id=name,profile=profile,objects=list(objects.values()),entrypoints=entries,dependencies=deps)
    canonical(out)
    return out
