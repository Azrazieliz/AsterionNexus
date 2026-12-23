"""Cross-check the reference grammar against the native UTF-8 frontier cases."""
import json
from unittest import TestCase

from asterion.owned.contracts import Budget
from asterion.owned.structured import GrammarMachine, validate
from asterion.owned.tokenization import ByteTokenizer


class BootstrapUtf8(TestCase):
    def setUp(self):
        self.schema = dict(type='string', minLength=1, maxLength=4)
        self.machine = GrammarMachine(self.schema, Budget(2 << 20, 2_000_000, 65536), max_states=64)

    def advance(self, raw):
        states = self.machine.initial
        for byte in raw:
            states = self.machine.step(states, byte)
        return states

    def test_exact_native_strings_and_byte_limit(self):
        for text in ['a', 'é', '中', '🪐', 'a中', 'éé', '\\\\', '\n']:
            raw = json.dumps(text, ensure_ascii=False).encode()
            self.assertIn((), self.advance(raw))
            self.assertTrue(validate(text, self.schema))
        for bad in [b'\x80', b'\xc0', b'\xed\xa0', b'\xe0\x80', b'\xf0\x80', b'\xf4\x90',
                    b'a\xf0', b'ab\xe2', b'abc\xc2']:
            self.assertFalse(self.advance(b'"' + bad))
        self.assertFalse(validate(json.loads('"\\ud800"'), self.schema))

    def test_tokenized_partial_scalar_cannot_close_or_consume_an_escape(self):
        piece = '中'.encode()
        tokenizer = ByteTokenizer([(piece[0]+8, piece[1]+8)])
        partial = self.machine.tokens(self.advance(b'"'), tokenizer)[264]
        choices = self.machine.tokens(partial, tokenizer)
        self.assertEqual(set(choices), set(range(0x80+8, 0xc0+8)))
        self.assertIn((), self.machine.step(choices[piece[2]+8], ord('"')))

    def test_strict_unicode_boundary_cases_keep_surviving_values(self):
        for point in (0x80, 0x7ff, 0x800, 0xd7ff, 0xe000, 0xffff, 0x10000, 0x10ffff):
            self.assertIn((), self.advance(b'"' + chr(point).encode() + b'"'))
