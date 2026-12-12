"""D082 source contracts. No Android startup, connection or provider operation."""
from pathlib import Path
import unittest
from xml.etree import ElementTree


APP = Path(__file__).resolve().parents[1] / "app/src/main"
PIXIV = "azrael/pixivdumpsync/"


def source(relative):
    return (APP / "java/com" / (relative + ".kt")).read_text(encoding="utf-8")


class NexusNoticeRoutes(unittest.TestCase):
    def test_registered_foreground_services_open_the_board(self):
        names = {node.get("{http://schemas.android.com/apk/res/android}name")
                 for node in ElementTree.parse(APP / "AndroidManifest.xml").iter("service")}
        for path, service in (
            ("azrael/galleryflow/SyncForegroundService", "com.azrael.galleryflow.SyncForegroundService"),
            (PIXIV + "SyncForegroundService", ".SyncForegroundService"),
            (PIXIV + "TorrentTransfers", ".TorrentTransferService"),
            (PIXIV + "XPhotoEngine", ".XPhotoService"),
            (PIXIV + "NduUploadService", ".NduUploadService"),
        ):
            with self.subTest(path=path):
                self.assertIn(service, names)
                body = source(path)
                self.assertRegex(body, r"val open\s*=\s*com\.asterion\.nexus\.NexusDownloadNotice\.open\((this|context),history=true\)")
                self.assertIn(".setContentIntent(open)", body)
                self.assertIn('.setContentTitle("Nexus · ', body)
                self.assertIn(".setVisibility(Notification.VISIBILITY_PRIVATE)", body)
                self.assertNotIn("AsterionHomeActivity::class.java", body)
                self.assertNotIn('putExtra("asterion_page"', body)
                self.assertNotRegex(body, r'"(?:GalleryFlow|Kuroha) sync"')
                if path.endswith("SyncForegroundService"):
                    self.assertIn("PendingIntent.getService(", body)
                    self.assertIn("ACTION_RESUME else ACTION_PAUSE", body)
                    self.assertIn(".setAction(toggleAction)", body)
                if path.endswith(("SyncForegroundService", "NduUploadService")):
                    self.assertIn("EmergencyBackfillStopReceiver.action(this)", body)
                    self.assertIn('"Stop"', body)

    def test_frozen_comics_service_keeps_its_approved_launcher(self):
        manifest = ElementTree.parse(APP / "AndroidManifest.xml")
        names = {node.get("{http://schemas.android.com/apk/res/android}name")
                 for node in manifest.iter("service")}
        self.assertIn(".ChapterArchiveService", names)
        body = source(PIXIV + "ChapterArchives")
        self.assertIn("NexusPremiumHomeActivity::class.java", body)
        self.assertIn(".setContentIntent(open)", body)

    def test_generic_and_direct_notices_remain_distinct(self):
        route = source("asterion/nexus/NexusDownloadNotice")
        self.assertIn("NexusPremiumHomeActivity::class.java).setAction(ACTION_OPEN)", route)
        self.assertIn("PendingIntent.FLAG_IMMUTABLE", route)
        self.assertIn('if(id!=null)intent.setData(Uri.parse("nexus-download:"+id))', route)
        self.assertIn('private const val HISTORY="nexus-download:history"', route)
        self.assertIn('else if(history)intent.setData(Uri.parse(HISTORY))', route)
        self.assertIn('intent.dataString==HISTORY', route)
        self.assertIn("NexusDownloadNotice.open(app,id)", source("asterion/videoflow/NexusDirectAcquisitionWorker"))
        self.assertIn("NexusDownloadNotice.open(context)", source("asterion/videoflow/TransferService"))
        self.assertIn("NexusDownloadNotice.open(app)", source(PIXIV + "BackfillStatusNotification"))

    def test_cold_and_warm_dispatch(self):
        host = source("asterion/nexus/NexusPremiumHomeActivity")
        cold, warm = host.split("override fun onNewIntent(", 1)
        for lifecycle, destination in ((cold, 'activeSection="Transfers"'), (warm, 'navigate("Transfers")')):
            dispatch = lifecycle.split("NexusDownloadNotice.ACTION_OPEN", 1)[1].split("}", 1)[0]
            self.assertIn("selectDownload(NexusDownloadNotice.selectedJob(intent),NexusDownloadNotice.opensHistory(intent))", dispatch)
            self.assertIn(destination, dispatch)
        self.assertIn("downloadHistoryRequested=id==null&&history", host)
        self.assertIn('outState.putBoolean("nexus_download_history",downloadHistoryRequested)', host)
        self.assertIn('savedInstanceState.getBoolean("nexus_download_history",false)', host)

    def test_aggregate_history_includes_non_receiving_storage_stages(self):
        view = source("asterion/nexus/NexusUnifiedWorkspace")
        consume = view.split("if(consumedOpen!=openVersion){", 1)[1].split("}else if", 1)[0]
        self.assertIn('focusedJob!=null->"Selected job"', consume)
        self.assertIn('historyRequested->"All"', consume)
        self.assertIn('else->"Board"', consume)
        self.assertIn('transferList.scrollToItem(0)', consume)
        policy = source("asterion/nexus/NexusDownloadBoardPolicy")
        self.assertLess(policy.index('groups.getValue("All").add(item)'), policy.index("if(row.storageStage)"))
        self.assertIn('downloading&&!storageStage', policy)


if __name__ == "__main__":
    unittest.main()
