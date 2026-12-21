#!/usr/bin/env python3
"""Check that choosing a signed task opens an already approved edition."""
from pathlib import Path
import unittest

app = Path(__file__).resolve().parents[1] / "app/src/main/java/com/asterion/nexus"


class OrdinaryEdition(unittest.TestCase):
    def test_retained_pack_makes_the_normal_choice_reachable(self):
        launcher = (app / "NexusFirstUse.kt").read_text()
        self.assertIn("NexusIntegratedExecutables.hasIndexedGeneralSource(app,profile)", launcher)
        self.assertIn("val canOpen=observed?.edition==true||savedSourceIndexed||", launcher)
        self.assertIn('if(profile=="E09")"Choose Knowledge type" else "Choose Knowledge"', launcher)
        index = (app / "NexusIntegratedExecutables.kt").read_text().split("fun hasIndexedGeneralSource(", 1)[1]
        index = index.split("private fun currentGeneralEdition", 1)[0]
        self.assertIn("NexusExecutablePack.installed(c)", index)
        self.assertIn('!row.optBoolean("incomplete")', index)
        self.assertNotIn("install(c,", index)

    def test_only_advanced_preparation_can_lower_pending_learning(self):
        launcher = (app / "NexusFirstUse.kt").read_text()
        direct = launcher.split("if(simpleTask&&imageOpen==null){", 1)[1].split("}else NexusFirstUse.openImage", 1)
        self.assertIn("reopenSavedGeneralEdition(app,profile,signal)", direct[0])
        self.assertNotIn("reconcile(", direct[0])
        self.assertIn("reconcile(app,profile,signal)", direct[1])
        self.assertIn("(!ordinaryStart&&observed?.pending==true", launcher)
        store = (app / "NexusIntegratedExecutables.kt").read_text().split("fun reopenSavedGeneralEdition(", 1)[1]
        exact = store.split("fun hasIndexedGeneralSource", 1)[0]
        self.assertIn("currentGeneralEdition(c,profile,signal) ?: recoverSignedEdition(c,profile,signal)", exact)
        self.assertNotIn("NexusIntegratedLearning.reconcile", exact)


if __name__ == "__main__":
    unittest.main()
