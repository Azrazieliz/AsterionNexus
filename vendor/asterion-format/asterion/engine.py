"""Pinned composition and deterministic, bounded evaluation of canonical IR."""
from dataclasses import dataclass
from operator import add, sub, mul, lt
from .store import Package, Fault, canonical, digest, require, identifier

@dataclass(frozen=True)
class Snapshot:
    package: Package
    revision: str
    manifest: dict

def matches(v,t):
    return {"int":type(v) is int,"bool":type(v) is bool,"string":type(v) is str,
            "json":True,"list":isinstance(v,list),"record":isinstance(v,dict)}.get(t,False)

class Environment:
    def __init__(self, root, packages=(), *, revision=None):
        self.root=root.manifest(revision)["id"]
        self.active={}
        self.gaps={}
        sources={}
        for p in (root,*packages):
            rev=(revision if p is root else None) or p.head()
            m=p.manifest(rev)
            require(m["id"] not in sources,"E_COLLISION","Duplicate supplied package",package=m["id"])
            sources[m["id"]]=Snapshot(p,rev,m)
        def visit(s, ancestors):
            name=s.manifest["id"]
            require(name not in ancestors,"E_DEP","Dependency cycle",package=name)
            if name in self.active:
                require(self.active[name].revision==s.revision,"E_CONFLICT","Incompatible active pins",package=name)
                return
            self.active[name]=s
            for dep,key in sorted(s.manifest["dependencies"].items()):
                child=sources.get(dep)
                if child:
                    require(child.revision==key,"E_INTEGRITY","Dependency revision mismatch",package=dep)
                elif s.manifest["embedded"].get(dep)==key:
                    m=s.package.manifest(key)
                    require(m["id"]==dep,"E_INTEGRITY","Embedded namespace mismatch")
                    child=Snapshot(s.package,key,m)
                else:
                    self.gaps[(name,dep)]="E_DEP"
                    continue
                visit(child,ancestors|{name})
        visit(sources[self.root],set())
        for owner,dep in list(self.gaps):
            if dep in self.active:
                require(self.active[dep].revision==self.active[owner].manifest["dependencies"][dep],
                        "E_CONFLICT","Incompatible embedded dependency pin",package=dep)
                del self.gaps[(owner,dep)]

    def raw(self,owner,target):
        parts=target.split("/") if isinstance(target,str) else []
        require(len(parts)==2,"E_DEFINITION","Expected package/object address")
        name,local=parts
        require(owner in self.active and (name==owner or name in self.active[owner].manifest["dependencies"]),
                "E_SCOPE","Undeclared package reference",address=target)
        require(name in self.active,"E_DEP","Dependency unavailable",package=name)
        source=self.active[name]
        return source.package.object(local,source.revision)

    def resolve(self,owner,target,expected=None):
        from .typesystem import check_type
        obj=self.raw(owner,target)
        require(check_type(self,target.split("/")[0],obj,expected),"E_TYPE","Relation type mismatch",address=target,expected=expected)
        return obj

    def inspect(self,target):
        name=target.split("/")[0]
        require(name in self.active,"E_SCOPE","Inactive package")
        return self.resolve(name,target)

    def validate_edges(self,owner,obj):
        for ref in obj["refs"]:
            self.resolve(owner,ref["target"],ref["type"])

    def query(self, *, type=None, relation=None, target=None):
        out=[]
        for name,s in sorted(self.active.items()):
            for local in sorted(s.manifest["objects"]):
                obj=s.package.object(local,s.revision)
                from .typesystem import check_type
                if type and not check_type(self,name,obj,type):
                    continue
                if (relation or target) and not any((not relation or r["relation"]==relation) and
                        (not target or r["target"]==target) for r in obj["refs"]):
                    continue
                out.append({"address":name+"/"+local,"hash":s.manifest["objects"][local],"type":obj["type"],"refs":obj["refs"]})
        return out

    def run(self, address, inputs=None, *, seed=0, max_steps=10000, max_bytes=8*1024*1024, grants=(), cancel=None):
        root=self.active[self.root]
        require(address.startswith(self.root+"/") and address.split("/",1)[1] in root.manifest["entrypoints"],
                "E_SCOPE","Operator is not an exported root entrypoint")
        require(type(seed) is int and 0<=seed<=0xffffffff and type(max_steps) is int and 0<max_steps<=1000000
                and type(max_bytes) is int and 0<max_bytes<=64*1024*1024,"E_LIMIT","Invalid execution profile")
        state=Evaluation(self,seed,max_steps,max_bytes,frozenset(grants),cancel)
        inputs={} if inputs is None else inputs
        value=state.invoke(self.root,address,inputs,0)
        return {"version":2,"entrypoint":address,"inputs":inputs,"result":value,"seed":seed,
                "numeric":"safe-int-v1","steps":state.steps,"trace":state.trace,
                "configuration":{"maxSteps":max_steps,"maxBytes":max_bytes,"grants":sorted(state.grants)},
                "dependencies":{k:s.revision for k,s in sorted(self.active.items())}}

