"""Reproduce the neutral E06 short-window controller, contracts and dispatch.
There are no recordings, model weights, grants, or authority credentials here.
"""
import json
from pathlib import Path
import sys

ROOT = Path(__file__).resolve().parents[2]
sys.path.insert(0, str(ROOT))
from asterion.knowledge_providers import ordinary_contract
from asterion.owned.construction_native import and_, all_, fold, kind_is, range_
from asterion.owned.package import native_dispatch_relocation
from asterion.owned.production_native import (arithmetic, integer, length, native_invocation,
                                              native_result, uuid_functions, value_functions)
from asterion.owned.resolver_native import (array, at, bind, branch, call, compare, concat, const,
                                            filter_, get, map_, merge, record, require, var)
from asterion.owned.voice_native import clock, tensor_functions, vector


def window():
    """Native production from literal language or explicit phone corrections.

    The latter is never a guess after a truncated decode. Singing uses one
    exact pitch and duration per supplied segment; no inferred identity.
    """
    inp = {'op': 'input', 'path': ''}

    def run(key, arguments):
        return get(native_invocation('@owner', '@' + key, arguments), '/result')

    context = get(var('brief'), '/context')
    mask = get(var('brief'), '/mask')
    units = get(var('pronunciation'), '/units')
    note = var('note')
    hz = get(note, '/frequency_hz')
    samples = get(note, '/samples')
    valid_note = and_(kind_is(samples, 'integer'), compare('gt', samples, const(0)),
                      compare('le', samples, const('@samples')), compare('ge', hz, const(1)),
                      compare('lt', hz, arithmetic('div', const('@rate'), const(2))))
    voiced = record(tokens=var('phones'), native=context, native_mask=mask)
    scored = merge(voiced, record(
        note_hz=vector(map_(var('notes'), 'note', hz), '@capacity', 30.),
        note_frames=vector(map_(var('notes'), 'note', arithmetic('div', samples, const('@hop'))),
                           '@capacity', 1.)))
    delivered = var('performance')
    duration = at(get(delivered, '/duration/values'), var('i'))
    span = branch(var('singing'), get(at(var('notes'), var('i')), '/samples'),
                  get(clock(arithmetic('ceil', arithmetic('mul', duration, const('@hop')))), '/numerator'))
    timeline = fold(range_(length(var('ids'))), 'i', record(end=const(0), segments=const([])), bind([
        ('start', get(var('acc'), '/end')),
        ('end', integer('add', var('start'), span)),
    ], require(and_(compare('gt', var('end'), var('start')), compare('le', var('end'), const('@samples'))),
               record(end=var('end'), segments=concat(get(var('acc'), '/segments'), array(record(
                   start=var('start'), end=var('end'), phone=at(var('ids'), var('i')))))),
               'complete-observed-performance-clock')))

    def column(value, default=0.):
        return vector(map_(get(var('timeline'), '/segments'), 'row', arithmetic('div', value, const('@hop'))),
                      '@capacity', default)

    first, last = get(var('row'), '/start'), get(var('row'), '/end')
    active = record(shape=const([1, 1, 1, '@capacity']), values=map_(range_(const('@capacity')), 'i',
                    branch(compare('lt', var('i'), length(var('ids'))), const(1), const(0))))
    text = get(inp, '/instruction')
    # Require a full learned pronunciation. An ambiguous or incomplete
    # frontier must never be treated as the user's own correction.
    learned = get(call('choose', run('phonology', record(context_tensor=context, context_mask=mask)),
                       get(inp, '/seed'), const(True)), '/value')
    unit = var('unit')
    coverage = fold(units, 'unit', record(previous=const(0), end=const(0)), bind([
        ('start', get(unit, '/start')), ('end', get(unit, '/end')),
        ('language', get(var('pronunciation'), '/language')),
        ('inventory', filter_(const('@inventory'), 'phone', and_(
            compare('eq', get(var('phone'), '/id'), get(unit, '/phone')),
            compare('eq', get(var('phone'), '/language'), var('language'))))),
    ], require(and_(compare('eq', length(var('inventory')), const(1)),
                    compare('ge', var('start'), get(var('acc'), '/previous')),
                    compare('le', var('start'), get(var('acc'), '/end')),
                    compare('le', var('start'), var('end')), compare('le', var('end'), length(text))),
               record(previous=var('start'), end=branch(compare('gt', var('end'), get(var('acc'), '/end')),
                       var('end'), get(var('acc'), '/end'))), 'literal-phonetic-coverage')))
    learned_ids = bind([('coverage', coverage)], require(
        compare('eq', get(var('coverage'), '/end'), length(text)),
        map_(units, 'unit', get(unit, '/phone')), 'incomplete-vocal-transcript'))
    values = [
        ('override', get(inp, '/phones')), ('notes', get(inp, '/notes')),
        ('manual', compare('gt', length(var('override')), const(0))),
        ('brief', run('context', record(captured_context=record(transcript=text, instruction=const(''),
                                                                sourceScore=const(None))))),
        ('pronunciation', branch(var('manual'), const(None), learned)),
        ('ids', branch(var('manual'), var('override'), learned_ids)),
        ('phones', require(and_(compare('gt', length(var('ids')), const(0)),
                all_(var('ids'), 'phone', compare('in', var('phone'), const('@ids')))),
            merge(call('padded_tokens', var('ids'), const('@capacity')), record(dtype=const('int32'))),
            'only-bound-articulated-phones')),
        ('singing', compare('gt', length(var('notes')), const(0))),
        ('performance', branch(var('singing'), require(and_(
                compare('eq', length(var('ids')), length(var('notes'))), all_(var('notes'), 'note', valid_note)),
            get(run('singing-performance', scored), '/outputs'), 'exact-note-for-each-phone'),
            get(run('performance', voiced), '/outputs'))),
        ('timeline', timeline),
        ('condition', get(run('performance-context', merge(delivered, record(
            duration=column(integer('sub', last, first), 1.), start=column(first), end=column(last),
            native=context, native_mask=mask, identity=get(delivered, '/acoustic'), phone_mask=active))),
            '/outputs')),
        ('initial', {'op': 'random', 'seed': get(inp, '/seed'), 'stream': 'owned-vocal-waveform',
                     'shape': const('@latent'), 'distribution': 'normal'}),
        ('latent', get(run('flow', record(state=var('initial'), native=get(var('condition'), '/context'),
            native_mask=get(var('condition'), '/mask'), time=const({'shape': [1], 'values': [0]}))), '/outputs/state')),
        ('wave', get(run('decode', record(latent=var('latent'))), '/outputs/media')),
        ('audio', call('voice.crop', var('wave'), get(var('timeline'), '/end'))),
        ('peak', fold(get(var('audio'), '/values'), 'x', const(0),
                      arithmetic('max', var('acc'), arithmetic('abs', var('x'))))),
        ('gain', arithmetic('div', const(1), arithmetic('max', const(1), var('peak')))),
        ('pcm', record(shape=get(var('audio'), '/shape'),
                values=map_(get(var('audio'), '/values'), 'x', arithmetic('mul', var('x'), var('gain'))))),
        ('encoded', run('wav', record(media=var('pcm')))),
    ]
    state = record(instruction=text, source_revision=get(inp, '/revision'), seed=get(inp, '/seed'),
        pronunciation=var('pronunciation'), explicitCorrection=var('manual'), phones=var('phones'),
        notes=var('notes'), performance=delivered, timeline=var('timeline'), latent=var('latent'),
        audio=var('wave'), exportSampleGain=var('gain'), canonicalIdentity=const(None),
        empiricalAcceptance=const('pending'))
    result = native_result('E06', '@owner', {'operation': 'produce/voice'},
        payload=record(sampleRate=const('@rate'), samples=get(var('timeline'), '/end'),
                       timeline=var('timeline'), identity=const(None)),
        construction=state, encoded=var('encoded'), format_='wav', medium='media:audio')
    crop = tensor_functions(dict(phone_capacity='@capacity', channels='@channels', samples='@samples',
                                 sample_rate='@rate'))['voice.crop']
    ready = and_(kind_is(text, 'string'), compare('gt', length(text), const(0)), kind_is(get(inp, '/phones'), 'array'),
                 kind_is(get(inp, '/notes'), 'array'), compare('le', length(get(inp, '/phones')), const('@capacity')),
                 compare('le', length(get(inp, '/notes')), const('@capacity')))
    return dict(schema='asterion.program/1', numericPolicy='strict-reference-v1',
        functions={**uuid_functions(), **value_functions(), 'voice.crop': crop},
        body=require(ready, bind(values, result), 'actual-voice-brief-and-performance'))


def compiled():
    result = {
        'profileContract': ordinary_contract('e06', 'profile', [], ['native']),
        'productionContract': ordinary_contract('e06', 'produce/voice', ['instruction', 'phones', 'notes', 'seed', 'revision'],
                                                ['artifacts', 'objects', 'outputs', 'construction', 'state']),
        'window': window(),
    }
    for kernel in ('tensor.flow', 'sequence.encode', 'media.encode'):
        body = native_dispatch_relocation(max_input_bytes=4 << 20, kernel=kernel)
        result[kernel] = [body[k].hex() for k in ('prefix', 'suffix')]
    return (json.dumps(result, sort_keys=True, separators=(',', ':'), ensure_ascii=False) + '\n').encode()


if __name__ == '__main__':
    path = ROOT / 'native/src/bootstrap_voice.json'
    if sys.argv[1:] == ['--write']:
        path.write_bytes(compiled())
    elif sys.argv[1:] or path.read_bytes() != compiled():
        raise SystemExit('Regenerate checked-in E06 source using --write')
    else:
        print('PASS exact bounded E06 utterance controller, dispatch and native contracts')
