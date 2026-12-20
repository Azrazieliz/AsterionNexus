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

    def test_stop_and_retry_invalidate_exact_work_without_reactivation(self):
        module = (ROOT / "app/src/main/java/com/azrael/pixivdumpsync/PendingAdaptation.kt").read_text()
        stopped = re.search(r'const val STOPPED = "([^"]+)"', module).group(1)
        change = re.search(r'"(UPDATE sources SET error=\?,history_epoch=\? WHERE [^"]+)"', SOURCE).group(1)
        progress = re.search(r'"(url=\? AND adapter=\? AND area=\? AND history_epoch=\? AND COALESCE[^"]+)"', SOURCE).group(1)
        admission = re.search(r'"""(SELECT adapter,area,cursor,history_complete,history_epoch,enabled[^"]+?)"""', SOURCE).group(1)
        def hold(path, epoch, stop):
            return self.db.execute(change,(stopped if stop else "Adaptation pending",epoch+1,
                "https://catalog.example/"+path,"VIDEOS",epoch,stopped,int(not stop))).rowcount
        address = "https://catalog.example/a"
        self.assertEqual(hold("a",4,True),1)
        self.assertEqual(hold("a",4,True),0)
        self.assertEqual(hold("b",7,False),0)
        self.assertEqual(hold("c",9,True),0)
        self.assertEqual(self.state("a"),("VIDEOS","VIDEOS",5,stopped,0,None))
        self.assertEqual(self.state("b"),("VIDEOS","VIDEOS",7,"other",0,None))
        self.assertEqual(self.state("c"),("VIDEOS","VIDEOS",9,"index warning",1,"p2"))
        for epoch in (4,5):
            self.assertEqual(self.db.execute("UPDATE sources SET error='late' WHERE "+progress,
                (address,"adaptive_pending","VIDEOS",epoch,stopped)).rowcount,0)
        self.assertIsNone(self.db.execute(admission,(address,stopped)).fetchone())
        self.assertEqual(hold("a",5,False),1)
        self.assertEqual(hold("a",5,False),0)
        self.assertEqual(self.db.execute(admission,(address,stopped)).fetchone(),
                         ("adaptive_pending","VIDEOS",None,0,6,0))
        pending = SOURCE.split("private fun pendingChecks(",1)[1].split("private fun deferCheck(",1)[0]
        self.assertIn("it in stopped||prefs.contains(it)",pending)
        self.assertIn("address in stopped",pending)

    def test_admission_counts_only_the_exact_bound_proof(self):
        entries = re.search(r'db.execSQL\("""(CREATE TABLE entries\(.*?)"""\)', SOURCE, re.S).group(1)
        self.db.execute(entries)
        owner, other = ("https://catalog.example/"+name for name in ("a","b"))
        owned, foreign = owner+"/one", other+"/two"
        self.db.executemany("INSERT INTO entries(url,source,title,area,kind,discovered_at,queued) VALUES(?,?,'Neutral','VIDEOS','provider_video',42,1)",
                            [(owned,owner),(foreign,other)])
        binding = SOURCE.split("if(verified!=null){",1)[1].split("// A stable insertion sequence",1)[0]
        self.assertIn("val bound=db.update",binding)
        self.assertIn("item.area==area && bound==1)admittedRepair++",binding)
        self.assertEqual(SOURCE.count("admittedRepair++"),1)
        exact = re.search(r'"(url=\? AND source=\? AND area=\? AND discovery_only=0 AND kind=\?)"',binding).group(1)
        def bind(url,kind="provider_video",area="VIDEOS"):
            return self.db.execute("UPDATE entries SET adaptive_recipe='local',adaptive_recipe_epoch=5 WHERE "+exact,
                                   (url,owner,area,kind)).rowcount
        self.assertEqual(bind(foreign),0)
        self.assertEqual(bind(owned,"provider_file"),0)
        self.assertEqual(bind(owned,area="BOOKS"),0)
        self.assertEqual(bind(owned),1)
        self.assertEqual(self.db.execute("SELECT source,queued,adaptive_recipe_epoch FROM entries ORDER BY source").fetchall(),
                         [(owner,1,5),(other,1,None)])

    def test_move_pending_only_invalidates_the_selected_site(self):
        self.assertIn("exactSource(address)?.takeUnless", METHOD)
        self.assertIn("stmt.bindString(5,site.url)", METHOD)
        exact_lookup = SOURCE.split("internal fun exactSource(",1)[1].split("private fun readSources(",1)[1].split("private fun ",1)[0]
        self.assertIn('else "WHERE url=?"', exact_lookup)
        self.assertIn("address?.let{arrayOf(it)}", exact_lookup)
        self.assertIn("Math.addExact(site.historyEpoch,1L)", METHOD)
        self.assertEqual(self.db.execute(MOVE, ("HENTAI","HENTAI",5,1,"https://catalog.example/a","adaptive_pending","VIDEOS",4)).rowcount,1)
        self.assertEqual(self.state("a"), ("HENTAI","HENTAI",5,"Adaptation pending",0,None))
        self.assertEqual(self.state("b"), ("VIDEOS","VIDEOS",7,"other",0,None))
        self.assertEqual(self.db.execute(MOVE, ("ARTWORK","ARTWORK",5,1,"https://catalog.example/a","adaptive_pending","VIDEOS",4)).rowcount,0)

    def test_removed_registration_does_not_redirect_to_sibling_catalogues(self):
        scope = SOURCE.split("internal fun nexusCatalogueSlice(",1)[1].split("internal data class DiscoveryPosition",1)[0]
        self.assertNotIn("SiteControls.key", scope)
        self.assertIn('where.add("entries.discovery_only=0")',scope)
        joined = re.search(r'(FROM entries JOIN sources s ON s.url=entries.source WHERE )"',scope).group(1)
        exact = re.search(r'if\(source!=null\)\{where.add\("([^"]+)"\);args.add\(source\)\}', scope).group(1)
        entries = re.search(r'db.execSQL\("""(CREATE TABLE entries\(.*?)"""\)', SOURCE, re.S).group(1)
        self.db.execute(entries)
        base = "https://catalog.example/"
        self.db.executemany("INSERT INTO entries(url,source,title,area,kind,discovered_at,discovery_only) VALUES(?,?,'Title','VIDEOS','video',42,?)",
                            [(s,base+s,0) for s in ("a","b","c")]+[("private",base+"a",1)])
        def rows(selected):
            return self.db.execute("SELECT entries.url "+joined+"entries.discovery_only=0 AND "+exact,(base+selected,)).fetchall()
        self.assertEqual(rows("a"),[("a",)])
        self.assertEqual(rows(""),[])
        self.db.execute("DELETE FROM sources WHERE url=?",(base+"a",))
        self.assertEqual(rows("a"),[])
        self.assertEqual(rows("b"),[("b",)])
        self.assertEqual(rows("c"),[("c",)])

    def test_alternate_website_admission_checks_before_normalization_or_write(self):
        actions = (ROOT / "app/src/main/java/com/azrael/pixivdumpsync/AdaptiveProviderActions.kt").read_text()
        parser = actions.split("fun websiteAddress(",1)[1].split("private fun inspectable(",1)[0]
        for marker in ("'?' in address", "'#' in address", "1..4095"):
            self.assertLess(parser.index(marker),parser.index("AdaptiveProviderUrl.parse(address)"))
        prepare = actions.split("fun prepareWebsite(",1)[1].split("fun resumeWebsite(",1)[0]
        self.assertLess(prepare.index("websiteAddress(address)"),prepare.index("registerPendingAdaptive("))
        pending = SOURCE.split("fun registerPendingAdaptive(",1)[1].split("fun recordPendingAdaptation(",1)[0]
        self.assertLess(pending.index("websiteAddress(url)"),pending.index("insertWithOnConflict("))

    def test_ambiguous_host_never_selects_or_registers_an_arbitrary_path(self):
        actions = (ROOT / "app/src/main/java/com/azrael/pixivdumpsync/AdaptiveProviderActions.kt").read_text()
        discovery = actions.split("fun registeredWebsite(", 1)[1].split("fun supports(", 1)[0]
        self.assertIn("registeredChoices(context,address).singleOrNull()", discovery)
        self.assertIn("matchingRegistrations(normalized)", discovery)
        matcher = SOURCE.split("internal fun matchingRegistrations(",1)[1].split("private fun readSources(",1)[0]
        self.assertLess(matcher.index("exactSource(address)?.let{return listOf(it)}"),matcher.index("SELECT url FROM sources"))
        self.assertIn("SiteControls.registrationKey(url)==key",matcher)
        self.assertIn("matches.size<2",matcher)
        self.assertIn("matches.mapNotNull(::exactSource)",matcher)
        prepare = actions.split("fun prepareWebsite(", 1)[1].split("fun resumeWebsite(", 1)[0]
        self.assertLess(prepare.index("check(choices.size<=1)"), prepare.index("registerPendingAdaptive("))

    def test_management_selects_one_path_and_does_not_change_sibling_sync(self):
        panel = (ROOT / "app/src/main/java/com/azrael/pixivdumpsync/SourceIndexPanel.kt").read_text()
        menu = panel.split("internal fun showStatus(",1)[1]
        self.assertIn("siblings.singleOrNull{it.url==selected[host]}",menu)
        self.assertLess(menu.index("if(site==null)return root"),menu.index("SourceIndex.moveRegisteredWebsite("))
        self.assertNotIn("SourceIndex.assignWebsiteModule(",menu)
        ready = menu.index("if(site==null)return root")
        self.assertLess(ready,menu.index("SiteControls.explicitlyEnabled(a,site.url)"))
        self.assertLess(ready,menu.index("SiteControls.setSync(a,site.url,enabled)"))
        self.assertNotIn("SiteControls.setSync(a,host",menu)
        delegate = SOURCE.split("fun assignWebsiteModule(context:",1)[1].split("fun moveRegisteredWebsite(context:",1)[0]
        self.assertIn("moveRegisteredWebsite(context,address,module)",delegate)

    def test_move_verified_keeps_recipe_authority_and_cursor(self):
        self.assertEqual(self.db.execute(MOVE, ("HENTAI","VIDEOS",9,0,"https://catalog.example/c","adaptive","VIDEOS",9)).rowcount,1)
        self.assertEqual(self.state("c"), ("HENTAI","VIDEOS",9,"index warning",1,"p2"))
        self.assertEqual(self.state("b"), ("VIDEOS","VIDEOS",7,"other",0,None))

if __name__ == "__main__":
    unittest.main()
