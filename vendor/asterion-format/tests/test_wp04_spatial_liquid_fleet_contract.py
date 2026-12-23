"""Future checks of the ordinary E04 native fleet admission contract."""
from collections import defaultdict
from copy import deepcopy

from asterion.owned.motion_native import mechanical_schema
from asterion.owned.structured import validate


def _hull(identity, first):
    return {"schema":"asterion.native-two-way-immersed-tracer/1","component":identity,
            "cell":first,"worldAxis":0,"massKg":1.,"liquidDensityKgPerCubicMetre":1000.,
            "dragKgPerSecond":.03,"minimumSubmersionMetres":.01,
            "residentDisplacedSolid":{"schema":"asterion.native-resident-convex-solid-liquid-displacement/1",
                "maximumEquivalentBedErrorMetres":.00001,"reciprocalCrossColumn":{
                    "schema":"asterion.native-reciprocal-immersed-solid-cross-column/1",
                    "cells":[first,first+1],"maximumSpeedMetresPerSecond":.2,
                    "maximumPartitionErrorCubicMetres":1e-8,"maximumUnresolvedPressureWorkJoules":1e-6,
                    "hydrostaticPressureRecovery":{"schema":"asterion.native-reciprocal-immersed-solid-pressure/1",
                        "maximumImpulseResidualNewtonSeconds":1e-6,"maximumHalfStepSeconds":.005,
                        "maximumIterations":32}}}}


def test_e04_normal_decoder_accepts_the_same_pressure_bearing_fleet_for_direct_and_staged_production():
    limits=defaultdict(lambda:16,label_bytes=128,surface_components=3)
    liquid=mechanical_schema(limits)["properties"]["liquidChannel"]["oneOf"][0]["properties"]
    fleet=liquid["immersedFleet"]
    input={"schema":"asterion.native-reciprocal-immersed-fleet/1","hulls":[_hull("hull-a",1),_hull("hull-b",6)]}
    assert validate(input,fleet)
    assert not validate({**input,"hulls":[input["hulls"][0]]},fleet)
    bad=deepcopy(input)
    del bad["hulls"][0]["residentDisplacedSolid"]["reciprocalCrossColumn"]["hydrostaticPressureRecovery"]
    assert not validate(bad,fleet)
    # A mere authored pose or forced yaw is not a solved hydraulics fleet.
    bad=deepcopy(input)
    bad["hulls"][1]["residentDisplacedSolid"]["prescribedYaw"]={"schema":"asterion.native-resident-prescribed-yaw/1"}
    assert not validate(bad,fleet)
    limits["surface_components"]=1
    assert "immersedFleet" not in mechanical_schema(limits)["properties"]["liquidChannel"]["oneOf"][0]["properties"]


