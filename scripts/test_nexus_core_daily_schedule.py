import pathlib
import unittest

ROOT = pathlib.Path(__file__).resolve().parents[1]
FUSION = ROOT / "fusion/src/main/java/com/ailm/android"
WORKERS = (FUSION / "workers/SetupWorkers.kt").read_text()
ADMISSION = (FUSION / "workers/AutomationAdmission.kt").read_text()
PANE = (FUSION / "ui/screens/NexusCorePane.kt").read_text()
VIEWMODEL = (FUSION / "ui/viewmodel/AppViewModel.kt").read_text()


class CoreDailyScheduleTest(unittest.TestCase):
    def test_daily_has_independent_durable_cadence(self):
        daily = WORKERS.split("internal fun enqueueDailyDiscovery(", 1)[1].split(
            "fun ensureAutomaticDiscovery(", 1)[0]
        self.assertIn("PeriodicWorkRequestBuilder<AutomationRecoveryWorker>(1L, TimeUnit.DAYS)", daily)
        self.assertIn(".setInitialDelay(1L, TimeUnit.DAYS)", daily)
        self.assertIn("ExistingPeriodicWorkPolicy.KEEP", daily)
        self.assertIn("DAILY_DISCOVERY_WORK_NAME", daily)
        self.assertIn("DISCOVERY_KEY to true", daily)

    def test_boot_start_and_foreground_register_before_admission(self):
        self.assertIn("submit { enqueueDailyDiscovery(context) }", WORKERS)
        self.assertIn("submit { enqueueRecovery(context) } && submit { enqueueDailyDiscovery(context) }", WORKERS)
        self.assertLess(ADMISSION.index("ensureCurrentDaily(app, expected, displayedResumeStatus)"),
                        ADMISSION.index("StandaloneRuntime.prepareAutomationRun("))
        worker = WORKERS.split("class AutomationRecoveryWorker(", 1)[1].split("class LibraryAutomationWorker", 1)[0]
        self.assertIn("AutomationStartPolicy.BackgroundWake.RECOVERY", worker)
        self.assertIn("AutomationStartPolicy.BackgroundWake.DISCOVERY", worker)
        self.assertLess(worker.index("automationBackgroundAllowed"), worker.index("StandaloneRuntime.initialize"))

    def test_paused_or_stopped_owner_controls_include_daily_work(self):
        self.assertIn("AutomationStartPolicy.allowsDisplayedStop(status)", PANE)
        self.assertIn("manager.cancelUniqueWork(LibraryAutomationWorker.DAILY_DISCOVERY_WORK_NAME)", VIEWMODEL)
        self.assertIn("manager.cancelUniqueWork(LibraryAutomationWorker.DAILY_DISCOVERY_WORK_NAME)", WORKERS)


if __name__ == "__main__":
    unittest.main()
