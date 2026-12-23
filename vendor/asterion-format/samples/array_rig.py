"""Public survey instrument fixture, with a flexible carrier and four linked hydrophones."""
import math
from asterion.rig import IDENTITY

def instrument(make,obj,view):
    vertices=[];weights=[];faces=[];materials=[]
    for row in range(17):
        bone=min(3,row//4)
        t=(row%4)*250
        influence=[[bone,1000]]
        if bone<3 and t: influence=[[bone,1000-t],[bone+1,t]]
        for i in range(8):
            angle=math.tau*i/8
            radius=6+(6 if row%4==2 else 0)
            vertices.append([row*8,round(math.cos(angle)*radius),round(math.sin(angle)*radius)])
            weights.append(influence)
        if row:
            for i in range(8):
                a=(row-1)*8+i;b=(row-1)*8+(i+1)%8
                faces.extend([[a,a+8,b],[b,a+8,b+8]])
                materials.extend([row//2%3]*2)
    bones=[];frames=[]
    for j in range(4):
        inverse=IDENTITY.copy();inverse[3]=-j*32
        bones.append({"id":"link"+str(j),"parent":j-1,"inverseBind":inverse})
    for tick in range(32):
        locals=[]
        for j in range(4):
            angle=.38*math.sin(math.tau*tick/32)*(.8+.2*j)
            c,s=round(1000*math.cos(angle)),round(1000*math.sin(angle))
            locals.append([c,-s,0,32 if j else 0,s,c,0,0,0,0,1000,0])
        frames.append(locals)
    mesh=obj("carrier","geometry:skin",dict(vertices=vertices,faces=faces,weights=weights,materials=materials))
    rig=obj("joints","motion:rig",dict(mesh="Array/carrier",bones=bones,frames=frames))
    rig["refs"]=[{"relation":"deforms","target":"Array/carrier","type":"geometry:skin"}]
    viewer=view("articulation","rig","Hydrophone array",description="Four coupled joints bend the weighted sensor carrier. Scrub the phase or drag to rotate.",
                rig="Array/joints",inputs={"tick":0},timeline={"name":"tick","max":31})
    return make("Array",".astk","knowledge",[mesh,rig,viewer],metadata={"studio":{"home":"Array/articulation"}})
