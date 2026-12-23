"""Generate the private E08 program, without selected originals or parameters.

This is uncalibrated evidence production, not canonical identification. Query
numbers are addresses, the decoded bytes are proposals, and no knownness
logit can silently stand in for a calibrated Character probability.
"""
from pathlib import Path
import json
import sys

ROOT = Path(__file__).resolve().parents[2]
sys.path.insert(0, str(ROOT))
from asterion.knowledge_providers import ordinary_contract
from asterion.owned.construction_native import and_, or_, flat, fold, range_, kind_is
from asterion.owned.package import native_dispatch_relocation
from asterion.owned.production_native import (integer, length, native_invocation, native_result, uuid_functions,
                                              bounded_image_projection, scoped_request)
from asterion.owned.resolver_native import (array, at, bind, branch, compare, concat, const, get, map_,
                                            record, require, var)


def invoke(key, **args):
    return get(native_invocation('@owner', '@' + key, record(**args)), '/result')


def tensor(shape, values, *, index=False):
    # The owned f32 kernels admit lexical ports only from actual integer
    # tensors; declaring float input would silently lose index authority.
    return record(shape=const(shape), dtype=const('int32' if index else 'f32le'), values=values)


def encoded(text, size):
    # The V2 context operands are literal BPE, NOT sequence BOS/EOS. Native
    # encoding writes both sentinels. Check total length before slicing either.
    return bind([('encoded', invoke('lexical', text=text)),
                 ('count', integer('sub', get(var('encoded'), '/tokenCount'), const(2)))],
        require(compare('le', var('count'), const(size)),
                map_(range_(const(size)), 't', branch(compare('lt', var('t'), var('count')),
                     at(get(var('encoded'), '/tokens/values'), integer('add', var('t'), const(1))), const(0))),
                'complete-e08-brief-without-truncation'))


def proposal():
    # Deterministic greedy candidate over real BPE pieces plus EOS only.
    # Preserve the raw native bytes even for an incomplete or non-UTF8 answer.
    def score(key):
        return at(var('logits'), integer('add', var('base'), key))

    best = fold(dict(op='range', start=const(8), end=const('@symbols')), 'symbol', const(2),
                branch(compare('gt', score(var('symbol')), score(var('acc'))), var('symbol'), var('acc')))
    padded = map_(range_(const('@tokens')), 'i', branch(compare('lt', var('i'), length(var('prefix'))),
                   at(var('prefix'), var('i')), const(0)))
    step = bind([
        ('old', var('acc')), ('prefix', get(var('old'), '/tokens')),
        ('base', integer('mul', var('position'), const('@vocabulary'))),
        ('logits', get(invoke('native-evidence', native=var('fused'), native_mask=var('mask'),
                             tokens=tensor([1, '@tokens'], padded, index=True)), '/outputs/logits/values')),
        ('winner', best), ('done', compare('eq', var('winner'), const(2))),
    ], record(tokens=concat(var('prefix'), array(var('winner'))),
              scores=concat(get(var('old'), '/scores'), array(score(var('winner')))), complete=var('done')))
    return fold(range_(const('@tokens')), 'position', const(dict(tokens=[1], scores=[], complete=False)),
                branch(get(var('acc'), '/complete'), var('acc'), step))


