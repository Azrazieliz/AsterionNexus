"""Private, disposable JNI check: neutral 8x6 image; no identity labels, user data or grants."""
from pathlib import Path
from tempfile import TemporaryDirectory
import os
import shutil
import subprocess
import sys
import numpy as np

from initial_resolver_binding_smoke import field, materialize, NATIVE
from test_bootstrap_identification import selected, identification_proposal, identification_sample, picture


def encode(s):
    return [v + 8 for v in s.encode('ascii')]


def samples(pixels, digest):
    rgb = np.asarray(pixels, dtype='<f4').transpose(2, 0, 1)[None]
    picture = field(rgb / np.float32(127.5) - np.float32(1))
    red = (rgb[0, 0, ::2, ::2] == 210).astype('<f4')
    blue = (rgb[0, 2, ::2, ::2] == 215).astype('<f4')
    masks = np.stack([red, blue])[None]
    positions = np.asarray([[[[0, 0], [.5, 2/3]], [[.5, 1/3], [1, 1]]]])
    # Two synthetic overlapping depth planes, ground truth in scene units.
    # Only the red query has an independent knownness measurement.
    boxes = positions.reshape(1, 2, 4)
    region = dict(masks=field(masks), mask_valid=field(np.ones_like(masks)), classes=field([[0, 1]], index=True),
                  knownness=field([[1, 0]]), knownness_valid=field([[1, 0]]),
                  boxes=field(boxes), boxes_valid=field(np.ones_like(boxes)),
                  box_variance=field(np.zeros_like(boxes)), positions=field(positions),
                  positions_valid=field(np.ones_like(positions)), visibility=field(np.ones((1, 2, 2, 1))),
                  visibility_valid=field(np.ones((1, 2, 2, 1))), inverse_depth=field([[red + blue * .5]]),
                  depth_valid=field([[red + blue]]), depth_variance=field([[np.zeros_like(red)]]))
    yield dict(stage='stage-0', evidence=[digest],
               fields=dict(region, image=picture, brief_tokens=field([encode('regions?')], index=True)))
    for i, (prompt, response) in enumerate([('corners?', 'R0:B1'), ('left', 'red L'), ('rght', 'blu R')], 1):
        extra = {}
        if i == 2:
            extra['condition_tokens'] = field([encode('hue?')], index=True)
        if i == 3:
            extra['prior_tokens'] = field([encode('red?')], index=True)
        fields = dict(image=picture, brief_tokens=field([encode(prompt)], index=True),
                      tokens=field([[1, *encode(response)]], index=True),
                      targets=field([[*encode(response), 2]], index=True),
                      labels=field([[encode('red '), encode('blue')]], index=True),
                      fields=field(np.pad(boxes, ((0, 0), (0, 0), (0, 12)))),
                      adjacency=field([[[.75, .25], [.25, .75]]]), valid=field([[1, 1]]), **extra)
        yield dict(stage=f'stage-{i}', evidence=[digest], fields=fields)


def prepare(root, *, check_source):
    spec, profile, assets, args, pixels = selected()
    digest = next(iter(assets['initialRecognition']))
    proposal = identification_proposal(spec, profile, assets, **args)
    observed = list(samples(pixels, digest))
    if check_source:
        raw, _ = picture()
        for i, stage in enumerate(proposal['acquisition']['stages']):
            labels = observed[i]['fields']
            del labels['image']
            observed[i] = identification_sample(proposal, stage['entry'], raw, labels,
                                                approval_binding=args['approval_binding'])
    jobs = [materialize(root, 'E08', proposal, [digest], observed)]
    if check_source:
        changed = observed
        changed[0]['fields']['image'] = next(samples(pixels, digest))['fields']['image']
        changed[0]['fields']['image']['values'][0] = 0.1
        jobs.append(materialize(root, 'E08', proposal, [digest], changed))
    return jobs


def main():
    if len(sys.argv) not in (3, 4) or (len(sys.argv) == 4 and sys.argv[3] != '--kernels-only'):
        raise SystemExit('Pass integrated JNI directory and org.json host jar [--kernels-only]')
    library, jar = map(lambda value: Path(value).resolve(strict=True), sys.argv[1:3])
    with TemporaryDirectory(prefix='recognition-engineering-') as tmp:
        root = Path(tmp).resolve()
        jobs = prepare(root, check_source=len(sys.argv) == 3)
        javac = ['javac'] if shutil.which('javac') else ['java', '-m', 'jdk.compiler/com.sun.tools.javac.Main']
        subprocess.run([*javac, '-source', '8', '-target', '8', '-classpath', jar, '-d', root,
                        NATIVE / 'android/src/org/asterion/runtime/InitialAcquisition.java',
                        NATIVE / 'qa/InitialRecognitionSmoke.java'], check=True)
        subprocess.run(['java', '-Xmx220m', f'-Djava.library.path={library}', '-cp', f'{root}{os.pathsep}{jar}',
                        'InitialRecognitionSmoke', '--synthetic', *jobs], check=True)


if __name__ == '__main__':
    main()
