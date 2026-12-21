#!/usr/bin/env python3
"""Check exact TeraBox custody is consumed by the actual visual study entries."""
from pathlib import Path
import unittest

root = Path(__file__).resolve().parents[1]
src = root / "app/src/main/java/com/asterion/nexus"
read = lambda name: (src / name).read_text()


class CloudVisualStudy(unittest.TestCase):
    def test_motion_and_visual_study_use_bounded_exact_cloud_custody(self):
        main = read("NexusVisualKnowledge.kt")
        projection = main.split("private fun <T> studyOriginal", 1)[1]
        survey = read("NexusRasterSurvey.kt").split("fun capture(", 1)[1].split("private fun save(", 1)[0]
        self.assertIn("NexusCloudOriginals.stage(c,uri,original){signal.isCanceled}", projection)
        self.assertLess(projection.index("NexusCloudOriginals.stage(c"), projection.index("openInputStream(uri)"))
        self.assertIn("NexusCloudOriginals.stage(c,uri,tmp,limit){signal.isCanceled}", survey)
        self.assertLess(survey.index("NexusCloudOriginals.stage(c"), survey.index('File(dir,"$key.source")'))

    def test_an_unversioned_cloud_row_does_not_open_an_alternate_original(self):
        stage = read("NexusCloudOriginals.kt").split("fun stage(", 1)[1]
        self.assertLess(stage.index("revisionForUri(uri)"), stage.index("NexusVerifiedImageSource("))
        self.assertIn("source.size in 1..maximumBytes", stage)
        self.assertIn("if(n>source.size-received)throw", stage)
        self.assertIn("if(received!=source.size)throw", stage)
        self.assertIn("retryFresh(true, stop, { current() })", stage)


if __name__ == "__main__":
    unittest.main()