class Evaluation:
    def __init__(self,env,seed,steps,size,grants,cancel=None):
        self.env,self.random,self.max_steps,self.remaining,self.grants=env,seed,steps,size,grants
        self.cancel=cancel
        self.steps=0
        self.trace=[]

    def charge(self,depth):
        require(not (self.cancel and self.cancel.is_set()),"E_CANCELLED","Execution cancelled")
        self.steps+=1
        require(depth<=96 and self.steps<=self.max_steps,"E_LIMIT","Execution depth or step budget")

    def measure(self,x):
        self.remaining-=len(canonical(x))
        require(self.remaining>=0,"E_LIMIT","Execution value budget")
        return x

    def invoke(self,owner,target,inputs,depth):
        self.charge(depth)
        obj=self.env.resolve(owner,target)
        self.env.validate_edges(target.split("/")[0],obj)
        require(obj["type"] in ("core:operator","component:wasm"),"E_OPERATOR","Target is not callable",address=target)
        self.measure(inputs)
        v=obj["value"]
        require(isinstance(inputs,dict) and set(inputs)==set(v["inputs"]) and
                all(matches(inputs[k],t) for k,t in v["inputs"].items()),"E_TYPE","Input signature mismatch",address=target)
        self.trace.append({"enter":target})
        owner=target.split("/")[0]
        ev=lambda expr,scope: self.evaluate(expr,scope,owner,depth+1)
        for cond in v.get("requires",[]):
            require(ev(cond,inputs) is True,"E_CONSTRAINT","Precondition failed",address=target)
        if obj["type"]=="component:wasm":
            from .components import execute
            source=self.env.active[owner]
            result=execute(source.package,source.revision,v,inputs,self.grants,cancel=self.cancel,trace=self.trace)
        else:
            result=ev(v["body"],inputs)
        require(matches(result,v["output"]),"E_TYPE","Output signature mismatch",address=target)
        for cond in v.get("ensures",[]):
            require(ev(cond,{**inputs,"result":result}) is True,"E_CONSTRAINT","Postcondition failed",address=target)
        self.trace.append({"exit":target})
        return self.measure(result)

    def evaluate(self,e,scope,owner,depth):
        self.charge(depth)
        require(isinstance(e,dict) and isinstance(e.get("op"),str),"E_TYPE","Invalid expression")
        op=e["op"]
        go=lambda x:self.evaluate(x,scope,owner,depth+1)
        def boolean(x):
            require(type(x) is bool,"E_TYPE","Boolean required")
            return x
        if op=="lit":
            return self.measure(e["value"])
        if op=="input":
            require(e["name"] in scope,"E_DEFINITION","Missing input",name=e["name"])
            return self.measure(scope[e["name"]])
        if op=="gap":
            raise Fault(e.get("code","E_SEMANTIC"),e["reason"])
        if op=="if":
            return go(e["then"] if boolean(go(e["cond"])) else e["else"])
        if op in ("read","field"):
            if op=="read":
                obj=self.env.resolve(owner,e["target"])
                if obj["type"]=="core:gap":
                    raise Fault(obj["value"].get("code","E_SEMANTIC"),obj["value"]["reason"])
                require(obj["type"]!="core:operator","E_TYPE","Expected knowledge object")
                x=obj["value"]
            else:
                x=go(e["value"])
            for k in e["path"]:
                if isinstance(x,list):
                    require(type(k) is int and 0<=k<len(x),"E_DEFINITION","Missing array index")
                else:
                    require(isinstance(x,dict) and type(k) is str and k in x,"E_DEFINITION","Missing property",key=k)
                x=x[k]
            return self.measure(x)
        if op=="call":
            return self.invoke(owner,e["target"],{k:go(v) for k,v in sorted(e["inputs"].items())},depth+1)
        if op=="array":
            return self.measure([go(x) for x in e["items"]])
        if op=="record":
            return self.measure({k:go(x) for k,x in sorted(e["items"].items())})
        if op in ("map","filter"):
            values=go(e["source"])
            require(isinstance(values,list),"E_TYPE","Collection required")
            out=[]
            for item in values:
                result=self.evaluate(e["body"],{**scope,e["name"]:item},owner,depth+1)
                if op=="map":
                    out.append(result)
                elif boolean(result):
                    out.append(item)
            return self.measure(out)
        if op=="random32":
            self.random=(1664525*self.random+1013904223)&0xffffffff
            return self.random
        args=e.get("args",[])
        if op in ("and","or","not"):
            require(len(args)==(1 if op=="not" else 2),"E_TYPE","Boolean arity mismatch")
            first=boolean(go(args[0]))
            if op=="not":
                return not first
            if op=="and":
                return first and boolean(go(args[1]))
            return first or boolean(go(args[1]))
        if op=="length":
            require(len(args)==1,"E_TYPE","length expects one argument")
            value=go(args[0])
            require(isinstance(value,(dict,list,str)),"E_TYPE","length requires collection")
            return len(value)
        if op=="at":
            require(len(args)==2,"E_TYPE","Lookup needs a collection and key")
            collection,key=map(go,args)
            require((type(collection) is list and type(key) is int and 0<=key<len(collection)) or
                    (type(collection) is dict and type(key) is str and key in collection),"E_DEFINITION","Collection key unavailable")
            return self.measure(collection[key])
        operators={"add":add,"sub":sub,"mul":mul,"lt":lt}
        require(op in operators or op in ("eq","mod","quot"),"E_OPERATOR","Unsupported operator",operator=op)
        require(len(args)==2,"E_TYPE","Binary operator arity")
        a,b=map(go,args)
        if op=="eq":
            return canonical(a)==canonical(b)
        require(type(a) is int and type(b) is int,"E_TYPE","Integer operands required")
        if op=="quot":
            require(b!=0,"E_CONSTRAINT","Zero divisor")
            return self.measure((abs(a)//abs(b))*(-1 if (a<0)!=(b<0) else 1))
        if op=="mod":
            require(b>0,"E_CONSTRAINT","Modulus must be positive")
            return a%b
        return self.measure(operators[op](a,b))
