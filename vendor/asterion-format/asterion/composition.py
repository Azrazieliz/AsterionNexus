"""Pure, explicit graph construction operations. Source objects stay immutable."""
from .store import canonical,digest,require,identifier
from copy import deepcopy

def specialize(env, source, new_id, changes, *, grant, kind="specialize"):
    """Build a derived object with a typed link to its base and field-level authority."""
    original=env.inspect(source)
    identifier(new_id)
    require(kind in ("specialize","overlay"),"E_OPERATOR","Unsupported derivation")
    allowed=set(original.get("authority",{}).get("overridable",[])) if isinstance(original.get("authority"),dict) else set()
    require(isinstance(changes,dict) and set(changes)<=set(grant)&allowed,"E_AUTHORITY","Protected property")
    require(isinstance(original["value"],dict),"E_TYPE","Expected structured object")
    obj=deepcopy(original)
    obj.update(id=new_id,value={**obj["value"],**deepcopy(changes)})
    obj["refs"].append({"relation":"specializes" if kind=="specialize" else "overlays","target":source,"type":original["type"]})
    obj["lineage"]={"base":digest(canonical(original)),"changed":sorted(changes),"operation":kind}
    return obj

def fuse(env, entry, bindings, *, seed=0):
    """The discipline supplies the construction function and declares semantic roles."""
    op=env.inspect(entry)
    roles=op.get("fusionRoles")
    require(isinstance(roles,dict) and len(roles)>=2 and set(roles)==set(bindings),"E_BINDING","Missing fusion roles")
    values={}
    for role,ty in roles.items():
        obj=env.resolve(entry.split("/")[0],bindings[role],ty)
        values[role]=obj["value"]
    receipt=env.run(entry,values,seed=seed)
    return {"construction":receipt["result"],"origins":bindings,"operator":entry,"receipt":receipt}

def counterfactual(env,entry,observed,intervention,*,seed=0):
    require(set(intervention)<=set(observed),"E_BINDING","Unknown intervention input")
    return {"baseline":env.run(entry,observed,seed=seed),"intervention":intervention,
            "alternative":env.run(entry,{**observed,**intervention},seed=seed)}
