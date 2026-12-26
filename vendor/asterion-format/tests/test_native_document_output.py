"""Future actual native Writing codec/selection regressions; unexecuted.

These are authored codec/semantic counterexamples. They establish no acquired
Writing competence and are not held-out literary quality observations.
"""
from copy import deepcopy
from hashlib import sha256
import io
import unittest
import zipfile
from xml.etree import ElementTree

from asterion.knowledge_providers import Assembly, Program, ordinary_contract
from asterion.owned.conformance import decode_document
from asterion.owned.contracts import Budget
from asterion.owned.document_exports import selected_export
from asterion.owned.resolver_native import record
from test_knowledge_portable import PortableKnowledgeTests, native_fixture_budget


def input_(path=""):
    return {"op": "input", "path": path}


class NativeDocumentOutput(unittest.TestCase):
    _seed = PortableKnowledgeTests._seed
    _public = PortableKnowledgeTests._public
    setUp = PortableKnowledgeTests.setUp
    write_fixture = PortableKnowledgeTests.write_fixture

    def encode(self, text, *, selected="docx", passages=None):
        assembly = Assembly(self.assembly.item, Budget(512 << 20, 1_000_000_000, 512 << 20), self.namespace)
        assembly.identities = deepcopy(self.assembly.identities)
        entries = {}
        for name in ("txt", "markdown", "docx"):
            program = {"schema": "asterion.codec/1", "format": name, "input": "text"}
            if name == "docx":
                program.update(maximumTextBytes=1 << 20, maximumParagraphs=65536, maximumOutputBytes=4 << 20)
            entries["export" if name == "txt" else "export_" + name] = assembly.program("document-" + name, program,
                ordinary_contract("regression", name, ["text"], ["bytes", "mime", "sha256", "format"]), kernel="media.encode")
        expression = selected_export(self.namespace, entries, input_(), input_("/text"), input_("/passages") if passages is not None else None)
        assembly.program("regression", Program(record(encoded=expression)),
            ordinary_contract("regression", "selected-document", ["text", "outputFormat", "passages"], ["encoded"], nullable=["passages"]),
            dependencies=list(entries.values()))
        path, trust = self.write_fixture(assembly=assembly)
        with self.library.open(path, trustedKeys=trust, compute=True, budget={**native_fixture_budget(),"depth":256}) as session:
            value = session.request({"method": "nativeInvoke", "operation": "regression", "inputs": {"text": text, "outputFormat": selected, "passages": passages},
                "budget": {"work": 500_000_000, "read_bytes": 64 << 20, "memory_bytes": 512 << 20,
                    "output_bytes": 64 << 20, "depth": 256, "branches": 1_000_000}})["result"]["encoded"]
        data = bytes(value["bytes"]["nativeBytes"])
        self.assertEqual(value["sha256"], sha256(data).hexdigest())
        return data, value

    def test_selected_conventional_format_contains_the_actual_authored_text(self):
        text = "日本語 & <雨>\n\n  \tα\rβ 🐉\n"
        for format_ in ("txt", "markdown", "docx"):
            with self.subTest(format=format_):
                data, receipt = self.encode(text, selected=format_)
                decoded = decode_document(data, receipt["mime"], Budget(128 << 20, 100_000_000, 32 << 20), maximum_decoded_bytes=8 << 20)
                self.assertEqual(decoded["text"], text)
                self.assertEqual(receipt["format"], format_)

    def test_long_document_preserves_actual_native_chapter_scene_and_passage_structure(self):
        passages = [{"kind": "chapter", "title": "Arrival", "text": "The first passage."},
            {"kind": "scene", "title": "夜", "text": "A second\nline."},
            {"kind": "paragraph", "title": "internal-label", "text": "Final literal paragraph."}]
        data, _ = self.encode("The first passage.\n\nA second\nline.\n\nFinal literal paragraph.", passages=passages)
        with zipfile.ZipFile(io.BytesIO(data)) as archive:
            ns = {"w": "http://schemas.openxmlformats.org/wordprocessingml/2006/main"}
            root = ElementTree.fromstring(archive.read("word/document.xml"))
            styles = [p.find("w:pPr/w:pStyle", ns).attrib["{" + ns["w"] + "}val"] for p in root.findall("w:body/w:p", ns)]
            self.assertEqual(styles, ["Heading1", "Normal", "Heading2", "Normal", "Normal"])
            self.assertNotIn("internal-label", archive.read("word/document.xml").decode())
            self.assertIn("word/styles.xml", archive.namelist())

    def test_an_unavailable_format_does_not_return_a_mislabelled_text_file(self):
        with self.assertRaises(Exception) as failed:
            self.encode("actual authored text", selected="pdf")
        self.assertIn("owned-selected-document-format-is-available", str(failed.exception))
