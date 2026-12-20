"""Offline contract for Android re-delivery of the exact model install."""
import pathlib
import unittest

RUNTIME = pathlib.Path(__file__).resolve().parents[1] / "fusion/src/main/java/com/ailm/android/runtime"
MODEL = (RUNTIME / "ai/LocalAiManager.kt").read_text()


class DownloadReceiptTest(unittest.TestCase):
    def test_completed_work_never_reenters_provider_or_destructive_import(self):
        dispatch = MODEL.split("fun downloadRegisteredModel(", 1)[1].split("fun removeModel(", 1)[0]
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
