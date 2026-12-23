"""Future literal Writing interaction regressions; source only, never executed here.

The authored strings are counterexamples for scalar offsets and source binding,
not acquired linguistic competence, quality evidence or populated demo files.
"""
from hashlib import sha256
import unittest

from test_knowledge_portable import PortableKnowledgeTests


class NativeTextSelection(unittest.TestCase):
    _seed = PortableKnowledgeTests._seed
    _public = PortableKnowledgeTests._public
    setUp = PortableKnowledgeTests.setUp
    write_fixture = PortableKnowledgeTests.write_fixture

    def fixture(self):
        text = "A🦉e\u0301日\r\nZ"
        identity = self.assembly.object("authored-text", "native:document", {"text": text,
            "passages": [{"id": "literal-first", "kind": "scene", "title": "Actual first span", "start": 0, "end": 5,
                "text": text[:5], "semantic": {"readings": [{"reading": {"clauses": [{"span": {"start": 0, "end": 5, "text": text[:5]},
                    "commitment": "hypothetical", "claims": [], "mentions": []}]}, "supportedInterpretation": False}]}}]})
        path, trust = self.write_fixture()
        return path, trust, identity, text

    def test_actual_native_range_rejects_dom_offsets_and_normalized_substitutes(self):
        path, trust, identity, text = self.fixture()
        with self.library.open(path, trustedKeys=trust) as session:
            state = session.request({"method": "inspect"})
            common = {"method": "nativeText", "object": identity, "namespace": state["namespace"], "revision": state["revision"]}
            page = session.request({**common, "operation": "read", "maximumCharacters": 4})
            self.assertEqual(page["text"], text[:4])
            self.assertEqual(page["characters"], len(text))
            self.assertEqual(page["sha256"], sha256(text.encode()).hexdigest())
            select = {**common, "operation": "select", "textPath": page["textPath"], "sha256": page["sha256"], "start": 1, "end": 4, "text": text[1:4]}
            selected = session.request(select)["selection"]
            self.assertEqual(selected["textRange"]["text"], text[1:4])
            self.assertEqual(len(selected["textRange"]["links"]), 2)
            self.assertEqual(selected["textRange"]["links"][1]["native"]["commitment"], "hypothetical")
            self.assertEqual(session.request({"method": "viewState"})["selected"], selected)
            for changed in ({"end": 5}, {"text": "🦉é"}, {"sha256": "0" * 64}):
                with self.subTest(changed=changed), self.assertRaises(Exception):
                    session.request({**select, **changed})
            self.assertEqual(session.request({"method": "viewState"})["selected"], selected)

    def test_structural_navigation_selects_the_literal_native_passage(self):
        path, trust, identity, text = self.fixture()
        with self.library.open(path, trustedKeys=trust) as session:
            page = session.request({"method": "nativeText", "operation": "read", "object": identity, "start": 4, "maximumCharacters": 3})
            self.assertEqual(page["text"], text[4:7])
            self.assertEqual(page["structure"][0]["textPath"], "/payload/text")
            self.assertEqual((page["structure"][0]["start"], page["structure"][0]["end"]), (0, 5))
            with self.assertRaises(Exception):
                session.request({"method": "nativeText", "operation": "read", "object": identity, "start": len(text) + 1})
