"""Generate only the E06 symbolic graph from the selected Files checkout.

No recording, inventory, annotation, acquisition grant, schedule, trainable
value or speaker is supplied to the lowerer as part of this source export.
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
    parser.add_argument('--profile', choices=('legacy', 'library48k'), default='legacy')
    args = parser.parse_args()
    files = args.files.resolve(strict=True)
    if not (files / 'asterion/owned/bootstrap_voice.py').is_file():
        parser.error('A Files revision with initial Voice lowering is required')
    sys.path.insert(0, str(files))
    from asterion.owned.bootstrap_voice import voice_template
    from asterion.owned.contracts import Architecture, canonical

    # Short 192 ms stereo windows, four phone positions. Speech supervision
    # retains an exact original + paired transcript; singing additionally
    # uses literal score/alignment and sample-clock-bound controls.
    if args.profile == 'legacy':
        spec = Architecture('E06', width=4, depth=1, heads=1, latent_channels=2, context_width=4,
                            codec_widths=(4,), vocabulary=264, window=4, region_classes=3, sample_rate=8000)
        profile = dict(id='nexus.voice.stereo.v1', extent=[1536], phone_capacity=4, token_capacity=384,
                       context_capacity=512, maximum_source_bytes=8192, steps=1, maximum_steps=2)
        template = voice_template(spec, profile)
        asset = 'voice-graphs-v1.json'
    else:
        # Same real mono 48 kHz codec and acoustic-context parameter shapes as
        # the incremental Library acoustic component. The one-second working
        # extent is the topology's observation window, not a product duration.
        spec = Architecture('E06', width=16, depth=1, heads=2, latent_channels=4, context_width=8,
                            codec_widths=(8,), vocabulary=264, window=256, region_classes=256,
                            input_channels=1, sample_rate=48000)
        profile = dict(id='nexus.voice.library48k.v2', extent=[48000], phone_capacity=32, token_capacity=1024,
                       context_capacity=2048, maximum_source_bytes=96044, steps=16, maximum_steps=1 << 20)
        limits = dict(maximum_nodes=4096, maximum_parameters=4096,
                      maximum_tensor_elements=1 << 22, maximum_total_elements=64 << 20)
        profile['graph_limits'] = limits
        template = voice_template(spec, profile, limits=limits)
        asset = 'voice-graphs-library48k-v2.json'
    if set(template) != {'architecture', 'stages'} or set(template['architecture']['source']) != {
            'author', 'purpose', 'ownedArchitecture', 'acquisitionComponents', 'parameterNames', 'voiceProfile'}:
        raise SystemExit('Not a bare E06 template')
    stages = [row['corpus'] for row in template['stages']]
    if stages != ['phonology', 'singing-score', 'singing-alignment', 'vocal-identity-construction',
                  'speech-transcription', 'acoustic-alignment', 'performance', 'waveform-codec', 'waveform-flow']:
        raise SystemExit('Unexpected Voice curriculum')
    data = canonical(template) + b'\n'
    dest = root / 'app/src/main/assets/asterion' / asset
    if args.write:
        dest.write_bytes(data)
    if dest.read_bytes() != data:
        raise SystemExit('E06 operators differ from the selected Files lowering')
    print(sha256(data).hexdigest(), len(data))


if __name__ == '__main__':
    main()
