"""Reproduce E09 topology only. No acquisition, labels, grants or K06 content."""
import argparse
from hashlib import sha256
from pathlib import Path
import sys


def main():
    root = Path(__file__).resolve().parents[1]
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('--files', type=Path, default=root / 'vendor/asterion-format')
    parser.add_argument('--write', action='store_true')
    args = parser.parse_args()
    files = args.files.resolve(strict=True)
    if not (files / 'asterion/owned/bootstrap_creator.py').is_file():
        parser.error('A Files revision with initial Creator lowering is required')
    sys.path.insert(0, str(files))
    from asterion.owned.bootstrap_creator import creator_template
    from asterion.owned.contracts import Architecture, canonical

    variants = [
        ("v1", "nexus.creator.raw.v1", dict(width=4, depth=1, heads=1, codec_widths=(4,),
            latent_channels=2, context_width=4, memory_slots=2)),
        ("v2", "nexus.creator.native-32.v2", dict(width=32, depth=3, heads=4, codec_widths=(8,16),
            latent_channels=8, context_width=32, memory_slots=8)),
        ("v3", "nexus.creator.native-32.v3", dict(width=32, depth=3, heads=4, codec_widths=(8,16),
            latent_channels=8, context_width=32, memory_slots=8)),
        ("v4", "nexus.creator.native-detail.v4", dict(width=64, depth=4, heads=8, codec_widths=(16,32),
            latent_channels=16, context_width=64, memory_slots=16)),
        ("v5", "nexus.creator.native-semantic.v5", dict(width=512, depth=12, heads=8, codec_widths=(32,64,128),
            latent_channels=32, context_width=256, memory_slots=32)),
        ("v6", "nexus.creator.native-construction.v6", dict(width=768, depth=24, heads=12, codec_widths=(64,128,256),
            latent_channels=64, context_width=512, memory_slots=64)),
        ("v7", "nexus.creator.native-frontier.v7", dict(width=1024, depth=32, heads=16, codec_widths=(64,128,256),
            latent_channels=128, context_width=768, memory_slots=128)),
        ("v8", "nexus.creator.native-deep-semantic.v8", dict(width=1536, depth=36, heads=24, codec_widths=(64,128,256),
            latent_channels=128, context_width=1024, memory_slots=128)),
        # Independent construction capacity; keep the exact 1024-wide
        # shared semantic foundation and observed source encoders.
        ("v9", "nexus.creator.native-specialist-foundation.v9", dict(width=2048, depth=44, heads=32, codec_widths=(64,128,256),
            latent_channels=128, context_width=1024, memory_slots=128)),
        ("v10", "nexus.creator.native-studio-construction.v10", dict(width=3072, depth=48, heads=48, codec_widths=(64,128,256),
            latent_channels=128, context_width=1024, memory_slots=128)),
    ]
    for version, identity, dimensions in variants:
        spec = Architecture('E09', input_channels=4, vocabulary=264, window=4,
                            sample_rate=8000, **dimensions)
        # Numerical lab evidence keeps the existing exact source extents.
        # The new topology raises representational capacity and retains the
        # complete dynamic context/target windows. No learned weights.
        # These are native observation windows, not source or output limits.
        # Older exact signed lessons keep their original eight-pixel layout.
        side, samples = (64, 2048) if version in ('v4','v5','v6','v7','v8','v9','v10') else (8, 256)
        profile = dict(id=identity, context_capacity=96, token_capacity=256,
                       observation_profiles=dict(image=dict(source_extent=[4, side, side]),
                           audio=dict(source_extent=[2, samples]), video=dict(source_extent=[4, 4, side, side]),
                           geometry=dict(construction_profile=dict(nodes=4, label_tokens=16)), text={}))
        if version in ('v3','v4','v5','v6','v7','v8','v9','v10'):
            profile['induction_obligation_width'] = 4
        template = creator_template(spec, profile,exact_resources=version in ('v5','v6','v7','v8','v9','v10'))
        if (set(template) != {'architecture', 'stages'} or
                set(template['architecture']['source']) != {'author', 'purpose', 'ownedArchitecture',
                    'acquisitionComponents', 'parameterNames', 'creatorProfile'} or
                [r['entry'] for r in template['stages']] != ['native-construction', 'operator-induction',
                    'source-image', 'source-audio', 'source-video', 'source-geometry', 'source-text', 'architecture-synthesis']):
            raise SystemExit('Not a bare eight-stage Creator template')
        data = canonical(template) + b'\n'
        dest = root / f'app/src/main/assets/asterion/creator-graphs-{version}.json'
        if args.write:
            dest.write_bytes(data)
        if data != dest.read_bytes():
            raise SystemExit(f'Creator {version} template differs from Files')
        from math import prod
        architecture=template['architecture']
        bank=sum(prod(slot['shape']) for slot in architecture['parameters'].values())
        active=max(sum(prod(slot['shape']) for slot in graph['parameters'].values()) for graph in architecture['programs'].values())
        print(version, sha256(data).hexdigest(), len(data),'bank',bank,'largest graph weights',active)


if __name__ == '__main__':
    main()
