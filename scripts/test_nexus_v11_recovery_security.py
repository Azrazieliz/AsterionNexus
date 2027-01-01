"""Exact production wiring checks for ownerless Download recovery.

The app's Android Control lease is still device-qualified separately; the
ordinary provider clients are intentionally usable by Gallery, so a missing
Download scope is not a safe fallback.
"""
from pathlib import Path
import re
import sqlite3
import unittest

NEXUS = Path(__file__).resolve().parents[1] / "app/src/main/java/com/asterion/nexus"
NETWORK = Path(__file__).resolve().parents[1] / "rounder/src/main/java/com/openlocal/office/core/FgDownloadNetwork.java"


class ElectionRecoverySecurity(unittest.TestCase):
    def test_ownerless_metadata_and_original_readback_share_attested_scope(self):
        actual = (NEXUS / "NexusDownloadV11ElectionRecovery.kt").read_text()
        runtime = (NEXUS / "NexusDownloadV11Runtime.kt").read_text()
        start = actual.index("FgDownloadNetwork.begin(c).use{network->")
        end = actual.index("Outcome.Verified(r)", start)
        # NoWrite facts are durable local journal decisions; they do not
        # require network or prematurely revive a stopped objective.
        self.assertLess(actual.index("if(state.opt(\"fileWriteStarted\")==false)"), start)
        self.assertLess(actual.index("Outcome.NoWrite"), start)
        for provider_call in (
            "FgTeraboxClient.forScope", "cloud.existingDirectory", "cloud.directoryIdentity",
            "cloud.confirmedPathAbsent", "cloud.selectedFileMetadata",
            "NexusCloudPublication.provePrivateV11", "registerVerifiedRemote"
        ):
            self.assertLess(start, actual.index(provider_call))
            self.assertLess(actual.rindex(provider_call), end)
        self.assertIn("network.checkCurrent()", actual[start:end])
        self.assertRegex(actual[start:end],r"current\(\)\s*// This is local admission")
        self.assertIn("NexusDownloadV11ElectionRecovery.reconcile(c,election,stop)", runtime)
        # The older already-proved receipt path still uses the publisher's
        # own protected verification, then reads local Registry facts.
        self.assertLess(actual.index("NexusDownloadV11Publication.verify"), start)
        publication = (NEXUS / "NexusDownloadV11Publication.kt").read_text().split("override fun verify(", 1)[1]
        self.assertLess(publication.index("FgDownloadNetwork.begin"), publication.index("cloud.selectedFileMetadata"))
        network = NETWORK.read_text()
        self.assertIn("lease==null?(HttpURLConnection)url.openConnection()", network)
        self.assertIn("if(controlEpoch(context,network)==null)throw unavailable()", network)

    def test_route_interruption_retains_election_and_retries_durable_revision(self):
        recovery = (NEXUS / "NexusDownloadV11ElectionRecovery.kt").read_text()
        runtime = (NEXUS / "NexusDownloadV11Runtime.kt").read_text()
        store = (NEXUS / "NexusDownloadV11Store.kt").read_text()
        catch = recovery.split("catch(interrupted:InterruptedIOException){", 1)[1].split("catch(interrupted:InterruptedException)", 1)[0]
        self.assertIn("active(stop)", catch)
        self.assertIn("Outcome.Pending", catch)
        self.assertIn("store.deferContentElection(election,System.currentTimeMillis()+60_000L)", runtime)
        self.assertIn("recoveryTurns.next(candidates,revision={it.updated})", runtime)
        defer = store.split("fun deferContentElection(", 1)[1].split("fun settleContentElection(", 1)[0]
        self.assertIn("old.updated!=expected.updated", defer)
        self.assertIn("Math.addExact(old.updated,1L)", defer)
        self.assertIn("account=? AND sha=? AND bytes=? AND token=? AND delivery_key=?", defer)

    def test_destructive_duplicate_study_cannot_relabel_generic_proof_as_fresh(self):
        identity = (NEXUS / "NexusCloudIdentity.kt").read_text().split("fun verifySelectedResumable(", 1)[1].split("fun verifySelectedTo(", 1)[0]
        duplicate = (NEXUS / "NexusLibraryDuplicateDiscovery.kt").read_text()
        self.assertIn("requireFresh:Boolean=false", identity)
        self.assertIn("if(requireFresh)null else verifiedRegistration", identity)
        self.assertLess(identity.index("if(requireFresh)null"), identity.index("journal.verifyDigests"))
        self.assertIn("revision.modified,remote.bytes,remote.md5", identity)
        self.assertIn("registerVerifiedRemoteFromReadback", identity)
        self.assertIn("mime,title,measured.first", identity)
        self.assertIn("remote,{!active()},requireFresh=true", duplicate)
        self.assertIn("exactlyReadNow=retained==null", duplicate)

    def test_post_ack_keeper_recovery_requires_current_exact_location_and_full_proof(self):
        cleanup = (NEXUS / "NexusVerifiedCleanup.kt").read_text()
        operation = (NEXUS / "NexusCloudOperations.kt").read_text()
        resolve = cleanup.split("private fun resolveKeeper(", 1)[1].split("data class Completion(", 1)[0]
        self.assertIn("currentExactObjectLocation(c,selected.account,selected.fsId,selected.bytes,selected.md5)", resolve)
        self.assertIn("next.modified==modified&&verified", resolve)
        self.assertIn("requireFresh=true", resolve)
        self.assertIn("original.sha256==sha&&verified", resolve)
        self.assertIn("return Keeper.Pending", resolve)
        finish = cleanup.split("fun finish(", 1)[1]
        self.assertIn("FgActiveOriginalUse.read(c,r.account,r.path,r.fsId)", finish)
        self.assertIn("finally{survivorLease?.close()}", finish)
        self.assertIn("Keeper.Unavailable->null", finish)
        self.assertIn("Keeper.Pending->return incomplete()", finish)
        self.assertIn("selected survivor location unavailable", finish)
        self.assertIn('"DELETED",custodyNote', operation)
        self.assertIn('if(result.error.isBlank())"Duplicate removed; survivor preserved"', operation)

    def test_relocated_keeper_rebind_only_stale_exact_valid_object(self):
        source = (NEXUS / "NexusDownloadV11Store.kt").read_text()
        cleanup = source.split("fun markExactDuplicateRemote(", 1)[1].split("fun markVerifiedJunkRemote(", 1)[0]
        where = re.search(r'db.update\("objects",values\("path" to survivor.path\),\s*"([^"]+)"', cleanup).group(1)
        db = sqlite3.connect(":memory:")
        self.addCleanup(db.close)
        db.execute("""CREATE TABLE objects(id INTEGER PRIMARY KEY,account,remote_id,sha,bytes,checksum,valid,verified_at,path)""")
        db.executemany("INSERT INTO objects VALUES(?,?,?,?,?,?,?,?,?)", [
            (1, "owner", 7, "sha", 21, "AbC", 1, 100, "/old"),
            (2, "foreign", 7, "sha", 21, "abc", 1, 100, "/foreign"),
            (3, "owner", 7, "different", 21, "abc", 1, 100, "/different"),
            (4, "owner", 7, "sha", 22, "abc", 1, 100, "/extent"),
            (5, "owner", 7, "sha", 21, "wrong", 1, 100, "/checksum"),
            (6, "owner", 7, "sha", 21, "abc", 0, 100, "/invalid"),
            (7, "owner", 7, "sha", 21, "abc", 1, 200, "/newer"),
        ])
        self.assertEqual(db.execute("UPDATE objects SET path=? WHERE "+where, ("/new", "owner", 7, "sha", 21, "abc", 150)).rowcount, 1)
        self.assertEqual([r[0] for r in db.execute("SELECT path FROM objects ORDER BY id")],
                         ["/new", "/foreign", "/different", "/extent", "/checksum", "/invalid", "/newer"])


if __name__ == "__main__":
    unittest.main()
