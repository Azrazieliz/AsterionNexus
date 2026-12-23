"""Independent standard GLB readback for the signed direct E03 Character diffuse view."""
from fractions import Fraction
from math import factorial, isqrt

from .independent_glb import IndependentGLB
from .wp04_k01_inferred_edit_observation import require
from .wp04_depth_observation import vec


def _color_law(law):
    if law["schema"]=="asterion.native-lambertian-reflectance/1":
        return 0,[vec(law["linearRGB"],3)]
    require(law["schema"]=="asterion.native-triangular-bernstein-diffuse/1",
        "Independently observed Character source must retain its native triangular diffuse law")
    d=law["degree"]
    require(type(d) is int and 1<=d<=12 and len(law["controlsLinearRGB"])==(d+1)*(d+2)//2,
        "Actual bounded signed diffuse polynomial is incomplete")
    return d,[vec(row,3) for row in law["controlsLinearRGB"]]


def observe_portable_character(raw,source,proof,limits,budget):
    """Derive the actual resolution, world triangles, float colors and an error bound independently."""
    materials=[_color_law(v["nativeDiffuseReflectance"]) for v in source["materials"]]
    shapes={v["id"]:v for v in source["components"]}
    require(len(shapes)==len(source["components"])>0 and source["joints"]==[],
        "Frozen Character projection must retain actual distinct body components and exclude rig substitution")
    worst=Fraction()
    known=affected=samples=face_total=0
    with IndependentGLB(raw,budget,**limits["glbReaderLimits"]) as reader:
        doc=reader.document
        require(doc.get("extensionsRequired")==["KHR_materials_unlit"] and len(doc["materials"])==1 and
            doc["materials"][0]["extensions"]=={"KHR_materials_unlit":{}} and
            doc["materials"][0]["pbrMetallicRoughness"]["baseColorFactor"]==[1.,1.,1.,1.] and
            not doc.get("animations") and not doc.get("skins"),
            "Exact independently reopened display must be unlit and must not pretend to be a rigged interchange")
        pose=reader.pose(include_geometry=True)
        seen=set()
        require(len(pose["primitives"])==len(shapes),"Reopened body GLB lacks a separate actual native component")
        for primitive in pose["primitives"]:
            node=doc["nodes"][primitive["node"]]
            name=node["name"]
            require(name in shapes and name not in seen and primitive["mode"]==4,
                "Reopened display has substituted or repeated a native part")
            seen.add(name)
            native=shapes[name]
            xyz=[vec(x,3) for x in native["vertices"]]
            wire=doc["meshes"][node["mesh"]]["primitives"][primitive["primitive"]]
            accessor=wire["attributes"]["COLOR_0"]
            require(doc["accessors"][accessor]["componentType"]==5126,"Actual independently reopened linear diffuse must use float colors")
            colors=reader.accessor(accessor)
            actual=primitive["actualPositions"]
            indices=primitive["actualIndices"]
            count=len(native["triangles"])
            per,remainder=divmod(len(indices),3*count)
            n=isqrt(per)
            require(remainder==0 and n*n==per and 1<n<=limits["maximumSubdivisions"] and
                n==proof["subdivisionsPerOriginalEdge"],"Actual conventional subdivision count is not source-face bounded")
            points=(n+1)*(n+2)//2
            grid=[(i,j) for i in range(n+1) for j in range(n+1-i)]
            ordinal={coords:a for a,coords in enumerate(grid)}
            require(len(actual)==len(colors)==points*count,"Reopened conventional view lacks samples on original native faces")
            for f,corners in enumerate(native["triangles"]):
                d,coeff=materials[native["faceMaterials"][f]]
                spread=max(max(row[k] for row in coeff)-min(row[k] for row in coeff) for k in range(3))
                bound=2*d*(d-1)*spread/(n*n)
                sampling=Fraction()
                affected+=int(d>1 and spread>0)
                for local,(i,j) in enumerate(grid):
                    budget.charge(work=32+64*len(coeff))
                    w=tuple(Fraction(v,n) for v in (i,j,n-i-j))
                    at=f*points+local
                    want=tuple(sum(xyz[corners[k]][axis]*w[k] for k in range(3)) for axis in range(3))
                    got=tuple(Fraction(x) for x in actual[at])
                    require(max(abs(a-z) for a,z in zip(want,got,strict=True))<=Fraction(limits["maximumCoordinateErrorMetres"]),
                        "Actual reopened conventional geometry moved away from the current adjusted native surface")
                    rgb=[Fraction() for _ in range(3)]
                    cursor=0
                    for a in range(d+1):
                        for z in range(d+1-a):
                            q=d-a-z
                            basis=(factorial(d)//(factorial(a)*factorial(z)*factorial(q)))*w[0]**a*w[1]**z*w[2]**q
                            for channel in range(3):rgb[channel]+=coeff[cursor][channel]*basis
                            cursor+=1
                    require(len(colors[at])==4 and colors[at][3]==1.,"Actual reopened diffuse opacity is not preserved")
                    sampling=max(sampling,max(abs(rgb[k]-Fraction(colors[at][k])) for k in range(3)))
                    samples+=1
                # Enumerate actual triangle incidences from the source lattice
                # without accepting the producer's source-face counts.
                triangles=[]
                for i,j in grid:
                    a,z,q,r=(ordinal.get(pair) for pair in ((i,j),(i+1,j),(i,j+1),(i+1,j+1)))
                    if z is not None and q is not None:triangles.extend((a,z,q))
                    if r is not None:triangles.extend((z,r,q))
                require(tuple(indices[f*per*3:(f+1)*per*3])==tuple(f*points+i for i in triangles),
                    "Actual conventional subdivisions changed original oriented source incidence")
                worst=max(worst,sampling+bound)
                known+=1
            face_total+=len(indices)//3
    require(affected>0 and known==sum(len(row["triangles"]) for row in shapes.values()) and
        face_total==proof["actualReopenedTriangles"] and worst<=Fraction(limits["maximumLinearChannelError"]),
        "The future case must exercise and independently bound actual higher-order Character diffuse")
    return {"higherOrderFaces":affected,"observedActualColors":samples,"observedActualTriangles":face_total,
        "wholeFaceLinearColorErrorBound":float(worst)}
