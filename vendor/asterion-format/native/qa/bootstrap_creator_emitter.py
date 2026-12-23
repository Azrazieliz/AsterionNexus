"""Reproduce the neutral private Creator controllers. No weights, grants,
measurement claims, knowledge instances or private user observations.
"""
import json
from pathlib import Path
import sys

ROOT = Path(__file__).resolve().parents[2]
sys.path.insert(0, str(ROOT))
from asterion.knowledge_providers import ordinary_contract, native_candidate_schema
from asterion.owned.creator_tree import tree_functions
from asterion.owned.construction_native import and_, kind_is, range_
from asterion.owned.package import native_dispatch_relocation
from asterion.owned.production_native import length, native_invocation, native_result, uuid_functions, value_functions
from asterion.owned.resolver_native import bind, call, compare, concat, const, get, map_, merge, record, require, var

KNOWLEDGE = [f'K{i:02}' for i in range(1, 8)]


def invoke(name, **args):
    return get(native_invocation('@owner', '@' + name, record(**args)), '/result')


def construction():
    """The learned model chooses every value. Reject incomplete trees rather
    than turning an incomplete file proposal into a Knowledge instance."""
    inp = {'op': 'input', 'path': ''}
    derivative, text = get(inp, '/derivative'), get(inp, '/instruction')
    # The grammar is signed with the operation. Only the exact K01–K07
    # derivative selected at invocation is substituted in the typed grammar.
    schema = native_candidate_schema('K01', maximum_nodes=1024, maximum_items=1024, maximum_string_bytes=65536)
    properties = schema.pop('properties')
    del properties['derivative']
    grammar = merge(const(schema), record(properties=merge(const(properties), record(
        derivative=record(const=derivative)))))
    values = [
        ('context', invoke('context', text=concat(derivative, const(':'), text))),
        ('decoded', invoke('native-construction', context_tensor=get(var('context'), '/context'),
                           context_mask=get(var('context'), '/mask'), value_schema=grammar)),
        ('selected', call('choose', var('decoded'), get(inp, '/seed'), const(True))),
        ('tree', get(var('selected'), '/value')),
        ('candidate', call('tree.decode', var('tree'))),
    ]
    state = record(instruction=text, derivative=derivative, source_revision=get(inp, '/revision'),
                   seed=get(inp, '/seed'), typedTree=var('tree'), tokens=get(var('selected'), '/tokens'),
                   admittedAsKnowledge=const(False), canonicalWrite=const(False), independentVerification=const('pending'))
    result = native_result('E09', '@owner', {'operation': 'produce/knowledge-proposal'},
                           payload=record(derivative=derivative, proposedKnowledge=var('candidate'),
                                          canonicalWrite=const(False), admittedAsKnowledge=const(False)),
                           construction=state)
    checked = and_(compare('eq', get(var('tree'), '/derivative'), derivative),
                   kind_is(var('candidate'), 'object'),
                   compare('eq', get(var('candidate'), '/derivative'), derivative),
                   compare('gt', length({'op': 'entries', 'value': var('candidate')}), const(1)))
    ready = and_(compare('in', derivative, const(KNOWLEDGE)), kind_is(text, 'string'), compare('gt', length(text), const(0)))
    return dict(schema='asterion.program/1', numericPolicy='strict-reference-v1',
                functions={**uuid_functions(), **value_functions(), **tree_functions()},
                body=require(ready, bind(values, require(checked, result, 'typed-independent-knowledge-review')),
                             'exact-knowledge-type-and-brief'))


def observe(modality):
    """One exact numeric window or typed scene plus a literal source briefing.
    Outputs are hypotheses only. These are not signed whole-resource observers."""
    inp = {'op': 'input', 'path': ''}
    values = [('context', invoke('context', text=get(inp, '/text')))]
    ctx, mask = get(var('context'), '/context'), get(var('context'), '/mask')
    if modality != 'text':
        if modality == 'geometry':
            args = {k: get(inp, '/' + k) for k in ('fields', 'labels', 'adjacency', 'valid')}
            features = invoke('observed-geometry-fields', **args)
            valid = get(var('features'), '/mask/values')
        else:
            features = invoke(modality + '-source-features', media=get(inp, '/media'))
            valid = map_(range_(const('@' + modality + 'Count')), 'i', const(1))
        values.append(('features', get(features, '/outputs')))
        ctx = record(shape=const('@' + modality + 'Context'),
                     values=concat(get(ctx, '/values'), get(var('features'), '/context/values')))
        mask = record(shape=const('@' + modality + 'Mask'), values=concat(get(mask, '/values'), valid))
    body = bind(values, invoke(modality + '-source-interpretation', context_tensor=ctx,
                               context_mask=mask, value_schema=get(inp, '/value_schema')))
    return dict(schema='asterion.program/1', numericPolicy='strict-reference-v1', functions={}, body=body)


def compiled():
    result = {
        'profileContract': ordinary_contract('e09', 'profile', [], ['native']),
        'productionContract': ordinary_contract('e09', 'produce/knowledge-proposal',
            ['derivative', 'instruction', 'seed', 'revision'], ['artifacts', 'objects', 'outputs', 'construction', 'state']),
        'construction': construction(), 'knowledge': KNOWLEDGE,
        'observations': {k: observe(k) for k in ('image', 'audio', 'video', 'geometry', 'text')},
    }
    dispatch = native_dispatch_relocation(max_input_bytes=4 << 20, kernel='sequence.encode')
    result['sequence.encode'] = [dispatch[k].hex() for k in ('prefix', 'suffix')]
    return (json.dumps(result, sort_keys=True, separators=(',', ':'), ensure_ascii=False) + '\n').encode()


if __name__ == '__main__':
    path = ROOT / 'native/src/bootstrap_creator.json'
    if sys.argv[1:] == ['--write']:
        path.write_bytes(compiled())
    elif sys.argv[1:] or path.read_bytes() != compiled():
        raise SystemExit('Regenerate checked-in Creator controller using --write')
    else:
        print('PASS exact bounded E09 emitter controllers and dispatch')
