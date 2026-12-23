"""Reproduce the native private E01/E02 controllers and E01 grammars.

No pixels, acquisition labels, fitted parameters or permission are embedded.
Bindings are fixed by the leased native journals, never by inference callers.
"""
import json
from pathlib import Path
import sys

ROOT = Path(__file__).resolve().parents[2]
sys.path.insert(0, str(ROOT))
from asterion.knowledge_providers import ordinary_contract
from asterion.owned.illustration_native import drawing_proposal_schema
from asterion.owned.package import native_dispatch_relocation
from asterion.owned.production_native import integer, native_invocation, native_result, uuid_functions
from asterion.owned.resolver_native import (at, bind, branch, compare, concat, const, filter_, get, map_,
                                            record, require, var)


def drawing(frame):
    # The grammar has no larger collection than an individual V2 tensor.
    # Actual token, working-memory and candidate bounds are enforced earlier.
    limits = dict.fromkeys(('maximumLabelBytes', 'maximumJoints', 'maximumVariables', 'maximumStations',
        'maximumMaterials', 'maximumControls', 'maximumCurves', 'maximumPatches', 'maximumLights',
        'maximumConstraints'), 1 << 20)
    return drawing_proposal_schema(dict(limits, frame=frame))


def command():
    # A single planar command has no parent variable table. Derive the
    # actual move/line/cubic/close grammar, admitting constants only.
    operators = drawing('unused')['properties']['curves']['items']['properties']['commands']['items']
    for op in operators['oneOf']:
        for name, vector in op['properties'].items():
            if name != 'op' and 'oneOf' in vector['items']:
                vector['items'] = vector['items']['oneOf'][0]
    return operators


def controller(edit):
    """Brief-driven generation, or explicit protected-grid reference editing.

    Edit localization remains a proposal. It never silently grants permission
    to overwrite a pixel. An RGB edit cannot alter the original opacity.
    """
    inp = {'op': 'input', 'path': ''}

    def call(key, **args):
        return get(native_invocation('@owner', '@' + key, record(**args)), '/result')

    def both(*items):
        return {'op': 'and', 'items': list(items)}

    def length(x):
        return {'op': 'length', 'value': x}

    def indices(end):
        return {'op': 'range', 'start': const(0), 'end': const(end)}

    def condition(name):
        suffix = get(var('typed'), '/' + name + '/values') if edit else map_(
            indices('@' + name + 'Pad'), 'i', const(0))
        return record(shape=const('@' + name + 'Shape'),
                      values=concat(get(var('brief'), '/' + name + '/values'), suffix))

    bindings = [('brief', call('context', text=get(inp, '/instruction')))]
    ready = compare('gt', length(get(inp, '/instruction')), const(0))
    if edit:
        mask = get(inp, '/editable/values')
        selected = compare('ge', var('m'), const(1))
        binary = {'op': 'or', 'items': [both(compare('ge', var('m'), const(i)), compare('le', var('m'), const(i)))
                                        for i in [0, 1]]}
        signed = both(compare('ge', var('x'), const(-1)), compare('le', var('x'), const(1)))
        ready = both(ready, compare('eq', get(inp, '/editable/shape'), const('@maskGrid')),
                     compare('eq', length(mask), const('@pixels')),
                     compare('eq', length(filter_(mask, 'm', binary)), const('@pixels')),
                     compare('gt', length(filter_(mask, 'm', selected)), const(0)),
                     compare('eq', length(filter_(get(inp, '/source/values'), 'x', signed)), const('@samples')))
        bindings.extend([
            ('typed', get(call('native-construction', **{k: get(inp, '/' + k)
                                for k in ('fields', 'labels', 'adjacency', 'valid')}), '/outputs')),
            ('reference', get(call('source-encode', media=get(inp, '/source')), '/outputs/latent')),
        ])
    field = dict(state=var('initial'), native=var('context'), native_mask=var('mask'),
                 time=const({'shape': [1], 'values': [0]}))
    if edit:
        field['source'] = var('reference')
    bindings.extend([
        ('context', condition('context')),
        ('mask', condition('mask')),
        ('initial', {'op': 'random', 'seed': get(inp, '/seed'), 'stream': 'owned-visual-flow',
                     'shape': const('@latent'), 'distribution': 'normal'}),
        ('latent', get(call('flow-source' if edit else 'flow', **field), '/outputs/state')),
        ('raw', get(call('decode', latent=var('latent')), '/outputs/media')),
    ])
    working = var('raw')
    retained = {}
    if edit:
        def channel(i):
            index = integer('add', integer('mul', const(i), const('@pixels')), var('p'))
            original = at(get(inp, '/source/values'), index)
            corrected = at(get(var('raw'), '/values'), index)
            return map_(indices('@pixels'), 'p', branch(compare('ge', at(mask, var('p')), const(1)),
                                                        corrected, original) if i < 3 else original)
        bindings.extend([
            ('localization', get(call('edit-localization', image=get(inp, '/source'), native=var('context'),
                                   native_mask=var('mask')), '/outputs/probability')),
            ('corrected', record(shape=get(var('raw'), '/shape'),
                values=concat(channel(0), channel(1), channel(2),
                              branch(compare('eq', const('@channels'), const(4)), channel(3), const([]))))),
        ])
        working = var('corrected')
        retained = dict(source=get(inp, '/source'), editable=get(inp, '/editable'), corrected=working,
                        localization=var('localization'), localizationAuthority=const('proposal-only'),
                        nativeConstruction=record(**{k: get(inp, '/' + k)
                                                    for k in ('fields', 'labels', 'adjacency', 'valid')}))
    bindings.append(('encoded', call('export', media=working)))
    construction = record(instruction=get(inp, '/instruction'), seed=get(inp, '/seed'),
        source_revision=get(inp, '/revision'), latent=var('latent'), raw=var('raw'),
        raster=get(var('encoded'), '/metadata'), empiricalAcceptance=const('pending'), **retained)
    # Profile substitution is applied only to these two native type names.
    result = native_result('PROFILE', '@owner', {'operation': 'produce/image-edit' if edit else 'produce/image'},
        payload=record(width=const('@width'), height=const('@height')),
        construction=construction, encoded=var('encoded'), format_='png', medium='media:image')
    graph = dict(schema='asterion.program/1', numericPolicy='strict-reference-v1',
                 functions=uuid_functions(), body=require(ready, bind(bindings, result), 'actual-bounded-image-input'))
    return json.loads(json.dumps(graph).replace('"owned:PROFILE-construction"', '"@constructionType"'))


def compiled():
    result = {'render': controller(False), 'edit': controller(True)}
    for domain in ('e01', 'e02'):
        result[domain] = ordinary_contract(domain, 'profile', [], ['native'])
    for kernel in ('tensor.flow', 'sequence.encode', 'media.encode'):
        body = native_dispatch_relocation(max_input_bytes=4 << 20, kernel=kernel)
        result[kernel] = [body[k].hex() for k in ('prefix', 'suffix')]
    values = {'bootstrap_image': result, 'bootstrap_drawing': {'document': drawing('@frame'), 'command': command()}}
    return {f'{name}.json': (json.dumps(data, sort_keys=True, separators=(',', ':'), ensure_ascii=False) + '\n').encode()
            for name, data in values.items()}


if __name__ == '__main__':
    for name, raw in compiled().items():
        path = ROOT / 'native/src' / name
        if sys.argv[1:] == ['--write']:
            path.write_bytes(raw)
        elif sys.argv[1:] or path.read_bytes() != raw:
            raise SystemExit('Regenerate checked-in visual native controllers using --write')
        else:
            print('PASS exact bounded visual source', name)
