"""Independent learned local residual bandwidth for E01/E02.

The global codec/flow latent and its acquired parameters are unchanged. Each
selected level rearranges the full source tile into interleaved spatial
channels without dropping a code, predicts a learned residual at that grid,
then reverses the rearrangement. Finer specialists see the earlier residual
construction. Ordinary acquisition supervises the final output and residual
against the exact same original. No external weights or procedural detail.
"""
from copy import deepcopy
import math
from . import portable
from .contracts import OwnedFault
from .graph_contract import validate_graph

SCHEMA="asterion.artwork-packed-detail/1"
PREFIX="codec.texture_detail."


def policy(profile, channels, limits):
    value=profile.get("artworkDetailPacking")
    if value is None:return None
    if (type(value) is not dict or not {"schema","levels","reconstructionWeight","residualWeight"}<=set(value)<={"schema","levels","reconstructionWeight","residualWeight","structureWeight"}
        or value["schema"]!=SCHEMA or "artworkTextureCurriculum" not in profile or "corpusFlowProjection" not in profile
        or any(type(value[k]) not in (int,float) or not math.isfinite(value[k]) or value[k]<=0 for k in ("reconstructionWeight","residualWeight"))
        or ("structureWeight" in value and (type(value["structureWeight"]) not in (int,float) or not math.isfinite(value["structureWeight"]) or value["structureWeight"]<=0))
        or type(value["levels"]) is not list or not value["levels"]):
        raise OwnedFault("invalid_artwork_detail_packing","Select actual corpus texture supervision and an authored packed-detail topology")
    h,w=profile["extent"];prior=max(h,w)+1
    for level in value["levels"]:
        if (type(level) is not dict or set(level)!={"factor","width","depth"} or
            any(type(level[k]) is not int or level[k]<=0 for k in level) or not 2<=level["factor"]<prior or level["factor"]>min(h,w)):
            raise OwnedFault("invalid_artwork_detail_packing","Packed detail levels must descend to actual finer native grids")
        f,d,n=level["factor"],level["width"],level["depth"];prior=f
        padded_h,padded_w=((h+f-1)//f)*f,((w+f-1)//f)*f
        cap=limits["maximum_tensor_elements"]
        if (channels*padded_h*padded_w>cap or d*(padded_h//f)*(padded_w//f)>cap or
            max(d*d*9,d*channels*f*f)>cap or n>limits["maximum_nodes"]):
            raise OwnedFault("invalid_artwork_detail_packing","Selected packed detail level exceeds the actual architecture grant")
    return deepcopy(value)


def space_to_depth(builder,x,factor):
    b,c,h,w=builder.shapes[x];hh=(h+factor-1)//factor;ww=(w+factor-1)//factor
    padded=(b,c,hh*factor,ww*factor)
    if padded!=builder.shapes[x]:x=builder.pad(x,padded)
    x=builder.reshape(x,(b,c,hh,factor,ww,factor))
    x=builder.transpose(x,(0,1,3,5,2,4))
    return builder.reshape(x,(b,c*factor*factor,hh,ww))


def depth_to_space(builder,x,factor,extent):
    b,packed,h,w=builder.shapes[x];c=packed//(factor*factor)
    if c*factor*factor!=packed:raise OwnedFault("invalid_artwork_detail_packing","Packed residual channels do not match exact inverse arrangement")
    x=builder.reshape(x,(b,c,factor,factor,h,w))
    x=builder.transpose(x,(0,1,4,2,5,3))
    x=builder.reshape(x,(b,c,h*factor,w*factor))
    actual=(b,c,*extent)
    return builder.slice(x,[0,0,0,0],actual) if builder.shapes[x]!=actual else x


def slots_for(selected,channels):
    slots={}
    for row in selected["levels"]:
        f,d,n=row["factor"],row["width"],row["depth"];packed=channels*f*f;stem=f"{PREFIX}{f}."
        def conv(name,outputs,inputs,k):
            slots[stem+name+".weight"]={"shape":[outputs,inputs,k,k],"dtype":"f32le"}
            slots[stem+name+".bias"]={"shape":[outputs],"dtype":"f32le"}
        conv("in",d,packed,1)
        for k in range(n):conv(f"local.{k}",d,d,3)
        conv("out",packed,d,1)
    return slots


def build(selected,slots,extent,limits):
    builder=portable.ProgramBuilder(slots,{"media":extent});state="media"
    for row in selected["levels"]:
        f,n=row["factor"],row["depth"];stem=f"{PREFIX}{f}."
        packed=space_to_depth(builder,state,f)
        hidden=builder.unary("silu",builder.convolution(packed,stem+"in"))
        for k in range(n):
            local=builder.unary("silu",builder.convolution(hidden,stem+f"local.{k}",padding=1))
            hidden=builder.binary("add",hidden,local)
        correction=depth_to_space(builder,builder.convolution(hidden,stem+"out"),f,extent[2:])
        state=builder.binary("add",state,correction)
    residual=builder.binary("sub",state,"media")
    graph=builder.finish({"media":state,"residual":residual})
    validate_graph(graph,**limits)
    return graph


def neutralize(table,selected):
    # No previously acquired global weight changes. Final residual projections
    # start exactly neutral; their real residual gradients start acquisition.
    for row in selected["levels"]:
        stem=f"parameter/{PREFIX}{row['factor']}.out."
        for suffix in ("weight","bias"):
            table[stem+suffix]["initializer"]={"kind":"constant","value":0}
