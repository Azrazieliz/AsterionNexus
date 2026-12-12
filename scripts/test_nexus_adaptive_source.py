#!/usr/bin/env python3
"""Offline SQL regressions for moving one exact provider registration."""
from pathlib import Path
import re
import sqlite3
import unittest

ROOT = Path(__file__).resolve().parents[1]
SOURCE = (ROOT / "app/src/main/java/com/azrael/pixivdumpsync/SourceIndex.kt").read_text()
METHOD = SOURCE.split("internal fun moveRegisteredWebsite(", 1)[1].split("fun sources()", 1)[0]
SCHEMA = re.search(r'db.execSQL\("""(CREATE TABLE sources\(.*?)"""\)', SOURCE, re.S).group(1)
MOVE = re.search(r'"(UPDATE sources SET module_area=.*?history_epoch=\?)"', METHOD).group(1)

class ExactWebsiteModuleTest(unittest.TestCase):
    def setUp(self):
        self.db = sqlite3.connect(":memory:")
        self.addCleanup(self.db.close)
        self.db.execute(SCHEMA)
        self.db.executemany("INSERT INTO sources(url,name,area,module_area,adapter,enabled,cursor,error,history_epoch) VALUES(?,?,?,?,?,?,?,?,?)", [
            ("https://catalog.example/a","a","VIDEOS","VIDEOS","adaptive_pending",0,None,"old error",4),
            ("https://catalog.example/b","b","VIDEOS","VIDEOS","adaptive_pending",0,None,"other",7),
            ("https://catalog.example/c","c","VIDEOS","VIDEOS","adaptive",1,"p2","index warning",9),
        ])

    def state(self, suffix):
        return self.db.execute("SELECT module_area,area,history_epoch,error,enabled,cursor FROM sources WHERE url=?", ("https://catalog.example/"+suffix,)).fetchone()

    def test_move_pending_only_invalidates_the_selected_site(self):
        self.assertIn("it.url==address", METHOD)
        self.assertIn("Math.addExact(site.historyEpoch,1L)", METHOD)
        self.assertEqual(self.db.execute(MOVE, ("HENTAI","HENTAI",5,1,"https://catalog.example/a","adaptive_pending","VIDEOS",4)).rowcount,1)
        self.assertEqual(self.state("a"), ("HENTAI","HENTAI",5,"Adaptation pending",0,None))
        self.assertEqual(self.state("b"), ("VIDEOS","VIDEOS",7,"other",0,None))
        self.assertEqual(self.db.execute(MOVE, ("ARTWORK","ARTWORK",5,1,"https://catalog.example/a","adaptive_pending","VIDEOS",4)).rowcount,0)

    def test_registered_source_identity_precedes_host_fallback(self):
        scope = SOURCE.split("private fun nexusRegistrationAddresses(", 1)[1].split("internal fun nexusCatalogueSlice(", 1)[0]
        self.assertIn("it.url==source", scope)
        self.assertLess(scope.index("return listOf(exact.url)"), scope.index("SiteControls.key(source)"))
        self.assertEqual(SOURCE.count("val addresses=nexusRegistrationAddresses(source)"), 2)

    def test_ambiguous_host_never_selects_or_registers_an_arbitrary_path(self):
        actions = (ROOT / "app/src/main/java/com/azrael/pixivdumpsync/AdaptiveProviderActions.kt").read_text()
        discovery = actions.split("fun registeredWebsite(", 1)[1].split("fun supports(", 1)[0]
        self.assertIn("registeredChoices(context,address).singleOrNull()", discovery)
        self.assertIn("if(exact.isNotEmpty())exact", discovery)
        prepare = actions.split("fun prepareWebsite(", 1)[1].split("fun resumeWebsite(", 1)[0]
        self.assertLess(prepare.index("check(choices.size<=1)"), prepare.index("registerPendingAdaptive("))

    def test_move_verified_keeps_recipe_authority_and_cursor(self):
        self.assertEqual(self.db.execute(MOVE, ("HENTAI","VIDEOS",9,0,"https://catalog.example/c","adaptive","VIDEOS",9)).rowcount,1)
        self.assertEqual(self.state("c"), ("HENTAI","VIDEOS",9,"index warning",1,"p2"))
        self.assertEqual(self.state("b"), ("VIDEOS","VIDEOS",7,"other",0,None))

if __name__ == "__main__":
    unittest.main()
