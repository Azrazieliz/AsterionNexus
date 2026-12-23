"""Offline authorization preparation; genuine independent ephemeral keys."""
from copy import deepcopy
from unittest import TestCase
from cryptography.exceptions import InvalidSignature
from cryptography.hazmat.primitives.asymmetric.ed25519 import Ed25519PrivateKey

from asterion.nexus_signed_visual_task import export_fragment, receiver_fingerprint, statement_fingerprint

PUBLISHER = "12345678-1000-4000-8000-012345678901"
RECEIVER = "12345678-2000-4000-8000-012345678901"
ISSUER = "12345678-3000-4000-8000-012345678901"
OBJECT = PUBLISHER + ":12345678-4000-4000-8000-012345678901"


def body():
    return {"schema": "nexus.signed-task/1", "purpose": "run", "issuer": ISSUER, "epoch": 2,
            "notBefore": 10, "expiresAt": 20, "project": "", "sources": [],
            "carrier": {"profile": "K02", "namespace": PUBLISHER, "object": OBJECT},
            "receiver": {"profile": "E02", "namespace": RECEIVER, "revision": "1"*64, "sha256": "2"*64},
            "request": {"instruction": "Anime façade", "width": 120, "height": 80, "seed": "781"}}


def sign(key, fingerprint):
    return {"publicKey": key.public_key().public_bytes_raw().hex(),
            "signature": key.sign(fingerprint.encode("ascii")).hex()}


