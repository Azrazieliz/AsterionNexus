"""Exact local orientation tensor supervision on the learned packed raster.

No learned output is replaced with analytical artwork. These parameter-free
teacher edges exist only to backpropagate the actual source patch structure.
"""
def name(factor):return f"packed_texture_structure_{factor}"

def append(b,raster,factor):
    _,c,h,w=b.shapes[raster];hh=h//factor;ww=w//factor
    # Complete original-coordinate cells only; incomplete trailing pixels
    # still learn through the unchanged full raster/residual objectives.
    crop=b.slice(raster,[0,0,0,0],[1,c,hh*factor,ww*factor])
    grid=b.reshape(crop,[1,c,hh,factor,ww,factor])
    grid=b.transpose(grid,[0,1,2,4,3,5])
    def pick(y,x):
        return b.reshape(b.slice(grid,[0,0,0,0,y,x],[1,c,hh,ww,1,1]),[1,c,hh,ww])
    a,z,u,v=(pick(0,0),pick(0,factor-1),pick(factor-1,0),pick(factor-1,factor-1))
    # Average opposite horizontal and vertical finite differences before
    # measuring their second moment. Cross term retains signed orientation;
    # bending term separates crossing/inconsistent contours from straight
    # edge fields. All four original samples contribute to each target.
    dx=b.binary("mul",b.binary("add",b.binary("sub",z,a),b.binary("sub",v,u)),scalar=.5)
    dy=b.binary("mul",b.binary("add",b.binary("sub",u,a),b.binary("sub",v,z)),scalar=.5)
    twist=b.binary("mul",b.binary("sub",b.binary("sub",v,u),b.binary("sub",z,a)),scalar=.5)
    return b.concatenate([b.binary("mul",dx,dx),b.binary("mul",dy,dy),
                          b.binary("mul",dx,dy),b.binary("mul",twist,twist)],1)
