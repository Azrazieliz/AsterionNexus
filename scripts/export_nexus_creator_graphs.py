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

    spec = Architecture('E09', width=4, depth=1, heads=1, codec_widths=(4,), input_channels=4,
                        latent_channels=2, context_width=4, vocabulary=264, window=4,
                        memory_slots=2, sample_rate=8000)
    profile = dict(id='nexus.creator.raw.v1', context_capacity=96, token_capacity=256,
                   observation_profiles=dict(image=dict(source_extent=[4, 8, 8]),
                       audio=dict(source_extent=[2, 256]), video=dict(source_extent=[4, 4, 8, 8]),
                       geometry=dict(construction_profile=dict(nodes=4, label_tokens=16)), text={}))
    template = creator_template(spec, profile)
    if (set(template) != {'architecture', 'stages'} or
            set(template['architecture']['source']) != {'author', 'purpose', 'ownedArchitecture',
                'acquisitionComponents', 'parameterNames', 'creatorProfile'} or
            [r['entry'] for r in template['stages']] != ['native-construction', 'operator-induction',
                'source-image', 'source-audio', 'source-video', 'source-geometry', 'source-text', 'architecture-synthesis']):
        raise SystemExit('Not a bare eight-stage Creator template')
    data = canonical(template) + b'\n'
    dest = root / 'app/src/main/assets/asterion/creator-graphs-v1.json'
    if args.write:
        dest.write_bytes(data)
    if data != dest.read_bytes():
        raise SystemExit('Creator template differs from Files')
    print(sha256(data).hexdigest(), len(data))


if __name__ == '__main__':
    main()
