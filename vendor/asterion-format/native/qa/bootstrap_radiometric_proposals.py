"""Private E02 direct and inverse proposal controllers.

Only registered fit observations enter the learned feature bank. The result
is an unaccepted bounded *proposal*, not an image, a sensor calibration,
a verified fit, or authority to learn from the supplied original.
"""
from pathlib import Path
import json
import sys

ROOT = Path(__file__).resolve().parents[2]
sys.path.insert(0, str(ROOT))
from asterion.owned.construction_native import and_, flat, range_
from asterion.owned.production_native import bounded_image_projection, length, native_invocation, scoped_request
from asterion.owned.resolver_native import (at, bind, branch, compare, concat, const, filter_, get, map_,
                                            record, require, unique, var)


def proposal(inverse):
    entry = 'inverse-hypotheses' if inverse else 'physical-scene'
    source = {'op': 'input', 'path': '/originals'}
    instruction = {'op': 'input', 'path': '/instruction'}

    def invoke(key, **args):
        return get(native_invocation('@owner', '@' + key, record(**args)), '/result')

    def fill(count, value=0):
        return map_(range_(const('@' + count)), 'cell', const(value))

    def fields(name, padding):
        return record(shape=const('@' + name + 'Shape'),
                      values=concat(get(var('brief'), '/' + name + '/values'), fill(padding),
                                    flat(map_(var('bank'), 'view', get(var('view'), '/' + name)))))

    # Check partition and duplicate claims before conditioning a single
    # source. An explicitly vacant slot is preserved at exactly its index.
    view = var('view')
    fit = var('fit')
    handle = get(view, '/source')
    declared = get(view, '/sourceSha256')
    proper = and_(compare('eq', get(view, '/partition'), const('fit')),
                  compare('eq', length(declared), const(64)))
    # Bind the actual short-lived resource pin, not a path or a caller's
    # claimed projection. The router also checks lease and revision.
    info_query = {'op': 'native.query', 'request': scoped_request(
        handle, operation=const('resourceInfo'), id=get(handle, '/object'))}
    available = and_(compare('eq', get(var('info'), '/namespace'), get(handle, '/namespace')),
        compare('ne', get(var('info'), '/revision'), const('self')),
        compare('eq', get(var('info'), '/info/sha256'), declared),
        compare('in', get(var('info'), '/info/mime'), const(['image/png', 'image/jpeg', 'image/webp'])))
    plan = dict(extent=['@height', '@width'], source_conditioning_channels='@channels',
                maximum_source_pixels=1 << 24, maximum_source_bytes=(1 << 19) - 1)
    observed = bind([
        ('info', info_query),
        ('projected', require(available, bounded_image_projection(handle, plan, full_sample_precision=True),
                              'e02-source-pin-mismatch')),
        ('encoded', require(compare('eq', get(var('projected'), '/sourceSha256'), declared),
                            get(invoke('physical-source', media=get(var('projected'), '/pixels')),
                                '/outputs/context/values'), 'e02-original-sha-mismatch')),
    ], record(context=var('encoded'), mask=fill('cells', 1),
              pin=record(namespace=get(var('info'), '/namespace'), revision=get(var('info'), '/revision'),
                         object=get(handle, '/object'), sha256=declared)))
    absent = record(context=fill('featureValues'), mask=fill('cells'), pin=const(None))
    slot = bind([('view', branch(compare('lt', var('index'), length(source)), at(source, var('index')), const(None)))],
                branch(compare('eq', view, const(None)), absent, observed))
    ready = and_(compare('gt', length(instruction), const(0)),
                 compare('le', length(source), const('@views')))
    eligible = and_(compare('ge', length(fit), const(2 if inverse else 1)),
                    compare('eq', length(fit), length(filter_(fit, 'view', proper))),
                    compare('eq', length(fit), length(unique(map_(fit, 'view', declared)))))
    # An undertrained decoder is allowed to return zero proposals. Preserve
    # truncation and the original scored alternatives instead of substituting
    # the training answer or synthesizing a scene in host code.
    values = get(var('decoded'), '/values')
    if inverse:
        values = filter_(values, 'candidate', and_(*(
            compare('eq', length(get(var('candidate'), '/value/native/' + name)), length(fit))
            for name in ('cameras', 'exposures'))))
    body = require(ready, bind([
        ('fit', filter_(source, 'view', compare('ne', view, const(None)))),
        ('brief', require(eligible, invoke('context', text=instruction), 'e02-distinct-fit-views-only')),
        ('bank', map_(range_(const('@views')), 'index', slot)),
        ('decoded', invoke(entry, context_tensor=fields('context', 'padValues'),
                          context_mask=fields('mask', 'padNodes'))),
    ], record(sources=map_(var('bank'), 'view', get(view, '/pin')),
              complete=get(var('decoded'), '/complete'), values=values,
              decode_policy=get(var('decoded'), '/decode_policy'), bounded_search=get(var('decoded'), '/bounded_search'),
              calibration=const('not-performed'), independentAcceptance=const('pending'))),
        'e02-nonempty-brief-and-bounded-view-bank')
    return dict(schema='asterion.program/1', numericPolicy='strict-reference-v1', functions={}, body=body)


def compiled():
    return (json.dumps({'physical-scene': proposal(False), 'inverse-hypotheses': proposal(True)},
                       sort_keys=True, separators=(',', ':')) + '\n').encode()


if __name__ == '__main__':
    path = ROOT / 'native/src/bootstrap_radiometric_proposals.json'
    if sys.argv[1:] == ['--write']:
        path.write_bytes(compiled())
    elif sys.argv[1:] or path.read_bytes() != compiled():
        raise SystemExit('Regenerate checked-in E02 native proposal controllers using --write')
    else:
        print('PASS E02 original resource, view bank and proposal controllers')