def test_e04_preserves_original_pressure_scope_for_a_two_axis_hull():
    limits=defaultdict(lambda:16,label_bytes=128,surface_components=3)
    liquid=mechanical_schema(limits)["properties"]["liquidChannel"]["oneOf"][0]["properties"]
    scope=liquid["immersedPlanarSolid"]
    native={"schema":"asterion.native-reciprocal-immersed-planar-solid/1","component":"hull",
            "cells":[0,1,4,5],"massKg":1.,"liquidDensityKgPerCubicMetre":1000.,
            "dragKgPerSecond":.03,"minimumSubmersionMetres":.01,
            "maximumSpeedMetresPerSecond":.2,"maximumPartitionErrorCubicMetres":1e-8,
            "maximumUnresolvedPressureWorkJoules":1e-6,
            "residentDisplacedSolid":{"schema":"asterion.native-resident-convex-solid-liquid-displacement/1",
                "maximumEquivalentBedErrorMetres":1e-5},
            "hydrostaticPressureRecovery":{"schema":"asterion.native-reciprocal-immersed-solid-pressure/1",
                "maximumImpulseResidualNewtonSeconds":1e-6,"maximumHalfStepSeconds":.005,"maximumIterations":32}}
    assert validate(native,scope)
    assert not validate({**native,"cells":[0,1]},scope)
    assert not validate({**native,"worldAxis":0},scope)
    vertical={"schema":"asterion.native-fully-submerged-vertical-buoyancy/1",
              "maximumVerticalWorkResidualJoules":1.e-6}
    assert validate({**native,"verticalResponse":vertical},scope)
    assert not validate({**native,"verticalResponse":{**vertical,"maximumVerticalWorkResidualJoules":0}},scope)
    assert not validate({**native,"verticalResponse":{**vertical,"forceNewtons":30.}},scope)
    floating={"schema":"asterion.native-free-surface-hull-buoyancy/1",
              "maximumVerticalWorkResidualJoules":1.e-6,
              "maximumFreeSurfaceHeadErrorMetres":1.e-6,"maximumFreeSurfaceHeadIterations":32}
    assert validate({**native,"cells":[0],"verticalResponse":floating},scope)
    assert not validate({**native,"cells":[0],"verticalResponse":vertical},scope)
    assert validate({**native,"cells":[0,1],"verticalResponse":floating},scope)
    assert validate({**native,"verticalResponse":floating},scope)
    assert not validate({**native,"cells":[],"verticalResponse":floating},scope)
    assert not validate({**native,"cells":[0],"verticalResponse":{**floating,"maximumFreeSurfaceHeadIterations":0}},scope)
    bearing={"schema":"asterion.native-hydrostatic-vertical-bearing/1","pivotMetres":[0.,0.,0.],
             "axialMomentOfInertiaKgMetresSquared":0.5,"maximumAbsAngleRadians":0.5,
             "maximumAngularSpeedRadiansPerSecond":2.,"maximumProjectionErrorMetres":1e-6,
             "maximumAngleRepresentationErrorRadians":1e-7,"maximumAngularImpulseErrorNewtonMetreSeconds":1e-8,
             "maximumAngularPressureWorkResidualJoules":1e-5}
    assert validate({**native,"dragKgPerSecond":0,"angularResponse":bearing},scope)
    assert not validate({**native,"angularResponse":bearing},scope)
    assert not validate({**native,"dragKgPerSecond":0,"angularResponse":bearing,"verticalResponse":vertical},scope)
    rigid={"schema":"asterion.native-spatial-hydrostatic-rigid-body/1","centreOfMassMetres":[0.,0.,0.],
           "isotropicMomentOfInertiaKgMetresSquared":1e-4,"maximumAngularSpeedRadiansPerSecond":4.,
           "maximumRigidProjectionErrorMetres":1e-9,"maximumOrientationChartResidual":1e-10,
           "maximumAngularImpulseErrorNewtonMetreSeconds":1e-10,"maximumCoupledWorkResidualJoules":1e-7}
    assert validate({**native,"dragKgPerSecond":0,"spatialRigidResponse":rigid},scope)
    assert not validate({**native,"spatialRigidResponse":rigid},scope)
    assert not validate({**native,"dragKgPerSecond":0,"angularResponse":bearing,"spatialRigidResponse":rigid},scope)
    calibrated={key:val for key,val in rigid.items() if key!="isotropicMomentOfInertiaKgMetresSquared"}
    calibrated.update(schema="asterion.native-spatial-hydrostatic-calibrated-tensor-body/1",
        calibratedMassSites=[{"originalPositionMetres":[i,0,0],"massKg":.25} for i in range(4)],
        calibrationEvidenceSha256="a"*64,calibratedMassSitesSha256="b"*64,
        minimumPrincipalInertiaKgMetresSquared=1e-8,maximumPrincipalInertiaKgMetresSquared=1.,
        maximumIndependentAngularWorkResidualJoules=1e-9)
    assert validate({**native,"dragKgPerSecond":0,"spatialRigidResponse":calibrated},scope)
    assert not validate({**native,"dragKgPerSecond":0,"spatialRigidResponse":{
        **calibrated,"calibrationEvidenceSha256":"a"*63}},scope)
    wet={"schema":"asterion.native-spatial-rigid-free-surface/1",
         "maximumFreeSurfaceHeadErrorMetres":1e-9,"maximumFreeSurfaceHeadIterations":32}
    assert validate({**native,"dragKgPerSecond":0,"spatialRigidResponse":{**rigid,"freeSurface":wet}},scope)
    assert validate({**native,"dragKgPerSecond":0,"spatialRigidResponse":{**calibrated,"freeSurface":wet}},scope)
    assert not validate({**native,"dragKgPerSecond":0,"spatialRigidResponse":{
        **rigid,"freeSurface":{**wet,"maximumFreeSurfaceHeadIterations":0}}},scope)
    drag={"schema":"asterion.native-spatial-rigid-distributed-wet-drag/1","wetDragKgPerSecondAtFullImmersion":.001,
          "maximumLocalMomentumResidualNewtonSeconds":1e-9,"maximumCumulativeWorkResidualJoules":1e-8}
    assert validate({**native,"dragKgPerSecond":0,"spatialRigidResponse":{**rigid,"distributedWetDrag":drag}},scope)
    assert validate({**native,"dragKgPerSecond":0,"spatialRigidResponse":{
        **calibrated,"distributedWetDrag":drag,"freeSurface":wet}},scope)
    assert not validate({**native,"dragKgPerSecond":0,"spatialRigidResponse":{
        **rigid,"distributedWetDrag":{**drag,"wetDragKgPerSecondAtFullImmersion":0}}},scope)
    fit={"schema":"asterion.native-directional-wet-drag-calibration/1","calibrationEvidenceSha256":"a"*64,
         "observationRosterSha256":"b"*64,"bodyPrincipalAxisQuaternionChart":[0,0,0],
         "maximumHeldOutForceErrorNewtons":1e-8,"maximumOperationalSlipMetresPerSecond":0.5,
         "observations":[{"observationSha256":f"{i:064x}","partition":"construction" if i<2 else "held-out",
                          "principalFrameSlipMetresPerSecond":[1,0,0],"principalFrameResistingForceNewtons":[.01,0,0]}
                         for i in range(4)]}
    wrapped={**native,"dragKgPerSecond":0,"spatialRigidResponse":{**rigid,"distributedWetDrag":{
        **drag,"directionalCalibration":fit}}}
    assert validate(wrapped,scope)  # The native fit separately rejects repeated stimuli.
    assert not validate({**wrapped,"spatialRigidResponse":{**rigid,"distributedWetDrag":{**drag,
        "directionalCalibration":{**fit,"maximumOperationalSlipMetresPerSecond":0.}}}},scope)
    limits["coordinates"]=3
    assert "immersedPlanarSolid" not in mechanical_schema(limits)["properties"]["liquidChannel"]["oneOf"][0]["properties"]

