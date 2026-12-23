"""Independent replay of E04 whole-cell wet geometry and signed rendered probes."""
from fractions import Fraction

from .conformance import rational, reserved
from .wp04_continuous_observation import _number, fail


SCHEMA="asterion.native-wet-cell-footprints/1"


def _inside(value,limits):
    return isinstance(limits,list) and len(limits)==2 and _number(limits[0])<=value<=_number(limits[1])


def observe_wet_trajectory(construction,policy,budget):
    """Recompute every fixed wet footprint and boundary on the actual source clock."""
    from .wp04_wet_footprint_geometry import (reconstruct, observe_phase, bind_open_liquid_source,
                                               verify_fixed_liquid_bed)
    required={"maximumCells","maximumFaces","maximumKeys","maximumVolumeDriftCubicMetres","maximumDyeDriftCubicMetres",
              "maximumCoordinateErrorMetres"}
    if (not isinstance(policy,dict) or set(policy)!=required or any(type(policy[k]) is not int or not 0<policy[k]<=2**31
            for k in ("maximumCells","maximumFaces","maximumKeys"))
            or any(not 0<_number(policy[k])<=1 for k in required if k not in ("maximumCells","maximumFaces","maximumKeys"))):
        fail("G06 independent wet reconstruction needs preregistered physical tolerances and bounded workspace")
    plan=construction["mechanicalPlan"]
    config=plan["liquidChannel"]
    solved=construction["mechanicalResult"]
    fluid=solved["solution"]["conservation"]
    topology=fluid["wetTopology"]
    if (config.get("boundary")!="reflecting" or config.get("allowDryCells") is not True
            or config.get("wetTopology",{}).get("schema")!=SCHEMA or plan.get("periodic") is not False
            or topology.get("schema")!=SCHEMA):
        fail("G06 wet observation here is scoped to whole-cell reflecting open trajectories, not periodic or inferred shorelines")
    native=construction["scene"]["timeline"]["coordinatePath"]
    keys=topology["keys"]
    poses=native["states"]
    clock=[rational(t) for t in fluid["exactSourceClock"]]
    if (not 3<=len(clock)<=policy["maximumKeys"] or clock[0]!=0 or clock!=sorted(set(clock))
            or len(poses)!=len(clock) or len(keys)!=len(clock) or len(fluid["frames"])+1!=len(clock)
            or native["interpolation"]!="linear"
            or [rational(t) for t in construction["scene"]["timeline"]["times"]]!=clock):
        fail("G06 wet finite volume, original poses, and exact raster-material clock diverged")
    rows,columns=(config["grid"][k] for k in ("rows","columns"))
    if any(type(v) is not int or v<2 for v in (rows,columns)):
        fail("G06 actual wet grid has invalid row or column extent")
    cells=rows*columns
    if (cells>policy["maximumCells"] or 2*cells>policy["maximumFaces"]
            or (topology["rows"],topology["columns"])!=(rows,columns)
            or topology.get("component")!=config["component"]):
        fail("G06 actual retained wet table changes the original finite domain")
    geometry=solved["collisionGeometry"]
    bindings=native["bindings"]
    if (geometry.get("sourceBindings")!=bindings or plan.get("bindings")!=bindings
            or geometry.get("positionUnit")!="m" or geometry.get("frame")!="world"):
        fail("G06 wet motion must keep exact original metric ownership")
    axis=config.get("verticalAxis")
    if type(axis) is not int or not 0<=axis<3:
        fail("G06 conserved depth lacks exact world vertical orientation")
    extent=_number(policy["maximumCoordinateErrorMetres"])
    dx=_number(config["cellLengthMetres"])
    dz=_number(config["channelWidthMetres"])/rows
    if dx<=0 or dz<=0 or min(dx,dz)<=16*extent:
        fail("G06 actual cell spacing must discriminate neighbouring wet footprints")
    native_dz=_number(float(dz))
    registration=_number(config["grid"]["maximumPlanarCellBindingErrorMetres"])
    volume_limit=_number(config["maximumVolumeResidualCubicMetres"])
    boundary_limit=config["wetTopology"]["maximumBoundaryEdgesPerKey"]
    if (not 0<registration<min(dx,native_dz)/4 or volume_limit<=0
            or type(boundary_limit) is not int or boundary_limit<=0
            or topology.get("maximumBoundaryEdgesPerKey")!=boundary_limit
            or topology.get("physicalCellSpacingMetres")!=[dx,native_dz]
            or topology.get("planarRegistrationMetres")!=registration
            or topology.get("maximumCellVolumeMismatchCubicMetres")!=volume_limit):
        fail("G06 retained liquid topology changed its signed physical grants")
    dye_limit=_number(policy["maximumDyeDriftCubicMetres"])
    with reserved(budget,cells*32768+len(geometry["vertices"])*4096+len(bindings)*128+(len(keys)+1)*4096):
        layout=reconstruct(config,geometry,bindings,plan["initialCoordinates"],topology,rows,columns,
                           min(extent,registration),dx,native_dz,budget,_number,fail)
        fixed_bed=bind_open_liquid_source(config,fluid,topology["sourceCellBedLevelsMetres"],budget,_number,fail)
        observed=[]
        base=None
        worst=[Fraction(0),Fraction(0)]
        changes=0
        for k,(when,key,pose) in enumerate(zip(clock,keys,poses,strict=True)):
            row=fluid["frames"][k-1] if k else None
            values=fluid["initialState"] if row is None else row["state"]
            beds=fluid.get("initialActualBedLevelsMetres",fluid["actualCellBedLevelsMetres"]) if row is None else row.get(
                "actualBedLevelsMetres",fluid["actualCellBedLevelsMetres"])
            verify_fixed_liquid_bed(fixed_bed,beds,budget,_number,fail)
            targets=fluid["initialTargets"] if row is None else row["targets"]
            world=pose["coordinates"]
            if (len(world)!=len(bindings) or rational(key["time"])!=when or row is not None and rational(row["time"])!=when
                    or not isinstance(key.get("orientedBoundaryGridEdges"),list) or len(key["orientedBoundaryGridEdges"])>boundary_limit):
                fail("G06 retained actual liquid domain or its stage clock is incomplete")
            active,totals=observe_phase(layout,world,values,beds,targets,key,rows,columns,dx,dz,extent,
                                        volume_limit,dye_limit,budget,_number,fail)
            if observed:
                changes+=observed[-1]["activeFaces"]!=active
            observed.append({"time":when,"activeFaces":active})
            if base is None:
                base=totals
            worst=[max(a,abs(b-c)) for a,b,c in zip(worst,base,totals,strict=True)]
        if (not changes or worst[0]>_number(policy["maximumVolumeDriftCubicMetres"]) or worst[1]>dye_limit):
            fail("G06 actual physical pixels were not driven by a changing conserved wet front")
        return {"actualWetPhaseCount":len(observed),"actualWetFrontChanges":changes,"actualWaterDriftCubicMetres":float(worst[0]),
                "actualDyeDriftCubicMetres":float(worst[1]),"actualWetMaterialIncidence":len(layout[1]),"wetPhases":observed}


