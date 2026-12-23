"""File-owned native E04 equation construction, dynamics and frame realization.

The independent temporal-image path remains intact. This path decodes actual
scene-specific coordinates, forces and constitutive equations with E04's owned
model, compiles its bounded expression graph, solves the real state trajectory,
and renders/exports the retained native scene. The numerical kernel contains
no motion library or Character/garment intelligence. Residual convergence is
recorded separately from physical-model validity and independent quality.
"""
from __future__ import annotations

from ..knowledge_motion import _constructed_fraction
from .contracts import OwnedFault
from .resolver import object_schema
from .resolver_native import const,var,record,array,get,at,bind,call,compare,branch,map_,concat,merge,require,function
from .production_native import arithmetic,integer,length,native_invocation,native_result,scoped_request,uuid_functions,value_functions,resource_functions
from .construction_native import native_functions,condition_bindings,range_,flat,fold,and_,or_,kind_is


def event_schedule_function(namespace, operation):
    """Compile the real signed action schedule, with an explicit no-event branch."""
    candidate_times=concat(array(const({"numerator":0,"denominator":1})),
        map_(get(var("motion"),"/steps"),"step",get(var("step"),"/time")))
    return function(["motion","eventRequirements"],branch(
        compare("eq",var("eventRequirements"),const(None)),const(None),get(native_invocation(namespace,
            operation,record(requirements=var("eventRequirements"),times=candidate_times)),"/result/requirements")))


def filter_(value,name,predicate):
    return {"op":"filter","value":value,"itemName":name,"body":predicate}


def all_(value,name,predicate):
    return compare("eq",length(filter_(value,name,{"op":"not","value":predicate})),const(0))


