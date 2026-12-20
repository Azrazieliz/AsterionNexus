import unittest

from nexus_live_acquisition_gate import evaluate


def transcript(marker, result="LIVE_ADAPTIVE_PASS", code=0):
    return f"AST_SIM: {marker}\nINSTRUMENTATION_RESULT: result={result}\nINSTRUMENTATION_CODE: {code}\n"


REOPENED = "ADAPTIVE_PUBLIC_ORIGINAL_REOPENED_OK"
BLOCKED = "ADAPTIVE_PUBLIC_ORIGINAL_EXTERNAL_HTTP_403"


class AcquisitionGateTest(unittest.TestCase):
    def test_exact_original_reopens_and_runner_finishes(self):
        self.assertEqual(evaluate(transcript(REOPENED), 0)["state"], "passed")

    def test_provider_block_never_passes(self):
        result = evaluate(transcript(BLOCKED, "LIVE_ADAPTIVE_EXTERNAL_BLOCK"), 0)
        self.assertEqual(result["state"], "external_block")
        self.assertEqual(result["http_status"], 403)

    def test_markers_cannot_override_timeout_crash_or_failure(self):
        for log, exit_code in (
            (transcript(REOPENED), 124),
            (transcript(REOPENED) + "INSTRUMENTATION_FAILED: Process crashed\n", 0),
            (transcript(REOPENED, code=-1), 0),
            (transcript(REOPENED, result="LIVE_ADAPTIVE_EXTERNAL_BLOCK"), 0),
            (transcript(REOPENED) + "AST_SIM: FAIL transfer error\n", 0),
            (transcript(REOPENED) + f"AST_SIM: {BLOCKED}\n", 0),
        ):
            with self.subTest(log=log, exit_code=exit_code):
                self.assertEqual(evaluate(log, exit_code)["state"], "failed")

    def test_stale_prefix_or_partial_transcript_is_not_success(self):
        for log in (
            f"AST_SIM: {REOPENED}\n",
            transcript(REOPENED + "_OLD"),
            "Log message: " + transcript(REOPENED),
            transcript(REOPENED) + "INSTRUMENTATION_CODE: 0\n",
            transcript("QUEUED"),
        ):
            with self.subTest(log=log):
                self.assertEqual(evaluate(log, 0)["state"], "failed")


if __name__ == "__main__":
    unittest.main()
