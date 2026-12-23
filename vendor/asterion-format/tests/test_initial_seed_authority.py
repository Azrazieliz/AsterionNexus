"""Authored authority checks for the direct private initial seed entry."""
import unittest

from asterion.owned.contracts import OwnedFault
from asterion.owned.initial_seed import prepare_initial_owned_seed, stage_authored_initial_seed


class InitialSeedAuthorityTests(unittest.TestCase):
    def test_emitted_sequence_adapter_must_keep_exact_acquired_merge_order(self):
        from asterion.owned.contracts import Budget
        from asterion.owned.initial_seed import _initial_executable_tokenizer
        from asterion.owned.tokenization import ByteTokenizer
        budget = Budget(1 << 20, 1 << 20, 1 << 20)
        pairs = [(73, 74), (75, 76)]
        registered = {"merges": [list(pair) for pair in pairs]}
        native = {"native_entries": [
            {"entry": "sequence.encode", "tokenizer": ByteTokenizer(pairs)},
            {"entry": "sequence.decode", "tokenizer": ByteTokenizer(pairs)},
        ]}
        tokenizer = _initial_executable_tokenizer(native, registered, 266, budget)
        self.assertEqual(len(tokenizer), 64)
        native["native_entries"][1]["tokenizer"] = ByteTokenizer(list(reversed(pairs)))
        with self.assertRaisesRegex(OwnedFault, "changed the exact registered acquired tokenizer"):
            _initial_executable_tokenizer(native, registered, 266, budget)
        self.assertEqual(budget.reservations, 0)
        self.assertIsNone(_initial_executable_tokenizer(
            {"native_entries": [{"entry": "tensor"}]}, None, 266, budget))

    def test_direct_knowledge_resolves_exact_owned_specialist_without_creator(self):
        import json
        from pathlib import Path
        from tempfile import TemporaryDirectory
        from types import SimpleNamespace
        from asterion.knowledge_providers import AcquiredModelResolver
        from asterion.owned.contracts import Budget, digest
        from asterion.owned.initial_seed import _initial_knowledge_resolver

        # Registry admission only. This small manifest cannot pass materialization
        # or prove that a trained parameter exists.
        with TemporaryDirectory() as directory:
            manifest = {"origin": "asterion-developed", "architecture": {"profile": "E06"},
                        "state": "trained_candidate", "steps": 1, "parameters": {"x": {}},
                        "lineage": ["fixture"], "evidence_roots": ["b" * 64]}
            (Path(directory) / "manifest.json").write_text(json.dumps(manifest), encoding="utf-8")
            revision = digest(manifest)
            entries = [{"entry": "tensor.program", "operation": "character.vocal-state"}]
            binding = {"profile": "E06", "owned_model": directory, "revision": revision, "entries": entries}
            calls = []
            registry = AcquiredModelResolver({"voice": binding, "creator": {**binding, "profile": "E09"}},
                lambda grant, record, use: calls.append((grant, use)))
            select = _initial_knowledge_resolver(registry)
            item = SimpleNamespace(grant="independent-source")
            budget = Budget(1 << 20, 1 << 20, 1 << 20)
            request = {"model": "voice", "revision": revision, "entries": entries}
            actual = select(request, item, None, budget)
            self.assertEqual((actual["profile"], actual["revision"], actual["entries"]), ("E06", revision, entries))
            for change in ({"model": "creator"}, {"owned_model": directory}, {"revision": "0" * 64},
                           {"entries": [{"entry": "tensor.program", "operation": "unregistered"}]}):
                with self.assertRaises(OwnedFault):
                    select({**request, **change}, item, None, budget)
            self.assertEqual(calls, [("independent-source", "knowledge-owned-intelligence")])
            self.assertEqual(budget.reservations, 0)
            self.assertIsNone(_initial_knowledge_resolver(None))

            # A primary E closure is not a Knowledge clip. Its constructor
            # generates the entries; a registry selector is not a mock one.
            from asterion.owned.initial_seed import _primary_selector, _verify_primary_declarations
            primary = {"model": "voice", "revision": revision}
            owner = SimpleNamespace(derivative="E06", grant="direct-primary")
            source = registry.initial_executable(_primary_selector(primary), owner, budget)
            self.assertEqual(source["architecture"], manifest["architecture"])
            self.assertEqual(source["revision"], revision)
            self.assertEqual(calls[-1], ("direct-primary", "knowledge-owned-intelligence"))
            with self.assertRaises(OwnedFault):
                select(primary, item, None, budget)
            with self.assertRaises(OwnedFault):
                registry.initial_executable(primary, SimpleNamespace(derivative="E01", grant="wrong"), budget)
            with self.assertRaises(OwnedFault):
                _primary_selector({**primary, "owned_model": directory})
            native = {"native_entries": [{"entry": "tensor.program", "operation": "speech", "root": "voice"}]}
            _verify_primary_declarations(native, primary, None, budget)
            _verify_primary_declarations(native, {**primary, "entries": native["native_entries"]}, None, budget)
            for declared in (entries, [{"operation": "speech", "entry": "wrong"}],
                             [{"operation": "speech", "entry": "tensor.program", "root": "foreign"}]):
                with self.assertRaises(OwnedFault):
                    _verify_primary_declarations(native, {**primary, "entries": declared}, None, budget)
            self.assertEqual(budget.reservations, 0)

    def test_primary_operations_are_distinct_lowered_routes(self):
        from asterion.owned.initial_seed import _initial_primary_operations
        entries = [{"operation": "model.second"}, {"operation": "model.first"}]
        self.assertEqual(_initial_primary_operations({"native_entries": entries}),
                         ["model.first", "model.second"])
        with self.assertRaisesRegex(OwnedFault, "absent or repeated primary operations"):
            _initial_primary_operations({"native_entries": [entries[0], entries[0]]})

    def test_reopened_program_cannot_replace_the_acquired_typed_parameter_span(self):
        from asterion.owned.contracts import Budget
        from asterion.owned.independent_package import CborDocument, Limits, _head, _text
        from asterion.owned.initial_seed import _initial_program_parameters

        def integer(value):
            return _head(0, value)

        def array(*items):
            return _head(4, len(items)) + b"".join(items)

        def record(**fields):
            pairs = sorted((_text(key), value) for key, value in fields.items())
            return _head(5, len(pairs)) + b"".join(key + value for key, value in pairs)

        def descriptor(byte):
            reference = _head(6, 60003) + array(
                _head(6, 60001) + _head(2, 32) + bytes([byte]) * 32, integer(6), integer(4))
            return record(sha256=_text("a" * 64), bytes=integer(4), dtype=_text("<f4"),
                          shape=array(integer(1)), chunks=array(reference), owned_name=_text("weights"))

        def program(byte):
            return record(encoder=record(parameters=record(weights=descriptor(byte))))

        budget = Budget(1 << 20, 1 << 20, 1 << 20)
        with CborDocument(descriptor(1), budget, Limits()) as admitted:
            with CborDocument(program(1), budget, Limits()) as actual:
                self.assertEqual(_initial_program_parameters(actual.root, {"weights": admitted.root}, budget),
                                 {"weights"})
            with CborDocument(program(2), budget, Limits()) as replaced:
                with self.assertRaisesRegex(OwnedFault, "substitutes an acquired parameter"):
                    _initial_program_parameters(replaced.root, {"weights": admitted.root}, budget)
        self.assertEqual(budget.reservations, 0)

    def test_denies_ordinary_private_staging_without_all_separate_grants(self):
        class MustNotWrite:
            def prepare(self, *args):
                raise AssertionError("unauthorized publication attempted")
        for missing in ("private_fixture_construction", "product_execution", "independent_evaluation"):
            grants = {"private_fixture_construction", "product_execution", "independent_evaluation"} - {missing}
            with self.assertRaises(OwnedFault) as outcome:
                stage_authored_initial_seed(None, {}, MustNotWrite(), maximum_signed_bytes=1,
                                            open_options={}, budget=None, phase_grants=grants)
            self.assertEqual(outcome.exception.code, "execution_not_authorized")
            with self.assertRaises(OwnedFault) as outcome:
                prepare_initial_owned_seed(None, None, MustNotWrite(), resolver={}, maximum_signed_bytes=1,
                                            open_options={}, budget=None, phase_grants=grants)
            self.assertEqual(outcome.exception.code, "execution_not_authorized")

    def test_initial_roster_preserves_separate_targets_and_creator_last(self):
        from pathlib import Path
        from tempfile import TemporaryDirectory
        from asterion.owned.creator import WorkItem
        from asterion.owned.initial_seed import INITIAL_SEED_ORDER, _independent_initial_targets
        with TemporaryDirectory() as directory:
            root = Path(directory)
            plans = {
                profile: (WorkItem(profile, profile, "original", None, (), "owner-" + profile,
                                   "exact-grant", ("profile_valid",), {}, 42),
                          root / (profile + ".private"), root / (profile + ".final"))
                for profile in INITIAL_SEED_ORDER
            }
            self.assertEqual(len(INITIAL_SEED_ORDER), 16)
            self.assertEqual(_independent_initial_targets(plans)[-1], "E09")
            missing = dict(plans)
            del missing["K07"]
            with self.assertRaises(OwnedFault):
                _independent_initial_targets(missing)
            item, target, publication = plans["E09"]
            with self.assertRaises(OwnedFault):
                _independent_initial_targets({**plans, "E09": (item, plans["E01"][1], publication)})
            with self.assertRaises(OwnedFault):
                _independent_initial_targets({**plans, "E09": (item, plans["E01"][2], publication)})
            with self.assertRaises(OwnedFault):
                _independent_initial_targets({**plans, "E09": (item, target, plans["E01"][2])})
            with self.assertRaises(OwnedFault):
                _independent_initial_targets(plans, {"K99"})
            with self.assertRaises(OwnedFault):
                _independent_initial_targets(plans, {"E09"})
            target.write_bytes(b"retain immutable private bytes")
            with self.assertRaises(OwnedFault):
                _independent_initial_targets(plans)
            self.assertEqual(_independent_initial_targets(plans, {"E09"}), INITIAL_SEED_ORDER)
            self.assertEqual(target.read_bytes(), b"retain immutable private bytes")

    def test_portable_baseline_manifest_does_not_export_paths_or_trust(self):
        from pathlib import Path
        from asterion.owned.initial_seed import (INITIAL_SEED_ORDER, PreparedInitialSeed,
                                                initial_baseline_manifest, reopen_initial_baselines)
        from asterion.owned.native_experiments import ExperimentFile
        prepared = {}
        for profile in INITIAL_SEED_ORDER:
            owner = "owner-" + profile
            file = ExperimentFile(Path("/local/private") / profile, owner, "a" * 64, profile,
                                  {"trustedKeys": {"opaque local authority": "secret"}})
            candidate = {"namespace": owner, "revision": file.revision, "manifestChunk": "b" * 64,
                         "candidateSha256": "c" * 64, "published": False}
            prepared[profile] = PreparedInitialSeed(file, candidate, "e" * 64,
                                                    {"complete": True, "closureDigest": "d" * 64})
        manifest, expected = initial_baseline_manifest(prepared)
        self.assertEqual([row["profile"] for row in manifest["files"]], list(INITIAL_SEED_ORDER))
        self.assertNotIn("local", str(manifest))
        self.assertNotIn("secret", str(manifest))
        with self.assertRaisesRegex(OwnedFault, "independent observation authority"):
            reopen_initial_baselines(manifest, expected, None, budget=None, phase_grants=())
        manifest["files"][0]["candidateSha256"] = "f" * 64
        with self.assertRaisesRegex(OwnedFault, "independently supplied handoff pin"):
            reopen_initial_baselines(manifest, expected, None, budget=None, phase_grants=("independent_evaluation",))
