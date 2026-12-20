"""Offline wiring checks for NX11-D031/D032/D039. No Android or provider access."""
from pathlib import Path
import re
import unittest


SOURCE = Path(__file__).resolve().parents[1] / "app/src/main/java/com/asterion/nexus"


def area(filename, start, end):
    return (SOURCE / filename).read_text(encoding="utf-8").split(start, 1)[1].split(end, 1)[0]


class CatalogueRecoveryTest(unittest.TestCase):
    def test_receipt_retry_replays_locally_before_any_provider_action(self):
        replay = area("NexusOnlineFederation.kt", "fun initialize(", "fun load(page:")
        self.assertIn("NexusPublicSearchJournal.restore(", replay)
        self.assertNotIn("AsterionSearchHub.searchForNexus", replay)
        self.assertIn("start=autoStart&&records.isEmpty()", replay)
        self.assertIn("if(start&&token==epoch)load(0)", replay)
        self.assertIn("if(token==epoch)stopped=true", replay)
        retry = area("NexusOnlineFederation.kt", "if(NexusOnlineFederationPolicy.needsReceiptRetry(", "Retry retained search")
        self.assertRegex(retry, r"group\.restored,group\.busy,group\.stopped,group\.restoreError\)\)\s*TextButton\(onClick=\{group\.initialize\(autoStart=false\)\}\)")
        self.assertNotIn("group.load(", retry)

    def test_stopped_or_failed_reads_cannot_report_successful_empty_coverage(self):
        state = area("NexusOnlineFederation.kt", "val showWebsiteOverview=", "DisposableEffect(websites,public)")
        self.assertIn("websites.stopped,websites.problem.isNotBlank()", state)
        self.assertIn("includesRetained&&NexusOnlineFederationPolicy.coverageInterrupted(", state)
        self.assertIn("scopedPublic.count{", state)
        self.assertIn("it.stopped,it.restoreError,it.errors.isNotEmpty()", state)
        self.assertIn("if(retainedInterrupted)1 else 0", state)
        view = area("NexusOnlineFederation.kt", 'key="retained-heading"', 'key="retained-more"')
        self.assertIn('if(!showWebsiteOverview)Text("No matching indexed items"', view)
        self.assertIn("websites.load(true)", view)

    def test_each_failed_page_can_retry_without_replaying_the_first_error(self):
        recovery = area("NexusOnlineFederation.kt", "fun retry(page:Int)", "fun stop()")
        self.assertIn("if(!restored){initialize();return}", recovery)
        self.assertIn("if(page in errors)load(page)", recovery)
        self.assertNotIn("minOrNull", recovery)
        chooser = area("NexusOnlineFederation.kt", "group.errors.toSortedMap()", 'Text("Close")')
        self.assertIn("group.retry(page)", chooser)
        self.assertIn("group.restored&&!group.busy", chooser)

    def test_retained_search_uses_owner_assignment_without_changing_original_recipe(self):
        search = area("NexusOnlineFederation.kt", "private class RetainedWebsitePages", "internal fun NexusOnlineFederation(")
        loaded = re.search(r"val (\w+)\s*=\s*SourceIndex\.retainedWebsiteSlice", search)
        self.assertIsNotNone(loaded)
        self.assertIn("NexusOnlineFederationPolicy.retainedModules(mode)", search)
        # Inspect the actual page returned by the pinned read, not a local
        # variable name. Kotlin tests exercise its exact routed projection.
        self.assertRegex(search, rf"\b{loaded[1]}\.entries\.map\s*\{{\s*it\.nexusEntry\(\)\s*\}}")
        self.assertNotIn("accepts(mode,it.area)", search)
        menu = area("NexusUnifiedWorkspace.kt", "DropdownMenu(expanded=providerOptions", "val needsAttention=scoped")
        self.assertIn("providers.forEach{provider->", menu)
        self.assertIn("chosenProvider=provider.url", menu)
        self.assertNotIn("groupBy{SiteControls.key", menu)

    def test_manual_refresh_does_not_clear_results_or_advance_a_failed_cursor(self):
        scope = area("NexusUnifiedWorkspace.kt", "private fun NexusAcquisitionCatalog(", "fun indexWebsite(")
        self.assertIn("NexusCatalogScope.FeedKey(area,appliedQuery,sourceFilter,discovery,suggestions,refresh)", scope)
        for state in ("rows", "providers", "catalogueNext", "catalogPage", "busy", "loadFailed"):
            self.assertIn(f"var {state} by remember(feedKey)", scope)
        self.assertIn("var busy by remember(feedKey){mutableStateOf(true)}", scope)
        self.assertIn("controls=false;busy=true;catalogPage=0;retryLoad++", scope)
        self.assertIn("NexusCatalogScope.emptyHeading(loadFailed,", scope)
        self.assertIn("if(loadFailed)retryLoad++ else catalogPage++", scope)
        read = scope.split("LaunchedEffect(feedKey,catalogPage,retryLoad)", 1)[1].split("DisposableEffect(Unit)", 1)[0]
        self.assertIn("val cursor=if(first)null else catalogueNext", read)
        self.assertIn("SourceIndex.nexusCatalogueSlice(ctx,feedKey.query,feedKey.area,feedKey.source,cursor)", read)
        self.assertIn("check(page.next==null||page.next!=cursor)", read)
        before, after = read.split("return@LaunchedEffect", 1)
        self.assertIn("loadFailed=true", before)
        self.assertIsNone(re.search(r"\b(?:rows|providers|catalogueNext)\s*=(?!=)", before))
        success, failure = after.split("catch(e:CancellationException)", 1)
        self.assertIn("catalogueNext=batch.next", success)
        self.assertIn("providers=batch.sources", success)
        self.assertIn("loadFailed=true", failure)
        self.assertIsNone(re.search(r"\b(?:rows|providers|catalogueNext)\s*=(?!=)", failure))


if __name__ == "__main__":
    unittest.main()
