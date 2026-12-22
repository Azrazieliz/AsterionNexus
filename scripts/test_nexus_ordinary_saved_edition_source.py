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
        self.assertIn('NexusKnowledgeCreationActivity.ordinary(activity,project)', launcher)
        self.assertIn('onClick = { verify(directTarget, simpleTask = true) }', launcher)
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
        shell = (app / "NexusAstraExecutables.kt").read_text()
        self.assertIn("remember(mode.id,project,cloudAccount)", shell)
        self.assertIn("NexusExecutableTrainingChoice(activity,profile,cloudAccount,project=project)", shell)
        self.assertNotIn("resumeFromCloudLibrary", pane + shell)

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
        self.assertIn('var savedToken by rememberSaveable(pin?.sha,profile,project)', panel)
        self.assertIn('val token=NexusResultReference.save(app,result)', panel)
        self.assertIn('savedReceiver=NexusPrivateReviewSource.uri(app,selected.pin).toString()', panel)
        self.assertIn('NexusPrivateReviewSource.parse(app,Uri.parse(checkNotNull(savedReceiver)))', panel)
        self.assertIn('NexusResultReference.reopen(app,pin.profile,token)', panel)
        self.assertIn('exact.revision==pin.revision&&exact.project.orEmpty()==project.orEmpty()', panel)
        self.assertIn('NexusIntegratedResults.verify(file,exact,signal)', panel)
        self.assertIn('if(active===signal&&foreground()&&savedToken==token)', panel)
        for file, result in (("NexusCanvasActivity.kt", "result"), ("NexusMeasuredGeometryActivity.kt", "model")):
            source = (app / file).read_text().split("NexusSignedVisualTaskPanel(", 1)[1].split("})", 1)[0]
            self.assertIn(f"NexusExecutableResultsActivity.focus(this,NexusResultIndex.media({result}))", source)

    def test_normal_visual_entry_uses_existing_signed_native_panel_before_legacy_lookup(self):
        launcher = (app / "NexusFirstUse.kt").read_text().split("internal fun NexusFirstUsePanel(", 1)[1]
        entry, legacy = launcher.split("val app = activity.applicationContext", 1)
        self.assertIn("ordinary&&!inLearning&&profile in NexusOrdinaryVisualEdition.profiles", entry)
        self.assertIn("NexusOrdinaryVisualGenerator(activity,profile,project,idle)", entry)
        self.assertIn("return", entry)
        self.assertIn("NexusIntegratedExecutables.hasIndexedGeneralSource", legacy)
        generator = (app / "NexusOrdinaryVisualGenerator.kt").read_text()
        self.assertIn('setOf("E01","E02","E03","E04")', generator)
        self.assertIn("reopenSavedGeneralEdition(c,profile,signal)", generator)
        self.assertIn('!revision.candidate&&revision.binding.kind=="integrated"&&revision.binding.profile==profile', generator)
        self.assertIn("NexusMeasuredProduction.current(c,revision.binding,null)", generator)
        self.assertNotIn(".install(", generator)
        self.assertNotIn(".reconcile(", generator)
        self.assertIn("NexusSignedCarrierStage.choices(app,project,profiles,signal)", generator)
        panel = (app / "NexusSignedVisualTaskPanel.kt").read_text()
        choose = panel.split("fun chooseSource", 1)[1].split("val select=", 1)[0]
        self.assertIn("pin?:NexusOrdinaryVisualEdition.open(app,profile,signal)", choose)
        self.assertIn("prepare(exact,signal)", choose)
        self.assertIn("LaunchedEffect(pendingUri,resumed,active==null,hostIdle)", panel)
        self.assertIn('Text(if(ordinaryInline)"Choose Knowledge from storage to create"', panel)
        self.assertIn("if(chosen!=null&&(!ordinaryInline||canCreate&&active==null))", panel)
        self.assertNotIn('"Generate"', panel)
        self.assertEqual(2, panel.count("chooseSource(createAfterVerification=ordinaryInline)"))
        self.assertIn("if(requested)pendingUri=uri", panel)
        self.assertIn("if(active===signal&&foreground())", choose)
        self.assertLess(choose.index("prepare(exact,signal)"), choose.index("create(verified,signal)"))
        self.assertIn("if(ordinaryInline&&createAfterVerification&&currentHostIdle)create(verified,signal)", choose)
        self.assertIn("chooseSource(createAfterVerification=false,prepare=it)", panel)
        self.assertIn("savedName=result.name", panel)
        self.assertIn('Text("Create with this file · "+row.pin.profile', generator)
        self.assertIn("startsCreation=true", generator)
        self.assertIn("Choose the file to create the result.", (app / "NexusApprovedCarrierPicker.kt").read_text())
        self.assertNotIn("OutlinedTextField", generator)
        self.assertNotIn("OutlinedTextField", panel)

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
