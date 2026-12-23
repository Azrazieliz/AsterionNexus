"""Finite expression synthesis with independent examples and retained counterexamples."""
from itertools import combinations
from .store import canonical,digest,require,Fault
from .engine import Evaluation

def discover(train,holdout,features):
    require(train and holdout and 1<=len(features)<=8 and len(set(features))==len(features)
            and len(train)+len(holdout)<=256,"E_LIMIT","Invalid search budget")
    require(not {canonical(r["inputs"]) for r in train}.intersection(canonical(r["inputs"]) for r in holdout),
            "E_EVIDENCE","Independent holdout required")
    for row in [*train,*holdout]:
        require(type(row["target"]) is int and all(type(row["inputs"].get(k)) is int for k in features),
                "E_TYPE","Integer observations required")
    groups={}
    conflicts=[]
    for row in train:
        key=tuple(row["inputs"][f] for f in features)
        if key in groups and groups[key]["target"]!=row["target"]:
            other=groups[key]
            missing=sorted(k for k in row["inputs"].keys() & other["inputs"].keys()
                           if k not in features and row["inputs"][k]!=other["inputs"][k])
            conflicts.append({"observations":[other,row],"distinguishingUnmodeledFields":missing})
        groups[key]=row
    leaves=[{"op":"input","name":f} for f in features]
    candidates=list(leaves)
    for a,b in combinations(leaves,2):
        for op in ("add","sub","mul"):
            candidates.append({"op":op,"args":[a,b]})
        candidates.append({"op":"sub","args":[b,a]})
        for context in leaves:
            if context in (a,b): continue
            candidates.append({"op":"if","cond":{"op":"lt","args":[context,{"op":"lit","value":0}]},
                               "then":a,"else":b})
    # Holdout cannot choose among hypotheses. Rank by size and bytes using training evidence only.
    valid=[]; rejected=[]
    def mismatch(expr,rows):
        for r in rows:
            evaluator=Evaluation(None,0,256,64*1024,frozenset())
            try:
                prediction=evaluator.evaluate(expr,r["inputs"],"",0)
            except Fault as e: return {"observed":r,"error":e.code}
            if prediction!=r["target"]: return {"observed":r,"predicted":prediction}
        return None
    for expr in candidates:
        failure=mismatch(expr,train)
        if failure is None: valid.append(expr)
        else: rejected.append({"hypothesis":expr,"counterexample":failure})
    chosen=min(valid,key=lambda x:(len(canonical(x)),canonical(x)),default=None)
    failure=mismatch(chosen,holdout) if chosen else None
    return {"state":"hypothetical" if chosen and failure is None else "refuted" if failure else "undetermined",
            "operator":None if chosen is None else {"inputs":{k:"int" for k in features},"output":"int","body":chosen},
            "trainingMatches":len(valid),"rejected":rejected,"holdoutCounterexample":failure,
            "conflicts":conflicts,"evidence":digest(canonical([train,holdout]))}