def mechanical_schema(limits):
    from .mechanical_cooperation import cooperation_schema
    from .spatial_contact_projector_native import scope_schema as affine_projector_scope
    number={"type":"number","maxDigits":20}
    nonnegative={**number,"minimum":0}
    positive={**number,"minimum":1e-12}
    integer_={"type":"integer","minimum":0,"maxDigits":20}
    label={"type":"string","minLength":1,"maxLength":limits["label_bytes"]}
    arr=lambda row,n,minimum=0:{"type":"array","items":row,"minItems":minimum,"maxItems":n}
    vector=lambda n:arr(number,n,n)
    time=object_schema({"numerator":integer_,"denominator":{**integer_,"minimum":1}})
    coordinate={**integer_,"maximum":limits["coordinates"]-1}
    node={**integer_,"maximum":limits["expression_nodes"]-1}
    binding={"oneOf":[
        object_schema({"kind":{"const":"component"},"id":label,"vertex":{**integer_,"maximum":limits["vertices"]-1},"axis":{**integer_,"maximum":2},"frame":{"const":"world"},"unit":{"const":"m"}}),
        object_schema({"kind":{"const":"joint"},"id":label,"path":{"enum":["translation","rotation","rotation-log","scale"]},"axis":{**integer_,"maximum":3},"frame":{"const":"local"},"unit":{"enum":["m","unit","rad"]}}),
        object_schema({"kind":{"const":"joint"},"id":label,"path":{"const":"rotation-axis-lift"},"axis":{**integer_,"maximum":2},
                       "frame":{"const":"local"},"unit":{"const":"rad"},"maximumAbsRadians":positive}),
        object_schema({"kind":{"const":"joint"},"id":label,"path":{"const":"rotation-log-factor"},"axis":{**integer_,"maximum":2},
                       "frame":{"const":"local"},"unit":{"const":"rad"},"factor":{"enum":[0,1]},"maximumRadiusRadians":positive}),
    ]}
    expressions={"oneOf":[
        object_schema({"kind":{"const":"constant"},"value":number}),
        object_schema({"kind":{"const":"coordinate"},"index":coordinate}),
        object_schema({"kind":{"const":"velocity"},"index":coordinate}),
        object_schema({"kind":{"const":"time"}}),
        object_schema({"kind":{"const":"control"},"source":{**integer_,"maximum":limits["motion_sources"]-1},"path":label}),
        object_schema({"kind":{"const":"operator"},"operator":{"enum":["add","sub","mul","div","neg","sqrt","sin","cos","exp","log","atan2","min","max"]},
            "arguments":arr(node,limits["operands"],1),"tieDerivative":{"const":"left"}}),
    ]}
    anchor=object_schema({"component":label,"triangle":integer_,
        "barycentric":arr({**nonnegative,"maximum":1},3,3)})
    fixed_face_frame=object_schema({"schema":{"const":"asterion.native-moving-fixed-normal-face-material-coulomb/1"},
        "transport":{"const":"reopen-actual-support-material-point"},"id":label,
        "worldNormalDirection":arr(number,3,3),"parameterEvidence":arr(label,limits["evidence"],1)})
    fixed_face_frame["properties"]["worldTangentReferenceAxis"]={"enum":[0,1,2]}
    friction_frame={"oneOf":[label,
        object_schema({"schema":{"const":"asterion.native-material-virtual-work-frame/1"},
            "transport":{"const":"differentiate-signed-material-coordinates"},"id":label}),
        object_schema({"schema":{"const":"asterion.native-prescribed-incremental-friction-frame/1"},
            "transport":{"const":"project-actual-world-anchor-increment-into-prescribed-tangent"},"id":label}),
        object_schema({"schema":{"const":"asterion.native-co-rotating-deforming-bearing/1"},
            "id":label,"localNormalAxis":{"enum":[0,1,2]},"localNormalSign":{"enum":[-1,1]},
            "worldRotationAxis":{"enum":[0,1,2]},"parameterEvidence":arr(label,limits["evidence"],1)}),
        object_schema({"schema":{"const":"asterion.native-deforming-finite-edge-coulomb/1"},
            "transport":{"const":"reopen-current-crossed-material-edges"},"id":label,
            "parameterEvidence":arr(label,limits["evidence"],1)}),
        object_schema({"schema":{"const":"asterion.native-moving-cartesian-face-material-coulomb/1"},
            "transport":{"const":"reopen-actual-support-material-point"},"id":label,
            "worldNormalAxis":{"enum":[0,1,2]},"worldNormalSign":{"enum":[-1,1]},
            "parameterEvidence":arr(label,limits["evidence"],1)}),
        fixed_face_frame,
        object_schema({"schema":{"const":"asterion.native-co-rotating-face-material-coulomb/1"},
            "transport":{"const":"reopen-actual-support-material-point"},"id":label,
            "localNormalAxis":{"enum":[0,1,2]},"localNormalSign":{"enum":[-1,1]},
            "worldRotationAxis":{"enum":[0,1,2]},"parameterEvidence":arr(label,limits["evidence"],1)}),
        object_schema({"schema":{"const":"asterion.native-independent-rotating-pivot-face-coulomb/1"},
            "transport":{"const":"reopen-actual-support-material-point"},"id":label,
            "localNormalAxis":{"enum":[0,1,2]},"localNormalSign":{"enum":[-1,1]},
            "worldRotationAxis":{"enum":[0,1,2]},"bodyWorldRotationAxis":{"enum":[0,1,2]},
            "parameterEvidence":arr(label,limits["evidence"],1)}),
        object_schema({"schema":{"const":"asterion.native-proper-carrier-finite-impact/1"},
            "id":label,"localNormalAxis":{"enum":[0,1,2]},"localNormalSign":{"enum":[-1,1]},
            "worldRotationAxis":{"enum":[0,1,2]},"parameterEvidence":arr(label,limits["evidence"],1)}),
        object_schema({"schema":{"const":"asterion.native-independent-pivot-finite-impact/1"},
            "id":label,"localNormalAxis":{"enum":[0,1,2]},"localNormalSign":{"enum":[-1,1]},
            "worldRotationAxis":{"enum":[0,1,2]},"bodyWorldRotationAxis":{"enum":[0,1,2]},
            "firstVertexCorner":{"enum":[0,1,2]},"parameterEvidence":arr(label,limits["evidence"],1)}),
        object_schema({"schema":{"const":"asterion.native-independent-axial-finite-impact/1"},
            "id":label,"localNormalAxis":{"enum":[0,1,2]},"localNormalSign":{"enum":[-1,1]},
            "worldRotationAxis":{"enum":[0,1,2]},"parameterEvidence":arr(label,limits["evidence"],1)}),
        object_schema({"schema":{"const":"asterion.native-off-pivot-rotor-finite-face-coulomb/1"},
            "transport":{"const":"reopen-actual-support-material-point"},"id":label,
            "localNormalAxis":{"enum":[0,1,2]},"localNormalSign":{"enum":[-1,1]},
            "worldRotationAxis":{"enum":[0,1,2]},"bodyLocalRotorAxis":{"enum":[0,1,2]},
            "parameterEvidence":arr(label,limits["evidence"],1)})]}
    friction=object_schema({"basis":{"const":"orthonormal-material-displacement"},"unit":label,"frame":friction_frame,
        "basisRoots":arr(arr(node,3,3),2,2),"normalRoots":arr(node,3,3),"displacementRoots":arr(node,3,3),"normalOffsetRoot":node,
        "coefficient":nonnegative,"compliance":nonnegative,"residualScale":positive,"multiplierScale":positive,
        "geometryAnchors":{"oneOf":[{"type":"null"},object_schema({"first":anchor,"second":anchor})]}})
    friction["required"].remove("geometryAnchors")
    friction["properties"]["geometryFixedEdgeCrossNormal"]=arr({**number,"minimum":-1,"maximum":1},3,3)
    friction["properties"]["geometryPrescribedAxialEdgeFrame"]={"const":True}
    friction["properties"]["geometryDeformingEdgeNormal"]={"const":True}
    constraint=object_schema({"id":label,"kind":{"enum":["equal","nonnegative"]},"compliance":nonnegative,"unit":label,
        "residualScale":positive,"continuousTolerance":nonnegative,"root":node,"friction":{"oneOf":[{"type":"null"},friction]}})
    constraint["properties"]["normalDampingNewtonSecondsPerMetre"]=nonnegative
    constraint["properties"]["prescribedCompliance"]=object_schema({
        "schema":{"const":"asterion.native-prescribed-compliance/1"},
        "minimumMetresPerNewton":positive,"maximumMetresPerNewton":positive,"root":node})
    view=object_schema({"camera":object_schema({"projection":{"const":"perspective"},"position":vector(3),"target":vector(3),"up":vector(3),
        "near":positive,"far":positive,"verticalFovDegrees":{**positive,"maximum":179}}),
        "lighting":object_schema({"ambient":vector(3),"directional":arr(object_schema({"direction":vector(3),"radiance":vector(3)}),limits["lights"]),
            "exposure":positive,"toneMap":{"enum":["linear","aces"]}}),
        "background":arr({"type":"integer","minimum":0,"maximum":255,"maxDigits":3},4,4)})
    light_properties=view["properties"]["lighting"]["properties"]["directional"]["items"]["properties"]
    light_properties["radianceTrack"]=object_schema({
        "schema":{"const":"asterion.native-directional-radiance-track/1"},"times":arr(time,4096,2),
        "radiances":arr(vector(3),4096,2),"interpolation":{"enum":["step","linear"]}})
    light_properties["orientationTrack"]=object_schema({
        "schema":{"const":"asterion.native-directional-orientation-track/1"},"times":arr(time,4096,2),
        "orientations":arr(vector(4),4096,2),"interpolation":{"enum":["step","linear"]}})
    view["properties"]["lighting"]["properties"]["directionalShadow"]=object_schema({
        "schema":{"const":"asterion.native-directional-hard-shadow/1"},
        "maximumRays":{"type":"integer","minimum":1,"maximum":8000000,"maxDigits":7},
        "maximumIntersectionsPerRay":{"type":"integer","minimum":1,"maximum":64,"maxDigits":2},
        "surfaceBiasMetres":{**nonnegative,"maximum":0.001}})
    shadow_schema=view["properties"]["lighting"]["properties"]["directionalShadow"]
    shadow_schema["properties"].update({
        "angularRadiusDegrees":{**nonnegative,"maximum":12},
        "angularSamples":{"enum":[1,4,8,16]},
        "allowScalarAlphaTransmission":{"type":"boolean"},"allowRGBSurfaceTransmission":{"type":"boolean"},
        "allowDielectricSlabTransmission":{"type":"boolean"},
        "includeEmissiveSurfaces":{"type":"boolean"},"diffuseReflectionSamples":{"enum":[4,8,16]},
        "maximumDiffuseBounces":{"type":"integer","minimum":1,"maximum":8000000,"maxDigits":7},
        "allowIdealMirrorTransport":{"type":"boolean"},
        "maximumMirrorBounces":{"type":"integer","minimum":1,"maximum":8000000,"maxDigits":7},
        "roughReflectionSamples":{"type":"integer","minimum":1,"maximum":8000000,"maxDigits":7},
        "attenuateCameraBackground":{"type":"boolean"},
        "volumeAbsorption":{"oneOf":[object_schema({
            "schema":{"const":"asterion.native-posed-"+kind+"-absorption/1"},
            "maximumIndependentShellPairs":{"type":"integer","minimum":1,"maximum":16_777_216},
            "maximumCrossingsPerRay":{"type":"integer","minimum":2,"maximum":16_777_216},
            "maximumPathLengthUncertaintyMetres":positive,
            **({"maximumOpticalDepthUncertainty":positive} if kind=="affine" else {})})
            for kind in ("homogeneous","affine")]},
        "diffuseEnvironment":object_schema({"schema":{"const":"asterion.native-cosine-sampled-diffuse-environment/1"},
            "worldUp":vector(3),"skyRadiance":vector(3),"groundRadiance":vector(3),
            "samples":{"type":"integer","minimum":4,"maximum":128,"maxDigits":3}})})
    for profile in shadow_schema["properties"]["volumeAbsorption"]["oneOf"]:
        profile["properties"]["singleScatteringSamplesPerChord"]={"type":"integer","minimum":2,"maximum":256}
        profile["properties"]["multipleScattering"]=object_schema({
            "schema":{"const":"asterion.native-bounded-volume-scattering-orders/1"},
            "maximumScatteringOrders":{"type":"integer","minimum":2,"maximum":8000000,"maxDigits":7},
            "directionsPerInteraction":{"type":"integer","minimum":2,"maximum":256,"maxDigits":3},
            "samplesPerInterVolumeChord":{"type":"integer","minimum":2,"maximum":256,"maxDigits":3}})
    camera_path_fields={"times":arr(time,4096,2),"positions":arr(vector(3),4096,2),"interpolation":{"enum":["linear","step"]}}
    view["properties"]["cameraDolly"]={"oneOf":[
        object_schema({**camera_path_fields,**path,**optics})
        for path in [{"schema":{"const":"asterion.native-fixed-basis-camera-dolly/1"}},
                     {"schema":{"const":"asterion.native-camera-transform-track/1"},"orientations":arr(vector(4),4096,2)}]
        for optics in [{},{"verticalFovDegrees":arr({**positive,"minimum":0.01,"maximum":179},4096,2)}]
    ]}
    step=object_schema({"time":time,"forces":arr(number,limits["coordinates"],1),"forceRoots":{"oneOf":[{"type":"null"},arr(node,limits["coordinates"],1)]},"damping":nonnegative})
    schema=object_schema({"bindings":arr(binding,limits["coordinates"],1),"initialCoordinates":arr(number,limits["coordinates"],1),
        "initialVelocity":arr(number,limits["coordinates"],1),"inverseMass":{"oneOf":[{"type":"null"},arr(nonnegative,limits["coordinates"],1),
            object_schema({"diagonal":arr(nonnegative,limits["coordinates"],1)}),
            object_schema({"matrix":arr(arr(number,limits["coordinates"],1),limits["coordinates"],1)})]},
        "massMatrix":{"oneOf":[{"type":"null"},object_schema({"roots":arr(arr(node,limits["coordinates"],1),limits["coordinates"],1)})]},
        "potentialRoot":{"oneOf":[{"type":"null"},node]},"forceScale":arr(positive,limits["coordinates"],1),
        "stateScale":arr(positive,limits["coordinates"]*2,2),"fixed":arr(object_schema({"index":{**integer_,"maximum":limits["coordinates"]*2-1},"value":number}),limits["coordinates"]*2),
        "trajectory":object_schema({"interpolation":{"enum":["linear","cubic-hermite"]}}),
        "surfacePhysics":arr(object_schema({"id":label,"thickness":nonnegative,"domain":{"enum":["surface","solid"]},
            "solidRule":{"oneOf":[{"type":"null"},{"enum":["even-odd","nonzero"]}]}}),limits["surface_components"],1),
        "nodes":arr(expressions,limits["expression_nodes"],1),"constraints":arr(constraint,limits["constraints"]),
        "steps":arr(step,limits["steps"],1),"duration":time,"periodic":{"type":"boolean"},"view":view,
        "parameterEvidence":arr(label,limits["evidence"]),"uncertainty":nonnegative,"unresolved":arr(label,limits["evidence"]),
        **cooperation_schema(limits)})
    schema["properties"]["affineProjectorConstraints"]=affine_projector_scope(label,positive)
    # Owned constitutive parameters and authorized original material
    # attachments; do not require the author to invent per-coordinate roots
    # for cloth or driven hair strips.
    schema["properties"]["expressionSurfaces"]=arr(object_schema({
        "component":label,"positions":arr(arr({"oneOf":[number,{"type":"object"}]},3,3),limits["coordinates"],1)}),limits["coordinates"],1)
    schema["properties"]["deformableSurfaces"]=arr(object_schema({
        "schema":{"const":"asterion.native-attached-deformable-surface/1"},
        "component":label,"materialKind":{"enum":["fabric","hair-ribbon"]},
        "warpCompliance":nonnegative,"weftCompliance":nonnegative,"shearCompliance":nonnegative,
        "bendCompliance":nonnegative,"strainTolerance":nonnegative,"bendToleranceRadians":nonnegative,
        "attachmentToleranceMetres":nonnegative,"maximumRestAttachmentMismatchMetres":nonnegative,
        "parameterEvidence":arr(label,limits["evidence"],1),
        "attachments":arr(object_schema({"vertex":{**integer_,"maximum":limits["vertices"]-1},
            "support":anchor,"normalClearanceMetres":positive}),limits["vertices"],1),
    }),limits["surface_components"],1)
    schema["properties"]["deformableSurfaces"]["items"]["properties"]["contactInduction"]=object_schema({
        "schema":{"const":"asterion.native-rest-enrolled-body-contact/1"},
        "bodyComponents":arr(label,limits["surface_components"],1),
        "maximumExaminedPairs":{**integer_,"minimum":1},
        "maximumContacts":{**integer_,"minimum":1,"maximum":limits["constraints"]},
        "searchDistanceMetres":positive,"maximumProjectionMismatchMetres":positive,
        "continuousGapToleranceMetres":nonnegative,
    })
    schema["properties"]["deformableSurfaces"]["items"]["properties"]["contactInduction"]["properties"].update({
        "rediscoverEachStep":{"type":"boolean"},
        "minimumPredictorSamples":{**integer_,"minimum":3,"maximum":17},
        "sweptBroadPhasePaddingMetres":nonnegative,
    })
    schema["properties"]["deformableSurfaces"]["items"]["properties"]["contactInduction"]["properties"]["friction"]=object_schema({
        "schema":{"const":"asterion.native-deformable-terminal-coulomb/1"},
        "coefficient":positive,"maximumSeatErrorMetres":positive,
        "maximumSlipResidualMetresPerSecond":positive,"maximumImpulseResidualNewtonSeconds":positive,
        "maximumProtectedVelocityResidual":positive,"parameterEvidence":arr(label,limits["evidence"],1),
        "bodyOffsetKinematics":{"enum":["centre-sheets-only","normal-offset-body-material-sheet"]},
    })
    schema["properties"]["centroidalSupportControl"]=object_schema({
        "schema":{"const":"asterion.native-centroidal-finite-support-control/1"},
        "massPoints":arr(object_schema({"component":label,"vertex":{**integer_,"maximum":limits["vertices"]-1},
            "kilograms":positive,"parameterEvidence":arr(label,limits["evidence"],1)}),limits["coordinates"]//3,1),
        "supportConstraints":arr(label,limits["constraints"],2),
        "centreOfMassWorldCorridorMetres":arr(vector(2),3,3),"momentReferenceWorldMetres":vector(3),
        "upWorldAxis":{"enum":[0,1,2]},"upSign":{"enum":[-1,1]},
        "minimumDistinctActiveSupports":{**integer_,"minimum":2,"maximum":limits["constraints"]},
        "minimumNormalForcePerSupportNewtons":positive,"minimumHorizontalSupportSeparationMetres":positive,
        "maximumForceResidualNewtons":positive,"maximumMomentResidualNewtonMetres":positive,
        "maximumRelativeMassMismatch":{**positive,"exclusiveMaximum":1},
        "maximumCells":{**integer_,"minimum":1},"maximumDepth":{**integer_,"minimum":1,"maximum":53},
        "minimumParameterWidth":{**positive,"maximum":1},"controlEvidence":arr(label,limits["evidence"],1),
    })
    schema["properties"]["viscousMetric"]={"oneOf":[{"type":"null"},object_schema({
        "schema":{"const":"asterion.native-mixed-inertial-viscous-metric/1"},
        "diagonalMassKg":arr(nonnegative,limits["coordinates"],1),
        "diagonalDragKgPerSecond":arr(nonnegative,limits["coordinates"],1)})]}
    schema["properties"]["liquidChannel"]=object_schema({
        "schema":{"const":"asterion.native-conserved-shallow-liquid-channel/1"},
        "boundary":{"enum":["periodic","reflecting"]},"component":label,"verticalAxis":{**integer_,"maximum":2},"initialState":arr({"oneOf":[vector(3),vector(4)]},limits["coordinates"],3),
        "minimumDepthMetres":positive,"cellLengthMetres":positive,"channelWidthMetres":positive,
        "gravityMetresPerSecondSquared":positive,"linearDragPerSecond":nonnegative,"courantLimit":{**positive,"maximum":0.45},
        "maximumVolumeResidualCubicMetres":positive,"maximumTracerResidualCubicMetres":positive,
        "maximumPeriodicDepthDifferenceMetres":positive,"maximumPeriodicDischargeDifference":positive,
        "maximumPeriodicDyeDifference":positive,"maximumPeriodicSurfaceSpeedDifferenceMetresPerSecond":positive,
        "accelerationMetresPerSecondSquared":arr(number,limits["steps"],1),
        "coordinateTargets":arr(object_schema({"cell":integer_,"coordinate":integer_,"bedLevelMetres":number}),limits["coordinates"],1)})
    schema["properties"]["liquidChannel"]["properties"]["immersedParticle"]=object_schema({
        "schema":{"const":"asterion.native-two-way-immersed-tracer/1"},"component":label,"cell":integer_,
        "worldAxis":{**integer_,"maximum":2},"massKg":positive,"liquidDensityKgPerCubicMetre":positive,
        "dragKgPerSecond":nonnegative,"minimumSubmersionMetres":positive})
    resident_displaced_solid=object_schema({
        "schema":{"const":"asterion.native-resident-convex-solid-liquid-displacement/1"},
        "maximumEquivalentBedErrorMetres":positive})
    resident_displaced_solid["properties"]["prescribedYaw"]=object_schema({
        "schema":{"const":"asterion.native-resident-prescribed-yaw/1"},
        "pivotMetres":vector(3),"stereographicGainPerSecondSquared":number,
        "maximumProjectionErrorMetres":positive})
    resident_displaced_solid["properties"]["prescribedCrossColumn"]=object_schema({
        "schema":{"const":"asterion.native-prescribed-immersed-solid-cross-column/1"},
        "cells":arr(integer_,limits["coordinates"],2),"speedMetresPerSecond":number,
        "maximumPartitionErrorCubicMetres":positive,"maximumCumulativeActuatorWorkJoules":positive})
    resident_displaced_solid["properties"]["reciprocalCrossColumn"]=object_schema({
        "schema":{"const":"asterion.native-reciprocal-immersed-solid-cross-column/1"},
        "cells":arr(integer_,limits["coordinates"],2),"maximumSpeedMetresPerSecond":positive,
        "maximumPartitionErrorCubicMetres":positive,"maximumUnresolvedPressureWorkJoules":positive})
    resident_displaced_solid["properties"]["reciprocalCrossColumn"]["properties"]["hydrostaticPressureRecovery"]=object_schema({
        "schema":{"const":"asterion.native-reciprocal-immersed-solid-pressure/1"},
        "maximumImpulseResidualNewtonSeconds":positive,"maximumHalfStepSeconds":positive,
        "maximumIterations":{**integer_,"minimum":1}})
    schema["properties"]["liquidChannel"]["properties"]["immersedParticle"]["properties"][
        "residentDisplacedSolid"]=resident_displaced_solid
    # Same ordinary signed spatial input for direct production and staged
    # continuation. The fleet profile requires recovered pressure, rather
    # than treating a collection of decorative tracer meshes as hydraulics.
    if limits["surface_components"]>=2:
        reciprocal_fields=resident_displaced_solid["properties"]["reciprocalCrossColumn"]["properties"]
        fleet_resident=object_schema({
            "schema":{"const":"asterion.native-resident-convex-solid-liquid-displacement/1"},
            "maximumEquivalentBedErrorMetres":positive,
            "reciprocalCrossColumn":object_schema(reciprocal_fields),
        })
        ordinary_hull=schema["properties"]["liquidChannel"]["properties"]["immersedParticle"]["properties"]
        fleet_hull=object_schema({**ordinary_hull,"residentDisplacedSolid":fleet_resident})
        schema["properties"]["liquidChannel"]["properties"]["immersedFleet"]=object_schema({
            "schema":{"const":"asterion.native-reciprocal-immersed-fleet/1"},
            "hulls":arr(fleet_hull,limits["surface_components"],2),
        })
    if limits["coordinates"]>=4:
        pressure=resident_displaced_solid["properties"]["reciprocalCrossColumn"]["properties"]["hydrostaticPressureRecovery"]
        planar_fields={
            "schema":{"const":"asterion.native-reciprocal-immersed-planar-solid/1"},
            "component":label,
            "massKg":positive,"liquidDensityKgPerCubicMetre":positive,"dragKgPerSecond":nonnegative,
            "minimumSubmersionMetres":positive,"maximumSpeedMetresPerSecond":positive,
            "maximumPartitionErrorCubicMetres":positive,"maximumUnresolvedPressureWorkJoules":positive,
            "residentDisplacedSolid":object_schema({
                "schema":{"const":"asterion.native-resident-convex-solid-liquid-displacement/1"},
                "maximumEquivalentBedErrorMetres":positive,
            }),"hydrostaticPressureRecovery":pressure,
        }
        submerged=object_schema({**planar_fields,"cells":arr(integer_,limits["coordinates"],4)})
        submerged["properties"]["verticalResponse"]=object_schema({
            "schema":{"const":"asterion.native-fully-submerged-vertical-buoyancy/1"},
            "maximumVerticalWorkResidualJoules":positive,
        })
        floating=object_schema({**planar_fields,"cells":arr(integer_,limits["coordinates"],1),"verticalResponse":object_schema({
            "schema":{"const":"asterion.native-free-surface-hull-buoyancy/1"},
            "maximumVerticalWorkResidualJoules":positive,"maximumFreeSurfaceHeadErrorMetres":positive,
            "maximumFreeSurfaceHeadIterations":{**integer_,"minimum":1},
        })})
        bearing=object_schema({**planar_fields,"cells":arr(integer_,limits["coordinates"],4),"dragKgPerSecond":{"const":0},
            "angularResponse":object_schema({
                "schema":{"const":"asterion.native-hydrostatic-vertical-bearing/1"},
                "pivotMetres":arr(number,3,3),"axialMomentOfInertiaKgMetresSquared":positive,
                "maximumAbsAngleRadians":positive,"maximumAngularSpeedRadiansPerSecond":positive,
                "maximumProjectionErrorMetres":positive,"maximumAngleRepresentationErrorRadians":positive,
                "maximumAngularImpulseErrorNewtonMetreSeconds":positive,
                "maximumAngularPressureWorkResidualJoules":positive,
            })})
        rigid=object_schema({**planar_fields,"cells":arr(integer_,limits["coordinates"],4),"dragKgPerSecond":{"const":0},
            "spatialRigidResponse":object_schema({
                "schema":{"const":"asterion.native-spatial-hydrostatic-rigid-body/1"},
                "centreOfMassMetres":arr(number,3,3),"isotropicMomentOfInertiaKgMetresSquared":positive,
                "maximumAngularSpeedRadiansPerSecond":positive,"maximumRigidProjectionErrorMetres":positive,
                "maximumOrientationChartResidual":positive,"maximumAngularImpulseErrorNewtonMetreSeconds":positive,
                "maximumCoupledWorkResidualJoules":positive,
            })})
        free_surface=object_schema({"schema":{"const":"asterion.native-spatial-rigid-free-surface/1"},
            "maximumFreeSurfaceHeadErrorMetres":positive,"maximumFreeSurfaceHeadIterations":{**integer_,"minimum":1}})
        distributed_drag=object_schema({"schema":{"const":"asterion.native-spatial-rigid-distributed-wet-drag/1"},
            "wetDragKgPerSecondAtFullImmersion":positive,"maximumLocalMomentumResidualNewtonSeconds":positive,
            "maximumCumulativeWorkResidualJoules":positive})
        calibration_digest={"type":"string","minLength":64,"maxLength":64}
        distributed_drag["properties"]["directionalCalibration"]=object_schema({
            "schema":{"const":"asterion.native-directional-wet-drag-calibration/1"},
            "calibrationEvidenceSha256":calibration_digest,"observationRosterSha256":calibration_digest,
            "bodyPrincipalAxisQuaternionChart":arr(number,3,3),"maximumHeldOutForceErrorNewtons":positive,
            "maximumOperationalSlipMetresPerSecond":positive,"observations":arr(object_schema({"observationSha256":calibration_digest,
                "partition":{"enum":["construction","held-out"]},"principalFrameSlipMetresPerSecond":arr(number,3,3),
                "principalFrameResistingForceNewtons":arr(number,3,3)}),limits["coordinates"],4),
        })
        rigid["properties"]["spatialRigidResponse"]["properties"].update(freeSurface=free_surface,distributedWetDrag=distributed_drag)
        calibrated_fields={**rigid["properties"]["spatialRigidResponse"]["properties"]}
        calibrated_fields.pop("isotropicMomentOfInertiaKgMetresSquared")
        calibrated_fields.pop("freeSurface")
        calibrated_fields.pop("distributedWetDrag")
        digest={"type":"string","minLength":64,"maxLength":64}
        calibrated_fields.update({
            "schema":{"const":"asterion.native-spatial-hydrostatic-calibrated-tensor-body/1"},
            "calibratedMassSites":arr(object_schema({"originalPositionMetres":arr(number,3,3),"massKg":positive}),
                limits["coordinates"],4),
            "calibratedMassSitesSha256":digest,"calibrationEvidenceSha256":digest,
            "minimumPrincipalInertiaKgMetresSquared":positive,"maximumPrincipalInertiaKgMetresSquared":positive,
            "maximumIndependentAngularWorkResidualJoules":positive,
        })
        anisotropic=object_schema({**planar_fields,"cells":arr(integer_,limits["coordinates"],4),"dragKgPerSecond":{"const":0},
            "spatialRigidResponse":object_schema(calibrated_fields)})
        anisotropic["properties"]["spatialRigidResponse"]["properties"].update(freeSurface=free_surface,distributedWetDrag=distributed_drag)
        schema["properties"]["liquidChannel"]["properties"]["immersedPlanarSolid"]={"oneOf":[submerged,floating,bearing,rigid,anisotropic]}
    moving_bottom_body={"component":label,"massKg":positive,"externalForceNewtons":number}
    bottom_footprint=object_schema({"cells":arr(integer_,limits["coordinates"],1),"triangles":arr(integer_,limits["coordinates"],1)})
    bottom_cells=arr(object_schema({"cell":integer_,"triangles":arr(integer_,2,2)}),limits["coordinates"],1)
    partial_bottom=object_schema({"stationaryRemainderAtOriginalDatum":{"const":True},"patches":arr(object_schema({
        "cell":integer_,"areaFraction":{**positive,"exclusiveMaximum":1},
        "triangles":arr(integer_,limits["coordinates"],1)}),limits["coordinates"],1)})
    partial_bottom["properties"]["allowSubareaWettingAndDrying"]={"type":"boolean"}
    schema["properties"]["liquidChannel"]["properties"]["movingBottomCoupling"]=object_schema({
        "schema":{"const":"asterion.native-reciprocal-moving-bottom/1"},
        "liquidDensityKgPerCubicMetre":positive,"maximumStepSeconds":positive,
        "maximumBottomTravelMetresPerSubstep":positive,"maximumImpulseResidualNewtonSeconds":positive,
        "maximumWorkResidualJoules":positive,"maximumCumulativeWorkResidualJoules":positive,
        "bodies":arr({"oneOf":[object_schema({**moving_bottom_body,"cellFaces":bottom_cells}),
            object_schema({**moving_bottom_body,"meshFootprint":bottom_footprint}),
            object_schema({**moving_bottom_body,"partialFootprint":partial_bottom}),
            object_schema({**moving_bottom_body,"cellFaces":bottom_cells,"partialFootprint":partial_bottom}),
            object_schema({**moving_bottom_body,"meshFootprint":bottom_footprint,"partialFootprint":partial_bottom})]},
            limits["surface_components"],1)})
    link={"firstComponent":label,"secondComponent":label,"stiffnessNewtonsPerMetre":nonnegative,"dampingNewtonSecondsPerMetre":nonnegative}
    schema["properties"]["liquidChannel"]["properties"]["movingBottomCoupling"]["properties"]["suspensionLinks"]=arr({"oneOf":[
        object_schema({**link,"restOffsetDifferenceMetres":number}),
        object_schema({**link,"worldAnchors":object_schema({"firstVertex":integer_,"secondVertex":integer_,
            "restSignedVerticalSeparationMetres":number})})]},
        limits["surface_components"]*(limits["surface_components"]-1)//2)
    sample_weight_sweep={**positive,"maximum":1}
    schema["properties"]["liquidChannel"]["properties"]["immersedParticle"]["properties"]["adjacentWetSupport"]={"oneOf":[
        object_schema({"schema":{"const":"asterion.native-two-cell-immersed-drag-support/1"},
            "neighbourCell":integer_,"maximumWeightSweepPerSubstep":sample_weight_sweep}),
        object_schema({"schema":{"const":"asterion.native-wet-lane-immersed-drag-support/1"},
            "cells":arr(integer_,limits["coordinates"],2),"maximumWeightSweepPerSubstep":sample_weight_sweep}),
    ]}
    liquid_palette=arr({**nonnegative,"maximum":1},3,3)
    schema["properties"]["liquidChannel"]["properties"]["grid"]=object_schema({
        "schema":{"const":"asterion.native-conserved-shallow-liquid-rectangular-grid/1"},
        "rows":{**integer_,"minimum":2},"columns":{**integer_,"minimum":2},"maximumPlanarCellBindingErrorMetres":positive,
        "accelerationAcrossMetresPerSecondSquared":arr(number,limits["steps"],1)})
    schema["properties"]["liquidChannel"]["properties"]["grid"]["properties"]["stationaryBaffles"]=arr(object_schema({
        "axis":{**integer_,"maximum":1},"lowerCell":integer_,"component":label,"triangles":arr(integer_,2,2)
    }),limits["coordinates"],1)
    schema["properties"]["liquidChannel"]["properties"]["grid"]["properties"]["stationaryBaffles"]["items"]["properties"][
        "allowOvertopping"]={"type":"boolean"}
    schema["properties"]["liquidChannel"]["properties"]["grid"]["properties"]["stationaryBaffles"]["items"]["properties"][
        "allowLateralBypass"]={"const":True}
    schema["properties"]["liquidChannel"]["properties"]["grid"]["properties"]["stationaryBaffles"]["items"]["properties"][
        "drivenTop"]=object_schema({"schema":{"const":"asterion.native-prescribed-shallow-liquid-crest/1"},
        "coordinates":arr(integer_,2,2),"heightsMetres":arr(number,limits["steps"]+1,2),
        "minimumHeightAboveBottomMetres":positive,"maximumHydraulicSweepMetresPerSubstep":positive})
    schema["properties"]["liquidChannel"]["properties"]["energyVerification"]=object_schema({
        "schema":{"const":"asterion.native-shallow-liquid-energy-policy/1"},
        "maximumAdvectionEnergyIncreasePerDensityPerSubstep":positive,
        "maximumCumulativeAdvectionEnergyIncreasePerDensity":positive})
    schema["properties"]["liquidChannel"]["properties"]["momentumVerification"]=object_schema({
        "schema":{"const":"asterion.native-shallow-liquid-momentum-policy/1"},
        "maximumMomentumResidualPerDensityPerSubstep":positive})
    schema["properties"]["liquidChannel"]["properties"]["momentumVerification"]["properties"][
        "maximumCumulativeAbsoluteResidualPerDensity"]=positive
    schema["properties"]["liquidChannel"]["properties"]["materialIncidence"]=object_schema({
        "schema":{"const":"asterion.native-liquid-material-incidence/1"},"maximumNeighbourCellSteps":integer_})
    schema["properties"]["liquidChannel"]["properties"]["periodicMaterialVerification"]=object_schema({
        "schema":{"const":"asterion.native-periodic-liquid-material-policy/1"},
        "maximumColorDifference":{**nonnegative,"maximum":1},"maximumColorRateDifferencePerSecond":nonnegative})
    schema["properties"]["liquidChannel"]["properties"]["allowDryCells"]={"type":"boolean"}
    schema["properties"]["liquidChannel"]["properties"]["wetTopology"]=object_schema({
        "schema":{"enum":["asterion.native-wet-triangle-complex/1","asterion.native-wet-cell-footprints/1"]},
        "maximumBoundaryEdgesPerKey":{**integer_,"minimum":1}})
    schema["properties"]["liquidChannel"]["properties"]["wetnessMaterialTargets"]=arr(object_schema({
        "cell":integer_,"material":integer_}),limits["coordinates"])
    schema["properties"]["liquidChannel"]["properties"]["maximumWarmCycles"]=integer_
    schema["properties"]["liquidChannel"]["properties"]["dyeMaterialTargets"]=arr(object_schema({
        "cell":integer_,"material":integer_,"clearLinearRGB":liquid_palette,"fullLinearRGB":liquid_palette}),limits["coordinates"])
    # Preserve the ordinary authored/staged fluid operation envelope
    # while allowing a distinct signed native environmental medium.
    env_side={"cell":integer_,"axis":{**integer_,"maximum":2},"side":{"enum":["lower","upper"]}}
    env_panel_side={**env_side,"side":{"enum":["lower","upper","interior"]}}
    env_pressure=object_schema({
        "schema":{"const":"asterion.native-small-signal-environment-pressure/1"},
        "dimensions":arr({**integer_,"minimum":1},3,3),"originMetres":arr(number,3,3),"cellSizeMetres":arr(positive,3,3),
        "cells":arr(object_schema({"densityKgPerCubicMetre":positive,"bulkModulusPascals":positive,
            "initialPressurePascals":number}),limits["coordinates"],2),
        "blockedInteriorFaces":arr(object_schema({"lowerCell":integer_,"axis":{**integer_,"maximum":2}}),3*limits["coordinates"]),
        "absorbingExteriorFaces":arr(object_schema(env_side),6*limits["coordinates"]),
        "volumeFlowSources":arr(object_schema({"cell":integer_,"cubicMetresPerSecondByInterval":arr(number,limits["steps"],1)}),limits["coordinates"]),
        "diaphragms":arr({"oneOf":[
            object_schema({**env_panel_side,"component":label,"massKg":positive,"stiffnessNewtonsPerMetre":positive,
                "dampingNewtonSecondsPerMetre":nonnegative,"maximumTravelMetres":positive}),
            object_schema({**env_panel_side,"component":label,"massKg":positive,"stiffnessNewtonsPerMetre":positive,
                "dampingNewtonSecondsPerMetre":nonnegative,"maximumTravelMetres":positive,
                "additionalCells":arr(integer_,limits["coordinates"],1)}),
            object_schema({**env_panel_side,"component":label,"maximumTravelMetres":positive,
                "tensionedMembrane":object_schema({"schema":{"const":"asterion.native-original-tensioned-pressure-membrane/1"},"material":label})}),
        ]},limits.get("surface_components",limits["coordinates"]),1),
        "initialInteriorFaceVelocityMetresPerSecond":arr(number,3*limits["coordinates"]),
        "maximumSubstepSeconds":positive,"maximumLocalEnergyResidualJoules":positive,
        "maximumCumulativeEnergyResidualJoules":positive,"maximumLocalDimensionlessLawResidual":positive,
    })
    material_digest={"type":"string","minLength":64,"maxLength":64}
    env_pressure["properties"]["initialDiaphragmVelocityEvidence"]=arr(object_schema({
        "component":label,"captureSha256":material_digest}),limits.get("surface_components",limits["coordinates"]),1)
    env_pressure["properties"]["passiveInteriorScreens"]=arr(object_schema({
        "schema":{"const":"asterion.native-calibrated-acoustic-screen/1"},
        "component":label,"lowerCell":integer_,"axis":{**integer_,"maximum":2},
        "resistancePascalSecondsPerMetre":positive,"addedMassKgPerSquareMetre":positive,
        "calibrationEvidenceSha256":material_digest,"observationRosterSha256":material_digest,
        "observations":arr(object_schema({"sourceSha256":material_digest,
            "partition":{"enum":["construction","held-out"]},
            "normalVelocityMetresPerSecond":number,"normalAccelerationMetresPerSecondSquared":number,
            "pressureDropPascals":number}),limits["evidence"],3),
    }),limits.get("surface_components",limits["coordinates"]),1)
    schema["properties"]["liquidChannel"]={"oneOf":[schema["properties"]["liquidChannel"],env_pressure]}
    impact_contact={"constraint":label,"restitution":{**nonnegative,"maximum":1}}
    impact_admission={"maximumMomentumResidualNewtonSeconds":positive,"maximumNormalSpeedResidualMetresPerSecond":positive}
    schema["properties"]["initialContactImpact"]={"oneOf":[
        object_schema({"schema":{"const":"asterion.native-initial-frictionless-contact-impact/1"},**impact_contact,**impact_admission}),
        object_schema({"schema":{"const":"asterion.native-initial-coulomb-contact-impact/1"},**impact_contact,**impact_admission}),
        object_schema({"schema":{"const":"asterion.native-initial-frictionless-impact-manifold/1"},
                       "contacts":arr(object_schema(impact_contact),limits["constraints"],2),**impact_admission}),
        object_schema({"schema":{"const":"asterion.native-initial-coulomb-impact-manifold/1"},
                       "contacts":arr(object_schema(impact_contact),limits["constraints"],2),**impact_admission}),
        object_schema({"schema":{"const":"asterion.native-initial-mixed-impact-manifold/1"},
                       "contacts":arr(object_schema({**impact_contact,
                           "tangentLaw":{"enum":["frictionless","coulomb"]}}),limits["constraints"],2),**impact_admission}),
    ]}
    step["properties"]["boundaryContactImpact"]=schema["properties"]["initialContactImpact"]
    step["properties"]["discoverContactImpact"]=schema["properties"]["initialContactImpact"]
    return schema


def equation_functions(namespace,plan,entries):
    functions={}
    node=var("node")
    argument=at(var("lowered"),var("argument"))
    valid_argument=require(compare("lt",var("argument"),length(var("lowered"))),argument,"mechanical-expression-topological-order")
    operator=record(op=get(node,"/operator"),args=map_(get(node,"/arguments"),"argument",valid_argument),tieDerivative=get(node,"/tieDerivative"))
    control=get(at(var("controls"),get(node,"/source")),"/result")
    selected_control={"op":"get","value":control,"path":get(node,"/path")}
    expression=branch(compare("eq",get(node,"/kind"),const("constant")),record(op=const("constant"),value=get(node,"/value")),
        branch(compare("eq",get(node,"/kind"),const("coordinate")),require(compare("lt",get(node,"/index"),var("coordinate_count")),
            record(op=const("coordinate"),index=get(node,"/index")),"actual-mechanical-coordinate-reference"),
        branch(compare("eq",get(node,"/kind"),const("velocity")),require(compare("lt",get(node,"/index"),var("coordinate_count")),
            record(op=const("velocity"),index=get(node,"/index")),"actual-mechanical-velocity-reference"),
        branch(compare("eq",get(node,"/kind"),const("time")),record(op=const("time")),
        branch(compare("eq",get(node,"/kind"),const("control")),require(kind_is(selected_control,"object"),
            selected_control,"actual-continuous-native-field-expression"),
            require(compare("eq",get(node,"/kind"),const("operator")),operator,"mechanical-expression-kind"))))))
    functions["motion.expression"] = function(["node","lowered","time","controls","coordinate_count"],expression)
    motion=var("motion")
    lowered=fold(get(motion,"/nodes"),"node",const([]),concat(var("acc"),array(call("motion.expression",node,var("acc"),var("time"),var("controls"),length(get(motion,"/bindings"))))))
    functions["motion.lower"] = function(["motion","time","controls"],lowered)
    from .mechanical_contact_binding import binding_functions
    functions.update(binding_functions())
    tangent_expression=call("contact.dot",var("row"),var("displacement"))
    mechanics=plan["spatial_profile"].get("mechanics",{})
    collision=mechanics.get("collision",{})
    edge_coefficient=get(var("source"),"/coefficient")
    edge_friction_frame=get(var("source"),"/frame")
    edge_friction_allowed=branch(compare("eq",edge_coefficient,const(0.)),
        const(collision.get("allowNormalOnlySlidingEdgeContact") is True),
        and_(const(collision.get("allowCoulombSlidingEdgeContact") is True),
            const(mechanics.get("frictionSolve",{}).get("allowPrescribedIncrementalTransport") is True),
            const(mechanics.get("continuous",{}).get("forceBalance",{}).get("requireFiniteLoadSupportWindows") is True),
            compare("eq",get(edge_friction_frame,"/schema",None),const("asterion.native-prescribed-incremental-friction-frame/1")),
            compare("eq",get(edge_friction_frame,"/transport",None),const("project-actual-world-anchor-increment-into-prescribed-tangent"))))
    deforming_friction_allowed=branch(compare("eq",edge_coefficient,const(0.)),
        const(collision.get("allowDeformingNormalOnlyEdgeContact") is True and collision.get("allowNormalOnlySlidingEdgeContact") is True),
        and_(const(collision.get("allowDeformingCoulombEdgeContact") is True and collision.get("allowCoulombSlidingEdgeContact") is True),
            const(mechanics.get("frictionSolve",{}).get("allowDeformingEdgeMaterialTransport") is True),
            compare("eq",get(edge_friction_frame,"/schema",None),const("asterion.native-deforming-finite-edge-coulomb/1")),
            compare("eq",get(edge_friction_frame,"/transport",None),const("reopen-current-crossed-material-edges"))))
    functions["motion.friction"] = function(["source","lowered","geometry"],bind([
        ("basis",map_(get(var("source"),"/basisRoots"),"row",map_(var("row"),"root",at(var("lowered"),var("root"))))),
        ("anchors",get(var("source"),"/geometryAnchors",None)),
        ("edge_normal",get(var("source"),"/geometryFixedEdgeCrossNormal",None)),
        ("axial",get(var("source"),"/geometryPrescribedAxialEdgeFrame",False)),
        ("deforming",get(var("source"),"/geometryDeformingEdgeNormal",False)),
        ("bearing_scope",require(branch(compare("eq",get(edge_friction_frame,"/schema",None),
            const("asterion.native-co-rotating-deforming-bearing/1")),
            and_(const(collision.get("allowBoundSurfaceContact") is True),
                const(mechanics.get("continuous",{}).get("forceBalance",{}).get("requireFiniteLoadSupportWindows") is True),
                const(mechanics.get("continuous",{}).get("forceBalance",{}).get("allowCoRotatingDeformingBearing") is True),
                compare("ne",var("anchors"),const(None)),compare("eq",var("edge_normal"),const(None)),
                compare("eq",edge_coefficient,const(0.)),compare("eq",get(var("source"),"/compliance"),const(0.))),
            const(True)),const(True),"signed-co-rotating-deforming-original-bearing")),
        ("deforming_enrolled",require(branch(var("deforming"),
            and_(deforming_friction_allowed,
                const(mechanics.get("continuous",{}).get("forceBalance",{}).get("requireFiniteLoadSupportWindows") is True),
                compare("eq",var("axial"),const(False)),compare("ne",var("edge_normal"),const(None)),
                compare("ne",var("anchors"),const(None))),
            const(True)),const(True),"signed-deforming-edge-material-contact")),
        ("axial_enrolled",require(branch(var("axial"),
            and_(const(collision.get("allowPrescribedRotatingSlidingEdgeContact") is True),
                const(collision.get("allowNormalOnlySlidingEdgeContact") is True),
                const(mechanics.get("continuous",{}).get("forceBalance",{}).get("requireFiniteLoadSupportWindows") is True),
                compare("ne",var("edge_normal"),const(None)),compare("eq",edge_coefficient,const(0.))),
            const(True)),const(True),"signed-prescribed-axial-edge-contact")),
        ("edge_enrolled",require(branch(compare("eq",var("edge_normal"),const(None)),const(True),
            and_(const(collision.get("allowBoundSurfaceContact") is True),
                branch(var("deforming"),deforming_friction_allowed,edge_friction_allowed),
                compare("ne",var("anchors"),const(None)),compare("eq",get(var("source"),"/compliance"),const(0.)))),const(True),
            "signed-geometry-bound-fixed-edge-contact")),
        ("bound_contact",branch(compare("eq",var("anchors"),const(None)),const(None),
            bind([("actual",call("contact.geometry-with-edge-policy",var("geometry"),var("anchors"),var("edge_normal"),var("axial")))],
                branch(var("deforming"),merge(var("actual"),record(scope=merge(get(var("actual"),"/scope"),
                    record(normal=const("oriented-first-cross-second-deforming-edges"))))),var("actual"))))),
        ("normal",branch(compare("eq",var("bound_contact"),const(None)),
            map_(get(var("source"),"/normalRoots"),"root",at(var("lowered"),var("root"))),get(var("bound_contact"),"/normal"))),
        ("displacement",branch(compare("eq",var("bound_contact"),const(None)),
            map_(get(var("source"),"/displacementRoots"),"root",at(var("lowered"),var("root"))),get(var("bound_contact"),"/displacement"))),
        ("offset",branch(compare("eq",var("bound_contact"),const(None)),
            at(var("lowered"),get(var("source"),"/normalOffsetRoot")),get(var("bound_contact"),"/offset"))),
    ],merge(var("source"),record(basisVectors=var("basis"),normalVector=var("normal"),relativeDisplacement=var("displacement"),
        normalOffset=var("offset"),geometryBinding=get(var("bound_contact"),"/scope",None),
        expressions=map_(var("basis"),"row",tangent_expression)))))
    functions["motion.constraints"] = function(["motion","lowered"],
        map_(get(motion,"/constraints"),"constraint",require(compare("lt",get(var("constraint"),"/root"),length(var("lowered"))),
            bind([("friction",branch(compare("eq",get(var("constraint"),"/friction",None),const(None)),const(None),
                call("motion.friction",get(var("constraint"),"/friction"),var("lowered"),get(motion,"/collisionGeometry",None)))),
                ("bound",compare("ne",get(var("friction"),"/geometryBinding",None),const(None)))],
                record(id=get(var("constraint"),"/id"),kind=get(var("constraint"),"/kind"),compliance=get(var("constraint"),"/compliance"),
                    residualScale=get(var("constraint"),"/residualScale"),continuousTolerance=get(var("constraint"),"/continuousTolerance"),
                    normalDampingNewtonSecondsPerMetre=get(var("constraint"),"/normalDampingNewtonSecondsPerMetre",None),
                    prescribedCompliance=branch(compare("eq",get(var("constraint"),"/prescribedCompliance",None),const(None)),const(None),
                        bind([("law",get(var("constraint"),"/prescribedCompliance"))],record(
                            schema=get(var("law"),"/schema"),minimumMetresPerNewton=get(var("law"),"/minimumMetresPerNewton"),
                            maximumMetresPerNewton=get(var("law"),"/maximumMetresPerNewton"),
                            expression=at(var("lowered"),get(var("law"),"/root"))))),
                    unit=require(branch(var("bound"),compare("eq",get(var("constraint"),"/unit"),const("m")),const(True)),
                        get(var("constraint"),"/unit"),"actual-world-surface-contact-metres"),friction=var("friction"),
                    expression=branch(var("bound"),record(op=const("add"),args=array(
                        call("contact.dot",get(var("friction"),"/normalVector"),get(var("friction"),"/relativeDisplacement")),
                        get(var("friction"),"/normalOffset"))),at(var("lowered"),get(var("constraint"),"/root"))))),
            "actual-constraint-expression-root")))
    return functions


def realization_functions(namespace,plan,entries):
    from .construction_native import kind_is
    from .spatial_contact_projector_native import projection_functions
    functions=projection_functions(namespace)
    allows_viscous=plan["spatial_profile"].get("mechanics",{}).get("forceSolve",{}).get("allowMixedInertialViscousMetric") is True
    motion,scene=var("motion"),var("scene")
    binding=var("binding")
    table=branch(compare("eq",get(binding,"/kind"),const("component")),get(scene,"/components"),get(scene,"/joints"))
    selected=filter_(table,"object",compare("eq",get(var("object"),"/id"),get(binding,"/id")))
    part_check=and_(compare("lt",get(binding,"/vertex"),length(get(var("object"),"/vertices"))),compare("lt",get(binding,"/axis"),const(3)),
        compare("eq",get(binding,"/frame"),const("world")),compare("eq",get(binding,"/unit"),const("m")))
    lift=compare("eq",get(binding,"/path"),const("rotation-axis-lift"))
    lift_scope=get(var("object"),"/rotationAxisLift",None)
    lift_check=branch(lift,and_(
        compare("eq",get(lift_scope,"/schema",None),const("asterion.native-joint-axis-lift/1")),
        compare("eq",get(binding,"/axis"),get(lift_scope,"/axis",None)),
        compare("eq",get(binding,"/maximumAbsRadians",None),get(lift_scope,"/maximumAbsRadians",None)),
        compare("gt",get(binding,"/maximumAbsRadians",0.),const(0.)),
        compare("eq",get(var("object"),"/limits",None),const(None))),const(True))
    chain=compare("eq",get(binding,"/path"),const("rotation-log-factor"))
    chain_scope=get(var("object"),"/rotationLogFactors",[])
    chart_grant=at(chain_scope,get(binding,"/factor"))
    chain_check=branch(chain,and_(
        compare("eq",length(chain_scope),const(2)),compare("in",get(binding,"/factor"),const([0,1])),
        compare("eq",get(chart_grant,"/schema"),const("asterion.native-local-rotation-factor/1")),
        compare("eq",get(chart_grant,"/factor"),get(binding,"/factor")),
        compare("eq",get(chart_grant,"/maximumRadiusRadians"),get(binding,"/maximumRadiusRadians")),
        compare("gt",get(binding,"/maximumRadiusRadians"),const(0.)),
        compare("le",get(binding,"/maximumRadiusRadians"),const(3.141592653589793)),
        compare("eq",get(var("object"),"/limits",None),const(None))),const(True))
    joint_check=and_(compare("lt",get(binding,"/axis"),branch(compare("eq",get(binding,"/path"),const("rotation")),const(4),const(3))),
        compare("eq",get(binding,"/frame"),const("local")),compare("eq",get(binding,"/unit"),branch(compare("eq",get(binding,"/path"),const("translation")),
            const("m"),branch(compare("in",get(binding,"/path"),const(["rotation-log","rotation-axis-lift","rotation-log-factor"])),const("rad"),const("unit")))),lift_check,chain_check)
    functions["motion.binding"] = function(["scene","binding"],bind([
        ("object",at(require(compare("eq",length(selected),const(1)),selected,"mechanical-binding-actual-scene-identity"),const(0))),
    ],require(branch(compare("eq",get(binding,"/kind"),const("component")),part_check,joint_check),binding,"native-mechanical-coordinate-frame")))
    # Pressure has its own finite, calibrated diaphragm inertia and the
    # original fluid inertance. It neither needs nor consumes an XPBD mass
    # basis. Refuse such competing authored data instead of ignoring it.
    pressure=compare("eq",get(motion,"/liquidChannel/schema",None),const("asterion.native-small-signal-environment-pressure/1"))
    no_generic_mass=and_(compare("eq",get(motion,"/inverseMass",None),const(None)),
        compare("eq",get(motion,"/massMatrix",None),const(None)))
    no_viscous_mass=compare("eq",var("viscous"),const(None))
    generic_metric_authority=branch(compare("eq",var("viscous"),const(None)),
        compare("ne",compare("eq",get(motion,"/massMatrix",None),const(None)),compare("eq",get(motion,"/inverseMass",None),const(None))),
        and_(const(allows_viscous),no_generic_mass,
            compare("eq",length(get(var("viscous"),"/diagonalMassKg")),var("extent")),
            compare("eq",length(get(var("viscous"),"/diagonalDragKgPerSecond")),var("extent"))))
    functions["motion.validate"] = function(["scene","motion"],bind([
        ("bindings",map_(get(motion,"/bindings"),"binding",call("motion.binding",scene,binding))),
        ("distinct",require(compare("eq",length({"op":"unique","value":map_(var("bindings"),"binding",call("surface.binding-normalized",binding))}),length(var("bindings"))),const(True),"one-native-binding-per-coordinate")),
        ("extent",length(var("bindings"))),
        ("shape",require(and_(compare("eq",length(get(motion,"/initialCoordinates")),var("extent")),
            compare("eq",length(get(motion,"/initialVelocity")),var("extent")),
            compare("eq",length(get(motion,"/stateScale")),integer("mul",const(2),var("extent"))),
            compare("eq",length(get(motion,"/forceScale")),var("extent")),compare("eq",length(get(motion,"/velocityUnits")),var("extent")),
            compare("eq",length(get(motion,"/forceUnits")),var("extent"))),const(True),"actual-native-mechanical-state-extent")),
        ("last_time",fold(get(motion,"/steps"),"step",const({"numerator":0,"denominator":1}),require(and_(
            compare("gt",get(var("step"),"/time"),var("acc")),compare("eq",length(get(var("step"),"/forces")),var("extent"))),get(var("step"),"/time"),"strict-complete-native-step-clock"))),
        ("one_shot_impact",require(branch(compare("eq",get(motion,"/periodic"),const(True)),
            and_(compare("eq",get(motion,"/initialContactImpact",None),const(None)),
                all_(get(motion,"/steps"),"entry",compare("eq",get(var("entry"),"/boundaryContactImpact",None),const(None)))),
            const(True)),const(True),"one-shot-contact-impulses-cannot-enter-periodic-shooting")),
        ("complete_clock",require(and_(compare("le",var("last_time"),get(motion,"/duration")),compare("ge",var("last_time"),get(motion,"/duration"))),const(True),"mechanical-steps-cover-actual-duration")),
        ("pending",require(compare("eq",length(get(motion,"/unresolved")),const(0)),const(True),"unresolved-motion-equations-require-correction")),
        ("viscous",get(motion,"/viscousMetric",None)),
        ("metric_authority",require(branch(pressure,and_(no_generic_mass,no_viscous_mass),generic_metric_authority),
            const(True),"one-actual-kinetic-overdamped-or-native-pressure-inertial-authority")),
        ("mass",branch(and_(compare("eq",pressure,const(False)),no_viscous_mass,compare("eq",get(motion,"/massMatrix",None),const(None))),
            call("motion.mass",get(motion,"/inverseMass"),var("extent")),const(None))),
        ("physics",branch(kind_is(get(motion,"/surfacePhysics"),"array"),{"op":"object","entries":map_(get(motion,"/surfacePhysics"),"surface",array(get(var("surface"),"/id"),var("surface")))},get(motion,"/surfacePhysics"))),
        ("interpolation",require(compare("in",get(motion,"/trajectory/interpolation"),const(["linear","cubic-hermite"])),const(True),"actual-retained-coordinate-interpolation")),
        ("normalized",merge(motion,record(inverseMass=var("mass"),surfacePhysics=var("physics")))),
        ("projectorSource",{"op":"input","path":"/affineProjectorSource","default":const(None)}),
        ("projectorScope",require(branch(or_(compare("ne",var("projectorSource"),const(None)),
            compare("ne",get(motion,"/affineProjectorConstraints",None),const(None))),
            and_(compare("ne",{"op":"input","path":"/nativeDynamics","default":const(None)},const(None)),
                 compare("eq",{"op":"input","path":"/nativeSpatialCorrection","default":const(None)},const(None))),
            const(True)),const(True),"actual-affine-contact-projection-cannot-rewrite-generated-or-retained-edit-state")),
    ],call("contact.projector.admit",var("normalized"),var("projectorSource"))))
    mass=var("mass")
    diagonal=branch(kind_is(mass,"array"),mass,get(mass,"/diagonal",None))
    functions["motion.mass"] = function(["mass","extent"],bind([("diagonal",diagonal)],
        branch(compare("ne",var("diagonal"),const(None)),require(compare("eq",length(var("diagonal")),var("extent")),record(diagonal=var("diagonal")),"complete-native-diagonal-mass"),
            require(and_(compare("eq",length(get(mass,"/matrix")),var("extent")),all_(get(mass,"/matrix"),"row",compare("eq",length(var("row")),var("extent")))),mass,"complete-native-generalized-mass"))))
    step=var("step")
    time=get(step,"/time")
    delta={"op":"rational","value":time,"offset":{"op":"rational","value":var("previous_time"),"scale":const(-1)},"float":True}
    functions["motion.step-definition"] = function(["motion","step","previous_time","sources","receiver"],bind([
        ("entryImpact",branch(compare("eq",get(var("previous_time"),"/numerator"),const(0)),get(motion,"/initialContactImpact",None),const(None))),
        ("explicitImpact",get(step,"/boundaryContactImpact",None)),
        ("scheduledImpact",require(or_(compare("eq",var("entryImpact"),const(None)),compare("eq",var("explicitImpact"),const(None))),
            branch(compare("eq",var("explicitImpact"),const(None)),var("entryImpact"),var("explicitImpact")),"one-signed-momentum-jump-per-actual-boundary")),
        ("controls",call("motion.controls",motion,var("sources"),var("receiver"),var("previous_time"),time)),
        ("lowered",call("motion.lower",motion,time,var("controls"))),
        ("discovery",get(step,"/discoverContactImpact",None)),
        ("constraints",call("contact.scope-discovery-catalog",call("motion.constraints",motion,var("lowered")),var("discovery"))),
        ("action_constraints",call("spatial.action.step-constraints",get(motion,"/collisionGeometry"),
            get(motion,"/spatialActionPrograms",[]),var("previous_time"),time)),
        ("force_expressions",branch(compare("ne",get(step,"/forceExpressions",None),const(None)),get(step,"/forceExpressions"),
            branch(compare("eq",get(step,"/forceRoots",None),const(None)),const(None),map_(get(step,"/forceRoots"),"root",at(var("lowered"),var("root")))))),
        ("potential",branch(compare("ne",get(motion,"/potentialExpression",None),const(None)),get(motion,"/potentialExpression"),
            branch(compare("eq",get(motion,"/potentialRoot",None),const(None)),const(None),at(var("lowered"),get(motion,"/potentialRoot"))))),
        ("metric",branch(compare("eq",get(motion,"/massMatrix",None),const(None)),const(None),
            branch(compare("ne",get(motion,"/massMatrix/entries",None),const(None)),get(motion,"/massMatrix"),
                record(entries=map_(get(motion,"/massMatrix/roots"),"row",map_(var("row"),"root",at(var("lowered"),var("root")))))))),
        ("fields",branch(or_(compare("eq",length(var("controls")),const(0)),{"op":"not","value":all_(var("controls"),"control",compare("eq",get(var("control"),"/result/state"),const("native-continuous-fields")))}),
            record(forceExpressions=var("force_expressions"),constraints=const([])),
            call("motion.combine-fields",motion,var("receiver"),var("controls"),var("force_expressions")))),
    ],record(time={"op":"rational","value":var("previous_time"),"float":True},dt=delta,damping=get(step,"/damping"),forces=get(step,"/forces"),
        discoverContactImpact=var("discovery"),
        initialContactImpact=var("scheduledImpact"),contactImpactBoundary=branch(compare("ne",var("explicitImpact"),const(None)),var("previous_time"),const(None)),
        forceExpressions=get(var("fields"),"/forceExpressions"),potentialExpression=var("potential"),coordinateUnits=map_(get(motion,"/bindings"),"binding",get(binding,"/unit")),
        inverseMass=get(motion,"/inverseMass"),massMatrix=var("metric"),stateScale=get(motion,"/stateScale"),forceScale=get(motion,"/forceScale"),
        forceUnits=get(motion,"/forceUnits"),
        constraints=bind([("material_rows",branch(compare("eq",get(motion,"/attachedMaterialCompilation",None),const(None)),
                const([]),get(motion,"/attachedMaterialCompilation/constraints"))),
            ("all",concat(concat(concat(var("constraints"),get(var("fields"),"/constraints")),var("action_constraints")),var("material_rows")))],
            require(branch(and_(compare("eq",length(var("action_constraints")),const(0)),compare("eq",length(var("material_rows")),const(0))),
                const(True),and_(compare("le",length(var("all")),const(plan["spatial_profile"]["mechanical_limits"]["constraints"])),
                    compare("eq",length({"op":"unique","value":map_(var("all"),"row",get(var("row"),"/id"))}),length(var("all"))))),
                var("all"),"actual-native-mechanical-material-and-action-constraint-grant")),
        controlReceipts=var("controls"),trajectory=get(motion,"/trajectory"),collisionGeometry=get(motion,"/collisionGeometry"),
        clock=record(start=var("previous_time"),end=time,units=const("s")),
        **({"viscousMetric":get(motion,"/viscousMetric",None)} if allows_viscous else {}))))
    schedule=fold(get(motion,"/steps"),"step",record(time=const({"numerator":0,"denominator":1}),steps=const([])),bind([
        ("definition",call("motion.step-definition",motion,step,get(var("acc"),"/time"),var("sources"),var("receiver"))),
    ],record(time=time,steps=concat(get(var("acc"),"/steps"),array(var("definition"))))))
    initial=record(coordinates=get(motion,"/initialCoordinates"),velocity=get(motion,"/initialVelocity"),multipliers=const([]))
    advance=fold(var("definitions"),"definition",record(state=initial,frames=const([]),converged=const(True)),bind([
        ("updated",get(native_invocation(namespace,entries["mechanical_step"],merge(var("definition"),record(state=get(var("acc"),"/state")))),"/result")),
    ],record(state=get(var("updated"),"/state"),frames=concat(get(var("acc"),"/frames"),array(var("updated"))),
        converged=and_(get(var("acc"),"/converged"),get(var("updated"),"/converged")))))
    periodic=get(native_invocation(namespace,entries["mechanical_cycle"],record(initial=initial,stateScale=get(motion,"/stateScale"),
        fixed=get(motion,"/fixed"),steps=var("definitions"))),"/result")
    mechanics=plan["spatial_profile"]["mechanics"]
    material_limits=("maximumExpressionDepth","maximumExpressionNodes")
    collision_config=mechanics.get("collision") or {}
    continuous_config=mechanics.get("continuous") or {}
    material_policy={**{key:mechanics.get(key) for key in material_limits},
        "maximumConstraints":plan["spatial_profile"]["mechanical_limits"]["constraints"],
        "allowNativeBodyContactInduction":collision_config.get("allowBoundSurfaceContact") is True
            and not collision_config.get("contactLawWindows")
            and isinstance(mechanics.get("frictionSolve"),dict)
            and not (continuous_config.get("forceBalance") or {}).get("requireFiniteLoadSupportWindows")}
    material_plan={"op":"geometry.assemble-attached-material","scene":var("scene"),"geometry":var("geometry"),
        "unboundRestGeometry":call("surface.geometry",var("scene"),merge(motion,record(bindings=const([])))),
        "profiles":var("material_profiles"),"policy":merge(const(material_policy),record(
            allowNativeBodyContactRediscovery=and_(compare("eq",get(motion,"/periodic"),const(False)),
                compare("eq",get(motion,"/viscousMetric",None),const(None))),
            allowMeasuredTerminalMaterialFriction=and_(
                const((mechanics.get("frictionSolve") or {}).get("allowMeasuredTerminalMaterialFriction") is True
                    and not collision_config.get("contactLawWindows") and not continuous_config.get("forceBalance")),
                compare("eq",get(motion,"/periodic"),const(False)),
                compare("eq",get(motion,"/viscousMetric",None),const(None)))))}
    functions["motion.prepare-receiver"] = function(["scene","motion","sources"],bind([
        ("geometry",call("surface.geometry",var("scene"),motion)),
        ("material_profiles",get(motion,"/deformableSurfaces",[])),
        ("materials",branch(compare("eq",length(var("material_profiles")),const(0)),const(None),
            require(and_(const(isinstance(mechanics.get("collision"),dict) and isinstance(mechanics.get("continuous"),dict)
                    and all(type(mechanics.get(k)) is int and mechanics[k]>0 for k in material_limits)),
                compare("eq",get(motion,"/liquidChannel",None),const(None))),
                material_plan,"actual-deformable-surface-requires-original-continuous-collision-and-an-independent-solid-solver"))),
        ("swept_material",get(var("materials"),"/sweptBodyContacts",None)),
        ("geometry",branch(compare("gt",length(get(var("swept_material"),"/profiles",[])),const(0)),
            merge(var("geometry"),record(sweptBodyContacts=var("swept_material"))),var("geometry"))),
        ("centroidal_control",get(motion,"/centroidalSupportControl",None)),
        ("geometry",branch(compare("eq",var("centroidal_control"),const(None)),var("geometry"),
            require(and_(const(continuous_config.get("allowMeasuredCentroidalSupportControl") is True
                    and (continuous_config.get("forceBalance") or {}).get("requireFiniteLoadSupportWindows") is True),
                compare("eq",get(motion,"/liquidChannel",None),const(None))),
                merge(var("geometry"),record(centroidalSupportControl=var("centroidal_control"))),
                "measured-body-balance-requires-authorized-exact-finite-support-force-control"))),
        ("motion",merge(motion,record(collisionGeometry=var("geometry"),attachedMaterialCompilation=var("materials")))),
        ("receiver",branch(compare("eq",length(var("sources")),const(0)),const(None),call("motion.receiver-state",var("scene"),motion,
            record(producer=record(namespace=const(namespace),revision={"op":"input","path":"/revision"},operation=const(plan["operation"])),
                sourcePins=map_(var("sources"),"source",get(var("source"),"/pin"))),var("geometry")))),
    ],record(motion=motion,initial=initial,collisionGeometry=var("geometry"),receiverState=var("receiver"))))
    functions["motion.controls-ready"] = function(["definition"],all_(get(var("definition"),"/controlReceipts"),"control",
        compare("eq",get(var("control"),"/result/state"),const("native-continuous-fields"))))
    functions["motion.prepare-solve"] = function(["scene","motion","sources"],bind([
        ("receiverPlan",call("motion.prepare-receiver",var("scene"),motion,var("sources"))),
        ("motion",get(var("receiverPlan"),"/motion")),("receiver",get(var("receiverPlan"),"/receiverState")),
        ("schedule",schedule),("definitions",get(var("schedule"),"/steps")),
        ("control_ready",all_(var("definitions"),"definition",call("motion.controls-ready",var("definition")))),
    ],merge(var("receiverPlan"),record(definitions=var("definitions"),controlReady=var("control_ready")))))
    functions["motion.flatten-solver-frames"] = function(["frames"],fold(var("frames"),"frame",const([]),
        concat(var("acc"),branch(compare("eq",get(var("frame"),"/segmentFrames",None),const(None)),
            array(var("frame")),get(var("frame"),"/segmentFrames")))))
    # Send the actual pinned, retargeted force laws, never caller- or
    # endpoint-sampled values. motion.step-definition has already run
    # motion.combine-fields, including the receiver/q digest and unit checks.
    liquid_field=var("liquidField")
    liquid_indices=get(liquid_field,"/coordinateBinding/indices")
    controls=get(var("definition"),"/controlReceipts")
    # Keep real observer laws separately from applied drive. They ask
    # questions about the retained receiver path, not hidden fluid state.
    observers=map_(controls,"control",record(fields=map_(
        filter_(get(var("control"),"/result/fields"),"field",
            compare("ne",get(var("field"),"/observationPlan",None),const(None))),
        "field",record(id=get(var("field"),"/id"),source=get(var("field"),"/source"),
            observationPlan=get(var("field"),"/observationPlan"),
            nativeDriver=record(period=get(var("field"),"/nativeDriver/period"))))))
    liquid_window=record(clock=get(var("definition"),"/clock"),observers=observers,forces=flat(map_(
        get(var("definition"),"/controlReceipts"),"control",bind([
            ("controlResult",require(and_(
                compare("eq",get(var("control"),"/result/state"),const("native-continuous-fields")),
                *[compare("eq",get(var("control"),"/result/clock/"+key),get(var("definition"),"/clock/"+key))
                    for key in ("start","end","units")]),
                get(var("control"),"/result"),"liquid-drive-requires-exact-pinned-Motion-control-interval")),
        ],flat(map_(require(compare("gt",length(get(var("controlResult"),"/fields")),const(0)),
            get(var("controlResult"),"/fields"),"liquid-drive-requires-an-actual-selected-Motion-law"),"liquidField",
            require(and_(compare("eq",get(liquid_field,"/effect"),const("force")),
                compare("eq",get(liquid_field,"/source"),get(var("controlResult"),"/source")),
                compare("eq",length(get(liquid_field,"/constraints")),const(0)),
                compare("eq",length(get(liquid_field,"/forceExpressions")),length(liquid_indices))),
                map_(range_(length(liquid_indices)),"lane",record(
                    source=get(liquid_field,"/source"),driver=get(liquid_field,"/id"),coordinate=at(liquid_indices,var("lane")),
                    forceUnit=at(get(liquid_field,"/coordinateBinding/sourceBinding/forceUnits"),var("lane")),
                    expression=at(get(liquid_field,"/forceExpressions"),var("lane")))),
                "liquid-drive-cannot-discard-non-force-Motion-authority")))))))
    liquid_source=record(
        clippedForceWindows=branch(compare("eq",length(var("sources")),const(0)),const([]),
            map_(get(var("prepared"),"/definitions"),"definition",liquid_window)),
        channel=get(motion,"/liquidChannel"),times=concat(array(const({"numerator":0,"denominator":1})),
            map_(get(motion,"/steps"),"step",get(var("step"),"/time"))),
        trajectory=get(motion,"/trajectory"),periodic=get(motion,"/periodic"),coordinates=length(get(motion,"/bindings")),
        bindings=get(motion,"/bindings"),initial=initial,collisionGeometry=get(var("prepared"),"/collisionGeometry"),collidingNativeSurface=const(True))
    liquid_admission=require(and_(compare("eq",length(get(motion,"/constraints")),const(0)),
        compare("eq",length(get(motion,"/spatialActionPrograms",[])),const(0)),
        compare("eq",get(motion,"/initialContactImpact",None),const(None)),
        compare("eq",get(motion,"/potentialExpression",None),const(None)),
        compare("eq",get(motion,"/potentialRoot",None),const(None)),
        compare("eq",get(motion,"/massMatrix",None),const(None)),
        compare("eq",length(get(motion,"/fixed",[])),const(0)),
        all_(get(motion,"/bindings"),"binding",and_(compare("eq",get(var("binding"),"/kind"),const("component")),
            compare("eq",get(var("binding"),"/unit"),const("m")))),
        all_(get(motion,"/steps"),"step",and_(
            compare("eq",get(var("step"),"/damping"),const(0.)),
            compare("eq",get(var("step"),"/forceRoots",None),const(None)),
            compare("eq",get(var("step"),"/forceExpressions",None),const(None)),
            compare("eq",get(var("step"),"/boundaryContactImpact",None),const(None)),
            compare("eq",get(var("step"),"/discoverContactImpact",None),const(None)),
            all_(get(var("step"),"/forces"),"force",compare("eq",var("force"),const(0.)))))),
        liquid_source,"independent-direct-liquid-transport-cannot-conflict-with-other-authored-force-or-contact-authority")
    functions["motion.liquid-source"] = function(["motion","sources","prepared"],liquid_admission)
    functions["motion.liquid-solution"] = function(["motion","sources","prepared"],
        get(native_invocation(namespace,entries["mechanical_fluid"],call("motion.liquid-source",motion,var("sources"),var("prepared"))),"/result"))
    functions["motion.solve"] = function(["scene","motion","sources"],bind([
        ("prepared",call("motion.prepare-solve",var("scene"),motion,var("sources"))),
        ("motion",get(var("prepared"),"/motion")),
        ("definitions",get(var("prepared"),"/definitions")),
        ("solution",branch(compare("ne",get(motion,"/liquidChannel",None),const(None)),
            call("motion.liquid-solution",motion,var("sources"),var("prepared")),
            branch(get(var("prepared"),"/controlReady"),branch(get(motion,"/periodic"),periodic,advance),
            record(initial=initial,frames=const([]),converged=const(False),state=const("native-Motion-applicability-unresolved"),
                controlReceipts=map_(var("definitions"),"definition",get(var("definition"),"/controlReceipts")))))),
        ("solution",call("contact.projector.verify-cycle",motion,var("solution"))),
    ],record(initial=branch(get(motion,"/periodic"),get(var("solution"),"/initial"),initial),frames=call("motion.flatten-solver-frames",get(var("solution"),"/frames")),
        definitions=var("definitions"),solution=var("solution"),converged=get(var("solution"),"/converged"),
        collisionGeometry=get(var("prepared"),"/collisionGeometry"),receiverState=get(var("prepared"),"/receiverState"),timeUnit=const("s"))))
    source_impact=get(var("solved"),"/frames/0/integration/initialContactImpact",None)
    actual_initial=branch(compare("eq",source_impact,const(None)),get(var("solved"),"/initial"),
        merge(get(var("solved"),"/initial"),record(velocity=get(source_impact,"/actualPostImpactVelocity"))))
    frames=get(var("solved"),"/frames")
    expression_geometry=branch(compare("ne",get(var("solved"),"/collisionGeometry/expressionPoseComponents",None),const(None)),
        get(var("solved"),"/collisionGeometry"),const(None))
    expression_position_policy=branch(compare("ne",expression_geometry,const(None)),const({
        "maximumExpressionNodes":mechanics["maximumExpressionNodes"],"maximumExpressionDepth":mechanics["maximumExpressionDepth"],
        "absoluteMetres":1e-5,"relative":4e-6}),const(None))
    outgoing=bind([("next",integer("add",var("i"),const(1))),
        ("original",get(at(frames,var("i")),"/state")),
        ("terminal",get(at(frames,var("i")),"/integration/terminalContactImpact",None)),
        ("friction",get(at(frames,var("i")),"/integration/terminalMaterialFriction",None)),
        ("impulse",branch(compare("ne",var("terminal"),const(None)),var("terminal"),
            branch(compare("lt",var("next"),length(frames)),
                get(at(frames,var("next")),"/integration/initialContactImpact",None),const(None))))],
        branch(compare("ne",var("friction"),const(None)),
            require(compare("eq",var("impulse"),const(None)),merge(var("original"),record(
                velocity=get(var("friction"),"/originalVelocity"),
                outgoingVelocity=get(var("friction"),"/actualPostFrictionVelocity"))),
                "one-authorized-native-velocity-boundary-per-exact-clock"),
            branch(compare("eq",var("impulse"),const(None)),var("original"),
                merge(var("original"),record(outgoingVelocity=get(var("impulse"),"/actualPostImpactVelocity"))))))
    states=concat(array(actual_initial),map_(range_(length(frames)),"i",outgoing))
    functions["motion.timeline"] = function(["scene","motion","solved","sources","materials"],bind([
        ("states",states),
        ("liquidDye",get(var("solved"),"/solution/conservation/dyeMaterialChannels",None)),
        ("effectiveMaterials",branch(compare("eq",var("liquidDye"),const(None)),var("materials"),
            branch(compare("eq",var("materials"),const(None)),var("liquidDye"),
                require(compare("eq",get(var("materials"),"/times"),get(var("liquidDye"),"/times")),
                    merge(var("materials"),record(channels=concat(get(var("materials"),"/channels"),get(var("liquidDye"),"/channels")))),
                    "conserved-dye-and-other-materials-share-the-actual-independent-clock")))),
        ("timeline",merge(record(
        duration=get(motion,"/duration"),times=concat(array(const({"numerator":0,"denominator":1})),map_(get(var("solved"),"/frames"),"frame",
            get(var("frame"),"/integration/sourceClock/end"))),
        units=const({"position":"m","time":"s","rotation":"unit-quaternion-xyzw"}),timeUnit=const("s"),encoding=const("rational"),channels=const([]),cloth=const([]),periodic=get(motion,"/periodic"),
        coordinatePath=record(schema=const("asterion.mechanical-coordinate-trajectory/1"),interpolation=get(motion,"/trajectory/interpolation"),bindings=get(motion,"/bindings"),states=var("states"),
            retainedExpressionPositionPolicy=expression_position_policy,
            segments=map_(get(var("solved"),"/frames"),"frame",record(startTime=get(var("frame"),"/integration/startTime"),dt=get(var("frame"),"/integration/dt"),
                sourceClock=get(var("frame"),"/integration/sourceClock"),immersedRotorWindow=get(var("frame"),"/integration/immersedRotorWindow",None),
                spatialRigidWindow=get(var("frame"),"/integration/spatialRigidWindow",None),contactImpulse=get(var("frame"),"/integration/initialContactImpact",None),
                terminalContactImpulse=get(var("frame"),"/integration/terminalContactImpact",None),
                terminalMaterialFriction=get(var("frame"),"/integration/terminalMaterialFriction",None),
                discoveredContactClock=get(var("frame"),"/integration/discoveredImpactClock",None),
                discoveredContactExecutionClock=get(var("frame"),"/integration/discoveredImpactExecutionClock",None),
                incomingBoundedInwardEvent=get(var("frame"),"/integration/incomingBoundedInwardEvent",None),
                boundedInwardEvent=get(var("frame"),"/integration/boundedInwardEvent",None),
                approachingDiscoveryCell=get(var("frame"),"/integration/discoveredImpactSourceClock",None),
                originalDiscoveryWindow=get(var("frame"),"/integration/affineDiscoveryOriginalWindow",None)))),
        sourcePins=var("sources"),closure=get(var("solved"),"/solution"),duplicateEndpointFrame=const(False),initialContactImpact=source_impact,
        physicalModelValidity=const("requires-independent-evidence"),appearanceClosure=const("requires-independent-verification")),
        branch(compare("eq",var("effectiveMaterials"),const(None)),const({}),record(materialChannels=var("effectiveMaterials"))))),
        ("proof_binding",{"op":"geometry.bind-render-trajectory","timeline":var("timeline"),"verified":get(var("solved"),"/frames"),
            "geometry":get(var("solved"),"/collisionGeometry")})],
        merge(scene,record(timeline=merge(var("timeline"),merge(record(coordinateProofBinding=var("proof_binding")),
            branch(compare("ne",expression_geometry,const(None)),record(retainedExpressionPoseGeometry=expression_geometry),const({}))))))))
    return functions


def character_scene_function():
    """Use the independently admitted native Character scene, not a GLB proxy."""
    selection=var("selection")
    actual=var("nativeCharacterCandidate")
    metric=var("nativeMetricCharacterScene")
    composed=var("nativeComposedCharacterScene")
    reconstructed=var("nativeReconstructedRigScene")
    open_metric=and_(metric,compare("eq",get(selection,"/observedOpenSurfaceRig",False),const(True)))
    diagnostic=compare("eq",get(actual,"/state"),const("native-measured-open-surface-rig-with-diagnostic-appearance"))
    measured=const("native-measured-rig-and-diffuse-operate-on-the-same-metric-surface")
    legacy=bind([
        ("selection",get(selection,"/spatialSceneSource",selection)),
        ("nativeCharacterHandle",get(selection,"/handle")),
        ("nativeMetricCharacterScene",compare("eq",get(selection,"/schema"),const("asterion.character-metric-matched-spatial-source/1"))),
        ("nativeComposedCharacterScene",compare("eq",get(selection,"/schema"),const("asterion.character-composed-matched-spatial-source/1"))),
        ("nativeReconstructedRigScene",compare("eq",get(selection,"/schema"),const("asterion.character-reconstructed-rig-spatial-source/1"))),
        ("nativeCharacterScope",require(and_(
            compare("in",get(selection,"/schema"),const(["asterion.character-matched-spatial-source/1",
                 "asterion.character-metric-matched-spatial-source/1","asterion.character-composed-matched-spatial-source/1",
                "asterion.character-reconstructed-rig-spatial-source/1"])),
            compare("ne",get(var("nativeCharacterHandle"),"/revision"),const("self"))),
            const(True),"exact-previous-independent-Character-source-revision")),
        ("nativeCharacterRecord",{"op":"native.query","request":scoped_request(var("nativeCharacterHandle"),
            operation=const("get"),kind=const("objects"),id=get(var("nativeCharacterHandle"),"/object"),
            pointer=branch(reconstructed,const("/payload/diagnostics/independentBodyCompletionCandidate/reconstructedRiggedScene"),
                branch(composed,const("/payload/diagnostics/independentBodyCompletionCandidate/combinedMaterialAndRig/nativePosedMaterial/nativeRendererBinding"),
                    branch(metric,const("/payload"),const("/payload/representation/bodyEquipmentMembership/independentMatchedRigAndAppearanceBody")))))}),
        ("nativeCharacterCandidate",get(at(require(and_(get(var("nativeCharacterRecord"),"/complete"),
            compare("eq",length(get(var("nativeCharacterRecord"),"/records")),const(1))),
            get(var("nativeCharacterRecord"),"/records"),"one-exact-authorized-native-Character-body"),const(0)),"/value")),
        ("nativeCharacterMesh",require(and_(
            compare("eq",get(actual,"/schema"),branch(reconstructed,const("asterion.character-verified-reconstructed-rig-binding/1"),
                branch(composed,const("asterion.character-composed-rig-and-diffuse-binding/1"),
                    branch(metric,const("asterion.character-measured-metric-rig-and-diffuse/1"),
                        const("asterion.character-measured-native-rig-and-diffuse-binding/1"))))),
            compare("eq",get(actual,"/state"),branch(reconstructed,const("native-reconstructed-body-rig-independently-replayed"),
                branch(composed,const("native-composed-rig-and-diffuse-operate-on-the-same-attached-body"),
                    branch(metric,branch(and_(open_metric,diagnostic),const("native-measured-open-surface-rig-with-diagnostic-appearance"),measured),
                        const("native-measured-rig-and-diffuse-operate-on-the-same-attached-body"))))),
            branch(metric,compare("eq",get(actual,"/observedOpenSurfaceOnly",False),open_metric),const(True)),
            branch(open_metric,and_(
                compare("eq",get(selection,"/wholeCharacterCoverageCertified"),const(False)),
                compare("eq",get(actual,"/nativeRiggedAppearanceBody/retainedGeometryCoverage/observedOpenPatchOnly"),const(True)),
                compare("eq",get(actual,"/nativeRiggedAppearanceBody/retainedGeometryCoverage/wholeCharacterCoverageCertified"),const(False)),
                compare("eq",get(actual,"/nativeRiggedAppearanceBody/originalOpenDepthEvidence/schema"),
                    const("asterion.open-depth-export-evidence/1"))),const(True)),
            compare("eq",get(actual,"/canonicalMutation"),const(False)),
            kind_is(get(actual,"/supportedNativeFaces"),"integer"),
            kind_is(get(actual,"/unresolvedNativeFaces"),"integer"),
            branch(reconstructed,and_(compare("ge",get(actual,"/supportedNativeFaces"),const(0)),
                compare("ge",get(actual,"/inferredNativeFaces"),const(0)),
                compare("eq",get(actual,"/heldoutUsedForFitting"),const(False)),
                compare("eq",get(actual,"/nativeRiggedAppearanceBody/characterForm"),get(selection,"/characterForm")),
                compare("eq",get(actual,"/nativeRiggedAppearanceBody/restPoseSha256"),get(selection,"/restPoseSha256"))),
                branch(and_(open_metric,diagnostic),and_(
                    compare("eq",get(actual,"/supportedNativeFaces"),const(0)),
                    compare("gt",get(actual,"/unresolvedNativeFaces"),const(0))),
                    compare("gt",get(actual,"/supportedNativeFaces"),const(0)))),
            compare("ge",get(actual,"/unresolvedNativeFaces"),const(0)),
            branch(compare("gt",get(actual,"/unresolvedNativeFaces"),const(0)),
                compare("eq",get(actual,"/unknownAppearanceUsesNeutralDiagnosticOnly"),const(True)),const(True)),
            compare("eq",get(actual,"/bindingGeometryDigest"),get(selection,"/bindingGeometryDigest")),
            compare("eq",get(actual,"/actualRigCatalogDigest"),get(selection,"/rigCatalogDigest")),
            branch(or_(composed,reconstructed),and_(compare("eq",get(actual,"/attachmentCorrespondenceDigest"),get(selection,"/attachmentCorrespondenceDigest")),
                compare("eq",get(actual,"/receiverTrainingRequired"),const(False))),const(True)),
            compare("eq",branch(reconstructed,{"op":"digest","domain":"K01-retained-verified-reconstructed-rig/v1","value":actual},
                branch(composed,{"op":"digest","domain":"K01-retained-composed-rig-diffuse/v1","value":actual},
                    branch(metric,{"op":"digest","domain":"K01-retained-metric-rig-diffuse/v1","value":actual},
                        {"op":"digest","domain":"K01-retained-matched-rig-diffuse-attachment/v1","value":actual}))),get(selection,"/candidateDigest")),
            compare("eq",get(actual,"/nativeRiggedAppearanceBody/units"),const("m")),
            compare("eq",get(actual,"/nativeRiggedAppearanceBody/space"),const("rig-bind-world")),
            compare("eq",get(actual,"/nativeRiggedAppearanceBody/matrixConvention"),const("row-major"))),
            get(actual,"/nativeRiggedAppearanceBody"),"exact-native-Character-geometry-rig-material-and-source-digests")),
    ],merge(var("nativeCharacterMesh"),record(lengthUnit=const("m"),componentCoordinates=const("bind-world"),
        skinConvention=const("world-joint-times-inverse-bind"),
        observedSurfaceRigOnly=open_metric,measuredWholeBodyClaim=const(False),
        nativeCharacterSource=record(namespace=get(var("nativeCharacterHandle"),"/namespace"),revision=get(var("nativeCharacterHandle"),"/revision"),
            object=get(var("nativeCharacterHandle"),"/object"),candidateDigest=get(selection,"/candidateDigest"),
            bindingGeometryDigest=get(actual,"/bindingGeometryDigest"),rigCatalogDigest=get(actual,"/actualRigCatalogDigest"),
            appearanceCoverage=record(
                independentlySupportedFaces=get(actual,"/supportedNativeFaces"),
                inferredNativeFaces=get(actual,"/inferredNativeFaces",0),
                unresolvedFaces=get(actual,"/unresolvedNativeFaces"),
                unresolvedFacesUseDiagnosticAppearanceOnly=compare("gt",get(actual,"/unresolvedNativeFaces"),const(0)),
                wholeCharacterAppearanceCertified=const(False)),
            receiverTrainingRequired=const(False)))))
    return function(["selection"],branch(kind_is(get(selection,"/operation",None),"string"),
        call("motion.invoke-native-character-scene",selection),legacy))



def editable_character_scene_function():
    """Clip frozen, inferred native anatomy for spatial use, not for unproved skinning."""
    from ..knowledge_character_edit_publication import (
        ADJUSTED_ATTACHMENT_DOMAIN,ADJUSTED_GEOMETRY_DOMAIN,ADJUSTMENT_DOMAIN,SLOT_POINTER,SLOT_SCHEMA,SPATIAL_SCHEMA,
    )
    selection=var("selection")
    pin=var("pinnedEditableCharacter")
    selected=var("editableCharacterSelection")
    candidate=var("editableCharacterCandidate")
    asset=var("editableCharacterAsset")
    adjusted=var("selectedOwnerAdjusted")
    sealed=var("editableCharacterSealed")
    revised=get(sealed,"/body/adjustment")
    base=get(sealed,"/body/original")
    revised_geometry={"op":"digest","domain":ADJUSTED_GEOMETRY_DOMAIN,"value":get(revised,"/asset")}
    revised_attachment={"op":"digest","domain":ADJUSTED_ATTACHMENT_DOMAIN,"value":record(geometry=revised_geometry,
        original=get(base,"/attachmentCorrespondenceDigest"),rigTransferred=const(False))}
    revised_candidate=record(schema=const("asterion.character-editable-reconstructed-body/1"),
        state=const("editable-original-bound-inferred-native-body"),canonicalMutation=const(False),receiverTrainingRequired=const(False),
        rigState=const("not-substituted-by-editable-frozen-body"),asset=get(revised,"/asset"),
        bindingGeometryDigest=revised_geometry,attachmentCorrespondenceDigest=revised_attachment,appearanceCoverage=get(base,"/appearanceCoverage"),
        reconstructionIdentity=record(**{key:get(base,"/"+key) for key in
            ("characterForm","frame","registeredPoseSha256","bareConfigurationSha256")}))
    legacy=bind([
        ("editableCharacterSelection",get(selection,"/spatialSceneSource",selection)),
        ("pinnedEditableCharacter",get(selected,"/handle")),
        ("selectedOwnerAdjusted",compare("eq",get(selected,"/schema"),const(SPATIAL_SCHEMA))),
        ("editableCharacterScope",require(and_(
            compare("in",get(selected,"/schema"),const(["asterion.character-editable-frozen-spatial-source/1",SPATIAL_SCHEMA])),
            compare("ne",get(pin,"/revision"),const("self"))),const(True),"exact-previous-immutable-editable-K01-source")),
        ("editableCharacterRecord",{"op":"native.query","request":scoped_request(pin,operation=const("get"),kind=const("objects"),
            id=get(pin,"/object"),pointer=branch(adjusted,const(SLOT_POINTER),
                const("/payload/diagnostics/independentBodyCompletionCandidate/editableBody")))}),
        ("editableCharacterSealed",get(at(require(and_(get(var("editableCharacterRecord"),"/complete"),
            compare("eq",length(get(var("editableCharacterRecord"),"/records")),const(1))),
            get(var("editableCharacterRecord"),"/records"),"one-entire-original-bound-K01-reconstruction"),const(0)),"/value")),
        ("editableCharacterCandidate",branch(adjusted,require(and_(
            compare("eq",get(sealed,"/schema"),const(SLOT_SCHEMA)),
            compare("eq",get(sealed,"/state"),const("retained-owner-adjusted-inferred-body")),
            compare("eq",get(sealed,"/digest"),get(selected,"/candidateDigest")),
            compare("eq",{"op":"digest","domain":ADJUSTMENT_DOMAIN,"value":get(sealed,"/body")},get(sealed,"/digest")),
            compare("eq",get(sealed,"/body/originalRigUnchanged"),const(True)),
            compare("eq",get(sealed,"/body/editedShapeIsNotNewObservation"),const(True)),
            compare("eq",get(revised,"/editReceipts/originalMeasuredAtomsUnchanged"),const(True)),
            compare("eq",get(revised,"/independentGeometryChecks/intersection"),const(False)),
            compare("eq",get(revised,"/asset/geometryProvenance/originalObservationsReverified"),const(False)),
            compare("eq",get(revised,"/empiricalAcceptance"),const("pending")),
            compare("eq",get(revised,"/canonicalMutation"),const(False))),
            revised_candidate,"signed-original-bound-adjustment-reopens-without-rebinding-the-original-rig"),sealed)),
        ("editableCharacterAsset",require(and_(
            compare("eq",get(candidate,"/schema"),const("asterion.character-editable-reconstructed-body/1")),
            compare("eq",get(candidate,"/state"),const("editable-original-bound-inferred-native-body")),
            compare("eq",get(candidate,"/canonicalMutation"),const(False)),
            compare("eq",get(candidate,"/receiverTrainingRequired"),const(False)),
            compare("eq",get(candidate,"/rigState"),const("not-substituted-by-editable-frozen-body")),
            compare("eq",get(candidate,"/asset/units"),const("m")),
            compare("eq",get(candidate,"/asset/space"),const("world")),
            compare("eq",get(candidate,"/asset/deformation"),const("final")),
            compare("eq",length(get(candidate,"/asset/joints")),const(0)),
            all_(get(candidate,"/asset/components"),"part",and_(
                compare("eq",length(get(var("part"),"/weights")),const(0)),
                compare("eq",length(get(var("part"),"/joint_indices")),const(0)))),
            *[compare("eq",get(candidate,"/reconstructionIdentity/"+key),get(selected,"/"+key))
                for key in ("characterForm","registeredPoseSha256","bareConfigurationSha256")],
            *[compare("eq",get(candidate,"/"+key),get(selected,"/"+key))
                for key in ("bindingGeometryDigest","attachmentCorrespondenceDigest")],
            branch(adjusted,const(True),compare("eq",{"op":"digest","domain":"K01-retained-editable-reconstructed-body/v1","value":candidate},
                get(selected,"/candidateDigest")))),get(candidate,"/asset"),"same-original-K01-geometry-and-diffuse-without-invented-skin")),
    ],merge(asset,record(nativeCharacterSource=record(namespace=get(pin,"/namespace"),revision=get(pin,"/revision"),
        object=get(pin,"/object"),candidateDigest=get(selected,"/candidateDigest"),
        bindingGeometryDigest=get(candidate,"/bindingGeometryDigest"),
        attachmentCorrespondenceDigest=get(candidate,"/attachmentCorrespondenceDigest"),rigCatalogDigest=const(None),
        appearanceCoverage=get(candidate,"/appearanceCoverage"),reconstructionIdentity=get(candidate,"/reconstructionIdentity"),
        ownerAdjustedFrozenGeometry=adjusted,affectsPose=const(False),measuredWholeBodyClaim=const(False),receiverTrainingRequired=const(False)))))
    return function(["selection"],branch(kind_is(get(selection,"/operation",None),"string"),
        call("motion.invoke-editable-character-scene",selection),legacy))

def character_scene_supplement_function(limits):
    """Assemble native authored cloth/environment without replacing K01 geometry."""
    character,supplement=var("character"),var("supplement")
    component,material,slot=var("component"),var("material"),var("slot")
    local_materials=var("localMaterials")
    offset=length(get(character,"/materials"))
    valid_slot=lambda value:require(and_(kind_is(value,"integer"),compare("ge",value,const(0)),
        compare("lt",value,length(local_materials))),
        integer("add",offset,value),"native-character-supplement-material-slot")
    components=map_(get(supplement,"/components"),"component",bind([
        ("faces",get(component,"/faceMaterials",None)),
        ("defaultMaterial",get(component,"/material",None)),
        ("part",merge(component,record(material=branch(compare("eq",var("defaultMaterial"),const(None)),
            const(None),valid_slot(var("defaultMaterial")))))),
    ],branch(compare("eq",var("faces"),const(None)),var("part"),
        require(compare("eq",length(var("faces")),length(get(component,"/triangles"))),
            merge(var("part"),record(faceMaterials=map_(var("faces"),"slot",valid_slot(slot)))),
            "every-native-supplement-face-material-incidence"))))
    column=lambda group,key:map_(group,"item",get(var("item"),key,None))
    pair_unique=lambda group:compare("eq",length(group),length({"op":"unique","value":group}))
    all_components=concat(get(character,"/components"),var("appended"))
    all_materials=concat(get(character,"/materials"),local_materials)
    roots=var("roots")
    extent=lambda field:fold(roots,"item",const(0),integer("add",var("acc"),
        length(get(var("item"),field))))
    rig_fields=or_(compare("ne",get(component,"/joints",None),const(None)),
                   compare("ne",get(component,"/weights",None),const(None)),
                   compare("ne",get(component,"/joint_indices",None),const(None)))
    proof=and_(
        compare("eq",get(supplement,"/schema"),const("asterion.e04-native-character-scene-supplement/1")),
        compare("eq",get(supplement,"/bindingGeometryDigest"),get(character,"/nativeCharacterSource/bindingGeometryDigest")),
        compare("eq",get(supplement,"/frame"),get(character,"/frame")),
        compare("eq",get(supplement,"/units"),const("m")),
        compare("eq",get(supplement,"/space"),const("rig-bind-world")),
        compare("eq",get(supplement,"/sourceGltf",None),const(None)),
        compare("eq",get(supplement,"/joints",None),const(None)),
        compare("eq",get(supplement,"/inverse_bind_matrices",None),const(None)),
        compare("gt",length(get(supplement,"/components")),const(0)),
        all_(get(supplement,"/components"),"component",and_(kind_is(get(component,"/id"),"string"),
            compare("gt",length(get(component,"/id")),const(0)),
            branch(rig_fields,and_(compare("ne",get(character,"/nativeCharacterSource/rigCatalogDigest",None),const(None)),
                compare("eq",get(supplement,"/rigCatalogDigest",None),get(character,"/nativeCharacterSource/rigCatalogDigest"))),const(True)))),
        all_(local_materials,"material",and_(kind_is(get(material,"/id"),"string"),
            compare("gt",length(get(material,"/id")),const(0)),
            *[compare("eq",get(material,path,None),const(None)) for path in (
                "/gltf/normalTexture","/gltf/occlusionTexture","/gltf/emissiveTexture",
                "/gltf/pbrMetallicRoughness/baseColorTexture","/gltf/pbrMetallicRoughness/metallicRoughnessTexture")])))
    receipt=record(sourceDigest={"op":"digest","domain":"owned-E04-character-authorized-supplement/v1","value":supplement},
        nativeCharacterGeometryUnchanged=const(True),nativeCharacterRigUnchanged=const(True),
        independentAdditionalComponentIds=column(var("appended"),"/id"),
        independentCharacterElementSource=get(supplement,"/source",None),originalIsolation=get(supplement,"/sourceIsolation",None),
        originalArticulationCorrespondence=get(supplement,"/originalArticulationCorrespondence",None),
        measuredElementPoseProvenance=get(supplement,"/measuredElementPoseProvenance",None),
        existingMaterialSlotsUnchanged=const(True),canonicalMutation=const(False))
    composed=bind([
        ("localMaterials",get(supplement,"/materials")),
        ("checked",require(proof,const(True),"native-character-supplement-must-use-the-authorized-metric-body-and-rig")),
        ("appended",components),("roots",all_components),("catalog",all_materials),
        ("componentIds",column(roots,"/id")),("materialIds",column(var("catalog"),"/id")),
    ],require(and_(compare("le",length(roots),const(limits["components"])),
        compare("le",length(var("catalog")),const(limits["materials"])),
        compare("le",extent("/vertices"),const(limits["vertices"])),
        compare("le",extent("/triangles"),const(limits["faces"])),
        pair_unique(var("componentIds")),
        pair_unique(filter_(var("materialIds"),"id",compare("ne",var("id"),const(None))))),
        bind([("receipt",receipt)],merge(character,record(components=roots,materials=var("catalog"),
            nativeCharacterSupplement=var("receipt"),
            nativeCharacterSupplements=concat(get(character,"/nativeCharacterSupplements",[]),array(var("receipt")))))),
        "unique-native-character-supplement-identities-and-combined-geometry-grants"))
    return function(["character","supplement"],branch(compare("eq",supplement,const(None)),character,composed))


def retained_character_element_functions():
    """Clip the existing Character-owned isolated-element operation directly."""
    from .creator_character_elements import element_contract

    functions={}
    character,native,selection=var("character"),var("element"),var("selection")
    basis=get(character,"/nativeCharacterSource")
    local=var("localJoints")
    original=get(character,"/joints")
    source_joint=var("joint")
    joint_id=lambda joint:get(joint,"/id")
    parent=lambda bank,index:bind([("parent",get(at(bank,index),"/parent",None))],
        branch(compare("eq",var("parent"),const(None)),const(None),branch(kind_is(var("parent"),"integer"),
            joint_id(at(bank,var("parent"))),var("parent"))))
    match=filter_(range_(length(original)),"index",
        compare("eq",joint_id(at(original,var("index"))),joint_id(source_joint)))
    mapped=map_(range_(length(local)),"localIndex",bind([
        ("joint",at(local,var("localIndex"))),("matches",match),
        ("target",at(require(compare("eq",length(var("matches")),const(1)),var("matches"),
            "exact-shared-joint-identity-for-isolated-element"),const(0))),
    ],require(and_(
        compare("eq",merge(source_joint,record(parent=const(None))),merge(at(original,var("target")),record(parent=const(None)))),
        compare("eq",parent(local,var("localIndex")),parent(original,var("target"))),
        compare("eq",at(get(native,"/inverse_bind_matrices"),var("localIndex")),
            at(get(character,"/inverse_bind_matrices"),var("target")))),
        var("target"),"exact-shared-original-joint-transform-parent-and-inverse-bind")))
    slot=var("slot")
    skin=bind([
        ("legacy",get(native,"/skeleton",None)),
        ("localJoints",branch(compare("eq",var("legacy"),const(None)),get(native,"/joints"),var("legacy"))),
        ("indices",branch(compare("ne",get(native,"/joint_indices",None),const(None)),get(native,"/joint_indices"),get(native,"/joints"))),
        ("bound",require(and_(compare("eq",get(native,"/space"),const("rig-bind-world")),
            compare("eq",get(native,"/matrixConvention"),get(character,"/matrixConvention")),
            compare("eq",length(get(native,"/inverse_bind_matrices")),length(local)),
            compare("eq",length(var("indices")),length(get(native,"/vertices"))),
            compare("eq",length(get(native,"/weights")),length(get(native,"/vertices")))),
            const(True),"isolated-skin-requires-common-world-bind-and-complete-incidence")),
        ("jointMap",mapped),
    ],record(joint_indices=map_(var("indices"),"palette",map_(var("palette"),"slot",
        at(var("jointMap"),slot))),weights=get(native,"/weights")))
    functions["motion.rebind-retained-element-skin"]=function(["character","element"],
        branch(compare("eq",length(get(native,"/weights",[])),const(0)),const({}),skin))
    # Retain actual independent native attributes. The catalog and local
    # skeleton are handled separately, never installed over the body.
    carry=["vertices","normals","tangents","uv","uvSets","texcoords","colors","morphTargets","morph_targets",
           "morphWeights","morph_weights","faceMaterials","faceLabels","faceOwnership","sourceFaces","topologyVertices",
           "topologyFaces","uvVertices","uvMode","sourceVertexWeights","sourceFaceAuthority",
           "sourceVertexAuthorityDenominator","surfaceFeatureIndexSpace","isolation","originalArticulationCorrespondence"]
    inherited={"op":"object","entries":filter_({"op":"entries","value":native},"entry",
        compare("in",at(var("entry"),const(0)),const(carry)))}
    materials=get(native,"/materials",[])
    own_material=get(native,"/material",None)
    inline=kind_is(own_material,"object")
    private_materials=branch(inline,concat(materials,array(own_material)),materials)
    material_catalog=map_(range_(length(private_materials)),"materialIndex",bind([
        ("retainedMaterial",at(private_materials,var("materialIndex")))],
        merge(var("retainedMaterial"),record(id=concat(get(selection,"/componentId"),const(":isolated-native-material:"),
            {"op":"digest","domain":"owned-E04-element-local-material-identity/v1","value":record(source=var("elementSource"),slot=var("materialIndex"))}),
            originalCharacterMaterialId=get(var("retainedMaterial"),"/id",None)))))
    component=merge(inherited,record(id=get(selection,"/componentId"),triangles=get(native,"/faces"),
            material=branch(inline,length(materials),branch(kind_is(own_material,"integer"),own_material,
                at(require(compare("gt",length(get(native,"/faceMaterials",[])),const(0)),get(native,"/faceMaterials"),
                    "actual-independent-element-native-material-required"),const(0))))),
        call("motion.rebind-retained-element-skin",character,native))
    handle=var("elementHandle")
    actual=var("consumed")
    source=get(actual,"/source")
    acquired_skin=get(actual,"/rigAcquisition",None)
    used_measured_skin=and_(compare("eq",var("elementOperation"),const("character.element.measured")),
        compare("gt",length(get(native,"/weights",[])),const(0)))
    garment_poses=get(acquired_skin,"/originalElementPoseEvidence",[])
    pose_count=lambda role:length(filter_(garment_poses,"receivedPose",
        compare("eq",get(var("receivedPose"),"/partition"),const(role))))
    original_pose_authority=and_(
        compare("eq",get(source,"/revision"),get(basis,"/revision")),
        compare("eq",get(acquired_skin,"/bodyGeometryDigest"),get(basis,"/bindingGeometryDigest")),
        compare("eq",get(acquired_skin,"/bodyRigCatalogDigest"),get(basis,"/rigCatalogDigest")),
        compare("eq",get(acquired_skin,"/heldoutUsedForFitting"),const(False)),
        compare("eq",get(acquired_skin,"/canonicalMutation"),const(False)),
        compare("eq",get(acquired_skin,"/receivingRigObservedSurfaceOnly",False),get(basis,"/observedSurfaceRigOnly",False)),
        compare("ge",pose_count("fit"),const(2)),compare("ge",pose_count("heldout"),const(1)),
        compare("eq",integer("add",pose_count("fit"),pose_count("heldout")),length(garment_poses)),
        all_(garment_poses,"receivedPose",and_(
            compare("eq",length(get(var("receivedPose"),"/sourceMediaSha256")),const(64)),
            compare("eq",length(get(var("receivedPose"),"/controlDigest")),const(64)),
            compare("eq",length(get(var("receivedPose"),"/registeredPoseSha256")),const(64)))))
    provider_inputs=record(element=get(selection,"/element"),dimension=var("requestedElementRepresentation"))
    element_contract_request=branch(compare("eq",var("elementOperation"),const("character.element.measured")),
        record(expectedProfile=const("K01"),expectedRequiredContract=const(element_contract())),record(expectedProfile=const("K01")))
    functions["motion.resolve-character-supplement"]=function(["character","selection"],branch(
        compare("eq",get(selection,"/schema",None),const("asterion.e04-k01-native-element-selection/1")),
        bind([
            ("elementHandle",get(selection,"/handle")),
            ("elementOperation",require(compare("in",get(selection,"/providerOperation","character.element"),
                const(["character.element","character.element.measured"])),
                get(selection,"/providerOperation","character.element"),"exact-supported-K01-element-interface")),
            ("scope",require(and_(compare("eq",get(handle,"/namespace"),get(basis,"/namespace")),
                compare("ne",get(handle,"/revision"),const("self")),
                compare("eq",get(selection,"/bindingGeometryDigest"),get(basis,"/bindingGeometryDigest"))),
                const(True),"exact-owner-K01-element-and-receiving-body-source")),
            ("requestedElementRepresentation",require(compare("in",get(selection,"/dimension","3d"),
                const(["3d","3d-articulated-observed","3d-rest-original"])),get(selection,"/dimension","3d"),
                "explicit-complete-element-observed-articulation-or-unchanged-original-rest")),
            ("profile",{"op":"native.query","request":scoped_request(handle,operation=const("get"),kind=const("objects"),
                id=get(handle,"/object"),pointer=concat(const("/payload/operations/"),var("elementOperation")))}),
            ("binding",get(at(require(and_(get(var("profile"),"/complete"),compare("eq",length(get(var("profile"),"/records")),const(1))),
                get(var("profile"),"/records"),"actual-pinned-K01-character-element-operation"),const(0)),"/value")),
            ("consumed",get({"op":"native.invoke","request":merge(scoped_request(handle,operation=var("binding"),
                inputs=provider_inputs),element_contract_request)},"/result")),
            ("element",get(actual,"/native")),("elementSource",source),
            ("admitted",require(and_(compare("eq",get(source,"/namespace"),get(handle,"/namespace")),
                compare("eq",get(source,"/revision"),get(handle,"/revision")),
                compare("eq",get(source,"/object"),get(selection,"/elementObject")),
                compare("eq",get(actual,"/bodyRequired"),const(False)),
                compare("eq",get(actual,"/receiverTrainingRequired"),const(False)),
                compare("eq",get(actual,"/canonicalMutation"),const(False)),
                branch(used_measured_skin,and_(original_pose_authority,branch(
                    compare("eq",var("requestedElementRepresentation"),const("3d-articulated-observed")),
                    compare("eq",get(acquired_skin,"/state"),const("independently-observed-partial-element-skin")),
                    compare("eq",get(acquired_skin,"/state"),const("independently-observed-portable-element-skin")))),const(True)),
                branch(compare("eq",var("requestedElementRepresentation"),const("3d-rest-original")),and_(
                    compare("eq",var("elementOperation"),const("character.element.measured")),
                    compare("eq",length(get(native,"/weights",[])),const(0)),
                    compare("eq",length(get(native,"/joint_indices",[])),const(0)),
                    compare("eq",acquired_skin,const(None))),const(True)),
                branch(compare("eq",var("requestedElementRepresentation"),const("3d-articulated-observed")),and_(
                    compare("eq",var("elementOperation"),const("character.element.measured")),
                    compare("eq",get(source,"/revision"),get(basis,"/revision")),
                    compare("eq",get(native,"/originalArticulationCorrespondence/schema"),
                        const("asterion.character-observed-element-articulation-correspondence/1")),
                    compare("eq",get(source,"/originalRestElementDigest"),
                        get(native,"/originalArticulationCorrespondence/originalRestElementDigest")),
                    compare("eq",get(native,"/originalArticulationCorrespondence/originalTriangleWindingPreserved"),const(True)),
                    compare("eq",length(get(native,"/originalArticulationCorrespondence/originalFaces")),length(get(native,"/faces"))),
                    compare("eq",length(get(native,"/originalArticulationCorrespondence/originalVertices")),length(get(native,"/vertices"))),
                    compare("eq",get(actual,"/rigAcquisition/state"),const("independently-observed-partial-element-skin")),
                    compare("eq",get(actual,"/rigAcquisition/observedSurfaceScope/qualifiedArticulationRegionOnly"),const(True)),
                    compare("eq",get(actual,"/rigAcquisition/bodyGeometryDigest"),get(basis,"/bindingGeometryDigest")),
                    compare("eq",get(actual,"/rigAcquisition/bodyRigCatalogDigest"),get(basis,"/rigCatalogDigest"))),const(True)),
                branch(compare("eq",var("elementOperation"),const("character.element.measured")),
                    compare("eq",get(actual,"/spatiallySelectable",False),const(True)),const(True)),
                compare("eq",get(native,"/isolation/schema"),const("asterion.element-isolation/1")),
                compare("eq",get(native,"/isolation/owner"),get(selection,"/element")),
                compare("eq",get(native,"/frame"),get(character,"/frame")),compare("eq",get(native,"/units"),const("m")),
                compare("in",get(native,"/space"),const(["rig-bind-world","world"])),
                compare("in",get(native,"/transform",None),const([None,[[1,0,0,0],[0,1,0,0],[0,0,1,0],[0,0,0,1]]]))),
                const(True),"exact-independent-native-element-geometry-and-world-bind-frame")),
            ("supplement",record(schema=const("asterion.e04-native-character-scene-supplement/1"),
                bindingGeometryDigest=get(basis,"/bindingGeometryDigest"),rigCatalogDigest=get(basis,"/rigCatalogDigest"),
                frame=get(native,"/frame"),units=const("m"),space=const("rig-bind-world"),
                components=array(component),materials=material_catalog,
                source=source,sourceIsolation=get(native,"/isolation"),
                originalArticulationCorrespondence=get(native,"/originalArticulationCorrespondence",None),
                measuredElementPoseProvenance=branch(used_measured_skin,
                    record(bodyGeometryDigest=get(acquired_skin,"/bodyGeometryDigest"),
                        bodyRigCatalogDigest=get(acquired_skin,"/bodyRigCatalogDigest"),
                        receivingRigObservedSurfaceOnly=get(acquired_skin,"/receivingRigObservedSurfaceOnly",False),
                        originalRestElementDigest=get(acquired_skin,"/originalRestElementDigest"),
                        originalElementPoseEvidence=garment_poses,heldoutUsedForFitting=const(False),
                        wholeBodyCollisionQualified=const(False)),const(None)))),
        ],call("motion.compose-character-supplement",character,var("supplement"))),
        call("motion.compose-character-supplement",character,selection)))
    return functions



def character_element_selection_set_function(maximum):
    base,selection=var("character"),var("selection")
    catalog=get(selection,"/elements",[])
    source_digest=get(base,"/nativeCharacterSource/bindingGeometryDigest")
    entry=var("selectedElement")
    owners=map_(catalog,"selectedElement",record(namespace=get(entry,"/handle/namespace"),element=get(entry,"/element")))
    admitted=and_(compare("eq",get(selection,"/bindingGeometryDigest"),source_digest),
        compare("gt",length(catalog),const(0)),compare("le",length(catalog),const(maximum)),
        compare("eq",length(owners),length({"op":"unique","value":owners})),
        all_(catalog,"selectedElement",and_(compare("eq",get(entry,"/schema"),
            const("asterion.e04-k01-native-element-selection/1")),
            compare("eq",get(entry,"/bindingGeometryDigest"),source_digest))))
    return function(["character","selection"],branch(
        compare("eq",get(selection,"/schema",None),const("asterion.e04-k01-native-element-selection-set/1")),
        require(admitted,fold(catalog,"selectedElement",base,
            call("motion.resolve-character-supplement",var("acc"),entry)),
            "bounded-exact-owner-picks-for-a-native-Character-outfit"),
        call("motion.resolve-character-supplement",base,selection)))

def spatial_character_composition_function():
    """Bind the same isolated K01 asset roster used by editable E03 and finite E04."""
    rigged,frozen,elements,legacy=map(var,("rigged","frozen","elements","legacySupplement"))
    owned_schemas=const(["asterion.e04-k01-native-element-selection/1",
        "asterion.e04-k01-native-element-selection-set/1"])
    return function(["rigged","frozen","elements","legacySupplement"],bind([
        ("source",require(compare("ne",compare("eq",rigged,const(None)),compare("eq",frozen,const(None))),
            branch(compare("ne",frozen,const(None)),call("motion.read-editable-character-scene",frozen),
                call("motion.read-native-character-scene",rigged)),
            "choose-one-actual-K01-body-before-selecting-independent-elements")),
        ("body",branch(compare("eq",elements,const(None)),var("source"),
            call("motion.compose-character-element-set",var("source"),require(
                compare("in",get(elements,"/schema",None),owned_schemas),elements,
                "ordinary-spatial-animation-consumes-only-scoped-owned-Character-element-selections")))),
    ],branch(compare("eq",legacy,const(None)),var("body"),
        call("motion.compose-character-element-set",var("body"),legacy))))


def protected_spatial_clock_function():
    """Retiming is not an implicit side effect of a scoped interval edit."""
    prior,requested,choice=map(var,("prior","requested","choice"))
    duration=var("duration")
    periodic=var("periodic")
    exact_policy=var("policy")
    selected=bind([
        ("duration",{"op":"rational","value":get(prior,"/mechanicalPlan/duration")}),
        ("periodic",require(kind_is(get(prior,"/mechanicalPlan/periodic"),"boolean"),
            get(prior,"/mechanicalPlan/periodic"),"actual retained spatial periodicity")),
        ("policy",branch(periodic,const("periodic"),const("finite"))),
    ],require(and_(compare("gt",duration,const({"numerator":0,"denominator":1})),
        branch(compare("eq",requested,const(None)),const(True),
            compare("eq",{"op":"rational","value":requested},duration)),
        or_(compare("eq",choice,const("native")),compare("eq",choice,exact_policy))),
        record(duration=duration,policy=exact_policy),"protected-spatial-correction-retains-the-original-clock-and-periodicity"))
    return function(["prior","requested","choice"],branch(compare("eq",prior,const(None)),
        record(duration=requested,policy=choice),selected))


def spatial_motion_program(namespace,plan,operations):
    from .geometry_import import imported_geometry_functions
    from .mechanical_surface import surface_functions
    from .mechanical_cooperation import cooperation_functions
    from .motion_verification_native import verification_functions
    entries={name:operations[operation] for name,operation in plan["entries"].items()}
    required={"context","construction_labels","construction_fields","spatial_scene","spatial_plan","mechanical_step","mechanical_cycle","spatial_render","spatial_events",
        "spatial_glb","spatial_apng","spatial_gif","spatial_ugoira","spatial_mov","mechanical_fluid","spatial_action_schedule"}
    if plan.get("kind")=="native-spatial-render-task":
        required |= {"spatial_frame_png","spatial_frames_apng","spatial_frames_mov","spatial_frames_ugoira",
            "mechanical_cycle_stage","mechanical_fluid_stage"}
    if not required<=entries.keys():
        raise OwnedFault("incomplete_plan","Native spatial animation lacks an actual owned planning/constraint/render/export path")
    profile=plan["spatial_profile"]
    if type(profile.get("correction_steps")) is not int or profile["correction_steps"]<1:
        raise OwnedFault("invalid_resource_profile","Spatial animation requires its explicit bounded owned correction policy")
    if not isinstance(profile["mechanics"].get("continuous"),dict) or not isinstance(profile["mechanics"].get("collision"),dict):
        raise OwnedFault("incomplete_plan","Spatial output requires its actual continuous path and complete-boundary collision verification policies")
    from ..knowledge_motion import validate_contact_isolation, validate_hybrid_pattern, validate_harmonic_phase_seed
    validate_contact_isolation(profile["mechanics"]["continuous"])
    validate_hybrid_pattern(profile["mechanics"].get("shooting", {}))
    validate_harmonic_phase_seed(profile["mechanics"].get("shooting", {}))
    from .production_native import resource_functions
    functions={**uuid_functions(),**value_functions(),**resource_functions(),**native_functions(namespace,plan,entries),
        **imported_geometry_functions(namespace,plan,entries),
        **equation_functions(namespace,plan,entries),**realization_functions(namespace,plan,entries),**surface_functions(),**cooperation_functions(namespace,plan),**verification_functions()}
    from .animation_exports import playback_functions
    functions.update(playback_functions())
    light_raw=var("lightOriginal")
    functions["spatial.calibrated-light-view"]=function(["baseView","sceneFrame","duration","lightHandles"],
        branch(compare("eq",length(var("lightHandles")),const(0)),var("baseView"),bind([
            ("sources",map_(require(and_(compare("ge",length(var("lightHandles")),const(3)),
                compare("le",length(var("lightHandles")),const(64))),var("lightHandles"),
                "bounded-original-clip-lighting-captures"),"lightOriginal",bind([
                    ("raw",call("read_bounded_animation_original",light_raw,const(plan["maximum_original_geometry_bytes"]))),
                ],record(resourcePin=get(var("raw"),"/resourcePin"),sha256=get(var("raw"),"/resourcePin/sha256"),
                    bytes=get(var("raw"),"/bytes"))))),
        ],{"op":"geometry.prepare-metered-clip-lighting","view":var("baseView"),"frame":var("sceneFrame"),
            "duration":var("duration"),"sources":var("sources")})))

    from .spatial_animation_correction_native import spatial_correction_functions
    functions.update(spatial_correction_functions(namespace,plan["operation"]))
    from .spatial_events_native import event_functions
    functions.update(event_functions(namespace,entries["spatial_events"]))
    from .spatial_action_library_native import library_functions
    action_library=profile.get("action_presets",{})
    if action_library:
        functions.update(library_functions(action_library))
    from .character_scene_cooperation import invoke_character_cooperation
    functions["motion.invoke-native-character-scene"]=invoke_character_cooperation()
    functions["motion.invoke-editable-character-scene"]=invoke_character_cooperation(frozen=True)
    functions["motion.read-native-character-scene"]=character_scene_function()
    functions["motion.read-editable-character-scene"]=editable_character_scene_function()
    functions["motion.compose-character-supplement"]=character_scene_supplement_function(profile["surface_limits"])
    functions.update(retained_character_element_functions())
    functions["motion.compose-character-element-set"]=character_element_selection_set_function(profile["surface_limits"]["components"])
    functions["motion.compose-selected-spatial-character"]=spatial_character_composition_function()
    from .spatial_action_constraints_native import constraint_functions as action_constraint_functions
    functions.update(action_constraint_functions())
    authored_materials=branch(compare("eq",var("prior"),const(None)),get(var("scene"),"/timeline/materialChannels",None),
        get(var("prior"),"/scene/timeline/materialChannels",None))
    functions["spatial.materials.select"]=function(["requested","prior","scene"],bind([("preserved",authored_materials)],
        branch(compare("eq",var("requested"),const(None)),var("preserved"),
            require(or_(and_(compare("eq",var("prior"),const(None)),compare("eq",var("preserved"),const(None))),
                compare("eq",var("requested"),var("preserved"))),var("requested"),"do-not-replace-actual-retained-spatial-material-authority"))))
    material_proof=lambda side:get(var(side),"/metadata/sampledMaterialObservation",None)
    functions["spatial.materials.loop"]=function(["materials","initial","terminal"],branch(
        compare("eq",var("materials"),const(None)),const(True),and_(*[
            and_(compare("eq",get(material_proof(side),"/state",None),const("observed-agreement")),
                 get(material_proof(side),"/closedValueAndDerivative",False)) for side in ("initial","terminal")])))
    sampled_probes=lambda frame:get(frame,"/metadata/sampledSurfacePointObservation",None)
    probe=var("probe")
    probe_loop_signature=lambda frame:map_(get(sampled_probes(frame),"/points",[]),"probe",record(
        id=get(probe,"/id"),component=get(probe,"/component"),role=get(probe,"/role"),
        triangle=get(probe,"/triangle"),barycentric=get(probe,"/barycentric"),
        state=get(probe,"/state"),pixel=get(probe,"/pixel"),winningFace=get(probe,"/winningFace")))
    functions["spatial.probes.loop"]=function(["initial","terminal"],compare("eq",
        probe_loop_signature(var("initial")),probe_loop_signature(var("terminal"))))
    # A pure structural predicate may reject a learned proposal without
    # hiding resource/cancellation faults. The subsequent numerical solve is
    # outside that pure attempt and retains its real finite unclosed state.
    # An owner-selected duration changes the actual integration schedule,
    # not playback speed alone. Re-solve and verify the resulting trajectory.
    original_duration={"op":"rational","value":get(var("motion"),"/duration")}
    requested_duration={"op":"rational","value":var("requested")}
    scale=record(numerator=integer("mul",get(var("duration"),"/numerator"),get(var("original"),"/denominator")),
                 denominator=integer("mul",get(var("duration"),"/denominator"),get(var("original"),"/numerator")))
    retimed=bind([("original",original_duration),("duration",requested_duration),
        ("positive",require(and_(compare("gt",var("original"),const({"numerator":0,"denominator":1})),
            compare("gt",var("duration"),const({"numerator":0,"denominator":1}))),const(True),"positive-native-requested-duration")),
        ("scale",scale)],
        merge(var("motion"),record(duration=var("duration"),steps=map_(get(var("motion"),"/steps"),"step",
            merge(var("step"),record(time={"op":"rational","value":get(var("step"),"/time"),"scale":var("scale")}))))))
    functions["motion.bind-request-clock"]=function(["motion","requested","loopPolicy"],bind([
        ("motion",branch(compare("eq",var("requested"),const(None)),var("motion"),retimed)),
        ("policy",require(compare("in",var("loopPolicy"),const(["native","periodic","finite"])),var("loopPolicy"),"actual-native-loop-policy")),
    ],branch(compare("eq",var("policy"),const("native")),var("motion"),
        merge(var("motion"),record(periodic=compare("eq",var("policy"),const("periodic")))))))
    functions["motion.protected-edit-clock"]=protected_spatial_clock_function()
    functions["motion.apply-request-controls"]=function(["motion","sources","prior"],bind([
        ("clock",call("motion.protected-edit-clock",var("prior"),
            {"op":"input","path":"/duration","default":const(None)},
            {"op":"input","path":"/loopPolicy","default":const("native")})),
    ],call("motion.bind-owner-periods",call("motion.bind-request-clock",var("motion"),
        get(var("clock"),"/duration"),get(var("clock"),"/policy")),var("sources"))))
    frame_count,height,width=plan["extent"]
    candidate_times=concat(array(const({"numerator":0,"denominator":1})),
        map_(get(var("motion"),"/steps"),"step",get(var("step"),"/time")))
    functions["motion.event-schedule"]=function(["motion","eventRequirements"],
        call("spatial.events.schedule",var("eventRequirements"),candidate_times))
    assessed=bind([("motion",get(var("admission"),"/value")),
        ("solved",call("motion.solve",var("scene"),var("motion"),var("sources"))),
        ("events",branch(and_(get(var("solved"),"/converged"),compare("ne",var("eventRequirements"),const(None))),
            branch(call("motion.event-schedule",var("motion"),var("eventRequirements")),
                bind([
                    ("eventView",branch(compare("eq",var("viewOverride"),const(None)),get(var("motion"),"/view"),var("viewOverride"))),
                    ("trajectory",call("motion.timeline",var("scene"),var("motion"),var("solved"),const([]),var("materialChannels"))),
                    ("observed",call("spatial.events.observe",var("eventRequirements"),var("trajectory"),var("solved"),var("eventView"),const([width,height]))),
                ],record(complete=call("spatial.events.complete",var("observed")),certificate=var("observed"),
                    state=const("independent-candidate-event-observation"))),
                record(complete=const(False),certificate=const(None),state=const("candidate-missing-exact-enrolled-event-clock"))),
            const(None)))],
        record(motion=var("motion"),solved=var("solved"),converged=and_(get(var("solved"),"/converged"),get(var("events"),"/complete",True)),
            eventAssessment=var("events"),admission=var("admission")))
    functions["motion.schedule-events"]=event_schedule_function(namespace,entries["spatial_action_schedule"])
    functions["motion.assess"] = function(["scene","motion","sources","eventRequirements","viewOverride","materialChannels","prior"],bind([
        ("motion",call("motion.apply-request-controls",var("motion"),var("sources"),var("prior"))),
        ("eventRequirements",call("motion.schedule-events",var("motion"),var("eventRequirements"))),
        ("admission",{"op":"attempt","value":call("motion.validate",var("scene"),
            call("spatial.action.bind-plan",var("motion"),var("eventRequirements")))}),
    ],branch(get(var("admission"),"/accepted"),assessed,
        record(motion=var("motion"),solved=const(None),converged=const(False),eventAssessment=const(None),admission=var("admission")))))
    from .spatial_style_visibility_native import style_sampling_functions
    functions.update(style_sampling_functions(namespace))
    from .visual_knowledge_native import production_theme_functions
    functions.update(production_theme_functions())
    from .spatial_retained_scene_native import source_functions,environment_function
    functions.update(source_functions(allow_native_optical=True))
    functions["retained-scene.environment"]=environment_function()
    inputs={"op":"input","path":""}
    decoded_scene=get(native_invocation(namespace,entries["spatial_scene"],record(context_tensor=get(var("encoded"),"/context"),context_mask=get(var("encoded"),"/mask"))),"/result")
    scene=get(call("choose",decoded_scene,get(inputs,"/seed"),get(inputs,"/deterministic")),"/value")
    times=map_(range_(const(frame_count)),"frame",{"op":"rational","value":get(var("motion"),"/duration"),"scale":_constructed_fraction(var("frame"),const(frame_count))})
    # The owned production has exactly one native timeline. An inspection
    # camera request must not silently select rest pose or another animation.
    def render_view(time):
        style=var("actual_style")
        projection=branch(compare("eq",style,const(None)),const(None),branch(
            compare("in",time,get(style,"/times")),get(style,"/projection"),const(None)))
        return merge(var("view"),record(animation=const(0),time={"op":"rational","value":time,"float":True},
            cameraSourceTime=time,loopAnimation=const(False),nativeStyleProjection=projection))
    rendered=map_(var("times"),"time",get(native_invocation(namespace,entries["spatial_render"],record(
        scene=var("animated"),extent=const([width,height]),collisionGeometry=get(var("solved"),"/collisionGeometry"),
        view=render_view(var("time")))),"/result"))
    view_override=branch(compare("ne",get(inputs,"/view",None),const(None)),get(inputs,"/view"),
        get(var("prior_spatial"),"/view",None))
    retained_handle=get(inputs,"/retainedSceneSource",None)
    retains_scene=compare("ne",retained_handle,const(None))
    has_source=or_(retains_scene,compare("ne",get(inputs,"/nativeScene",None),const(None)),
        compare("ne",get(inputs,"/nativeCharacterScene",None),const(None)),
        compare("ne",get(inputs,"/nativeEditableCharacterScene",None),const(None)),
        compare("ne",get(inputs,"/nativeSpatialCorrection",None),const(None)),
        compare("gt",length(get(inputs,"/nativeInputs/geometry",[])),const(0)))
    authored_native=and_(has_source,compare("ne",get(inputs,"/nativeDynamics",None),const(None)))
    selected_character=call("motion.compose-selected-spatial-character",
        var("characterSceneSelection"),var("editableCharacterSelection"),var("characterEquipmentSelection"),get(inputs,"/nativeScene",None))
    values=[
        ("spatial_edit",get(inputs,"/nativeSpatialCorrection",None)),
        ("prior_spatial",branch(compare("eq",var("spatial_edit"),const(None)),const(None),call("spatial.edit.source",var("spatial_edit")))),
        ("style_binding",call("spatial.style.revision",get(inputs,"/nativeSpatialStyle",None),var("prior_spatial"))),
        ("requested_events",call("spatial.actions.from-controls",get(inputs,"/nativeSpatialActionPreset",None),
            get(inputs,"/nativeSpatialActionOffsetMillis",0),get(inputs,"/nativeSpatialActionTempoPercent",100),
            get(inputs,"/nativeSpatialEvents",None)) if action_library else get(inputs,"/nativeSpatialEvents",None)),
        ("event_requirements",call("spatial.events.requirements",var("requested_events"),var("prior_spatial"))),
        ("encoded",branch(authored_native,const(None),
            get(native_invocation(namespace,entries["context"],record(text=get(inputs,"/instruction",""))),"/result"))),
        ("theme_binding",call("construction.resolve-theme",inputs,and_(
            compare("eq",var("prior_spatial"),const(None)),compare("eq",get(inputs,"/nativeDynamics",None),const(None))),
            get(var("prior_spatial"),"/themeBinding",None))),
        ("design_request",call("construction.themed-input",inputs,var("theme_binding"))),
        ("base_encoded",branch(or_(authored_native,compare("eq",var("theme_binding"),const(None))),var("encoded"),
            merge(var("encoded"),record(retainedDesign=get(var("design_request"),"/nativeConstruction"))))),
        *((key,branch(authored_native,const(None),value)) for key,value in condition_bindings(var("design_request"))),
        ("imported_geometry",branch(compare("eq",var("prior_spatial"),const(None)),
            call("geometry.import",get(inputs,"/nativeInputs/geometry",[]),get(inputs,"/sourcePose")),
            require(compare("eq",length(get(inputs,"/nativeInputs/geometry",[])),const(0)),const(None),
                "temporal-correction-cannot-import-replacement-geometry"))),
        ("characterSceneSelection",get(inputs,"/nativeCharacterScene",None)),
        ("editableCharacterSelection",get(inputs,"/nativeEditableCharacterScene",None)),
        ("characterEquipmentSelection",get(inputs,"/nativeCharacterElements",None)),
        ("editableCharacterRole",require(or_(compare("eq",var("characterSceneSelection"),const(None)),
            compare("eq",var("editableCharacterSelection"),const(None))),const(True),"choose-the-actual-Character-geometry-authority-once")),
        ("character_selected",or_(compare("ne",var("characterSceneSelection"),const(None)),
            compare("ne",var("editableCharacterSelection"),const(None)))),
        ("characterEquipmentScope",require(branch(compare("eq",var("characterEquipmentSelection"),const(None)),const(True),
            and_(var("character_selected"),compare("eq",var("prior_spatial"),const(None)))),const(True),
            "independent-Character-equipment-needs-a-selected-K01-body-and-cannot-replace-a-pinned-correction-scene")),
        ("retained_scene",branch(retains_scene,require(and_(compare("eq",var("prior_spatial"),const(None)),
            compare("eq",var("imported_geometry"),const(None)),
            or_(var("character_selected"),compare("eq",get(inputs,"/nativeScene",None),const(None))),
            compare("ne",get(retained_handle,"/namespace"),const(namespace))),
            get(call("retained-scene.read",retained_handle,get(inputs,"/retainedSceneObject",None)),"/scene"),
            "one pinned external E03 native scene, not conflicting replacement geometry"),const(None))),
        ("scene",branch(retains_scene,branch(var("character_selected"),
            call("retained-scene.environment",selected_character,var("retained_scene")),
                var("retained_scene")),branch(compare("ne",var("prior_spatial"),const(None)),
            require(and_(compare("eq",get(inputs,"/nativeScene",None),const(None)),compare("eq",var("characterSceneSelection"),const(None)),
                compare("eq",var("editableCharacterSelection"),const(None))),
                get(var("prior_spatial"),"/spatialRevision/restScene"),"spatial-correction-consumes-its-actual-pinned-rest-scene"),
            branch(or_(compare("ne",var("characterSceneSelection"),const(None)),compare("ne",var("editableCharacterSelection"),const(None))),
                require(compare("eq",var("imported_geometry"),const(None)),
                    selected_character,
                    "one-authoritative-native-Character-source-plus-explicit-native-environment"),
                branch(compare("eq",var("imported_geometry"),const(None)),
                    branch(compare("eq",get(inputs,"/nativeScene",None),const(None)),scene,get(inputs,"/nativeScene")),
                    require(compare("eq",get(inputs,"/nativeScene",None),const(None)),call("geometry.world-scene",var("imported_geometry")),"one-authoritative-scene-source-per-operation")))))),
        ("material_channels",call("spatial.materials.select",get(inputs,"/nativeSpatialMaterials",None),var("prior_spatial"),var("scene"))),
        ("observations",call("motion.observe-sources",get(inputs,"/motionSources",[]))),
        ("scene_context",branch(authored_native,const(None),call("construction.context",merge(record(scene=var("scene"),constraints=get(var("design_request"),"/nativeConstruction",None),motionSources=var("observations"),
            temporalCorrection=branch(compare("eq",var("prior_spatial"),const(None)),const(None),record(
                initialPlan=get(var("prior_spatial"),"/mechanicalPlan"),firstStep=get(var("spatial_edit"),"/firstStep"),
                lastStepExclusive=get(var("spatial_edit"),"/lastStepExclusive")))),
            branch(compare("eq",var("event_requirements"),const(None)),const({}),record(spatialEvents=var("event_requirements")))),
            get(var("base_encoded"),"/context"),get(var("base_encoded"),"/mask")))),
        ("motion",branch(compare("eq",get(inputs,"/nativeDynamics",None),const(None)),bind([
            ("decoded",get(native_invocation(namespace,entries["spatial_plan"],record(context_tensor=get(var("scene_context"),"/context"),context_mask=get(var("scene_context"),"/mask"))),"/result")),
        ],get(call("choose",var("decoded"),get(inputs,"/seed"),get(inputs,"/deterministic")),"/value")),get(inputs,"/nativeDynamics"))),
        ("first",call("motion.assess",var("scene"),var("motion"),var("observations"),var("event_requirements"),view_override,
            var("material_channels"),var("prior_spatial"))),
    ]
    # The long-task entry uses the same admitted native proposal, but a
    # nonperiodic solve no longer has to complete before its first checkpoint.
    spatial_setup=bind(values[:-1],record(scene=var("scene"),themeBinding=var("theme_binding"),
        motion=call("motion.apply-request-controls",var("motion"),var("observations"),var("prior_spatial")),observations=var("observations"),
        prior=var("prior_spatial"),edit=var("spatial_edit"),baseEncoded=var("base_encoded"),eventRequirements=var("event_requirements"),
        materialChannels=var("material_channels")))
    correction_request={"op":"object","entries":filter_({"op":"entries","value":inputs},"design_field",
        compare("eq",compare("in",at(var("design_field"),const(0)),const(["themeSource","themeSelection"])),const(False)))}
    functions["motion.correction-proposal"]=function(["scene","base_encoded","observations","search","iteration","eventRequirements","prior"],bind([
        ("context",call("construction.context",record(scene=var("scene"),previous=get(var("search"),"/current"),
            sourceRequest=branch(compare("eq",get(var("base_encoded"),"/retainedDesign",None),const(None)),correction_request,
                merge(correction_request,record(nativeConstruction=get(var("base_encoded"),"/retainedDesign")))),
            motionSources=var("observations"),ownedSpatialEvents=var("eventRequirements"),numericPolicy=const(profile["mechanics"])),
            get(var("base_encoded"),"/context"),get(var("base_encoded"),"/mask"))),
        ("decoded",get(native_invocation(namespace,entries["spatial_plan"],record(context_tensor=get(var("context"),"/context"),context_mask=get(var("context"),"/mask"))),"/result")),
        ("seed",record(original=get(inputs,"/seed"),stage=const("mechanical-correction"),iteration=var("iteration"),
            previous={"op":"digest","domain":"owned-E04-correction-frontier/v1","value":get(var("search"),"/current")})),
        ("proposal",get(call("choose",var("decoded"),var("seed"),get(inputs,"/deterministic")),"/value")),
    ],record(motion=call("motion.apply-request-controls",var("proposal"),var("observations"),var("prior"))
        if plan.get("kind")=="native-spatial-render-task" else var("proposal"),seed=var("seed"))))
    correction=bind([
        ("choice",call("motion.correction-proposal",var("scene"),var("base_encoded"),var("observations"),var("search"),var("iteration"),
            var("event_requirements"),var("prior_spatial"))),
        ("assessment",call("motion.assess",var("scene"),get(var("choice"),"/motion"),var("observations"),var("event_requirements"),
            view_override,var("material_channels"),var("prior_spatial"))),
    ],record(current=var("assessment"),trace=concat(get(var("search"),"/trace"),array(record(iteration=var("iteration"),
        seed=get(var("choice"),"/seed"),previous=get(var("search"),"/current"))))))
    search={"op":"iterate","stateName":"search","indexName":"iteration","maximum":const(profile["correction_steps"]),
        "initial":record(current=var("first"),trace=const([])),
        "condition":and_({"op":"not","value":get(var("search"),"/current/converged")},compare("eq",get(inputs,"/nativeDynamics",None),const(None))),
        "body":correction}
    values += [("search",search),("candidate",get(var("search"),"/state/current")),
        ("motion",get(var("candidate"),"/motion")),("solved",get(var("candidate"),"/solved"))]
    edit_view=branch(compare("eq",get(inputs,"/view",None),const(None)),
        branch(compare("eq",var("prior_spatial"),const(None)),get(var("motion"),"/view"),get(var("prior_spatial"),"/view")),
        get(inputs,"/view"))
    edit_view=call("spatial.calibrated-light-view",edit_view,get(var("scene"),"/frame"),
        get(var("motion"),"/duration"),get(inputs,"/nativeInputs/meteredLighting",[]))
    verified_edit=branch(compare("eq",var("prior_spatial"),const(None)),const(None),
        call("spatial.edit.verify",var("spatial_edit"),var("prior_spatial"),var("solved"),var("motion"),var("observations"),var("view")))
    if plan.get("kind")=="native-spatial-render-task":
        from .spatial_animation_continuation_native import spatial_continuation
        return spatial_continuation(namespace,plan,entries,functions,spatial_setup,profile["correction_steps"])
    from .animation_exports import (selected_export,admitted_additional_spatial_formats,encode_additional_spatial_formats,
                                    attach_additional_spatial_formats)
    prepared_values=[
        ("additional_formats",admitted_additional_spatial_formats(inputs,var("prior_spatial"))),
        ("view",edit_view),
        ("verified_edit",verified_edit),
        ("animated",call("motion.timeline",var("scene"),var("motion"),var("solved"),get(inputs,"/motionSources",[]),var("material_channels"))),
        ("spatial_events",get(var("candidate"),"/eventAssessment/certificate",None)),
    ]
    render_values=[
        ("times",times),("actual_style",call("spatial.style.admit",get(inputs,"/nativeSpatialStyle",None),var("times"))),
        ("rendered",rendered),
        ("style_samples",branch(compare("eq",var("actual_style"),const(None)),const([]),bind([
            ("posed",filter_(var("rendered"),"rendered_frame",
                compare("ne",get(var("rendered_frame"),"/metadata/posedStyleProjection"),const(None)))),
            ("exact",require(compare("eq",length(var("posed")),length(get(var("actual_style"),"/times"))),
                var("posed"),"every-actual-K04-highlight-sample-requires-its-own-posed-renderer-view")),
        ],map_(var("exact"),"styled",call("spatial.style.observe",var("actual_style"),var("styled")))))),
        ("inspection_end",get(native_invocation(namespace,entries["spatial_render"],record(
            scene=var("animated"),extent=const([width,height]),collisionGeometry=get(var("solved"),"/collisionGeometry"),
            view=render_view(get(var("motion"),"/duration")))),"/result")),
        ("motion_verification",call("motion.verify.spatial",var("scene"),var("motion"),var("solved"),var("observations"),
            record(start=get(at(var("rendered"),const(0)),"/rgba"),end=get(var("inspection_end"),"/rgba")),
            record(namespace=const(namespace),revision=get(inputs,"/revision"),operation=const(plan["operation"])))),
        ("all_Motions",require(and_(get(var("motion_verification"),"/complete"),get(var("motion_verification"),"/coherent")),const(True),
            "every-selected-Motion-must-verify-all-actual-output-closure-obligations")),
        ("pixels",record(width=const(width),height=const(height),frames=map_(var("rendered"),"frame",get(var("frame"),"/rgba")))),
        ("durations",map_(range_(const(frame_count)),"frame",{"op":"rational","value":get(var("motion"),"/duration"),"scale":const({"numerator":1,"denominator":frame_count})})),
        ("loop",call("animation.loop",get(inputs,"/playback","auto"),and_(get(var("motion"),"/periodic"),
            compare("eq",get(at(var("rendered"),const(0)),"/rgba"),get(var("inspection_end"),"/rgba")),
            call("spatial.materials.loop",var("material_channels"),at(var("rendered"),const(0)),var("inspection_end")),
            call("spatial.probes.loop",at(var("rendered"),const(0)),var("inspection_end"))))),
        ("encoded",selected_export(namespace,entries,inputs,var("pixels"),var("durations"),spatial=True,periodic=get(var("loop"),"/repeat"))),
        ("same_render_conventional",encode_additional_spatial_formats(namespace,entries,var("additional_formats"),
            var("pixels"),var("durations"),get(var("loop"),"/repeat"))),
        ("spatial_alternate",branch(compare("ne",get(var("animated"),"/timeline/coordinateProofBinding/expressionPoseComponents",None),const(None)),
            const({"state":"unavailable","status":"portable GLB does not yet encode the complete verified original expression surface trajectory"}),
            get(native_invocation(namespace,entries["spatial_glb"],record(media=merge(var("animated"),
            record(explicitNativeViewLighting=get(var("view"),"/lighting",None),
                explicitNativeViewCamera=record(camera=get(var("view"),"/camera",None),width=const(width),height=const(height),
                    background=get(var("view"),"/background",None),
                    dolly=get(var("view"),"/cameraDolly",None)))))),"/result"))),
    ]
    construction=record(scene=var("animated"),mechanicalPlan=var("motion"),mechanicalResult=var("solved"),view=var("view"),
        samples=var("times"),durations=var("durations"),renderMetadata=map_(var("rendered"),"frame",get(var("frame"),"/metadata")),
        importedGeometry=var("imported_geometry"),retainedE03Scene=get(var("scene"),"/nativeRetainedScene",None),
        sourcePins=get(inputs,"/motionSources",[]),nativeConstruction=get(inputs,"/nativeConstruction",None),themeBinding=var("theme_binding"),
        correction=var("search"),ownedOperations=const(entries),exportFormat=get(var("encoded"),"/format"),
        conventionalEncoding=get(var("encoded"),"/metadata",None),motionVerification=var("motion_verification"),spatialEvents=var("spatial_events"),
        nativeStyleObservations=var("style_samples"),nativeStyleBinding=var("style_binding"),
        playback=var("loop"),inspectionEndpoint=var("inspection_end"),
        spatialRevision=record(schema=const("asterion.spatial-animation-native-state/1"),producer=const(plan["operation"]),
            restScene=var("scene"),motionPins=map_(var("observations"),"source",get(var("source"),"/pin")),correction=var("verified_edit")),
        alternateExportStatus=record(glb=record(state=get(var("spatial_alternate"),"/state"),detail=get(var("spatial_alternate"),"/status"))),
        empiricalAcceptance=const("pending"))
    def spatial_result(alternates=()):
        return native_result("E04",namespace,plan,payload=merge(var("animated"),record(width=const(width),height=const(height),frameCount=const(frame_count),
            duration=get(var("motion"),"/duration"),native3D=const(True),complete=const(True))),construction=construction,encoded=var("encoded"),
            format_=get(var("encoded"),"/format"),medium="media:animation",alternate_exports=alternates)
    rendered_result=bind(render_values,attach_additional_spatial_formats(namespace,inputs,
        branch(compare("eq",get(var("spatial_alternate"),"/state"),const("available")),
            spatial_result((("glb",get(var("spatial_alternate"),"/artifact")),)),spatial_result()),
        var("same_render_conventional")))
    unresolved_events=native_result("E04",namespace,plan,payload=record(native3D=const(True),complete=const(False),
        status=const("spatial-event-obligations-unresolved")),
        construction=record(scene=var("animated"),mechanicalPlan=var("motion"),mechanicalResult=var("solved"),
            spatialEvents=var("spatial_events"),empiricalAcceptance=const("pending")))
    completed=bind(prepared_values,branch(call("spatial.events.complete",var("spatial_events")),rendered_result,unresolved_events))
    incomplete=native_result("E04",namespace,plan,payload=record(native3D=const(True),complete=const(False),
        status=branch(compare("ne",get(var("candidate"),"/eventAssessment",None),const(None)),
            const("spatial-event-obligations-unresolved"),const("mechanical-frontier-unresolved")),actualCandidate=var("candidate")),
        construction=record(scene=var("scene"),mechanicalPlan=var("motion"),mechanicalResult=var("solved"),
            correction=var("search"),originalRequest=inputs,importedGeometry=var("imported_geometry"),
            sourcePins=get(inputs,"/motionSources",[]),ownedOperations=const(entries),empiricalAcceptance=const("pending")))
    body=bind(values,branch(get(var("candidate"),"/converged"),completed,incomplete))
    return {"schema":"asterion.program/1","numericPolicy":"strict-reference-v1","functions":functions,"body":body}
