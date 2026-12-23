"""Finite replay of a domain-defined transition operator over a pinned initial state."""
from .store import canonical,digest,require

def simulate(env,address,ticks,*,seed=0,history=False):
    spec=env.inspect(address)
    require(spec["type"]=="simulation:system","E_TYPE","Expected simulation system")
    v=spec["value"]
    require(type(ticks) is int and 0<=ticks<=min(v["maxTicks"],4096),"E_LIMIT","Simulation horizon")
    state=v["initial"]
    require(type(seed) is int and 0<=seed<=0xffffffff,"E_RANGE","Invalid simulation seed")
    frames=[state] if history else []
    size=len(canonical(state));steps=0;chain=digest(canonical([address,state,seed]))
    for tick in range(ticks):
        receipt=env.run(v["transition"],{"state":state,"tick":tick},seed=(seed+tick)&0xffffffff,max_steps=10000)
        state=receipt["result"]
        encoded=canonical(state);size+=len(encoded)
        steps+=receipt["steps"]
        require(size<=32*1024*1024 and steps<=2_000_000,"E_LIMIT","Simulation budget")
        chain=digest(canonical([chain,tick,digest(encoded)]))
        if history:frames.append(state)
    return {"system":address,"root":env.root,"revision":env.active[env.root].revision,"seed":seed,"tick":ticks,
            "state":state,"trajectory":chain,"history":frames,"steps":steps}
