"""Service-to-ledger routing contracts. No Android startup or provider operation."""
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
        for path, service, group in (
            ("azrael/galleryflow/SyncForegroundService", "com.azrael.galleryflow.SyncForegroundService", "GALLERY"),
            (PIXIV + "SyncForegroundService", ".SyncForegroundService", "PIXIV"),
            (PIXIV + "TorrentTransfers", ".TorrentTransferService", "TORRENTS"),
            (PIXIV + "XPhotoEngine", ".XPhotoService", "X"),
            (PIXIV + "NduUploadService", ".NduUploadService", "UPLOADS"),
        ):
            with self.subTest(path=path):
                self.assertIn(service, names)
                body = source(path)
                self.assertIn("NexusNoticeSource." + group, body)
                if path.endswith("SyncForegroundService"):
                    self.assertIn(".setContentIntent(com.asterion.nexus.NexusDownloadNotice.source(this,source))", body)
                    self.assertIn(".setContentTitle(title)", body)
                    self.assertIn('"Nexus · ', body)
                else:
                    self.assertRegex(body, r"val open\s*=\s*com\.asterion\.nexus\.NexusDownloadNotice\.source\((this|context),com\.asterion\.nexus\.NexusNoticeSource\." + group + r"\)")
                    self.assertIn(".setContentIntent(open)", body)
                    self.assertIn('.setContentTitle("Nexus · ', body)
                self.assertIn(".setVisibility(Notification.VISIBILITY_PRIVATE)", body)
                self.assertNotIn("AsterionHomeActivity::class.java", body)
                self.assertNotIn('putExtra("asterion_page"', body)
                self.assertNotRegex(body, r'"(?:GalleryFlow|Kuroha) sync"')
                if path.endswith("SyncForegroundService"):
                    self.assertIn("PendingIntent.getService(", body)
                    self.assertIn("ACTION_RESUME else ACTION_PAUSE", body)
                    self.assertIn("if(address!=null)", body)
                if path.endswith(("SyncForegroundService", "NduUploadService")):
                    self.assertIn("EmergencyBackfillStopReceiver.action(this)", body)
                    self.assertIn('"Power off Nexus"', body)

    def test_frozen_comics_service_keeps_its_approved_launcher(self):
        manifest = ElementTree.parse(APP / "AndroidManifest.xml")
        names = {node.get("{http://schemas.android.com/apk/res/android}name")
                 for node in manifest.iter("service")}
        self.assertIn(".ChapterArchiveService", names)
        body = source(PIXIV + "ChapterArchives")
        self.assertIn("NexusDownloadNotice.source(context,com.asterion.nexus.NexusNoticeSource.COMICS)", body)
        self.assertIn(".setContentIntent(open)", body)

    def test_generic_and_direct_notices_remain_distinct(self):
        route = source("asterion/nexus/NexusDownloadNotice")
        self.assertIn("NexusPremiumHomeActivity::class.java).setAction(ACTION_OPEN)", route)
        self.assertIn("PendingIntent.FLAG_IMMUTABLE", route)
        self.assertIn('if(id!=null)intent.setData(Uri.parse("nexus-download:"+id))', route)
        self.assertIn('private const val HISTORY="nexus-download:history"', route)
        self.assertIn('else if(history)intent.setData(Uri.parse(HISTORY))', route)
        self.assertIn('intent.dataString==HISTORY', route)
        self.assertIn('board(context).setData(Uri.parse(group.address))', route)
        self.assertIn('NexusNoticeSource.forAddress(intent.dataString)', route)
        self.assertIn("NexusDownloadNotice.open(app,id)", source("asterion/videoflow/NexusDirectAcquisitionWorker"))
        self.assertIn("NexusDownloadNotice.source(context,com.asterion.nexus.NexusNoticeSource.VIDEO)", source("asterion/videoflow/TransferService"))
        self.assertIn("NexusDownloadNotice.open(app)", source(PIXIV + "BackfillStatusNotification"))

    def test_cold_and_warm_dispatch(self):
        host = source("asterion/nexus/NexusPremiumHomeActivity")
        cold, warm = host.split("override fun onNewIntent(", 1)
        for lifecycle, destination in ((cold, 'activeSection="Transfers"'), (warm, 'navigate("Transfers")')):
            dispatch = lifecycle.split("NexusDownloadNotice.ACTION_OPEN", 1)[1].split("}", 1)[0]
            self.assertIn("selectDownload(NexusDownloadNotice.selectedJob(intent),NexusDownloadNotice.opensHistory(intent),NexusDownloadNotice.selectedSource(intent))", dispatch)
            self.assertIn(destination, dispatch)
        self.assertIn("downloadFocus=NexusNavigationFrame.downloadTarget(id,history,source)", host)
        self.assertIn('outState.putString("nexus_download_focus",downloadFocus.takeIf{activeSection=="Transfers"})', host)
        self.assertIn('savedInstanceState.getString("nexus_download_focus")', host)
        self.assertIn('savedInstanceState.getBoolean("nexus_download_history",false)', host)
        self.assertIn('}else if(intent?.action==NexusDownloadNotice.ACTION_OPEN)', cold)

    def test_aggregate_history_includes_non_receiving_storage_stages(self):
        view = source("asterion/nexus/NexusUnifiedWorkspace")
        consume = view.split("if(consumedOpen!=openVersion){", 1)[1].split("}else if", 1)[0]
        self.assertIn("val filter=host?.downloadView?:localView", view)
        self.assertIn("refresh()", consume)
        self.assertIn('transferList.scrollToItem(0)', consume)
        target = source("asterion/nexus/NexusNavigationFrame").split("fun downloadTarget", 1)[1].split("fun selectedJob", 1)[0]
        self.assertIn('id!=null -> checkedFocus("Transfers","job:"+id)?:"Board"', target)
        self.assertIn('history -> "All"', target)
        self.assertIn('else -> source?.filter?:"Board"', target)
        policy = source("asterion/nexus/NexusDownloadBoardPolicy")
        self.assertLess(policy.index('groups.getValue("All").add(item)'), policy.index("if(row.storageStage)"))
        self.assertIn('downloading&&!storageStage', policy)


if __name__ == "__main__":
    unittest.main()
