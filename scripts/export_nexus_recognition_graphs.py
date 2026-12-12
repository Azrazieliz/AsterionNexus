"""Synchronize E08 unsigned operators only; no permission, labels, originals or weights."""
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
    if not (files / 'asterion/owned/bootstrap_identification.py').is_file():
        parser.error('An approved Files source with initial Identification lowering is required')
    sys.path.insert(0, str(files))
    from asterion.owned.bootstrap_identification import _product, _curriculum, _LIMITS
    from asterion.owned.bootstrap_media import boundary, parameters
    from asterion.owned.contracts import Architecture, canonical
    from asterion.owned.graph_contract import GraphArchitecture

    spec = Architecture('E08', width=8, depth=1, heads=1, latent_channels=4, context_width=8,
                        codec_widths=(8,), vocabulary=264, window=4, memory_slots=2, instances=2,
                        landmarks=2, region_classes=3, input_channels=3)
    profile = dict(id='visual-regions-16', extent=[16, 16], token_capacity=32, context_capacity=32,
                   construction=dict(nodes=2, label_tokens=16))
    source, heads = _product(spec, profile)
    programs, components, stages = _curriculum(spec, profile, source, heads)
    table = parameters(source['parameters'])
    provenance = dict(author='asterion-developed', purpose='initial-owned-acquisition',
                      ownedArchitecture=spec.record(), acquisitionComponents=components,
                      recognitionProfile=profile, parameterNames={k: k.removeprefix('parameter/') for k in table})
    arch = GraphArchitecture('E08', programs, table, {k: boundary('E08', k, g) for k, g in programs.items()},
                             provenance, _LIMITS)
    data = canonical(dict(architecture=arch.record(), stages=stages)) + b'\n'
    dest = root / 'app/src/main/assets/asterion/recognition-graphs-v1.json'
    if args.write:
        dest.write_bytes(data)
    if dest.read_bytes() != data:
        raise SystemExit('E08 operators differ from the selected Files lowering')
    print(sha256(data).hexdigest(), len(data))


if __name__ == '__main__':
    main()
