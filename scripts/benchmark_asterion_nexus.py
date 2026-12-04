#!/usr/bin/env python3
"""Compare portable Asterion v2 data and pure policies with existing host representations."""

import hashlib
import json
import platform
import statistics
import sys
import tempfile
import time
import tracemalloc
import zlib
from pathlib import Path

ROOT = Path(__file__).resolve().parents[1]
SDK = ROOT / "vendor/asterion-format"
sys.path.insert(0, str(SDK))

from asterion.engine import Environment
from asterion.store import Package, canonical


def measure(operation, count):
    result = operation()
    observations = []
    for _ in range(count):
        started = time.perf_counter_ns()
        operation()
        observations.append(time.perf_counter_ns() - started)
    tracemalloc.start()
    operation()
    _, peak = tracemalloc.get_traced_memory()
    tracemalloc.stop()
    return result, {"median_us": round(statistics.median(observations) / 1000, 3), "python_peak_bytes": peak}


def trial(directory):
    # A provider procedure contains structure and media type, with no credentials or media URLs.
    recipe = {"listing": "main#archive a[href]", "original": "article#gallery img", "kind": "IMAGE"}
    replacement = {**recipe, "kind": "VIDEO"}
    recipe_file = directory / "recipe.json"
    recipe_file.write_bytes(canonical({"revision": 3, "current": recipe, "previous": replacement}))
    recipe_package = directory / "Provider.astk"
    stored_recipe = {"id": "procedure", "type": "nexus:provider-recipe", "refs": [], "value": recipe}
    with Package(recipe_package, create=True) as package:
        first = package.commit(expected=None, package_id="ProviderProcedure", profile="knowledge", objects=[stored_recipe])
        second = package.commit(expected=first, objects=[{**stored_recipe, "value": replacement}])
        package.restore("main", second, first)
        assert package.object("procedure")["value"] == recipe
        assert package.object("procedure", second)["value"]["kind"] == "VIDEO"

    def read_recipe():
        with Package(recipe_package) as package:
            return package.object("procedure", first)["value"]

    plain, plain_recipe = measure(lambda: json.loads(recipe_file.read_bytes())["current"], 2000)
    portable, indexed_recipe = measure(read_recipe, 2000)
    assert plain == portable == recipe

    taxonomy = ROOT / "fusion/src/main/assets/nexus_reference_knowledge/series_1623_entries.json"
    content = taxonomy.read_bytes()
    expected_hash = hashlib.sha256(content).hexdigest()
    taxonomy_package = directory / "Taxonomy.astk"
    with Package(taxonomy_package, create=True) as package:
        revision = package.commit(expected=None, package_id="NexusSeries", profile="knowledge",
                                  resources={"series": content})

    def decode_taxonomy(data):
        assert hashlib.sha256(data).hexdigest() == expected_hash
        return len(json.loads(data))

    with Package(taxonomy_package) as package:
        count, plain_taxonomy = measure(lambda: decode_taxonomy(taxonomy.read_bytes()), 120)
        count_indexed, indexed_taxonomy = measure(
            lambda: decode_taxonomy(b"".join(package.stream("series", revision))), 120)
        assert count_indexed == count == 1623

    # Compare identical decisions with and without the portable interpreter and receipt.
    minimum_width = {"op": "lt", "args": [{"op": "lit", "value": 799}, {"op": "input", "name": "longEdge"}]}
    operator = {"id": "accept", "type": "core:operator", "refs": [], "value": {
        "inputs": {"longEdge": "int", "verified": "bool"}, "output": "bool",
        "body": {"op": "and", "args": [{"op": "input", "name": "verified"}, minimum_width]}}}
    with Package(directory / "Decision.asterion", create=True) as package:
        package.commit(expected=None, package_id="DiscoveryPolicy", profile="intelligence",
                       objects=[operator], entrypoints=["accept"])
        environment = Environment(package)
        test = [{"longEdge": edge, "verified": flag} for edge in (600, 799, 800, 1920) for flag in (False, True)]

        def direct():
            return [value["verified"] and value["longEdge"] >= 800 for value in test]

        def interpreted():
            return [environment.run("DiscoveryPolicy/accept", value)["result"] for value in test]

        accepted, direct_decision = measure(direct, 2000)
        accepted_indexed, indexed_decision = measure(interpreted, 2000)
        assert accepted == accepted_indexed

    return {
        "host": {"system": platform.system(), "architecture": platform.machine(), "python": platform.python_version()},
        "provider_procedure": {"json": {**plain_recipe, "bytes": recipe_file.stat().st_size},
                               "asterion_v2_two_revisions": {**indexed_recipe, "bytes": recipe_package.stat().st_size}},
        "series_catalogue": {"entries": count, "json": {**plain_taxonomy, "bytes": taxonomy.stat().st_size,
                             "deflated_payload_bytes": len(zlib.compress(content, 6))},
                             "asterion_v2": {**indexed_taxonomy, "bytes": taxonomy_package.stat().st_size}},
        "discovery_policy_eight_equal_cases": {"host_function": direct_decision, "asterion_engine": indexed_decision},
    }


if __name__ == "__main__":
    with tempfile.TemporaryDirectory(prefix="nexus-asterion-benchmark-") as temporary:
        print(json.dumps(trial(Path(temporary)), indent=2))
