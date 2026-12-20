"""Exercise the actual remote import claim/write predicates offline."""
import pathlib
import re
import sqlite3
import unittest

root = pathlib.Path(__file__).resolve().parents[1]
src = (root / "app/src/main/java/com/azrael/pixivdumpsync/TeraBoxRemoteOriginals.kt").read_text()
schema = re.search(r'db.execSQL\("""(CREATE TABLE remote_originals\(.*?\))"""\)', src, re.S).group(1)
fence = re.search(r'writableDatabase.update\("remote_originals",values,\s*"([^"]+)"', src).group(1)
clock = re.search(r',updated_at=(MAX\(updated_at\+1,\?\)) WHERE ', src).group(1)


hold = re.search(r'changeLoginState\(scope,1,"([^"]+)"\)', src)[1]
renew = re.search(r'changeLoginState\(scope,2,"([^"]+)"\)', src)[1]
retry = "".join(re.findall(r'"([^"]+)"',
    src.split('return advance("login_recovery=0",', 1)[1].split('shown.accountScope', 1)[0]))


class RemoteImportRevisionTest(unittest.TestCase):
    def setUp(self):
        self.db = sqlite3.connect(":memory:")
        self.addCleanup(self.db.close)
        self.db.execute(schema)
        self.db.executemany(
            """INSERT INTO remote_originals
               (id,account_scope,url_cipher,category,filename,destination,state,created_at,updated_at,retry_after)
               VALUES ('same',?,'inert','ARTWORK','original.webp','/kept','QUEUED',1000,1000,55)""",
            [("selected",), ("other",)],
        )

    def row(self, account="selected"):
        return self.db.execute(
            "SELECT state,updated_at,destination,task_id,login_recovery,retry_after "
            "FROM remote_originals WHERE id='same' AND account_scope=?", (account,)).fetchone()

    def owner(self, sql):
        self.db.execute(f"UPDATE remote_originals SET {sql},updated_at={clock} WHERE account_scope='selected'", (1000,))

    def worker(self, sql, state, rev, next_rev):
        return self.db.execute(
            f"UPDATE remote_originals SET {sql},updated_at=? WHERE {fence}",
            (next_rev, "same", "selected", state, rev)).rowcount

    def test_pause_resume_and_cancel_reject_an_old_worker_even_at_same_clock(self):
        self.owner("state='PAUSED'")
        self.assertEqual(self.worker("state='ERROR'", "QUEUED", 1000, 1001), 0)
        self.assertEqual(self.row(), ("PAUSED", 1001, "/kept", None, 0, 55))
        self.owner("state='QUEUED'")
        self.assertEqual(self.worker("state='SUBMITTED'", "QUEUED", 1000, 1001), 0)
        self.owner("state='CANCELLED'")
        self.assertEqual(self.worker("state='QUEUED'", "QUEUED", 1002, 1003), 0)
        self.assertEqual(self.row(), ("CANCELLED", 1003, "/kept", None, 0, 55))
        self.assertEqual(self.row("other"), ("QUEUED", 1000, "/kept", None, 0, 55))

    def test_submit_claim_owns_the_exact_account_path_before_any_post(self):
        # Both workers independently observed an empty destination before either
        # sent anything. Only the atomic database claim may authorize a POST.
        claim = re.search(r'db.compileStatement\("""(UPDATE remote_originals SET state=\'SUBMITTED\'.*?)"""\)', src, re.S)[1]
        args = lambda scope,key,old: (61000,old+1,scope,key,"original.webp","/kept",old,4)
        self.db.execute("""INSERT INTO remote_originals (id,account_scope,url_cipher,category,
            filename,destination,state,created_at,updated_at) VALUES
            ('second','selected','other-url','ARTWORK','original.webp','/kept','QUEUED',1000,1000)""")
        self.assertEqual(self.db.execute(claim,args("selected","same",1000)).rowcount,1)
        self.assertEqual(self.db.execute(claim,args("selected","second",1000)).rowcount,0)
        self.assertEqual(self.db.execute(claim,args("selected","same",1000)).rowcount,0)
        # Reopening the queue after an uncertain POST must still forbid a second
        # reservation; a matching name/id in another account is independent.
        self.db.commit()
        reopened=sqlite3.connect(":memory:")
        self.addCleanup(reopened.close)
        self.db.backup(reopened)
        self.assertEqual(reopened.execute(claim,args("selected","second",1000)).rowcount,0)
        self.assertEqual(reopened.execute(claim,args("other","same",1000)).rowcount,1)
        reopened.execute("UPDATE remote_originals SET state='VERIFIED' WHERE account_scope='selected' AND id='same'")
        self.assertEqual(reopened.execute(claim,args("selected","second",1000)).rowcount,0)
        handler=src.split('val retryAt=System.currentTimeMillis()+60_000L',1)[1]
        self.assertLess(handler.index('claimSubmission(account,job,retryAt)?:continue'),
                        handler.index('client.submitRemoteOriginal('))

    def test_cross_mode_reselect_uses_only_exact_url_and_account_before_any_new_transfer(self):
        reuse=re.search(r'val reuseLookup="""(.*?)"""',src,re.S)[1]
        self.db.execute("UPDATE remote_originals SET state='SUBMITTED',task_id='same-task' WHERE account_scope='selected'")
        self.db.execute("UPDATE remote_originals SET state='VERIFIED',task_id='other-task' WHERE account_scope='other'")
        self.db.execute("""INSERT INTO remote_originals
            (id,account_scope,url_cipher,category,filename,destination,state,created_at,updated_at)
            VALUES ('lookalike','selected','different-url','ARTWORK','original.webp','/kept','VERIFIED',1000,1000)""")
        self.db.execute("UPDATE remote_originals SET remote_size=22,remote_fs_id=101,remote_path='/kept/original.webp'")
        exact=self.db.execute(reuse,("same","selected")).fetchone()
        self.assertEqual(exact[:5],("SUBMITTED","ARTWORK","original.webp","/kept","/kept/original.webp"))
        self.assertEqual(self.db.execute(reuse,("same","unknown")).fetchall(),[])
        self.assertEqual(self.db.execute(reuse,("missing","selected")).fetchall(),[])
        self.assertEqual(self.db.execute(reuse,("same","other")).fetchone()[0],"VERIFIED")
        self.db.execute("UPDATE remote_originals SET state='CANCELLED' WHERE id='same' AND account_scope='selected'")
        self.assertEqual(self.db.execute(reuse,("same","selected")).fetchall(),[])
        source=src.split("internal fun reopenTrackedSelection(",1)[1]
        self.assertLess(source.index("priorSelection(id,uploadScope)"),source.index("cloud.readRange("))
        self.assertIn("revision.requireDetails(cloud.selectedFileDetails(revision.path))",source)
        self.assertIn("check(priorSelection(id,uploadScope)==record)",source)
        workspace=(root / "app/src/main/java/com/asterion/nexus/NexusUnifiedWorkspace.kt").read_text()
        selection=workspace.split("internal suspend fun acquireNexusEntry(",1)[1]
        self.assertLess(selection.index("cloudQueue.reopenTrackedSelection("),
                        selection.index("NexusDownloadStaging.enqueue("))
        self.assertLess(selection.index("cloudQueue.reopenTrackedSelection("),
                        selection.index("NexusDirectAcquisitionWorker.submitSharedPublicResult("))

    def test_exact_fresh_destination_claim_and_accepted_task_are_retained(self):
        self.assertEqual(self.worker("destination='/wanted'", "QUEUED", 1000, 1001), 1)
        self.assertEqual(self.worker("state='SUBMITTED',retry_after=61000", "QUEUED", 1000, 1001), 0)
        self.assertEqual(self.worker("state='SUBMITTED',retry_after=61000", "QUEUED", 1001, 1002), 1)
        self.assertEqual(self.worker("task_id='typed-server-receipt'", "SUBMITTED", 1002, 1003), 1)
        self.assertEqual(self.row(), ("SUBMITTED", 1003, "/wanted", "typed-server-receipt", 0, 61000))

    def test_late_metadata_rejection_uses_exact_renewal_without_a_new_submission(self):
        handler = src.split("}catch(e:Exception){\n                    if(lease", 1)[1]
        branch = handler.split('val submittedOrUncertain=job.state=="SUBMITTED"', 1)[0]
        self.assertIn('e is FgTeraboxClient.MetadataFailure&&e.sessionExpired', branch)
        self.assertIn('e.operation in setOf("directory listing","file metadata")', branch)
        self.assertLess(branch.index("!cancelled()&&NduSettings.holdRemoteImports(ctx,lease,e)"), branch.index("break"))
        self.assertEqual(self.worker("state='SUBMITTED',task_id='accepted',attempts=4,task_page=23", "QUEUED", 1000, 1001), 1)
        for key, state in [("queued", "QUEUED"), ("paused", "PAUSED"), ("done", "VERIFIED"), ("stopped", "CANCELLED")]:
            self.db.execute("""INSERT INTO remote_originals
                (id,account_scope,url_cipher,category,filename,destination,state,created_at,updated_at,retry_after,attempts,task_page)
                VALUES (?,'selected','inert','ARTWORK','original.webp','/kept',?,1000,1000,55,4,23)""",
                (key, state))
        self.assertEqual(self.db.execute(
            f"UPDATE remote_originals SET login_recovery=1,updated_at={clock} WHERE account_scope=? AND " + hold,
            (1010, "selected")).rowcount, 2)
        self.assertEqual(self.worker("state='ERROR',attempts=5", "SUBMITTED", 1001, 1011), 0)
        self.db.commit()
        reopened = sqlite3.connect(":memory:")
        self.addCleanup(reopened.close)
        self.db.backup(reopened)
        self.db = reopened
        self.assertEqual(reopened.execute(
            f"UPDATE remote_originals SET login_recovery=2,updated_at={clock} WHERE account_scope=? AND " + renew,
            (1020, "selected")).rowcount, 2)
        self.assertEqual(self.row(), ("SUBMITTED", 1020, "/kept", "accepted", 2, 55))
        owner_retry=f"UPDATE remote_originals SET login_recovery=0,updated_at={clock} WHERE "+retry
        exact=(1030,"selected","same","SUBMITTED","ARTWORK","original.webp","/kept","accepted",1020)
        self.assertEqual(reopened.execute(owner_retry,exact[:-1]+(1010,)).rowcount,0)
        self.assertEqual(reopened.execute(owner_retry,exact).rowcount,1)
        self.assertEqual(self.row(), ("SUBMITTED", 1030, "/kept", "accepted", 0, 55))
        self.assertEqual(reopened.execute("SELECT id,state,login_recovery,attempts,task_page FROM remote_originals "
            "WHERE account_scope='selected' ORDER BY id").fetchall(), [
            ("done","VERIFIED",0,4,23), ("paused","PAUSED",0,4,23), ("queued","QUEUED",2,4,23),
            ("same","SUBMITTED",0,4,23), ("stopped","CANCELLED",0,4,23)])
        self.assertEqual(self.row("other"), ("QUEUED", 1000, "/kept", None, 0, 55))

    def test_paused_login_requires_fresh_query_only_verification(self):
        self.assertEqual(self.worker("state='SUBMITTED',task_id='accepted'", "QUEUED", 1000, 1001), 1)
        self.owner("login_recovery=1")
        self.assertEqual(self.worker("state='VERIFIED'", "SUBMITTED", 1001, 1002), 0)
        self.owner("login_recovery=2")
        self.owner("login_recovery=0")
        self.assertEqual(self.worker("state='VERIFIED'", "SUBMITTED", 1001, 1002), 0)
        self.assertEqual(self.row(), ("SUBMITTED", 1004, "/kept", "accepted", 0, 55))
        self.assertEqual(self.worker("state='VERIFIED'", "SUBMITTED", 1004, 1005), 1)
        self.assertEqual(self.row(), ("VERIFIED", 1005, "/kept", "accepted", 0, 55))
        claim = src.index('job=job.copy(state="SUBMITTED"')
        self.assertLess(claim, src.index("client.submitRemoteOriginal("))
        self.assertEqual(src.count("client.submitRemoteOriginal("), 1)


if __name__ == "__main__":
    unittest.main()
