"""Bounded deterministic parameter synthesis with an independently pinned evaluator."""
from .store import canonical,digest,require,Fault
from .engine import Environment

def experiment(environment, policy, current):
    """Policy belongs to the calling authority. Candidate packages cannot supply it."""
    evaluator=environment.active[environment.root]
    require(evaluator.revision==policy["evaluator"],"E_AUTHORITY","Evaluator pin mismatch")
    train,holdout=policy["train"],policy["holdout"]
    require(train and holdout and not {canonical(x["input"]) for x in train}.intersection(canonical(x["input"]) for x in holdout),
            "E_EVIDENCE","Training/holdout overlap or empty split")
    candidates=policy["candidates"]
    require(isinstance(candidates,list) and 0<len(candidates)<=256 and len(train)+len(holdout)<=256 and
            len(candidates)*(len(train)+len(holdout))<=8192,"E_LIMIT","Experiment budget")
    def score(candidate,examples):
        errors=[]
        for ex in examples:
            result=environment.run(policy["entry"],{"candidate":candidate,"sample":ex["input"]})["result"]
            require(type(result) is int and type(ex["target"]) is int,"E_TYPE","Integer loss target required")
            errors.append(abs(result-ex["target"]))
        return errors
    def trial(value):
        try:
            return dict(value=value,loss=score(value,train),regression=score(value,holdout))
        except Fault as e:
            return dict(value=value,error=e.code,detail=str(e))
    base=trial(current)
    require("error" not in base,"E_EVALUATION","Baseline cannot be evaluated")
    trials=[trial(x) for x in candidates]
    eligible=[t for t in trials if "error" not in t and sum(t["loss"])<sum(base["loss"]) and
              all(n<=old for n,old in zip(t["regression"],base["regression"]))]
    best=min(eligible,key=lambda t:(sum(t["loss"]),canonical(t["value"])),default=base)
    return dict(policy=digest(canonical(policy)),baseline=base,trials=trials,selected=best["value"],
                improved=best is not base,evaluator=evaluator.revision)

def evolve(p,branch,expected,environment,policy,*,authorize):
    require(authorize==digest(canonical(policy)),"E_AUTHORITY","Evolution policy lacks host grant")
    require(p.head(branch)==expected,"E_CONFLICT","Experiment branch moved")
    m=p.manifest(expected)
    target=policy["target"]
    require(m["id"]==policy["package"] and m["profile"]=="model" and m["id"] not in environment.active,
            "E_AUTHORITY","Candidate and evaluator authorities must be independent")
    obj=p.object(target,expected)
    require(obj["type"]=="model:parameter" and obj.get("authority")=="evolvable","E_AUTHORITY","Protected object")
    report=experiment(environment,policy,obj["value"])
    logid="Experiment."+digest(canonical([expected,report]))
    log=dict(id=logid,type="evolution:trial",value={"policy":policy,"report":report,"from":expected},refs=[])
    objects=[log]
    if report["improved"]:
        objects.append({**obj,"value":report["selected"]})
    revision=p.commit(expected=expected,branch=branch,objects=objects,reason="bounded-experiment")
    return {"revision":revision,"parent":expected,"experiment":logid,**report}

def replay(p,rev,logid,env):
    log=p.object(logid,rev)["value"]
    policy=log["policy"]
    current=p.object(policy["target"],log["from"])["value"]
    report=experiment(env,policy,current)
    require(canonical(report)==canonical(log["report"]),"E_CONFLICT","Replay diverged")
    return report
