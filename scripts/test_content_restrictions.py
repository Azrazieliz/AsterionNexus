"""Exercise the owner-approved regression check against actual Git worktrees."""
from pathlib import Path
import subprocess
import tempfile
import unittest

from check_content_restrictions import violations


class ContentRestrictionCheck(unittest.TestCase):
    def setUp(self):
        self.directory = tempfile.TemporaryDirectory()
        self.addCleanup(self.directory.cleanup)
        self.root = Path(self.directory.name)
        subprocess.run(["git", "init", "-q", str(self.root)], check=True)

    def write(self, name, content, tracked=True):
        path = self.root / name
        path.parent.mkdir(parents=True, exist_ok=True)
        path.write_text(content)
        if tracked:
            subprocess.run(["git", "add", "--", name], cwd=self.root, check=True)

    def test_detects_reintroduced_conditions_in_new_and_existing_production_files(self):
        self.write("app/src/main/Study.kt", 'val instruction = "nonsexual study"')
        self.write("fusion/src/main/Rating.kt", "if (rtCount != 1) return false", tracked=False)
        found = list(violations(self.root))
        self.assertEqual(len(found), 2)
        self.assertTrue(any("Study.kt:1:" in item for item in found))
        self.assertTrue(any("Rating.kt:1:" in item for item in found))

    def test_preserves_legacy_fixtures_without_treating_them_as_production(self):
        self.write("vendor/asterion-format/tests/compatibility.py", 'purpose = "nonsexual-clinical-anatomical-study"')
        self.write("docs/history.md", "An earlier implementation required age-appropriate studies.")
        self.assertEqual(list(violations(self.root)), [])

    def test_detects_reintroduced_generation_framing_and_artistic_vetoes(self):
        self.write("vendor/asterion-format/native/src/generation.rs",
                   'let instruction = "Use neutral stance and expression";\n'
                   'let required = ["fullBodyAndPerspectives", "artisticQualityAndIndependence"];')
        found = list(violations(self.root))
        self.assertEqual(len(found), 2)

    def test_descriptive_classification_and_owner_search_are_not_imposed_conditions(self):
        self.write("fusion/src/main/Tags.kt", 'val labels = listOf("SFW", "Ecchi", "NSFW")')
        self.write("app/src/main/Search.kt", 'val selectedTags = preferences.getString("excluded_tags", "")')
        self.assertEqual(list(violations(self.root)), [])


if __name__ == "__main__":
    unittest.main()