def test_ordinary_environment_pressure_keeps_the_native_fluid_dispatch_envelope():
    limits=defaultdict(lambda:16,label_bytes=128,surface_components=3)
    channels=mechanical_schema(limits)["properties"]["liquidChannel"]
    pressure={"schema":"asterion.native-small-signal-environment-pressure/1",
              "dimensions":[2,1,1],"originMetres":[0,0,0],"cellSizeMetres":[1,1,1],
              "cells":[{"densityKgPerCubicMetre":1,"bulkModulusPascals":4,"initialPressurePascals":p} for p in (.02,0)],
              "blockedInteriorFaces":[],"absorbingExteriorFaces":[],"volumeFlowSources":[],
              "diaphragms":[{"cell":1,"axis":0,"side":"upper","component":"diaphragm","massKg":1,
                            "stiffnessNewtonsPerMetre":1,"dampingNewtonSecondsPerMetre":.1,"maximumTravelMetres":.1}],
              "initialInteriorFaceVelocityMetresPerSecond":[0],"maximumSubstepSeconds":.03125,
              "maximumLocalEnergyResidualJoules":1e-12,"maximumCumulativeEnergyResidualJoules":1e-10,
              "maximumLocalDimensionlessLawResidual":1e-12}
    assert validate(pressure,channels)
    assert not validate({**pressure,"liquidDensityKgPerCubicMetre":1000},channels)
    assert not validate({**pressure,"dimensions":[2,1]},channels)
    interior={**pressure,"diaphragms":[{**pressure["diaphragms"][0],"cell":0,"side":"interior"}],
              "initialInteriorFaceVelocityMetresPerSecond":[]}
    assert validate(interior,channels)
    assert not validate({**interior,"absorbingExteriorFaces":[{"cell":0,"axis":0,"side":"interior"}]},channels)
    film={"component":"diaphragm","cell":1,"axis":0,"side":"upper","maximumTravelMetres":.05,
          "tensionedMembrane":{"schema":"asterion.native-original-tensioned-pressure-membrane/1","material":"measured-film"}}
    assert validate({**pressure,"diaphragms":[film]},channels)
    assert not validate({**pressure,"diaphragms":[{**film,"massKg":1.}]},channels)
