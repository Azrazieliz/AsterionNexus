"""Future E07 technical parity checks, not literary or empirical qualification."""
from contextlib import contextmanager
from dataclasses import replace
from hashlib import sha256
from io import BytesIO
from types import SimpleNamespace
import unittest
from zipfile import ZipFile

from asterion.owned.conformance import Artifact
from asterion.owned.contracts import Budget, OwnedFault, digest
from asterion.owned import g11_clean_writing as writing


def docx(body):
    payload = BytesIO()
    with ZipFile(payload, "w") as archive:
        archive.writestr("[Content_Types].xml",
            '<Types xmlns="http://schemas.openxmlformats.org/package/2006/content-types">'
            '<Override PartName="/word/document.xml" '
            'ContentType="application/vnd.openxmlformats-officedocument.wordprocessingml.document.main+xml"/>'
            '</Types>')
        archive.writestr("_rels/.rels",
            '<Relationships xmlns="http://schemas.openxmlformats.org/package/2006/relationships">'
            '<Relationship Id="rId1" Type="http://schemas.openxmlformats.org/officeDocument/2006/'
            'relationships/officeDocument" Target="word/document.xml"/></Relationships>')
        archive.writestr("word/document.xml",
            '<w:document xmlns:w="http://schemas.openxmlformats.org/wordprocessingml/2006/main">'
            '<w:body>' + body + '</w:body></w:document>')
    return payload.getvalue()


class WriterExportSourceTests(unittest.TestCase):
    def setUp(self):
        self.budget = Budget(8 << 20, 2_000_000, 8 << 20)

    def test_selected_docx_is_independently_reopened_after_native_run(self):
        text = "L'aube & lumière\t春\nSecond line"
        correct = docx("<w:p><w:r><w:t>L'aube &amp; lumière</w:t><w:tab/><w:t>春</w:t></w:r></w:p>"
                       "<w:p><w:r><w:t>Second line</w:t></w:r></w:p>")
        wrong = docx('<w:p><w:r><w:t>Well-formed but unrelated</w:t></w:r></w:p>')
        mime = writing.DOCUMENT_MIME["docx"]
        native = {"text":text, "textSha256":sha256(text.encode()).hexdigest(), "textBytes":len(text.encode())}
        result = writing.independently_observe_text(correct,mime,native,self.budget)
        self.assertEqual(result["rawSha256"],sha256(correct).hexdigest())
        self.assertNotEqual(result["rawSha256"],result["textSha256"])
        with self.assertRaises(OwnedFault):
            writing.independently_observe_text(wrong,mime,native,self.budget)

    def test_terminal_outcome_requires_retained_conventional_bytes_and_exact_revision(self):
        revision = "3"*64
        packet = "4"*64
        namespace = "writer-file"
        route = {"capture":"created", "clean":"write", "namespace":namespace,
                 "writing":{"operation":"produce/story", "inputs":{"instruction":"Held-out brief",
                            "outputFormat":"markdown"}, "seed":13}}
        artifact_id = writing.document_artifact(route["clean"])
        raw = b"# Story\n\nActual retained Markdown."
        fingerprint = sha256(raw).hexdigest()
        mime = writing.DOCUMENT_MIME["markdown"]
        export = {"artifact":artifact_id, "resource":"actual-document", "mime":mime, "format":"markdown",
                  "sha256":fingerprint, "bytes":len(raw)}
        native = {"text":raw.decode(), "textSha256":fingerprint, "textBytes":len(raw),
                  "qualityEstablished":False, "eventPlan":{}, "causalTrace":{}, "export":export}
        result = {"namespace":namespace, "profile":"E07", "revision":revision, "sourceSha256":packet,
                  "creatorActive":False, "ordinaryReadOnlyOpening":True, "textObservation":native}
        proof = {"operation":writing.KIND, "source":"created", "actualNativeDispatch":True,
                 "requestDigest":digest(writing._request(route["writing"],revision))}
        state = {"steps":{"write":{"result":result,"observation":proof},
                          "created":{"result":{"revision":revision,"sha256":packet}}}}

        @contextmanager
        def read(artifact, budget):
            self.assertEqual(artifact.identity,artifact_id)
            yield raw

        document = Artifact(artifact_id,mime,fingerprint,len(raw),namespace,revision)
        outcome = SimpleNamespace(native_state=state, outputs={artifact_id:document},
                                  sources=SimpleNamespace(read=read))
        accepted = writing.observe_retained(outcome,route,self.budget)
        self.assertEqual(accepted["independentDocument"]["rawSha256"],fingerprint)
        outcome.outputs[artifact_id] = replace(document,revision="5"*64)
        with self.assertRaises(OwnedFault):
            writing.observe_retained(outcome,route,self.budget)
        outcome.outputs.clear()
        with self.assertRaises(OwnedFault):
            writing.observe_retained(outcome,route,self.budget)
