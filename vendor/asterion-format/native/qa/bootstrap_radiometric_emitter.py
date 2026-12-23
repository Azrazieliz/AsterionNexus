"""Reproduce the two native E02 value grammars, without source answers.

Use the same physical scene, camera, optics and inverse hypothesis grammar
as the calibrated route. These schemas are for *proposals*. No fabricated
wavelengths, observations, calibration, fitting controls or quality gates.
"""
import json
from pathlib import Path
import sys

ROOT = Path(__file__).resolve().parents[2]
sys.path.insert(0, str(ROOT))
from asterion.owned.radiance_native import physical_schema
from asterion.owned.radiance_inverse_native import inverse_proposal_schema


def schemas(spectral_count, views):
    # Upper structural limits of a V2 tensor. Actual resource use is bounded
    # more tightly by signed token extents, grammar, memory and work grants.
    limits = dict.fromkeys(('objects', 'materials', 'media', 'triangles', 'point_lights',
        'lens_iterations', 'evidence_bytes', 'evidence_roots', 'unobserved_regions', 'textures',
        'texture_width', 'texture_height', 'texture_channels', 'texture_values', 'uv_sets',
        'volume_dimension', 'volume_values', 'motion_keys'), 1 << 20)
    inverse = dict.fromkeys(('maximumParameters', 'maximumDirections', 'maximumTargets',
        'maximumConstraints', 'maximumConstraintTerms', 'maximumPathBytes'), 1 << 20)
    inverse['maximumViews'] = views
    return {'physical-scene': physical_schema(limits, spectral_count),
            'inverse-hypotheses': inverse_proposal_schema(inverse, limits, spectral_count)}


def compiled():
    # Keep only extents as relocations, never caller-provided schemas.
    # Comparing two ordinary instantiations avoids magic sentinel values.
    def bind(a, b):
        if isinstance(a, dict):
            assert a.keys() == b.keys()
            return {k: bind(a[k], b[k]) for k in a}
        if isinstance(a, list):
            return [bind(x, y) for x, y in zip(a, b, strict=True)]
        if a == b:
            return a
        return {(3, 5): '@spectrum', (24, 40): '@volumeFloor', (4, 7): '@views'}[a, b]
    templates = bind(schemas(3, 4), schemas(5, 7))
    return (json.dumps(templates, sort_keys=True, separators=(',', ':')) + '\n').encode()


if __name__ == '__main__':
    path = ROOT / 'native/src/bootstrap_radiometric.json'
    if sys.argv[1:] == ['--write']:
        path.write_bytes(compiled())
    elif sys.argv[1:] or path.read_bytes() != compiled():
        raise SystemExit('Regenerate checked-in E02 native proposal grammars using --write')
    else:
        print('PASS exact bounded E02 native scene and inverse hypothesis grammars')
