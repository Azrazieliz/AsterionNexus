"""Reproduce the E05 topology without any observations, weights or authority.

Source-time synchronization only. Android does not import Python, checkpoints,
selection manifests or a network service to construct an acquisition request.
"""
import argparse
from hashlib import sha256
from pathlib import Path
import sys


def main():
    root = Path(__file__).resolve().parents[1]
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('--files', type=Path, default=root / 'vendor/asterion-format')
    parser.add_argument('--write', action='store_true', help='regenerate the tracked topology')
    args = parser.parse_args()
    files = args.files.resolve(strict=True)
    if not (files / 'asterion/owned/bootstrap_sound.py').is_file():
        parser.error('A Files revision with initial Sound lowering is required')
    sys.path.insert(0, str(files))
    from asterion.owned.bootstrap_sound import sound_template
    from asterion.owned.contracts import Architecture, canonical

    # Whole 128-ms stereo study windows; no cropping or resampling at enrollment.
    spec = Architecture('E05', width=8, depth=1, heads=1, context_width=8, vocabulary=264,
                        latent_channels=2, codec_widths=(4, 8, 8), window=4, memory_slots=2, sample_rate=16000)
    profile = dict(id='nexus.sound.stereo.v1', extent=[2048], context_capacity=96, token_capacity=128,
                   construction=dict(nodes=4, label_tokens=160, maximum_depth=1), steps=2, maximum_steps=4,
                   long_form=dict(prefixSamples=512, formTokenCapacity=96))
    template = sound_template(spec, profile)
    if set(template) != {'architecture', 'stages'} or set(template['architecture']['source']) != {
            'author', 'purpose', 'ownedArchitecture', 'acquisitionComponents', 'parameterNames', 'soundProfile'}:
        raise SystemExit('Not a bare E05 template')
    data = canonical(template) + b'\n'
    dest = root / 'app/src/main/assets/asterion/sound-graphs-v1.json'
    if args.write:
        dest.write_bytes(data)
    if dest.read_bytes() != data:
        raise SystemExit('E05 operators differ from the selected Files lowering')
    print(sha256(data).hexdigest(), len(data))


if __name__ == '__main__':
    main()
