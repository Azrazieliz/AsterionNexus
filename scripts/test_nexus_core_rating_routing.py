import pathlib
import unittest

HOME=pathlib.Path(__file__).resolve().parents[1]
RUNTIME=(HOME/"fusion/src/main/java/com/ailm/android/runtime/StandaloneRuntime.kt").read_text()
COMPACT=RUNTIME.split("fun nexusRetainedRatingSuggestion(",1)[1].split("/** High-precision quality score",1)[0]
FULL=RUNTIME.split("fun artworkRating(imageId:",1)[1].split("fun lowRatingDeletionSuggestions(",1)[0]
class OwnerRatingRouting(unittest.TestCase):
    def test_owner_choice_precedes_all_legacy_scores(self):
        self.assertIn("retainedOwnerRating(db,imageId,sourceUri)",COMPACT)
        self.assertLess(COMPACT.index("owner.projection.label"),COMPACT.index("ArtworkPrecisionRatingPolicy.retainedBasis"))
        self.assertIn("currentOwnerChoice() == owner.choice",COMPACT)
    def test_an_abstention_or_missing_edition_never_derives_a_thumbnail_score(self):
        self.assertNotIn("if(ownerScore == null &&",FULL)
        self.assertIn("if(owner.projection.permitsLegacy &&",FULL)
        self.assertIn("takeIf{owner.projection.permitsLegacy &&",FULL)
        self.assertIn("owner_analysis_rating_label",FULL)
if __name__=="__main__":
    unittest.main()
