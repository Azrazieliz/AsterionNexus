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

    profiles = [
        ('v1',8,1,1,8,False),
        ('v2',256,8,8,128,True),
        ('v3',768,16,12,256,True),
        ('v4',1024,24,16,512,True),
        ('v5',1280,32,20,768,True),
        ('v6',1536,40,24,1024,True),
        ('v7',2048,44,32,1024,True),
    ]
    for version,width,depth,heads,ctx,exact in profiles:
        spec = Architecture('E07', width=width, depth=depth, heads=heads, context_width=ctx, vocabulary=264,
                            latent_channels=2, codec_widths=(4,), window=4, memory_slots=2, sample_rate=8000)
        template = writing_template(spec, context=256, tokens=256, request_context=2944, request_tokens=256,
                                    exact_resources=exact)
        if set(template) != {'architecture', 'stages'} or set(template['architecture']['source']) != {
                'author', 'purpose', 'ownedArchitecture', 'acquisitionComponents', 'parameterNames'}:
            raise SystemExit('Not a bare architecture template')
        data = canonical(template) + b'\n'
        dest = root / f'app/src/main/assets/asterion/writing-graphs-{version}.json'
        if args.write:
            dest.write_bytes(data)
        if dest.read_bytes() != data:
            raise SystemExit(f'E07 {version} operators differ from the selected Files lowering')
        from math import prod
        architecture=template['architecture']
        bank=sum(prod(slot['shape']) for slot in architecture['parameters'].values())
        active=max(sum(prod(slot['shape']) for slot in graph['parameters'].values()) for graph in architecture['programs'].values())
        print(version,sha256(data).hexdigest(),len(data),'bank',bank,'largest graph weights',active)


if __name__ == '__main__':
    main()
