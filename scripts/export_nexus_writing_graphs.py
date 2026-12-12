"""Reproduce Nexus's E07 symbolic operators from an approved Files source tree.

This is source synchronization, not part of an Android build or execution.
Only unsigned graph descriptions may cross this boundary. Study texts, owner
approval, samples, seed, optimizer schedule and weights are not build assets.
"""
import argparse
from hashlib import sha256
from pathlib import Path
import sys


def main():
    root = Path(__file__).resolve().parents[1]
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('--files', type=Path, default=root / 'vendor/asterion-format')
    parser.add_argument('--write', action='store_true', help='regenerate the tracked topology instead of comparing')
    args = parser.parse_args()
    files = args.files.resolve(strict=True)
    if not (files / 'asterion/owned/bootstrap_writing.py').is_file():
        parser.error('A Files revision with initial Writing lowering is required')
    sys.path.insert(0, str(files))
    from asterion.owned.bootstrap_writing import writing_template
    from asterion.owned.contracts import Architecture, canonical

    # Bounded initial phone profile. The width/context pair keeps every
    # actual resolver edge under the unchanged native 4 Mi-element limit.
    spec = Architecture('E07', width=8, depth=1, heads=1, context_width=8, vocabulary=264,
                        latent_channels=2, codec_widths=(4,), window=4, memory_slots=2, sample_rate=8000)
    template = writing_template(spec, context=256, tokens=256, request_context=2944, request_tokens=256)
    if set(template) != {'architecture', 'stages'} or set(template['architecture']['source']) != {
            'author', 'purpose', 'ownedArchitecture', 'acquisitionComponents', 'parameterNames'}:
        raise SystemExit('Not a bare architecture template')
    data = canonical(template) + b'\n'
    dest = root / 'app/src/main/assets/asterion/writing-graphs-v1.json'
    if args.write:
        dest.write_bytes(data)
    if dest.read_bytes() != data:
        raise SystemExit('E07 operators differ from the selected Files lowering')
    print(sha256(data).hexdigest(), len(data))


if __name__ == '__main__':
    main()
