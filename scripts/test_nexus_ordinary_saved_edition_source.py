#!/usr/bin/env python3
"""Check that choosing a signed task opens an already approved edition."""
from pathlib import Path
import unittest

app = Path(__file__).resolve().parents[1] / "app/src/main/java/com/asterion/nexus"


class OrdinaryEdition(unittest.TestCase):
    def test_retained_pack_makes_the_normal_choice_reachable(self):
        launcher = (app / "NexusFirstUse.kt").read_text()
        self.assertIn("NexusIntegratedExecutables.hasIndexedGeneralSource(app,profile)", launcher)
        self.assertIn("val canOpen=observed?.edition==true||savedSourceIndexed||", launcher)
        self.assertIn('if(browseCreator)"Review first Creator files" else "Choose Knowledge"', launcher)
        index = (app / "NexusIntegratedExecutables.kt").read_text().split("fun hasIndexedGeneralSource(", 1)[1]
        index = index.split("private fun currentGeneralEdition", 1)[0]
        self.assertIn("NexusExecutablePack.installed(c)", index)
        self.assertIn('!row.optBoolean("incomplete")', index)
        self.assertNotIn("install(c,", index)

    def test_ordinary_metadata_uses_scoped_picker_without_running_or_installing(self):
        launcher = (app / "NexusFirstUse.kt").read_text()
        inputs = launcher.split("fun inputProfiles(",1)[1].split("fun offerWriting(",1)[0]
        for tool in range(1,10):
            self.assertIn(f'"E{tool:02}"', inputs)
        for picker in ["NexusSignedWritingTask.retained", "NexusSignedIdentification.retained", "NexusSignedCarrierStage.choices"]:
            self.assertIn(picker + "(c,project,", inputs)
        self.assertIn("signal.throwIfCanceled()", inputs)
        for forbidden in ("install(", "reconcile(", "enqueue(", "startActivity(", ".run("):
            self.assertNotIn(forbidden, inputs)
        pane = (app / "NexusAstraPane.kt").read_text()
        self.assertIn("remember(workspace,cloudAccount)", pane)
        self.assertIn("NexusLibraryNativeTrainingChoice(activity,cloudAccount)", pane)
        self.assertNotIn("resumeFromCloudLibrary", pane)

    def test_astra_workspace_keeps_tools_contextual_and_reopens_exact_saved_methodology(self):
        pane = (app / "NexusAstraPane.kt").read_text()
        self.assertIn('Text("Change tool")', pane)
        self.assertNotIn("modes.chunked", pane)
        self.assertNotIn('item(key="projects")', pane)
        self.assertIn('Filter(project=projectId,profile="K02",knowledgeOnly=true)', pane)
        self.assertIn('NexusExecutableResultsActivity.focus(host,ref)',
                      (app / "NexusRetainedWorkShelf.kt").read_text())
        self.assertIn('Text("Open .asterion file")', pane)
        self.assertIn('NexusEmbeddedNativeWorkspace(Uri.parse(openedUri),mode.profile,selectedRevision', pane)

    def test_visual_saved_result_survives_relayout_without_history_substitution(self):
        panel = (app / "NexusSignedVisualTaskPanel.kt").read_text()
        self.assertIn('var savedToken by rememberSaveable(pin.sha,project)', panel)
        self.assertIn('savedToken=NexusResultReference.save(app,result)', panel)
        self.assertIn('NexusResultReference.reopen(app,pin.profile,token)', panel)
        self.assertIn('exact.revision==pin.revision&&exact.project.orEmpty()==project.orEmpty()', panel)
        self.assertIn('NexusIntegratedResults.verify(file,exact,signal)', panel)
        self.assertIn('if(active===signal&&foreground()&&savedToken==token)', panel)
        for file, result in (("NexusCanvasActivity.kt", "result"), ("NexusMeasuredGeometryActivity.kt", "model")):
            source = (app / file).read_text().split("NexusSignedVisualTaskPanel(", 1)[1].split("})", 1)[0]
            self.assertIn(f"NexusExecutableResultsActivity.focus(this,NexusResultIndex.media({result}))", source)

    def test_only_advanced_preparation_can_lower_pending_learning(self):
        launcher = (app / "NexusFirstUse.kt").read_text()
        direct = launcher.split("if(simpleTask&&imageOpen==null){", 1)[1].split("}else NexusFirstUse.openImage", 1)
        self.assertIn("reopenSavedGeneralEdition(app,profile,signal)", direct[0])
        self.assertNotIn("reconcile(", direct[0])
        self.assertIn("reconcile(app,profile,signal)", direct[1])
        self.assertIn("(!ordinaryStart&&observed?.pending==true", launcher)
        store = (app / "NexusIntegratedExecutables.kt").read_text().split("fun reopenSavedGeneralEdition(", 1)[1]
        exact = store.split("fun hasIndexedGeneralSource", 1)[0]
        self.assertIn("currentGeneralEdition(c,profile,signal) ?: recoverSignedEdition(c,profile,signal)", exact)
        self.assertNotIn("NexusIntegratedLearning.reconcile", exact)


if __name__ == "__main__":
    unittest.main()
