"""Private paired E02 acquisition, lowering and host-reopen regression.

One generated chart, three PNGs and two generated construction labels. The
test exercises the owned radiometric heads and original-reading controllers
through a signed private host session (not the small standalone parser);
it is not evidence of physical calibration, visual quality or publication.

Run: python3 native/qa/initial_radiometric_genesis_smoke.py <.so> <org.json.jar> [--verify]
"""
from copy import deepcopy
from hashlib import sha256
import json
from pathlib import Path
import sys

import numpy as np

from initial_image_genesis_smoke import confirm_visual, exercise_visual, run
from initial_image_smoke import field
from initial_radiometric_smoke import chart, fixture, observation
from asterion.owned.bootstrap_image import verify_radiometric_proposal
from asterion.owned.contracts import canonical
from asterion.store import Fault


def confirm(target, resolver, plan_bytes, packed):
    from bootstrap_radiometric_emitter import schemas
    from bootstrap_radiometric_proposals import proposal
    left = json.loads((target.parent / 'request.json').read_bytes())
    source = left['proposal']['architecture']['source']
    heads = verify_radiometric_proposal(left['proposal'], approval_binding=source['approvalBinding'])
    assert len(heads) == 10
    physical, inverse = chart()
    dim = deepcopy(physical)
    dim['scene']['materials'][0]['emissionRadiance'][0] = .08
    raw = {canonical(physical), canonical(inverse)}
    raw.update(bytes.fromhex(observation(document, exposure)[0]['bytes'])
               for document, exposure in [(dim, 1), (physical, 1), (physical, 1.5)])
    assert len(raw) == 5
    plan = confirm_visual(target, resolver, plan_bytes, packed, domain='E02', original=raw, heads=heads,
                          extra=('propose/physical-scene', 'propose/inverse-hypotheses'))
    exports = plan['exports']
    records = plan['records']

    def program(name):
        mid = exports[name]['object']
        pid = records['mechanisms'][mid]['payload']['program']
        return records['objects'][pid]['payload']

    for head, grammar in schemas(3, 3).items():
        learned = program('owned/neutral/' + head)
        assert learned['schema'] == grammar
        views = 3 if head == 'inverse-hypotheses' else 1
        extent = 10 + 4 * views
        refs = {k: exports['owned/neutral/' + k]['object'] for k in ('context', 'physical-source', head)}
        symbols = dict(refs, owner=plan['namespace'], views=views, height=4, width=4, channels=4, cells=4,
                       featureValues=16, contextShape=[1, extent, 4], maskShape=[1, 1, 1, extent],
                       padNodes=2, padValues=8)

        def relocate(term):
            if isinstance(term, dict):
                return {k: relocate(v) for k, v in term.items()}
            if isinstance(term, list):
                return [relocate(v) for v in term]
            return symbols[term[1:]] if isinstance(term, str) and term.startswith('@') else term

        name = 'propose/' + head
        assert program(name) == relocate(proposal(views > 1))
        roots = exports[name]['closureRoots']
        assert len(roots) == 4 and all(r['table'] == 'mechanisms' for r in roots)
        assert {r['id'] for r in roots} == set(refs.values()) | {exports[name]['object']}
    return plan


def exercise(handle, request, spans, plan, limits, revision):
    exercise_visual(handle, request, spans, plan, limits, revision)
    prefix = 'owned/neutral/'
    resources = {r['payload']['sha256']: i for i, r in plan['records']['objects'].items()
                 if r['type'] == 'native:resource'}

    def invoke(operation, **args):
        reply = handle.request(dict(method='nativeInvoke', operation=operation, inputs=args,
                                    budget=limits, revision=revision, seed=[0] * 32))
        assert not reply['acquisitionGranted'] and reply['receipt']['calls']
        assert reply['mechanism'] == plan['exports'][operation]['object'] and reply['revision'] == revision
        return reply['result']

    def fit(digest):
        return dict(partition='fit', sourceSha256=digest, source=dict(
            namespace=plan['namespace'], revision=revision, object=resources[digest]))

    # Compare against a separately assembled context. Use the mathematical
    # chart, not retraining inputs, for the direct encoder reference.
    physical, _ = chart()
    brief = invoke(prefix + 'context', text='light')
    originals, encodings = [], []
    for exposure in (1, 1.5):
        original, pixels = observation(physical, exposure)
        samples = np.rint((pixels.astype('f8') + 1) * 127.5) / 127.5 - 1
        encoded = invoke(prefix + 'physical-source', media=field(samples))['outputs']['context']
        assert encoded['shape'] == [1, 4, 4] and np.isfinite(encoded['values']).all()
        originals.append(fit(original['sha256']))
        encodings.append(encoded['values'])
    assert encodings[0] != encodings[1]
    direct, bright = originals
    for head, indices in [('physical-scene', [0]), ('inverse-hypotheses', [0, None, 1])]:
        views, pins = [], []
        context = brief['context']['values'] + [0] * 8
        mask = brief['mask']['values'] + [0] * 2
        for index in indices:
            view = None if index is None else originals[index]
            views.append(view)
            pins.append(None if view is None else dict(view['source'], sha256=view['sourceSha256']))
            context.extend([0] * 16 if index is None else encodings[index])
            mask.extend([int(index is not None)] * 4)
        raw = invoke(prefix + head, context_tensor=dict(shape=[1, len(mask), 4], values=context),
                     context_mask=dict(shape=[1, 1, 1, len(mask)], values=mask))
        assert raw['complete'] is not raw['bounded_search']['truncated']
        if head == 'inverse-hypotheses':
            raw['values'] = [v for v in raw['values'] if all(
                len(v['value']['native'][k]) == 2 for k in ('cameras', 'exposures'))]
        candidate = invoke('propose/' + head, instruction='light', originals=views)
        assert candidate == dict(raw, sources=pins, independentAcceptance='pending', calibration='not-performed')
        print('PASS', head, 'observed context, source pins and native decoder replay; complete:',
              candidate['complete'], 'alternatives:', len(candidate['values']))

    # Never substitute a fit descriptor, use a sealed view, treat the JSON
    # training answer as a photograph or silently shrink an overfull bank.
    other = fit(sha256(canonical(physical)).hexdigest())
    stale = dict(direct, source=dict(direct['source'], revision='0' * 64))
    bad = [[], [direct], [direct, direct], [direct, None, bright, None],
           [dict(direct, partition='held-out'), bright], [dict(direct, sourceSha256='0' * 64), bright],
           [other, bright], [stale, bright]]
    for views in bad:
        try:
            invoke('propose/inverse-hypotheses', instruction='light', originals=views)
        except Fault as error:
            assert ('E_UNAVAILABLE' if views[0:1] == [stale] else 'E_PREDICATE') in str(error), error
        else:
            raise AssertionError('Invalid source bank accepted')
    print('PASS', len(bad), 'missing, altered, stale, duplicate, non-image, sealed or overfull bank refusals')


if __name__ == '__main__':
    if len(sys.argv) not in (3, 4) or sys.argv[3:] not in ([], ['--verify']):
        raise SystemExit('Pass <libasterion_store.so> <org.json.jar> [--verify]')
    binary, jar = (Path(arg).resolve(strict=True) for arg in sys.argv[1:3])
    run(binary, jar, fixture(), bool(sys.argv[3:]), confirm, exercise, 10, live_session=True)
