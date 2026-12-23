"""Hierarchical affine skinning. Q1000 matrices keep machine frames portable."""
from .store import require
Q=1000
IDENTITY=[Q,0,0,0,0,Q,0,0,0,0,Q,0]

def matrix(value):
    require(type(value) is list and len(value)==12 and all(type(i) is int and abs(i)<=10**8 for i in value),"E_TYPE","Invalid affine matrix")
    return value

def compose(a,b):
    out=[]
    for row in range(3):
        for col in range(4):
            value=sum(a[4*row+i]*b[4*i+col] for i in range(3))//Q
            if col==3:value+=a[4*row+3]
            out.append(value)
    return matrix(out)

def pose(env,address,tick):
    obj=env.inspect(address)
    require(obj["type"]=="motion:rig","E_TYPE","Expected rig")
    spec=obj["value"];owner=address.split("/")[0]
    mesh=env.resolve(owner,spec["mesh"],"geometry:skin")["value"]
    frames=spec["frames"];bones=spec["bones"]
    require(type(tick) is int and 0<=tick<len(frames) and 0<len(bones)<=256,"E_RANGE","Frame or skeleton extent")
    local=frames[tick]
    require(len(local)==len(bones),"E_TYPE","Frame does not bind all joints")
    world=[];skin=[]
    for i,bone in enumerate(bones):
        parent=bone["parent"];require(type(parent) is int and -1<=parent<i,"E_TYPE","Invalid joint parent")
        w=compose(IDENTITY if parent<0 else world[parent],matrix(local[i]))
        world.append(w);skin.append(compose(w,matrix(bone["inverseBind"])))
    positions=mesh["vertices"];weights=mesh["weights"]
    require(len(positions)==len(weights) and len(positions)<=200000 and len(mesh["faces"])<=200000,"E_LIMIT","Skin extent")
    output=[]
    for p,links in zip(positions,weights):
        require(len(p)==3 and all(type(x) is int and abs(x)<=10**7 for x in p),"E_TYPE","Invalid rest position")
        require(1<=len(links)<=8 and all(type(i) is int and 0<=i<len(skin) and type(w) is int and w>0 for i,w in links)
                and sum(w for i,w in links)==Q,"E_BINDING","Invalid skin weights")
        xyz=[]
        for row in range(3):
            total=0
            for i,w in links:
                m=skin[i];r=4*row
                total+=w*(sum(m[r+k]*p[k] for k in range(3))+m[r+3]*Q)
            xyz.append(total//(Q*Q))
        output.append(xyz)
    require(all(type(f) is list and len(f)==3 and all(type(i) is int and 0<=i<len(output) for i in f) for f in mesh["faces"]),
            "E_TYPE","Invalid mesh faces")
    return {"vertices":output,"faces":mesh["faces"],"materials":mesh["materials"],"joints":world,"tick":tick,"source":address}
