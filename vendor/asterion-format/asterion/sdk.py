"""One session API for Studio and headless clients. Writes need explicit host grants."""
from typing import TypedDict, Any
from .store import Package, Fault, require, canonical, digest
from .engine import Environment
from .composition import counterfactual, fuse
from .evolution import replay,experiment,evolve
from .discovery import discover
from .model import infer
from .reason import verify_derivation, check_formula
from .training import example
from .simulation import simulate
from .rig import pose

class Request(TypedDict):
    method:str
    params:dict[str,Any]

class Session:
    def __init__(self,root,packages=(),*,edit=False,grants=(),policy=None):
        self.root=root
        self.packages=tuple(packages)
        self.policy=policy
        self.edit=edit
        self.grants=frozenset(grants)
        self.env=Environment(root,self.packages)
    def request(self,req:Request):
        method,p=req.get("method"),req.get("params",{})
        require(isinstance(p,dict),"E_TYPE","Expected named parameters")
        env=self.env
        if method=="inspect":
            return env.inspect(p["address"])
        if method=="query":
            return env.query(**p)
        if method=="packages":
            return {k:{"revision":s.revision,"manifest":s.manifest} for k,s in env.active.items()}
        if method in ("run","preview"):
            return env.run(p["entry"],p.get("inputs"),seed=p.get("seed",0),grants=self.grants if method=="run" else ())
        if method=="capabilities":
            return {"protocol":"asterion.session/2","numeric":"safe-int-v1","grants":sorted(self.grants),
                    "edit":self.edit,"root":env.root,"gaps":[list(k) for k in sorted(env.gaps)]}
        if method=="proof":
            o=env.inspect(p["address"])
            if o["type"]=="theory:derivation": return verify_derivation(**o["value"])
            if o["type"]=="theory:formula": return check_formula(o["value"])
            raise Fault("E_PROOF_OBLIGATION","Object has no supported verifier")
        if method=="model":
            name,key=p["address"].split("/")
            s=env.active[name]
            return infer(s.package,s.revision,key,p["conditioning"],p.get("adapter"))
        if method=="fuse":
            return fuse(env,p["entry"],p["bindings"],seed=p.get("seed",0))
        if method=="counterfactual":
            return counterfactual(env,p["entry"],p["inputs"],p["intervention"])
        if method=="example":
            return example(env,p["entry"],p["index"],p.get("seed",0))
        if method=="pose": return pose(env,p["address"],p["tick"])
        if method=="simulate":
            return simulate(env,p["address"],p["ticks"],seed=p.get("seed",0),history=p.get("history",False))
        if method=="discover":
            return discover(p["train"],p["holdout"],p["features"])
        if method in ("experiment","evolve","replay"):
            policy=self.policy
            if method=="replay":
                policy=self.root.object(p["experiment"],p["revision"])["value"]["policy"]
            require(policy is not None,"E_PERMISSION","An independent evaluation policy is required")
            selected=next((pkg for pkg in self.packages if pkg.head()==policy["evaluator"]),None)
            require(selected is not None,"E_DEP","Pinned evaluator package unavailable")
            evaluator=Environment(selected,[pkg for pkg in self.packages if pkg is not selected])
            if method=="replay": return replay(self.root,p["revision"],p["experiment"],evaluator)
            branch=p.get("branch","main")
            current=self.root.head(branch)
            if method=="experiment":
                return experiment(evaluator,policy,self.root.object(policy["target"],current)["value"])
            require(self.edit,"E_PERMISSION","Session is read-only")
            result=evolve(self.root,branch,p["expected"],evaluator,policy,authorize=digest(canonical(policy)))
            self.env=Environment(self.root,self.packages)
            return result
        if method in ("branch","restore"):
            require(self.edit,"E_PERMISSION","Session is read-only")
            if method=="branch": self.root.branch(p["name"],p["revision"])
            else: self.root.restore(p["name"],p["expected"],p["revision"])
            self.env=Environment(self.root,self.packages)
            return {"head":self.root.head(p["name"])}
        if method=="history":
            return [r[0] for r in self.root.db.execute("SELECT hash FROM snapshots ORDER BY hash")]
        if method=="compare":
            a=self.root.manifest(p["before"])
            b=self.root.manifest(p["after"])
            return {k:{name:[a[k].get(name),b[k].get(name)] for name in sorted(a[k].keys()|b[k].keys())
                       if a[k].get(name)!=b[k].get(name)} for k in ("objects","resources","embedded","dependencies")}
        if method=="edit":
            require(self.edit,"E_PERMISSION","Session is read-only")
            old=self.root.object(p["id"],p["expected"])
            require(old.get("authority")=="editable","E_AUTHORITY","Object is protected")
            obj={**old,"value":p["value"]}
            rev=self.root.commit(expected=p["expected"],objects=[obj],reason="object edit")
            self.env=Environment(self.root,self.packages)
            return {"revision":rev}
        raise Fault("E_CAPABILITY","Unknown session method",method=method)