def recognition():
    inputs = {'op': 'input', 'path': ''}
    source = var('source')
    instruction = get(inputs, '/instruction')
    def optional(path):
        value = get(inputs, path, None)
        return branch(compare('eq', value, const(None)), const(''), value)
    prior = optional('/prior')
    condition = optional('/condition')
    selected = branch(compare('ne', prior, const('')), prior, condition)
    role = branch(compare('ne', prior, const('')), const('observation-correction'),
                  branch(compare('ne', condition, const('')), const('native-conditioning'), const('native-observation')))
    brief = branch(compare('eq', selected, const('')), encoded(instruction, '@contextSize'),
                   concat(encoded(instruction, '@left'), encoded(selected, '@right')))
    query = var('region')
    offset = integer('add', integer('mul', query, const(4)), var('axis'))

    def four(name):
        return map_(range_(const(4)), 'axis', at(get(var('perception'), '/' + name + '/values'), offset))

    # User-independent, address-only labels; fields are inferred spatial
    # evidence, not copied teacher boxes or guessed human-readable classes.
    fields = branch(compare('lt', query, const('@instances')),
                    concat(four('boxes'), four('variance'),
                           array(at(get(var('perception'), '/knownness/values'), query)), const([0]*7)),
                    const([0]*16))
    name = at(const('@queryLabels'), query)
    labels = map_(range_(const('@labelSize')), 'position',
                  branch(compare('lt', var('position'), length(name)), at(name, var('position')), const(0)))
    row = map_(range_(const('@nodes')), 'other', branch(compare('eq', query, var('other')), const(1), const(0)))
    typed = record(labels=tensor([1, '@nodes', '@labelSize'], flat(map_(range_(const('@nodes')), 'region', labels)), index=True),
                   fields=tensor([1, '@nodes', 16], flat(map_(range_(const('@nodes')), 'region', fields))),
                   valid=tensor([1, '@nodes'], const('@valid')),
                   adjacency=tensor([1, '@nodes', '@nodes'], flat(map_(range_(const('@nodes')), 'region', row))))
    context = tensor('@typedShape', concat(get(var('intent'), '/values'), get(var('typed'), '/context/values')))
    mask = tensor('@maskShape', concat(map_(var('brief'), 'tok', branch(compare('eq', var('tok'), const(0)),
                    const(0), const(1))), get(var('typed'), '/mask/values'), map_(range_(const('@instances')), 'instance', const(1))))
    projected = bounded_image_projection(source, dict(extent=['@height', '@width'],
                  source_conditioning_channels='@channels', maximum_source_bytes=(1 << 19)-1, maximum_source_pixels=1 << 24))
    authority = get(var('info'), '/info/sha256')
    values = [
        ('sources', get(inputs, '/nativeInputs/source')),
        ('source', require(and_(kind_is(var('sources'), 'array'), compare('eq', length(var('sources')), const(1))),
                           at(var('sources'), const(0)), 'one-authorized-recognition-original')),
        ('info', {'op': 'native.query', 'request': scoped_request(source,
                              operation=const('resourceInfo'), id=get(source, '/object'))}),
        ('projected', require(and_(
                compare('eq', get(var('info'), '/namespace'), get(source, '/namespace')),
                compare('ne', get(var('info'), '/revision'), const('self')),
                or_(compare('eq', get(source, '/revision'), const('self')),
                    compare('eq', get(source, '/revision'), get(var('info'), '/revision'))),
                compare('in', get(source, '/sha256', None), array(const(None), authority)),
                compare('in', get(var('info'), '/info/mime'), const(['image/png', 'image/jpeg', 'image/webp']))),
                projected, 'exact-authorized-original-required')),
        ('brief', require(compare('eq', get(var('projected'), '/sourceSha256'), authority), brief, 'image-pin-changed')),
        ('intent', get(invoke('context', tokens=tensor([1, '@contextSize'], var('brief'), index=True)), '/outputs/context')),
        ('perception', get(invoke('perception', image=get(var('projected'), '/pixels'), native=var('intent')), '/outputs')),
        ('typedInput', typed),
        ('typed', get(native_invocation('@owner', '@native-construction', var('typedInput')), '/result/outputs')),
        ('fused', get(invoke('evidence-context', native=context,
                            features=get(var('perception'), '/features')), '/outputs/context')),
        ('mask', mask), ('proposal', proposal()),
        ('bytes', flat(map_(get(var('proposal'), '/tokens'), 'piece', branch(compare('lt', var('piece'), const(8)),
                         const([]), at(const('@pieces'), integer('sub', var('piece'), const(8))))))),
    ]
    state = record(schema=const('asterion.initial-recognition-observation/1'),
                   source=record(namespace=get(var('info'), '/namespace'), revision=get(var('info'), '/revision'),
                                 object=get(source, '/object'), sha256=authority, size=get(var('info'), '/info/size'),
                                 mime=get(var('info'), '/info/mime')),
                   source_revision=get(inputs, '/revision'),
                   observationRole=role, briefTokens=var('brief'), observations=var('perception'),
                   constructionInput=var('typedInput'), proposal=var('proposal'), proposalBytes=var('bytes'),
                   identification=const(dict(status='deferred-review', identity=None, probability=None,
                                              reason='independent-calibration-and-canonical-comparison-required')),
                   canonical_write=const(False), empiricalAcceptance=const('pending'))
    result = native_result('E08', '@owner', dict(operation='produce/identification'), payload=state, construction=state)
    valid = and_(kind_is(instruction, 'string'), compare('gt', length(instruction), const(0)),
                 kind_is(prior, 'string'), kind_is(condition, 'string'),
                 or_(compare('eq', prior, const('')), compare('eq', condition, const(''))))
    return dict(schema='asterion.program/1', numericPolicy='strict-reference-v1', functions=uuid_functions(),
                body=require(valid, bind(values, result), 'one-e08-brief-with-at-most-one-condition-or-prior'))


def compiled():
    result = {'profileContract': ordinary_contract('e08', 'profile', [], ['native']),
              'recognition': recognition()}
    body = native_dispatch_relocation(max_input_bytes=4 << 20, kernel='sequence.encode')
    result['sequence.encode'] = [body[k].hex() for k in ('prefix', 'suffix')]
    return (json.dumps(result, sort_keys=True, separators=(',', ':'), ensure_ascii=False) + '\n').encode()


if __name__ == '__main__':
    path = ROOT / 'native/src/bootstrap_recognition.json'
    if sys.argv[1:] == ['--write']:
        path.write_bytes(compiled())
    elif sys.argv[1:] or path.read_bytes() != compiled():
        raise SystemExit('Regenerate checked-in E08 controller using --write')
    else:
        print('PASS bounded E08 program, native dispatch and profile contract')
