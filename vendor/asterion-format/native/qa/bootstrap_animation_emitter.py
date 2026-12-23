"""Reproduce the native E04 digital clip operation; no media or weights embedded."""
from pathlib import Path
import json
import sys

ROOT = Path(__file__).resolve().parents[2]
sys.path.insert(0, str(ROOT))
from asterion.knowledge_providers import ordinary_contract
from asterion.owned.package import native_dispatch_relocation
from asterion.owned.production_native import native_invocation, native_result, uuid_functions
from asterion.owned.resolver_native import bind, compare, concat, const, get, map_, record, require, var


def animation():
    inputs = {'op': 'input', 'path': ''}

    def call(key, **args):
        return get(native_invocation('@owner', '@' + key, record(**args)), '/result')

    def padded(name):
        # Identical to the actual unconditioned temporal field's brief join.
        return record(shape=const('@' + name + 'Shape'), values=concat(
            get(var('brief'), '/' + name + '/values'),
            map_({'op': 'range', 'start': const(0), 'end': const('@' + name + 'Pad')}, 'i', const(0))))

    instruction = get(inputs, '/instruction')
    rate = get(inputs, '/frameRate')
    values = [
        ('brief', call('context', text=instruction)),
        ('initial', {'op': 'random', 'seed': get(inputs, '/seed'), 'stream': 'owned-visual-flow-initial',
                     'shape': const('@latent'), 'distribution': 'normal'}),
        ('latent', get(call('flow', state=var('initial'), native=padded('context'), native_mask=padded('mask'),
                           time=const({'shape': [1], 'values': [0]})), '/outputs/state')),
        ('clip', get(call('decode', latent=var('latent')), '/outputs/media')),
        ('schedule', map_({'op': 'range', 'start': const(0), 'end': const('@frames')}, 'i',
                          record(numerator=const(1), denominator=rate))),
        ('encoded', call('export', media=var('clip'), durations=var('schedule'))),
    ]
    construction = record(instruction=instruction, seed=get(inputs, '/seed'), source_revision=get(inputs, '/revision'),
                          latent=var('latent'), rawFrames=var('clip'), durations=var('schedule'),
                          exportObservation=get(var('encoded'), '/metadata'), empiricalAcceptance=const('pending'))
    result = native_result('E04', '@owner', {'operation': 'produce/animation'},
                           payload=record(width=const('@width'), height=const('@height'), frames=const('@frames'),
                                          durations=var('schedule'), plays=const(1)),
                           construction=construction, encoded=var('encoded'), format_='apng', medium='media:animation')
    ready = {'op': 'and', 'items': [compare('gt', {'op': 'length', 'value': instruction}, const(0)),
                                    compare('ge', rate, const(1)), compare('le', rate, const(65535))]}
    return dict(schema='asterion.program/1', numericPolicy='strict-reference-v1', functions=uuid_functions(),
                body=require(ready, bind(values, result), 'actual-animation-brief-and-positive-clock'))


def compiled():
    result = {
        'profileContract': ordinary_contract('e04', 'profile', [], ['native']),
        'productionContract': ordinary_contract('e04', 'produce/animation',
            ['instruction', 'frameRate', 'seed', 'revision'], ['artifacts', 'objects', 'outputs', 'construction', 'state']),
        'animation': animation(),
    }
    for kernel in ('tensor.flow', 'sequence.encode', 'media.encode'):
        body = native_dispatch_relocation(max_input_bytes=4 << 20, kernel=kernel)
        result[kernel] = [body[k].hex() for k in ('prefix', 'suffix')]
    return (json.dumps(result, sort_keys=True, separators=(',', ':'), ensure_ascii=False) + '\n').encode()


if __name__ == '__main__':
    path = ROOT / 'native/src/bootstrap_animation.json'
    if sys.argv[1:] == ['--write']:
        path.write_bytes(compiled())
    elif sys.argv[1:] or path.read_bytes() != compiled():
        raise SystemExit('Regenerate checked-in E04 controller using --write')
    else:
        print('PASS exact bounded E04 digital animation controller, dispatch and native contracts')
