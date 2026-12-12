"""Reproduce the two unsigned spatial intake topologies. No data or weights."""
import argparse
from hashlib import sha256
from pathlib import Path
import sys


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('--files', type=Path, required=True)
    parser.add_argument('--write', action='store_true')
    args = parser.parse_args()
    sys.path.insert(0, str(args.files.resolve(strict=True)))
    from asterion.owned.bootstrap_geometry import geometry_template
    from asterion.owned.bootstrap_animation import animation_template
    from asterion.owned.contracts import Architecture, canonical

    solid = dict(maximumSources=2, maximumDepthPixels=256, maximumSamples=512, maximumComponents=64,
        maximumCells=4096, maximumNodes=8192, maximumTetrahedra=24576, maximumNonzeros=262144,
        maximumStencil=64, maximumVertices=4096, maximumFaces=8192, maximumPairChecks=65536,
        maximumSupportLeaves=4096, maximumFreeCells=4096, maximumDepth=8, minimumDepth=1,
        maximumBalancePasses=16, maximumIterations=256, maximumLevels=8, smoothingSweeps=4, coarseSweeps=16,
        maximumLabelBytes=2048, holdoutStride=4, minimumFittingSamples=3, minimumHeldoutSamples=0,
        isovalue=.5, screeningWeight=1., normalSupportScale=2., resolutionSigmaScale=2., normalFieldScale=1.,
        relativeResidualTolerance=.001, absoluteResidualTolerance=.0001, maximumFitPotentialRms=.05,
        maximumHeldoutPotentialRms=.05, minimumConfidence=.1, minimumFacingCosine=.01, maximumRelativeDepthJump=.2,
        minimumPositiveDepth=.00001, minimumDoubleArea=.000001, cameraRankTolerance=.000001,
        barycentricTolerance=.000001, freeSpaceSigmaMargin=3., maximumNormalizedSigma=.2,
        minimumIsovalueSeparation=.001, minimumComponentVolume=.000001, requireExplicitDepthPartition=True)
    for code, name, template in [('E03', 'geometry', geometry_template), ('E04', 'animation', animation_template)]:
        spec = Architecture(code, width=8, depth=1, heads=1, codec_widths=(8,), input_channels=4,
                            latent_channels=4, context_width=8, vocabulary=264, window=4, memory_slots=2)
        profile = dict(id='nexus.' + name + '.v1', context_capacity=48, token_capacity=96,
                       construction=dict(nodes=4, label_tokens=16))
        if code == 'E03':
            profile.update(vertex_capacity=8, joint_capacity=4, solid_reconstruction=solid,
                texture=dict(height=16, width=16, steps=2, maximum_steps=4),
                references=dict(extent=[16,16], maximum_views=1), depth_conditioning=dict(extent=[16,16]))
        else:
            profile.update(extent=[8,16,16], steps=2, maximum_steps=4)
        obj = template(spec, profile)
        if set(obj) != {'architecture', 'stages'} or set(obj['architecture']['source']) != {
                'author', 'purpose', 'ownedArchitecture', 'acquisitionComponents', 'parameterNames', name + 'Profile'}:
            raise SystemExit('Not a bare architecture template')
        raw = canonical(obj) + b'\n'
        asset = Path(__file__).resolve().parents[1] / 'app/src/main/assets/asterion' / (name + '-graphs-v1.json')
        if args.write:
            asset.write_bytes(raw)
        if asset.read_bytes() != raw:
            raise SystemExit(f'{code} differs from selected native topology')
        print(code, sha256(raw).hexdigest(), len(raw))


if __name__ == '__main__':
    main()
