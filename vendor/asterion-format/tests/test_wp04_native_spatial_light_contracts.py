"""Future source check for the real E04 decoder's native optical controls."""
from collections import defaultdict

from asterion.owned.executable_providers import spatial_schema
from asterion.owned.motion_native import mechanical_schema
from asterion.owned.structured import validate


def test_native_spatial_decoder_accepts_optional_emission_and_rgb_interfaces_without_defaults():
    limits = defaultdict(lambda: 16, label_bytes=128)
    material = spatial_schema(limits)["properties"]["materials"]["items"]
    ordinary = {"id": "panel", "base_color": [1, 1, 1, 1], "metallic": 0,
                "roughness": 1, "native_controls": [0] * 6}
    assert validate(ordinary, material)
    optical = dict(ordinary, emissive=[0.25, 0.5, 0.125], doubleSided=False,
                   nativeRayTransmission={"schema": "asterion.native-rgb-surface-light-transmission/1",
                                          "linearRGB": [0.5, 0.25, 1]})
    assert validate(optical, material)
    assert validate(dict(ordinary, nativeDiffuseReflectance={
        "schema": "asterion.native-lambertian-reflectance/1","linearRGB": [0.5, 0.25, 0.125],
    }), material)
    optical["nativeRayTransmission"]["linearRGB"][0] = 2
    assert not validate(optical, material)


def test_native_spatial_mechanics_view_can_request_emitters_under_the_explicit_hemisphere_contract():
    limits = defaultdict(lambda: 16, label_bytes=128)
    lighting = mechanical_schema(limits)["properties"]["view"]["properties"]["lighting"]
    shadow = lighting["properties"]["directionalShadow"]
    source = {"schema": "asterion.native-directional-hard-shadow/1", "maximumRays": 16,
              "maximumIntersectionsPerRay": 4, "surfaceBiasMetres": 0.00001}
    assert validate(source, shadow)
    assert validate({**source, "includeEmissiveSurfaces": True, "diffuseReflectionSamples": 4, "diffuseEnvironment": {
        "schema": "asterion.native-cosine-sampled-diffuse-environment/1", "worldUp": [0, 0, 1],
        "skyRadiance": [0, 0, 0], "groundRadiance": [0, 0, 0], "samples": 16,
    }}, shadow)
    assert not validate({**source, "includeEmissiveSurfaces": "true"}, shadow)
