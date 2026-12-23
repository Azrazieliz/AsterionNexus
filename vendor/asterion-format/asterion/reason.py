"""Deduction certificates and a bounded SMT adapter over mathematical integers."""
from .store import Fault, canonical, digest, require

STATES=("proven","computationally_verified","empirically_observed","owner_defined","assumed",
        "hypothetical","undefined","contradictory","undetermined","refuted")

def verify_derivation(premises, steps, conclusion):
    require(len(steps)<=10000 and len(canonical([premises,steps,conclusion]))<=2_000_000,"E_LIMIT","Proof budget")
    statements=[]
    for step in steps:
        rule=step["rule"]
        if rule=="premise":
            idx=step["index"]
            require(type(idx) is int and 0<=idx<len(premises),"E_PROOF","Invalid premise index")
            fact=premises[idx]
        elif rule=="modus_ponens":
            i,j=step["implication"],step["antecedent"]
            require(all(type(k) is int and 0<=k<len(statements) for k in (i,j)),"E_PROOF","Invalid proof dependency")
            implication=statements[i]
            require(type(implication) is dict and set(implication)=={"implies"} and
                    type(implication["implies"]) is list and len(implication["implies"])==2 and
                    canonical(implication["implies"][0])==canonical(statements[j]),"E_PROOF","Modus ponens mismatch")
            fact=implication["implies"][1]
        else:
            raise Fault("E_PROOF","Unsupported deduction rule",rule=rule)
        statements.append(fact)
    require(statements and canonical(statements[-1])==canonical(conclusion),"E_PROOF","Conclusion not derived")
    return {"state":"proven","assumptions":premises,"conclusion":conclusion,"trace":statements,"kernel":"mp/1"}

def check_formula(v,timeout_ms=1500):
    import z3
    require(1<=timeout_ms<=10000 and len(canonical(v))<=512000,"E_LIMIT","Proof budget")
    variables={}
    for name,t in v["variables"].items():
        require(t in ("int","bool"),"E_TYPE","Unsupported formal sort")
        variables[name]=z3.Int(name) if t=="int" else z3.Bool(name)
    ops={"add":lambda a,b:a+b,"sub":lambda a,b:a-b,"mul":lambda a,b:a*b,"lt":lambda a,b:a<b,
         "eq":lambda a,b:a==b,"not":z3.Not,"and":z3.And,"or":z3.Or,"if":z3.If}
    def expr(e):
        op=e["op"]
        if op=="gap": raise Fault("E_PROOF_OBLIGATION",e["reason"])
        if op=="lit":
            x=e["value"]
            require(type(x) in (int,bool),"E_TYPE","Expected integer or boolean literal")
            return z3.BoolVal(x) if type(x) is bool else z3.IntVal(x)
        if op=="input":
            require(e["name"] in variables,"E_DEFINITION","Undefined formal variable")
            return variables[e["name"]]
        require(op in ops,"E_OPERATOR","Unsupported formal operator",operator=op)
        args=[e[k] for k in ("cond","then","else")] if op=="if" else e["args"]
        args=list(map(expr,args))
        arity=1 if op=="not" else 3 if op=="if" else 2
        require(len(args)==arity,"E_TYPE","Formal operator arity mismatch")
        if op in ("add","sub","mul","lt"):
            require(all(z3.is_int(x) for x in args),"E_TYPE","Formal arithmetic requires integer operands")
        elif op in ("not","and","or"):
            require(all(z3.is_bool(x) for x in args),"E_TYPE","Formal logic requires boolean operands")
        elif op=="eq":
            require(args[0].sort()==args[1].sort(),"E_TYPE","Formal equality sort mismatch")
        elif op=="if":
            require(z3.is_bool(args[0]) and args[1].sort()==args[2].sort(),"E_TYPE","Formal conditional sort mismatch")
        return ops[op](*args)
    solver=z3.Solver()
    solver.set(timeout=timeout_ms,rlimit=200000,random_seed=0)
    base={"theory":"smt-integer/v1","solver":z3.get_version_string(),"obligation":digest(canonical(v))}
    try:
        solver.add(*map(expr,v.get("assumptions",[])))
        sat=solver.check()
        if sat==z3.unsat: return {**base,"state":"contradictory"}
        if sat==z3.unknown: return {**base,"state":"undetermined","reason":solver.reason_unknown()}
        solver.add(z3.Not(expr(v["claim"])))
        result=solver.check()
        if result==z3.unsat: return {**base,"state":"computationally_verified","method":"negation-unsatisfiable"}
        if result==z3.unknown: return {**base,"state":"undetermined","reason":solver.reason_unknown()}
        model=solver.model()
        return {**base,"state":"refuted","counterexample":{k:str(model.eval(x,model_completion=True)) for k,x in variables.items()}}
    except Fault as e:
        if e.code!="E_PROOF_OBLIGATION": raise
        return {**base,"state":"undefined","code":e.code,"reason":str(e)}
    except (z3.Z3Exception,TypeError) as e:
        raise Fault("E_TYPE","Invalid typed formal expression") from e
