"""Generate/check host-only, unsigned visual operators from an isolated Files tree.

There are no models, samples, original bytes, tokenizer, approval, or
instructions to train in these fixtures. No APK asset is installed.
"""
import argparse
from hashlib import sha256
from pathlib import Path
import sys


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('--files', type=Path, required=True)
    parser.add_argument('--write', action='store_true')
    args = parser.parse_args()
    root = Path(__file__).resolve().parents[1]
    files = args.files.resolve(strict=True)
    if not (files / 'asterion/owned/bootstrap_image.py').is_file():
        parser.error('An approved Files source with initial image operators is required')
    sys.path.insert(0, str(files))
    from asterion.owned.bootstrap_image import image_template, radiometric_template
    from asterion.owned.contracts import Architecture, canonical

    for role, name, template in [('E01', 'image', image_template),
                                 ('E02', 'radiometric', radiometric_template)]:
        spec = Architecture(role, width=8, depth=1, heads=1, codec_widths=(8,), input_channels=4,
                            latent_channels=4, context_width=8, vocabulary=264 if role == 'E01' else 768,
                            window=4, memory_slots=2)
        profile = dict(id='visual-rgba-16', extent=[16, 16], context_capacity=48,
                       token_capacity=160, construction=dict(nodes=16, label_tokens=128),
                       steps=8, maximum_steps=16)
        if role == 'E02':
            profile['physical'] = dict(spectralCount=3, inverse=dict(maximumViews=3, tokenCapacity=256))
        obj = template(spec, profile)
        if set(obj) != {'architecture', 'stages'} or set(obj['architecture']['source']) != {
                'author', 'purpose', 'ownedArchitecture', 'acquisitionComponents', 'parameterNames', 'imageProfile'}:
            raise SystemExit('Not a bare architecture template')
        data = canonical(obj) + b'\n'
        dest = root / 'app/src/test/resources/asterion' / (name + '-graphs-v1.json')
        if args.write:
            dest.parent.mkdir(parents=True, exist_ok=True)
            dest.write_bytes(data)
        if dest.read_bytes() != data:
            raise SystemExit(f'{role} host operators differ from the selected Files lowering')
        print(role, sha256(data).hexdigest(), len(data))


if __name__ == '__main__':
    main()