def observe_wet_pixels(construction,wet,frames,pixel_policy,budget):
    """Read independently decoded actual export bytes at frozen source probes."""
    if (not isinstance(pixel_policy,list) or len(pixel_policy)<2 or not frames):
        fail("G06 actual wet pixel effect needs positive and negative source observations")
    actual=[]
    journal=construction["frameJournal"]
    phases=wet["wetPhases"]
    component=construction["mechanicalPlan"]["liquidChannel"]["component"]
    for unit in pixel_policy:
        if not isinstance(unit,dict) or set(unit)!={"index","probe","triangle","wet","rgba"}:
            fail("G06 ordinary wet render needs exact independent full pixel/calibration selector")
        i,identity,face,expected=unit["index"],unit["probe"],unit["triangle"],unit["wet"]
        if type(i) is not int or not 0<=i<len(frames) or type(face) is not int or face<0 or type(expected) is not bool:
            fail("G06 independently enrolled wet pixel selector escapes the actual permitted playback")
        rows=journal[i]["sampledSurfacePointObservation"]["points"]
        matches=[row for row in rows if row["id"]==identity and row["component"]==component and row["triangle"]==face]
        phase=rational(journal[i]["time"])
        key=max((key for key in phases if key["time"]<=phase),key=lambda key:key["time"])
        if len(matches)!=1 or ((face in key["activeFaces"])!=expected):
            fail("G06 actual wet/dry raster sample was detached from its original mechanical source")
        checked=matches[0]
        winner=checked.get("winningFace") or {}
        pixel=checked.get("pixel")
        measurements=frames[i].get("selectedPixels",{})
        if not isinstance(pixel,list) or len(pixel)!=2 or tuple(pixel) not in measurements:
            fail("G06 native wet optical target did not locate an independently reopened candidate pixel")
        if ((winner.get("component")==component and winner.get("triangle")==face)!=expected
                or expected and checked.get("state")!="observed-target-raster-fragment"):
            fail("G06 actual wet optical winner disagrees with the scoped geometry's independently calculated active faces")
        rgba=measurements[tuple(pixel)]
        intervals=unit["rgba"]
        budget.charge(work=64)
        if (not isinstance(intervals,list) or len(intervals)!=4 or list(rgba)!=checked.get("actualRgba")
                or any(not _inside(Fraction(value),limits) for value,limits in zip(rgba,intervals,strict=True))):
            fail("G06 actual independently reopened animation pixel differs from the calibrated wet/dry appearance")
        actual.append((face,expected))
    groups={face:{value for got,value in actual if got==face} for face,_ in actual}
    if not any(states=={True,False} for states in groups.values()):
        fail("G06 wet optical fixture must observe the same finite original face both dry and wetted")
    return {"actualWetOpticalPixels":len(actual),"actualWetDryFaceTransitions":sum(v=={True,False} for v in groups.values())}