class SignedTaskAuthoring(TestCase):
    def test_exact_domain_separation_and_native_contract_vector(self):
        plan = body()
        author, owner = Ed25519PrivateKey.generate(), Ed25519PrivateKey.generate()
        statement, receiver = statement_fingerprint(plan), receiver_fingerprint(plan)
        first, second = sign(author, statement), sign(owner, receiver)
        self.assertEqual(statement, "d23c5b37be614ce2df67c4ffbf1e990c079111c050e477aafa2309027bfb3e7d")
        fragment = export_fragment(plan, first, second)
        self.assertEqual(fragment["chunks"][0]["expectedDigest"],
                         "8b58223a4af528f6d8b3f0555de9d46ad36eecc004ba05aa68d0547fb173e6bf")
        self.assertEqual(fragment["records"]["objects"][OBJECT]["payload"]["receiverApproval"], second)
        owner.public_key().verify(bytes.fromhex(second["signature"]), receiver.encode("ascii"))
        with self.assertRaises(InvalidSignature):
            owner.public_key().verify(bytes.fromhex(second["signature"]), statement.encode("ascii"))
        with self.assertRaises(ValueError):
            export_fragment(plan, first, first)
        plan["request"]["width"] = 121
        with self.assertRaises(InvalidSignature):
            author.public_key().verify(bytes.fromhex(first["signature"]), statement_fingerprint(plan).encode("ascii"))

    def test_foreign_e08_original_and_unadmitted_extra_input_refused(self):
        plan = body()
        plan["receiver"]["profile"] = "E08"
        plan["carrier"]["profile"] = "K01"
        plan["request"] = {"instruction": "Identify the observed original", "original": {
            "object": PUBLISHER + ":12345678-5000-4000-8000-012345678901",
            "bytes": 68, "sha256": "3"*64, "mime": "image/png"}}
        self.assertEqual(len(statement_fingerprint(plan)), 64)
        forged = deepcopy(plan)
        forged["request"]["original"]["object"] = ISSUER + ":12345678-5000-4000-8000-012345678901"
        with self.assertRaises(ValueError):
            statement_fingerprint(forged)
        for field, value in (("file", "/untrusted"), ("mime", "application/octet-stream"), ("bytes", 0)):
            forged = deepcopy(plan)
            forged["request"]["original"][field] = value
            with self.assertRaises(ValueError):
                statement_fingerprint(forged)

    def test_geometry_source_revision_is_part_of_both_approvals(self):
        plan = body()
        plan["receiver"]["profile"] = "E03"
        plan["request"] = {"instruction": "Build the figure",
                           "construction": "Keep the approved proportions"}
        plan["sources"] = [
            {"role": "conditioning", "profile": "K02",
             "namespace": "12345678-7000-4000-8000-012345678901", "revision": "3"*64,
             "sha256": "4"*64, "bytes": 4096, "manifestChunk": "5"*64},
            {"role": "conditioning", "profile": "K04",
             "namespace": "12345678-8000-4000-8000-012345678901", "revision": "6"*64,
             "sha256": "7"*64, "bytes": 8192, "manifestChunk": "8"*64},
        ]
        before = (statement_fingerprint(plan), receiver_fingerprint(plan))
        revised = deepcopy(plan)
        revised["sources"][0]["revision"] = "9"*64
        self.assertNotEqual(before[0], statement_fingerprint(revised))
        self.assertNotEqual(before[1], receiver_fingerprint(revised))
        revised["sources"][0]["profile"] = "K04"
        with self.assertRaises(ValueError):
            statement_fingerprint(revised)

    def test_exact_sound_and_voice_reject_alternate_or_unreviewed_inputs(self):
        plan = body()
        plan["receiver"]["profile"], plan["carrier"]["profile"] = "E05", "K05"
        plan["request"] = {"instruction": "Render the exact score", "score": ["C4 E4", "G4"],
                           "bpm": 120, "beats": 4, "bars": 2, "seed": "881"}
        before = statement_fingerprint(plan)
        revised = deepcopy(plan)
        revised["request"]["score"].reverse()
        self.assertNotEqual(before, statement_fingerprint(revised))
        for field, value in (("bars", 0), ("bpm", 120.5), ("score", ["C4|E4"]), ("seed", " 881")):
            revised = deepcopy(plan)
            revised["request"][field] = value
            with self.assertRaises(ValueError):
                statement_fingerprint(revised)
        plan["receiver"]["profile"], plan["carrier"]["profile"] = "E06", "K01"
        plan["request"] = {"phrases": ["Say this exactly.", "Then say this."], "pauseMs": 0, "seed": "12"}
        plan["sources"] = [{"role": "voice-evidence", "profile": "K01",
                            "namespace": "12345678-7000-4000-8000-012345678901", "revision": "3"*64,
                            "sha256": "4"*64, "bytes": 4096, "manifestChunk": "5"*64}]
        self.assertEqual(len(statement_fingerprint(plan)), 64)
        for key in ("role", "namespace"):
            revised = deepcopy(plan)
            revised["sources"][0][key] = "conditioning" if key == "role" else PUBLISHER
            with self.assertRaises(ValueError):
                statement_fingerprint(revised)
        plan["request"]["phrases"][0] += "\nDo not split this"
        with self.assertRaises(ValueError):
            statement_fingerprint(plan)

    def test_exact_writing_correction_does_not_author_a_mixed_task_or_path(self):
        plan = body()
        plan["receiver"]["profile"] = "E07"
        plan["request"] = {"instruction": "Revise the approved passage.", "section": 2, "revisionOf": {
            "id": "12345678-7000-4000-8000-012345678901", "file": "output-0.txt",
            "bytes": 9007199254740993, "sha256": "7"*64}}
        self.assertEqual(len(statement_fingerprint(plan)), 64)
        for field, value in (("section", 0), ("continuations", [])):
            revised = deepcopy(plan)
            revised["request"][field] = value
            with self.assertRaises(ValueError):
                statement_fingerprint(revised)
        plan["request"]["revisionOf"]["file"] = "../output-0.txt"
        with self.assertRaises(ValueError):
            statement_fingerprint(plan)

    def test_exact_creator_sequence_and_closure_keep_both_authorities(self):
        plan = body()
        plan["receiver"]["profile"] = "E09"
        plan["carrier"]["profile"] = "K03"
        originals = [{"object": PUBLISHER + f":12345678-5000-4000-8000-{i:012d}",
                      "sha256": f"{i:064x}", "bytes": 369 + i, "mime": "image/png"}
                     for i in range(1, 7)]
        plan["request"] = {"derivative": "K03", "instruction": "Compare these authorized compositions.",
                           "originals": originals[:3]}
        approver, owner = Ed25519PrivateKey.generate(), Ed25519PrivateKey.generate()
        first, second = sign(approver, statement_fingerprint(plan)), sign(owner, receiver_fingerprint(plan))
        fragment = export_fragment(plan, first, second)
        export = fragment["exports"]["nexus.task.e09/1"]
        self.assertEqual(export["closureRoots"], [{"id": item["object"]} for item in originals[:3]])
        changed = deepcopy(plan)
        changed["request"]["originals"].reverse()
        with self.assertRaises(InvalidSignature):
            owner.public_key().verify(bytes.fromhex(second["signature"]), receiver_fingerprint(changed).encode("ascii"))
        for changes in ({"derivative": "K01"}, {"derivative": "K07"}, {"target": RECEIVER},
                        {"originals": originals[:2]}, {"originals": originals[:2]+[originals[0]]},
                        {"originals": originals[:2]+[dict(originals[2], sha256=originals[0]["sha256"])]},
                        {"originals": originals[:2]+[dict(originals[2], object=ISSUER+originals[2]["object"][36:])]},
                        {"originals": originals[:2]+[dict(originals[2], mime="audio/wav")]},
                        {"originals": originals[:2]+[dict(originals[2], bytes=2**63)]}):
            changed = deepcopy(plan)
            changed["request"].update(changes)
            with self.subTest(changes=changes), self.assertRaises(ValueError):
                statement_fingerprint(changed)
        changed = deepcopy(plan)
        changed["sources"] = [{"role": "conditioning"}]
        with self.assertRaises(ValueError):
            statement_fingerprint(changed)
        for profile in ("K02", "K04", "K05", "K06"):
            other = deepcopy(plan)
            req = other["request"]
            req["derivative"] = profile
            if profile == "K05":
                req.update(artist="Approved artist", originals=[dict(row, mime="audio/wav") for row in originals])
            elif profile == "K06":
                req.update(fps=24, originals=originals[:4])
            elif profile == "K02":
                req["originals"] = originals
            self.assertEqual(len(statement_fingerprint(other)), 64)
