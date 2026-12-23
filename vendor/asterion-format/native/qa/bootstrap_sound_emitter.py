"""Reproduce E05 private bounded-window controller source, never an acquisition.

Symbols are bound only by the native composer to the actual profile, executable
identity and measured weights. No score, audio, grant or model lives here.
"""
import json
from pathlib import Path
import sys

ROOT = Path(__file__).resolve().parents[2]
sys.path.insert(0, str(ROOT))
from asterion.knowledge_providers import ordinary_contract
from asterion.owned.package import native_dispatch_relocation
from asterion.owned.production_native import arithmetic, native_invocation, native_result, uuid_functions
from asterion.owned.resolver_native import (bind, compare, concat, const, get, map_, merge,
                                            record, require, var)


def window():
    """Direct score-guided short synthesis, not full arrangement acceptance."""
    inp = {'op': 'input', 'path': ''}

    def call(key, **args):
        return get(native_invocation('@owner', '@' + key, record(**args)), '/result')

    def padded(name):
        # Paired with bootstrap_sound.brief(): an absent external native graph
        # contributes no values and no active attention-mask positions.
        return record(shape=const('@' + name + 'Shape'),
                      values=concat(get(var('brief'), '/' + name + '/values'),
                      map_({'op': 'range', 'start': const(0), 'end': const('@' + name + 'Pad')}, 'i', const(0))))

    bindings = [
        ('brief', call('context', text=get(inp, '/instruction'))),
        ('score', call('score-tokens', text=get(inp, '/score'))),
        ('condition', get(call('score-context',
            tokens=merge(get(var('score'), '/tokens'), record(dtype=const('int32'))),
            native=padded('context'), native_mask=padded('mask')), '/outputs')),
        ('initial', {'op': 'random', 'seed': get(inp, '/seed'), 'stream': 'owned-sound-flow',
                     'shape': const('@latent'), 'distribution': 'normal'}),
        ('latent', get(call('flow', state=var('initial'), native=get(var('condition'), '/context'),
                            native_mask=get(var('condition'), '/mask'), time=const({'shape': [1], 'values': [0]})),
                       '/outputs/state')),
        ('wave', get(call('decode', latent=var('latent')), '/outputs/media')),
        # One transparent sample-domain gain. Keep the unmodified model result
        # alongside it; never describe this as independent true-peak mastering.
        ('peak', {'op': 'fold', 'value': get(var('wave'), '/values'), 'initial': const(0),
                  'itemName': 'x', 'body': arithmetic('max', var('acc'), arithmetic('abs', var('x')))}),
        ('gain', arithmetic('div', const(1), arithmetic('max', const(1), var('peak')))),
        ('pcm', record(shape=get(var('wave'), '/shape'),
            values=map_(get(var('wave'), '/values'), 'x', arithmetic('mul', var('x'), var('gain'))))),
        ('encoded', call('wav', media=var('pcm'))),
    ]
    construction = record(score=get(inp, '/score'), instruction=get(inp, '/instruction'),
        tokens=get(var('score'), '/tokens'), seed=get(inp, '/seed'), source_revision=get(inp, '/revision'),
        latent=var('latent'), audio=var('wave'), exportSampleGain=var('gain'), empiricalAcceptance=const('pending'))
    result = native_result('E05', '@owner', {'operation': 'produce/sound'}, payload=record(
        sampleRate=const('@rate'), samples=const('@samples'), score=get(inp, '/score')),
        construction=construction, encoded=var('encoded'), format_='wav', medium='media:audio')
    ready = {'op': 'and', 'items': [compare('gt', {'op': 'length', 'value': get(inp, '/' + name)},
                                          const(0)) for name in ('instruction', 'score')]}
    return dict(schema='asterion.program/1', numericPolicy='strict-reference-v1',
                functions=uuid_functions(), body=require(ready, bind(bindings, result), 'actual-sound-brief-and-score'))


def compiled():
    result = {
        'profileContract': ordinary_contract('e05', 'profile', [], ['native']),
        'productionContract': ordinary_contract('e05', 'produce/sound',
            ['instruction', 'score', 'seed', 'revision'], ['artifacts', 'objects', 'outputs', 'construction', 'state']),
        'window': window(),
    }
    for kernel in ('tensor.flow', 'sequence.encode', 'media.encode'):
        body = native_dispatch_relocation(max_input_bytes=4 << 20, kernel=kernel)
        result[kernel] = [body[k].hex() for k in ('prefix', 'suffix')]
    return (json.dumps(result, sort_keys=True, separators=(',', ':'), ensure_ascii=False) + '\n').encode()


if __name__ == '__main__':
    path = ROOT / 'native/src/bootstrap_sound.json'
    if sys.argv[1:] == ['--write']:
        path.write_bytes(compiled())
    elif sys.argv[1:] or path.read_bytes() != compiled():
        raise SystemExit('Regenerate checked-in E05 source using --write')
    else:
        print('PASS exact bounded E05 synthesis controller, dispatch and native contracts')
