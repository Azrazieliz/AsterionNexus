"""Private first-edition decoder and resolver are different signed roles."""
import json
from pathlib import Path
from unittest import TestCase

from asterion.owned.resolver_native import request_program, resolver_contract


class BootstrapDecoderContract(TestCase):
    def test_exact_emitter_ports_match_the_actual_nested_invoke(self):
        path = Path(__file__).resolve().parents[1] / 'native/src/bootstrap_emitter.json'
        emitted = json.loads(path.read_bytes())
        decoder = resolver_contract(decoder=True)
        public = resolver_contract()
        self.assertEqual(emitted['decoderContract'], decoder)
        self.assertEqual(emitted['resolverContract'], public)
        self.assertEqual(emitted['resolver'], request_program('@owner', '@catalog', '@decoder'))
        bindings = {r['name']: r['value'] for r in emitted['resolver']['body']['bindings']}
        invoke = bindings['decoded']
        self.assertEqual(invoke['op'], 'native.invoke')
        call = invoke['request']['fields']
        self.assertEqual(call['operation'], {'op': 'const', 'value': '@decoder'})
        self.assertEqual(set(call['inputs']['fields']), set(decoder['inputs']))
        self.assertEqual(set(decoder['inputs']), {'captured_context', 'value_schema'})
        self.assertEqual(set(decoder['outputs']), {'complete', 'values', 'decode_policy', 'bounded_search'})
        self.assertEqual({k: v['native_type'] for k, v in decoder['outputs'].items()},
                         dict(complete='native:boolean', values='native:array',
                              decode_policy='native:text', bounded_search='native:record'))
        self.assertEqual(set(public['inputs']), {'context'})
        self.assertEqual(set(public['outputs']), {'interpretations'})
        self.assertEqual(decoder['effects'], [])
        self.assertEqual(decoder['owner_revision'], 'self')
        self.assertEqual(decoder['numeric_policy'], 'strict-reference-v1')
        for fields, checks in [('inputs', 'preconditions'), ('outputs', 'postconditions')]:
            self.assertEqual({p['value']['path'] for p in decoder[checks] if p['op'] == 'present'},
                             {'/' + key for key in decoder[fields]})
