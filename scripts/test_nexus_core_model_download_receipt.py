"""Offline contract for Android re-delivery of the exact model install."""
import pathlib
import re
import sqlite3
import unittest

RUNTIME = pathlib.Path(__file__).resolve().parents[1] / "fusion/src/main/java/com/ailm/android/runtime"
MODEL = (RUNTIME / "ai/LocalAiManager.kt").read_text()
REPO = (RUNTIME / "ai/LocalAiRepository.kt").read_text()
SCHEMA = (RUNTIME / "ai/LocalAiSchema.kt").read_text()
WORKER = (RUNTIME.parent / "workers/SetupWorkers.kt").read_text()


class DownloadReceiptTest(unittest.TestCase):
    def test_registered_query_finds_exact_current_work_without_using_history_limit(self):
        db = sqlite3.connect(":memory:")
        self.addCleanup(db.close)
        for t, name in (("TABLE_MODELS", "ai_models"), ("TABLE_INSTALL_RUNS", "ai_install_runs")):
            sql = re.search(r'(CREATE TABLE \$\{ifNotExistsSql\}\$' + t + r' \(.*?\n\s*\))', SCHEMA, re.S).group(1)
            db.execute(sql.replace("$" + t, name).replace("${ifNotExistsSql}", ""))
        db.execute("""INSERT INTO ai_models(model_id,version,display_name,hash_sha256,source_uri,install_state,
                     created_at_ms,updated_at_ms) VALUES('vision','1','Vision','pkg','exact','queued',1,1)""")
        db.executemany("""INSERT INTO ai_install_runs(install_id,model_id,version,action,source_uri,expected_hash,status,
                       created_at_ms) VALUES(?,'vision','1',?,?,?,?,?)""", [
            ("active", "download", "exact", "pkg", "registered", 1),
            ("different-package", "download", "exact", "other", "registered", 2),
            ("different-source", "download", "other", "pkg", "registered", 3),
            ("done", "download", "exact", "pkg", "succeeded", 4),
            ("manual", "local_import", "exact", "pkg", "registered", 5),
        ])
        frame = REPO.split("internal fun registeredModelDownloads(", 1)[1].split("fun updateInstallRun(", 1)[0]
        sql = re.search(r'val sql = """(.*?)"""', frame, re.S).group(1)
        sql = sql.replace("${LocalAiSchema.TABLE_INSTALL_RUNS}", "ai_install_runs").replace(
            "${LocalAiSchema.TABLE_MODELS}", "ai_models")
        self.assertEqual([row[0] for row in db.execute(sql)], ["active"])
        db.execute("UPDATE ai_models SET installed=1 WHERE model_id='vision'")
        self.assertEqual(db.execute(sql).fetchall(), [])

    def test_registration_is_durable_before_the_exact_android_request(self):
        registration = MODEL.split("fun registerModelDownload(", 1)[1].split(
            "internal fun recoverRegisteredModelDownloads(", 1)[0]
        self.assertLess(registration.index("repository.registerModelDownload(descriptor, run)"),
                        registration.index("scheduleRegisteredModelDownload(run)"))
        handoff = MODEL.split("private fun scheduleRegisteredModelDownload(", 1)[1].split(
            "private fun downloadPackage(", 1)[0]
        self.assertIn("if (!stillRegistered()) return DownloadSchedule.SUPERSEDED", handoff)
        self.assertIn(".addTag(exactTag)", handoff)
        self.assertIn("ExistingWorkPolicy.KEEP", handoff)
        self.assertIn("confirmed(includeFinished = true) -> DownloadSchedule.QUEUED", handoff)
        txn = REPO.split("internal fun registerModelDownload(", 1)[1].split(
            "internal fun registeredModelDownloads(", 1)[0]
        self.assertLess(txn.index("beginTransactionNonExclusive()"), txn.index("upsertModel(model)"))
        self.assertLess(txn.index("upsertInstallRun(run)"), txn.index("setTransactionSuccessful()"))
        install = REPO.split("internal fun publishRegisteredModelInstall(", 1)[1].split(
            "internal fun registeredModelDownloads(", 1)[0]
        self.assertLess(install.index("beginTransactionNonExclusive()"),
                        install.index("LocalModelEligibility.currentDownloadRequest("))
        self.assertLess(install.index("LocalModelEligibility.currentDownloadRequest("),
                        install.index("upsertModel(model)"))
        self.assertLess(install.index("check(complete())"), install.index("setTransactionSuccessful()"))
        cold = WORKER.split("class ModelDownloadWorker(", 1)[1].split("class CharacterSheetIndexWorker(", 1)[0]
        self.assertLess(cold.index("StandaloneRuntime.initialize(applicationContext)"),
                        cold.index("StandaloneRuntime.downloadAiModel("))

    def test_an_obsolete_physical_worker_cannot_overlap_the_exact_model_transfer(self):
        owner = MODEL.split("fun downloadRegisteredModel(", 1)[1].split("fun downloadRegisteredModelOwned(", 1)[0]
        self.assertLess(owner.index("activeModelDownloads.add(installId)"),
                        owner.index("downloadRegisteredModelOwned(installId)"))
        self.assertIn('"retryable" to true', owner)
        self.assertIn("finally {", owner)
        self.assertIn("activeModelDownloads.remove(installId)", owner)
        copy = MODEL.split("private fun downloadPackage(", 1)[1].split(
            "private fun ownsDownloadInstallPath(", 1)[0]
        self.assertIn("requireModelTransferActive()\n                        val count = input.read(buffer)\n"
                      "                        requireModelTransferActive()", copy)
        self.assertIn("requireModelTransferActive()\n            target.delete()", copy)
        worker = WORKER.split("class ModelDownloadWorker(", 1)[1].split("class CharacterSheetIndexWorker(", 1)[0]
        self.assertIn("runInterruptible(Dispatchers.IO) { StandaloneRuntime.downloadAiModel(installId) }", worker)

    def test_completed_work_never_reenters_provider_or_destructive_import(self):
        dispatch = MODEL.split("fun downloadRegisteredModelOwned(", 1)[1].split("fun removeModel(", 1)[0]
        before_provider = dispatch.split("val downloaded = downloadPackage(run)", 1)[0]
        self.assertIn('if (run.status == "succeeded")', before_provider)
        self.assertIn("ownsDownloadInstallPath(run.installId, installed.installPath)", before_provider)
        self.assertIn("currentDownloadReceipt(installed, run)", before_provider)
        self.assertIn("repository.getInstallRun(installId) == run", before_provider)
        self.assertIn('"status" to "already_installed"', before_provider)
        self.assertIn('if (ownsInstalledPath != false) return mapOf', before_provider)
        self.assertNotIn("importLocalModel(", before_provider)
        self.assertNotIn("deleteRecursively()", before_provider)
        self.assertNotIn("updateInstallRun(", before_provider)
        self.assertNotIn("activateInstalledModel(", dispatch)

    def test_replay_checks_exact_package_directory_not_basename_prefix(self):
        custody = MODEL.split("private fun ownsDownloadInstallPath(", 1)[1].split(
            "fun downloadRegisteredModel(", 1)[0]
        self.assertIn("installation.parentFile == root && installation.name == installId", custody)
        self.assertIn("File(path).canonicalPath.startsWith(installation.path + File.separator)", custody)


if __name__ == "__main__":
    unittest.main()
