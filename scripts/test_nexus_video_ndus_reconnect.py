"""Offline VideoFlow same-account reconnect: exact hold, no publisher replay."""
import re
import sqlite3
import tempfile
import unittest
from pathlib import Path
from scripts.test_nexus_native_video_account_fence import APP, PUB, DB, BROWSER, SCOPE, WRONG, VIDEO_URL, sql

NEXUS = APP / 'asterion/nexus'
BROWSE = (NEXUS / 'NexusBrowseSession.kt').read_text()
CLOUD = (NEXUS / 'NexusCloudPublication.kt').read_text()
ENGINE = (APP / 'asterion/videoflow/TransferService.kt').read_text()
BOARD = (APP / 'azrael/pixivdumpsync/UnifiedDownloadsUi.kt').read_text()
HOME = (APP / 'azrael/pixivdumpsync/AsterionHomeActivity.kt').read_text()
PREFIX = re.search(r'const val SIGN_IN_PREFIX="([^"]+)"', PUB)[1]
ERROR = PREFIX + re.search(r'const val ACCOUNT_REQUIRED="([^"]+)"', PUB)[1]
HOLD_WHERE = re.search(r'"""(id=\? AND url=\? AND lease=\? AND state=\x27error\x27.*?)"""',
                       PUB.split('fun reconnectHold(', 1)[1], re.S)[1]
SELECT = re.search(r'"(SELECT publication_request,publication_scope,publication_destination,publication_folder_id,publication_browser,publication_exact FROM videos WHERE )"', PUB)[1]


class NativeVideoNDUSReconnect(unittest.TestCase):
    def setUp(self):
        folder = tempfile.TemporaryDirectory()
        self.addCleanup(folder.cleanup)
        self.path = Path(folder.name) / 'video.sqlite'
        db = sqlite3.connect(self.path)
        self.addCleanup(db.close)
        db.execute(sql('CREATE TABLE videos', DB))
        for field in ('request', 'scope', 'destination', 'name'):
            db.execute(f'ALTER TABLE videos ADD COLUMN publication_{field} TEXT')
        for field in ('folder_id', 'location', 'checked'):
            db.execute(f'ALTER TABLE videos ADD COLUMN publication_{field} INTEGER NOT NULL DEFAULT 0')
        db.execute(sql('ALTER TABLE videos ADD COLUMN publication_browser', PUB))
        db.execute(sql('ALTER TABLE videos ADD COLUMN publication_exact', PUB))
        db.execute("""INSERT INTO videos(id,url,title,state,lease,error,attempts,retry_after,publication_request,
            publication_scope,publication_destination,publication_folder_id,publication_browser,publication_exact)
            VALUES(1,?,'Selected image video','error',42,?,2,31000,'unrelated-to-url',?,'/My existing Videos',0,?,1)""",
            (VIDEO_URL, ERROR, SCOPE, BROWSER))
        db.commit()

    def hold(self, db, id=1, url=VIDEO_URL, lease=42, uri=''):
        return db.execute(SELECT + HOLD_WHERE, (id, url, lease, ERROR, uri)).fetchone()

    def test_request_survives_reopen_before_folder_identity_exists(self):
        db = sqlite3.connect(self.path)
        self.addCleanup(db.close)
        expected = ('unrelated-to-url', SCOPE, '/My existing Videos', 0, BROWSER, 1)
        self.assertEqual(self.hold(db), expected)
        self.assertEqual(db.execute('SELECT state,attempts,retry_after FROM videos').fetchone(), ('error', 2, 31000))
        for override in ({'id': 12}, {'url': VIDEO_URL+'&foreign'}, {'lease': 43}, {'uri': 'content://another'}):
            self.assertIsNone(self.hold(db, **override))
        for mutation in ("publication_browser=NULL", "publication_request=NULL",
                         "state='paused'", "state='done'", "error='same looking publisher error'"):
            db.execute('BEGIN')
            db.execute('UPDATE videos SET ' + mutation)
            self.assertIsNone(self.hold(db))
            db.rollback()
        # A remapped account/folder remains a different selection even if a
        # stale dialog retains the exact lease/error and visible filename.
        db.execute('UPDATE videos SET publication_browser=?, publication_folder_id=57', (WRONG,))
        self.assertNotEqual(self.hold(db), expected)

    def test_ordinary_entry_points_use_confirmed_same_slot_and_separate_retry(self):
        video = BROWSE.split('internal fun showVideoAccountAccess', 1)[1].split('private fun showSavedDownloadAccountAccess', 1)[0]
        self.assertIn('if(live!=pin||NduSettings.browserForReceipt(app,pin.scope)!=browser', video)
        self.assertIn('singleOrNull{it.scope==browser}', video)
        self.assertIn('VideoEngine.retrySelectedVideo(app,shown)', video)
        generic = BROWSE.split('private fun showSavedDownloadAccountAccess', 1)[1].split('private class ChangedPublication', 1)[0]
        self.assertIn('CheckTeraBoxSavingAccess(account,{reconnect=false},recheck={target();Unit})', generic)
        self.assertIn('target();retry()', generic)
        on_renewal = generic.split('recheck={target();Unit}){', 1)[1].split('}else AlertDialog', 1)[0]
        self.assertNotIn('retry()', on_renewal)
        self.assertIn('showVideoAccountAccess(a,item,videoAccountHold)', BOARD)
        self.assertIn('showVideoAccountAccess(this,v,pin)', HOME)
        self.assertIn('renewAccount(context,account.scope,supplied,expected,requireSavingProof)', BROWSE)
        authentication = CLOUD.split('internal fun renewAccount', 1)[1].split('internal fun recoverUnassigned', 1)[0]
        self.assertLess(authentication.index('verifyRenewal(change)'), authentication.index('renewAuthorized(context,lease'))
        self.assertIn('stillAuthorized(context,renewed)&&cloud.sameAuthorizedSession(browserScope,renewed.token)', authentication)

    def test_initial_and_historical_folder_probes_share_typed_hold_not_provider_attempt(self):
        initial = PUB.split('fun prepare(', 1)[1].split('fun requireFetchTarget', 1)[0]
        pinned = PUB.split('fun requireFetchTarget', 1)[1].split('fun retained', 1)[0]
        self.assertIn('destinationRead(client,account.browserScope){', initial)
        self.assertIn('client.directoryIdentity(account.browserScope,folderPath)', initial)
        self.assertIn('val folder=destinationRead(cloud,account.browserScope){', pinned)
        typed = PUB.split('inline fun <T> destinationRead', 1)[1].split('fun installBrowserPin', 1)[0]
        self.assertIn('client.distinguishLocationFailure(scope,failed)', typed)
        self.assertIn('root!==failed&&root.operation=="directory listing"&&root.sessionExpired', typed)
        self.assertIn('throw NeedsDestination(ACCOUNT_REQUIRED)', typed)
        self.assertIn('throw root', typed)
        handler = ENGINE.split('else if(t is VideoPublication.NeedsDestination)', 1)[1].split('else if(t is FullVersionUnavailable)',1)[0]
        self.assertIn('holdDestination(next,reason)', handler)
        self.assertNotIn('failClaim', handler)


if __name__ == '__main__':
    unittest.main()
