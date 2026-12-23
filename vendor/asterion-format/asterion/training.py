"""Repeatable virtual data and independent split assignment using a pinned generator."""
from .store import digest,canonical,require

def example(env,entry,index,seed=0):
    require(type(index) is int and 0<=index<=2**53-1,"E_RANGE","Invalid dataset index")
    identity=[env.active[env.root].revision,entry,seed,index]
    key=digest(canonical(identity))
    draw=int(key[:8],16)
    receipt=env.run(entry,{"index":index},seed=draw)
    return {"id":key,"split":"holdout" if int(key[8:16],16)%5==0 else "train",
            "origin":"procedural","sample":receipt["result"],"receipt":receipt}
