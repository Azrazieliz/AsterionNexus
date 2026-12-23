#!/usr/bin/env python3
"""Contract: Nexus has exactly one owner-facing app and one integrated shell.

Checks the production manifest and Kotlin entrypoints; CI Android compilation
and on-device acceptance remain separate mandatory gates.
"""
import hashlib
import pathlib
import json
import re
import sqlite3
import xml.etree.ElementTree as ET

ROOT=pathlib.Path(__file__).resolve().parents[1]
APP=ROOT/"app/src/main"
ANDROID="{http://schemas.android.com/apk/res/android}"
def attr(element,key):
    return element.get(ANDROID+key)
def check():
    manifest=ET.parse(APP/"AndroidManifest.xml").getroot()
    application=manifest.find("application")
    assert application is not None, "Missing application"
    launchers=[]
    for node in application.findall("activity")+application.findall("activity-alias"):
        for filt in node.findall("intent-filter"):
            actions={attr(a,"name") for a in filt.findall("action")}
            categories={attr(c,"name") for c in filt.findall("category")}
            if "android.intent.action.MAIN" in actions and "android.intent.category.LAUNCHER" in categories:
                launchers.append(attr(node,"name"))
    assert launchers==["com.asterion.nexus.NexusPremiumHomeActivity"], launchers
    assert len(application.findall("activity"))>1, "Native readers/workers must stay registered"
    work_service=[s for s in application.findall("service") if attr(s,"name")=="androidx.work.impl.foreground.SystemForegroundService"]
    assert len(work_service)==1 and "dataSync" in attr(work_service[0],"foregroundServiceType"), "WorkManager dataSync type must match the native worker promotion"

    shell=(APP/"java/com/asterion/nexus/NexusPremiumHomeActivity.kt").read_text(encoding="utf-8")
    workspace=(APP/"java/com/asterion/nexus/NexusUnifiedWorkspace.kt").read_text(encoding="utf-8")
    # Inspect mounted primary navigation and the separate contextual menu.
    nav=shell.split("@Composable fun DestinationNavigation(){",1)[1].split("CompositionLocalProvider(LocalNexusChromeVisible",1)[0]
    home_dock = (APP/"java/com/asterion/nexus/NexusHomeStart.kt").read_text(encoding="utf-8").split('internal fun NexusHomeDock(',1)[1].split('private fun HomeDestination(',1)[0]
    assert 'if(compactHome)NexusHomeDock(' in shell and re.findall(r'HomeDestination\("([^"]+)"', home_dock) == [
        'Library','Downloads','Automation','Astra']
    assert re.findall(r'"(Library|Downloading|Organising|Astra)" to "(?:Folder|Download|Organise|Astra)"', nav) == [
        'Library','Downloading','Organising','Astra']
    assert 'if(active||target=="Astra")toggleSections(target)' in nav and 'SectionMenu(target)' in nav
    assert '},resume=true)' in nav
    assert 'AnimatedVisibility(visible=immersiveChrome&&!showSearch&&chromeVisible' in shell
    assert 'if(released&&hideAfterContact&&!showMore&&!showTools)' in shell
    assert 'LaunchedEffect(scrollEpoch)' not in shell
    assert '.then(if(!mediaWorkspace)Modifier.padding(bottom=52.dp)' not in shell
    assert 'NexusFloatingAction("Menu","Switch workspace")' not in shell
    assert 'NavigationBar(' not in shell and 'NexusSectionRail(' not in shell, "No permanently reserved navigation bar or tab rail"
    assert 'activeSection by mutableStateOf("Home")' in shell
    assert '"Library" to listOf("Home","Folders")' in shell, "Media filters belong to the folder view"
    assert '"Downloading" to listOf("Modules","Suggestions","Search","Transfers")' in shell, "Following must not be a separate global module"
    assert 'onSaveInstanceState(outState:Bundle)' in shell
    assert 'GridCells.Fixed(2)' in workspace and 'StaggeredGridCells.Fixed(2)' in workspace
    assert 'routeHistory.removeAt(routeHistory.lastIndex)' in shell and 'onReturn=::returnToPrevious' in shell
    cloud_body=workspace.split("private fun NexusUnifiedCloud(",1)[1].split("private fun NexusUnifiedOrganize(",1)[0]
    assert 'mediaFilter' not in cloud_body, "No nested duplicate media filter"
    account_form = 'if(addingAccount&&canAdd)ConnectNexusAccount('
    assert cloud_body.count(account_form) == 1, "Connection credentials must be contextual and eligible"
    assert 'val saved=access.snapshot?:return' in cloud_body
    assert 'val firstAvailable=saved.uploadChoice()==NexusCloudAccess.UploadChoice.CONNECT_FIRST' in cloud_body
    assert 'val canAdd=uploadSettingsAvailable&&(accounts.isNotEmpty()||firstAvailable)' in cloud_body
    assert 'saved.firstConnection(connectOnOpen,access.retries)' in cloud_body
    assert 'TeraBox session (ndus)' not in cloud_body
    session=(APP/"java/com/asterion/nexus/NexusBrowseSession.kt").read_text(encoding="utf-8")
    dialog=session.split('fun ConnectNexusAccount(',1)[1].split('private class DownloadAccounts',1)[0]
    assert 'AlertDialog(' in dialog and 'PasswordVisualTransformation()' in dialog
    assert 'var session by remember{mutableStateOf("")}' in dialog and 'rememberSaveable' not in dialog
    assert dialog.index('val token=session.trim()') < dialog.rindex('session=""') < dialog.index('submit(label.trim(),token,automatic)')
    assert 'offerAutomatic:Boolean=false' in dialog and 'var enable by remember{mutableStateOf(false)}' in dialog
    assert 'val automatic=selectForDownloads||offerAutomatic&&enable' in dialog
    assert 'navGlyph' not in shell
    sections = shell.split('@Composable fun SectionMenu(target:String)', 1)[1].split('@Composable fun DestinationNavigation()', 1)[0]
    assert "val expanded=showMore&&sectionMenuTarget.ifEmpty{destination}==target" in sections
    assert 'NexusAnchoredMenu(expanded=expanded,onDismissRequest={showMore=false},title="${workspaceLabel(target)} sections")' in sections
    assert 'onClick={showMore=false;select(target,choice' in sections
    assert 'NexusLibraryNavigationMenu.choices' in sections and 'FilterChip(selected=context==choice' not in shell
    popup = (APP/"java/com/asterion/nexus/NexusAnchoredMenu.kt").read_text(encoding="utf-8").split('internal fun NexusAnchoredMenu(', 1)[1]
    assert 'Popup(' in popup and 'popupPositionProvider = frame' in popup
    assert 'Modifier.width(width).heightIn(max = height)' in popup and '.verticalScroll(scroll)' in popup
    assert "librarySearch&&showSearch" in shell and "splashScreen.setOnExitAnimationListener" in shell
    cloud_media=(APP/"java/com/asterion/nexus/NexusCloudMediaPane.kt").read_text(encoding="utf-8")
    folder_pages = cloud_media.split('suspend fun loadPages(',1)[1].split('fun requestMore(',1)[0]
    assert 'client.cachedDirectoryPage(path,page,true)' in folder_pages
    assert 'client.browseDirectoryPage(path,page).also{confirmLiveFolder()}' in folder_pages, "The visible directory must fetch the exact provider page even while indexing is deferred"
    assert 'directory.update(id,path,page,result,refresh)' in folder_pages
    assert re.search(r'catch\s*\(cancelled:\s*CancellationException\)\s*{\s*throw cancelled\s*}\s*catch\s*\(problem:\s*Exception\)', folder_pages)
    assert 'NexusAdaptiveGallery(rows,density,{density=it}' in cloud_media, "Adaptive directory rendering required"
    assert "NexusFolderPolicy.directChild(path, child)" in cloud_media
    assert 'val folderKey = "folder:$accountScope"' in cloud_media
    assert 'listOf("All","Images","Books","Videos","Audio","Assets")' not in cloud_media
    assert 'files.addAll(fresh.filter { !it.folder })' in cloud_media
    assert 'NexusFolderPolicy.physicalLayout(path,directory.files.map{it.path to it.mime},directory.folders.size)' in cloud_media
    assert 'NexusFolderPolicy.stableLayout(retainedLayout,observedLayout,observedFiles>0)' in cloud_media
    assert 'else onOpen(item.uri,item.mime,item.name,-1)' in cloud_media
    assert "index.search(" not in cloud_media, "Directory browsing must not require global indexing"
    # Check the whole external-search implementation, including its
    # asynchronous provider route, rather than a stale zero-argument signature.
    search=workspace.split("private fun NexusUnifiedSearch(",1)[1].split("private fun NexusDonorModules(",1)[0]
    assert "providerPage(query,requestedMode,0,token)" in search and "cloudIndexes.forEach" not in search and "localResults(" not in search
    assert "AsterionSearchHub.searchForNexus" in search, "External search must use the provider execution path"
    assert "AdaptiveProviderActions.enroll" in search and "AdaptiveProviderActions.next" in search
    assert "val provider = providerSource" in search and "providerSource = discovery.source" in search, "Catalogue continuation must not depend on visible items"
    assert "SearchPageCoverage.hasMore(routePages,searchPage)" in search, "External pagination must use observed route coverage"
    assert "NexusDonorModules(onCoreRoute)" in workspace and "nexus_module_context" not in workspace
    modules=(APP/"java/com/asterion/nexus/NexusAcquisitionModule.kt").read_text(encoding="utf-8")
    for panel in ["AsterionAccountPanels.pixiv", "AsterionCosplayGallery.render", "AsterionUnifiedFollowing.x",
                  "AsterionAdultHub.render", "panels.books()", "panels.torrents()", "AssetsPanel.render"]:
        assert panel in modules, "Original acquisition workflow missing: " + panel
    assert 'effectiveCloudScope' in shell and 'onRoute("CloudConnect")' in shell
    assert 'onBrowseAccount={scope->onStorage(true,scope)}' in shell
    assert 'NexusRetainedLibrarySearch(Modifier.weight(1f).fillMaxWidth(),onWorkspaceOpen){scope->onStorage(true,scope)}' in shell
    reconnect_failures = cloud_media.split('val affected=selected.filter',1)[1].split('Text(affected.mapNotNull',1)[0]
    assert reconnect_failures.startswith('{it.scope in directory.errors || it.scope in directory.refreshErrors}')
    assert 'val denied=affected.filter{directory.needsAccess[it.scope]==true}' in reconnect_failures
    same_account = 'if(previous==verified.scope)refreshAfterAction=true'
    assert same_account in reconnect_failures.split('if(denied.isNotEmpty())BrowseReconnectAction(denied,enabled=!busy)',1)[1]
    # A user can still explicitly renew current access without an error.
    reconnect_menu = cloud_media.split('if(selected.isNotEmpty())BrowseReconnectAction(selected,enabled=!busy)',1)[1].split('Text("Manage TeraBox")',1)[0]
    assert same_account in reconnect_menu and 'folderMenu=false' in reconnect_menu
    deferred = cloud_media.split('LaunchedEffect(directory,busy,refreshAfterAction)',1)[1].split('LaunchedEffect(viewOrder',1)[0]
    assert re.search(r'if\(refreshAfterAction&&!directory\.busy\)\s*{\s*refreshAfterAction=false\s*requestMore\(refresh=true\)', deferred)
    assert 'TextButton(onClick=onManageSources){Text("Reconnect TeraBox")}' not in cloud_media
    assert 'BrowseReconnectAction(eligible,enabled=!connecting)' in cloud_body
    # Manage, reconnect and add-account are distinct owner actions.
    reconnect=cloud_body.split('BrowseReconnectAction(eligible,enabled=!connecting)',1)[1].split('confirmStop?.takeIf{',1)[0]
    assert 'NexusCloudPublication' not in reconnect and 'accountScope=verified.scope' in reconnect
    # Enrollment alone is neither destination selection nor send permission.
    enrollment=cloud_body.split(account_form,1)[1].split('if(selectedTree==null&&accounts.isNotEmpty())Row(',1)[0]
    assert enrollment.startswith('accountLabel,false,') and 'offerAutomatic=publicationScope.isBlank()' in enrollment
    verified = enrollment.index('check(saved.sameDownloadSettings(before))')
    first = enrollment.index('if(first)check(before.uploadChoice()==NexusCloudAccess.UploadChoice.CONNECT_FIRST)')
    issued = enrollment.index('NexusCloudPublication.addAccount(ctx,label,token,firstOnly=first)')
    assert verified < first < issued < enrollment.index('if(automatic){')
    selection='NexusCloudPublication.selectAccount(ctx,account.scope,activeAtSelection,before.epoch)'
    opt_in = enrollment.split('if(automatic){',1)[1].split('}else{',1)[0]
    assert enrollment.count('NexusCloudPublication.selectAccount(')==1
    assert opt_in.index('check(linked.sameDownloadSettings(access.checked()))') < opt_in.index(selection)
    access=(APP/"java/com/asterion/nexus/NexusCloudAccess.kt").read_text()
    assert 'val firstAvailable=saved.uploadChoice()==NexusCloudAccess.UploadChoice.CONNECT_FIRST' in cloud_body
    assert 'val canAdd=uploadSettingsAvailable&&(accounts.isNotEmpty()||firstAvailable)' in cloud_body
    assert '!automatic&&!previousUpload&&publicationScope.isBlank()&&available.isEmpty()&&uploadScopes.isEmpty()' in access
    history=(APP/"java/com/asterion/nexus/NexusPublicationHistory.kt").read_text(encoding="utf-8")
    manual=history.split('if(connecting)ConnectNexusAccount("Primary",false,',1)[1].split('fun act(',1)[0]
    assert 'NexusCloudPublication.addAccount(activity.applicationContext,name,session,firstOnly=true)' in manual
    assert 'if(displayed==generation)chooseFolder()' in manual and 'offerAutomatic' not in manual
    assert not any(effect in manual for effect in ('selectAccount(', 'setEnabled(', 'enqueue(', 'approvePhoneUpload('))
    publication=(APP/"java/com/asterion/nexus/NexusCloudPublication.kt").read_text(encoding="utf-8")
    add=publication.split('fun addAccount(',1)[1].split('internal fun stopAutomatic(',1)[0]
    assert 'FgTeraboxClient.addAccount(context,label,"ndus="+token)' in add and 'NduTeraboxClient' not in add
    assert 'if(firstOnly)check(NexusCloudAccess(context.applicationContext,true).read().uploadChoice()== NexusCloudAccess.UploadChoice.CONNECT_FIRST)' in ' '.join(add.split())
    assert not any(effect in add for effect in ('activateAccount(', 'selectAccount(', 'setEnabled(', 'requestImmediate('))
    stop_auto=publication.split('internal fun stopAutomatic(',1)[1].split('fun selectAccount(',1)[0]
    assert stop_auto.index('expectedPolicy==NduSettings.policyEpoch(context)') < stop_auto.index('publicationScope(context)==expectedBrowser') < stop_auto.index('NduSettings.setEnabled(context,false)')
    select=publication.split('fun selectAccount(',1)[1].split('fun connect(',1)[0]
    assert 'expectedActive==null||expectedActive==publicationScope(context)' in select
    assert 'NduSettings.stillAuthorized(context,account)' in select and 'browser.sameAuthorizedSession(browserScope,account.token)' in select
    assert 'current() NduTeraboxClient(account.token,account.host).connect() current()' in ' '.join(select.split())
    assert select.index('NduTeraboxClient(account.token,account.host).connect()') < select.index('NduSettings.activateAccount(context,browserScope)')
    assert select.index('NexusPublicationFolders.migrateLegacy') < select.index('NduSettings.activateAccount(context,browserScope)')
    assert 'binding.edit().clear()' not in select, "Preserve previous binding until activation succeeds"
    assert 'NduSettings.activateAccount(context,oldBrowser)' in select, "Restore previous account after failed binding write"
    folders=(APP/"java/com/asterion/nexus/NexusPublicationFolders.kt").read_text(encoding="utf-8")
    # The current route verifies both the existing path and retained folder
    # object identity before returning a pinned job; it cannot re-resolve it
    # to a different automatic destination.
    for_job=folders.split("internal fun forJob(",1)[1].split("private fun wakeUnrouted(",1)[0]
    assert 'check(job.accountScope==account.scope&&NduSettings.stillAuthorized(context,account))' in for_job
    retained=for_job.split('job.destination?.let{path->',1)[1].split('val selected=resolveForAccount',1)[0]
    assert 'job.destinationFolderId?.let{requireIdentity(cloud,account.browserScope,path,it).first}' in retained
    assert '?:requireExisting(cloud,account.browserScope,path)' in retained
    identity=folders.split('internal fun requireIdentity(',1)[1].split('internal fun configured(',1)[0]
    assert 'NduSettings.validateDirectory(path)' in identity
    assert 'val id=cloud.directoryIdentity(scope,folder)' in identity
    assert 'check(id>0&&(expected==null||expected==id))' in identity
    assert identity.count('checkpoint(cloud,scope)')==2
    assert 'queue.pinDestination(job,selected)' in for_job
    assert 'else requireExisting(cloud,account.browserScope,pinned)' in for_job
    exists=folders.split('internal fun requireExisting(',1)[1].split('internal fun requireIdentity(',1)[0]
    assert 'NduSettings.validateDirectory(path)' in exists and 'if(!cloud.existingDirectory(folder))' in exists
    assert exists.count('checkpoint(cloud,scope)')==2
    before, after = exists.split('if(!cloud.existingDirectory(folder))',1)
    assert 'checkpoint(cloud,scope)' in before and 'checkpoint(cloud,scope)' in after
    assert after.index('checkpoint(cloud,scope)') < after.index('return folder')
    cloud_client=(ROOT/"rounder/src/main/java/com/openlocal/office/core/FgTeraboxClient.java").read_text(encoding="utf-8")
    directory=cloud_client.split('public boolean existingDirectory(',1)[1].split('private static final class Link',1)[0]
    assert 'FgDirectoryEvidence.exactMetadataRow(info,folder)' in directory and 'row.optInt("isdir",-1)==1' in directory
    assert 'FgDirectoryEvidence.checkedChildPage(rows,parent,folder,seen)' in directory
    assert 'currentDirectoryRows(scope,parent,page,session)' in directory
    assert 'refreshDirectoryPage(' not in directory
    assert 'if(rows.length()<pageSize()){requireScope(scope);return false;}' in directory
    # Publication retains the content-bound resumable upload and verifies the
    # live folder identity before effect and after exact original readback.
    registered=publication.split('private fun publishRegisteredLocked(',1)[1].split('internal fun <T:Any> reconcileMove(',1)[0]
    donor=publication.split('private fun publishDonorLocked(',1)[1].split('private fun recordLocation(',1)[0]
    assert 'client.uploadPinned(context,uri,stageName,folder,account.scope,plan,stop,progress,' in registered
    assert 'destinationFolderId,safeName,::folderCheck,if(privateSource) ::privateOriginal else null,sharedVideoKey)' in registered
    assert 'val privateSource=phoneSource||sharedVideo' in registered and 'check(!phoneSource||local)' in registered
    assert 'val plan=if(privateSource)checkNotNull(localPlan)' in registered
    assert 'check(!stop()&&privateSource&&edition?.current(true)==true&&' in registered
    assert 'val reviewedFinal:(()->Unit)?=if(phoneSource)::folderCheck else null' in registered
    assert 'check(registry.localPresent(item))' in registered and 'return registry.original(item).inputStream()' in registered
    assert 'client.uploadPinned(context,uri,stageName,folder,account.scope,plan,stop,progress,folderId,safeName,::folderCheck)' in donor
    assert 'client.verifyPinned(plan,safeName,folder,stop,settle=!phoneSource,reviewedPhoneName=reviewedFinal)' in registered and 'client.verifyPinned(plan,safeName,folder,stop)' in donor
    assert 'verifyRemoteBytes(cloud,account.browserScope,existing,plan,stop,observe)' in registered
    stage=registered.index('verifyRemoteBytes(cloud,browserScope,staged,plan,stop,observe,TransferPhase.STAGE)')
    final=registered.index('verifyRemoteBytes(cloud,account.browserScope,final,plan,stop,observe)')
    assert stage < registered.index('val final=finishMove(') < final < registered.index('folderCheck()',final) < registered.index('recordLocation(context,item,account.browserScope,final,verifiedAt)')
    assert 'NduBoundUpload.verifyMeasured(input,plan,' in publication and 'return final.withReadback(plan.sha256,verifiedAt)' in registered
    assert 'folderCheck()' in registered and 'folderCheck();return at' in donor
    assert "runCatching{client.verifyPinned" not in publication
    uploader=(APP/"java/com/azrael/pixivdumpsync/NduTeraboxClient.kt").read_text(encoding="utf-8")
    proof=(APP/"java/com/azrael/pixivdumpsync/NduRemoteProof.kt").read_text(encoding="utf-8")
    assert "NduBoundUpload.Session.open" in uploader and "session?.acknowledged(index,part.md5)" in uploader
    assert "NduRemoteProof.exactPathRow(response,path)" in uploader
    assert "if(rows.length()==0)return null" in proof and "if(rows.length()!=1)throw" in proof
    assert "Existing cloud path lacks the required hash proof" in uploader
    assert "cloud.moveFileChecked(staged.path,folder,name,plan.bytes,staged.fsId,plan.md5)" in publication
    # A settled scroll must not reveal immersive controls. Returning to a
    # section, an explicit inward gesture and accessibility can restore them.
    scroll=shell.split("val scrollObserver=remember{",1)[1].split("LaunchedEffect(section)",1)[0]
    assert "override fun onPostScroll(consumed:Offset,available:Offset,source:NestedScrollSource):Offset" in scroll
    assert "!searchOpen" in scroll and "abs(consumed.y)>1f||kotlin.math.abs(consumed.x)>1f" in scroll
    assert "source==NestedScrollSource.UserInput" in scroll and "afterMovement=true" in scroll
    assert "if(inContact)hideAfterContact=true" in scroll and "immersiveWorkspace" in scroll
    assert "chromeVisible=false" in scroll and "return Offset.Zero" in scroll and "requestChrome()" not in scroll
    assert "afterMovement=false;chromeVisible=true;interaction++" in shell and "LaunchedEffect(section){requestChrome()" in shell
    gesture=shell.split(".pointerInput(section,showSearch,immersiveChrome){",1)[1].split(".semantics{customActions=",1)[0]
    touch=(APP/"java/com/asterion/nexus/NexusTouchPolicy.kt").read_text()
    assert "in 24f*pxPerDp..56f*pxPerDp" in touch and "event.changes.singleOrNull()" in gesture
    assert 'gesture.cancel()' in gesture and 'point.id!=down.id' in gesture and 'point.isConsumed,point.pressed' in gesture
    assert "if(consumed||" in touch and "dx*inward>=48f*pxPerDp" in touch
    assert "requestChrome()" in gesture.split("NexusNavigationGesture.Action.INWARD->",1)[1].split("NexusNavigationGesture.Action.EMPTY_TAP",1)[0]
    assert 'CustomAccessibilityAction("Open navigation")' in shell and 'else->if(!onReturn())' in shell, "Navigation must be reachable by accessibility and Back"
    assert '!childPressed&&!moved&&release' in touch and 'viewConfiguration.touchSlop' in gesture and 'down.isConsumed' in gesture
    assert 'CustomAccessibilityAction("Open current view options")' in shell and 'KEYCODE_F10' in shell
    assert '"Astra" to listOf("Art","Sound","Writer","Foundry","Executables")' in shell
    assert 'select("Astra",choice)' in shell and 'openSpecialist("Core:PluginManager")' in shell
    assert all(x in shell for x in ['"Home"','"Folders"','"Activity"','"Taxonomy"','"Review"','"Search"','"Transfers"'])
    assert 'NexusWorkspace(section=section' in shell, "Section routing must stay in the same Activity"
    assert "startActivity(Intent(this,NexusSearchActivity::class.java))" not in shell
    assert "startActivity(Intent(this,NexusCloudActivity::class.java))" not in shell
    assert "startActivity(Intent(this,NexusCoreActivity::class.java))" not in shell
    for route in ["NexusUnifiedSearch(", "NexusUnifiedTransfers(", "NexusUnifiedCloud(", "NexusCorePane("]:
        assert route in workspace, "Missing unified view "+route
    gradle=(ROOT/"app/build.gradle.kts").read_text(encoding="utf-8")
    assert 'applicationId = "com.asterion.nexus"' in gradle
    assert 'implementation(project(":fusion"))' in gradle
    assert 'implementation(project(":rounder"))' in gradle
    assert 'onQueryChanged(value)' in shell
    device_folders=(APP/"java/com/asterion/nexus/NexusDeviceFolders.kt").read_text(encoding="utf-8")
    assert "putInt(FgTeraboxDocumentsProvider.PAGE_OFFSET,offset)" in device_folders
    visual=(APP/"java/com/asterion/nexus/NexusVisual.kt").read_text(encoding="utf-8")
    icon=(APP/"res/drawable-nodpi/ic_asterion_nexus.png").read_bytes()
    palette = (ROOT/"fusion/src/main/java/com/ailm/android/ui/theme/AsterionTheme.kt").read_text(encoding="utf-8")
    xml_colors = {node.attrib["name"]: node.text for node in ET.parse(APP/"res/values/nexus_palette.xml").getroot()}
    for role, rgb in (("Canvas","0D0E13"), ("Panel","161820"), ("Raised","20232D"), ("Divider","2C2E3A"),
                      ("Text","F1EEF5"), ("TextMuted","A9A7B7"), ("Silver","D4D9E1"), ("Accent","C3B0F6"),
                      ("Selected","423958"), ("Error","FFB4AB")):
        assert f"val {role} = Color(0xFF{rgb})" in palette and f"AsterionColors.{role}" in visual, role
        assert xml_colors["nexus_"+role.lower()] == "#"+rgb, role
    assert attr(application,"theme") == "@style/NexusTheme" and "AsterionTheme {" in visual
    for route in (APP/"java/com/asterion/nexus").glob("*.kt"):
        composition = route.read_text(encoding="utf-8")
        if re.search(r"\bsetContent\s*\{", composition):
            # The exact-copy comparison is a transparent ComponentDialog. A full-size
            # NexusSkin surface here would fill its transparent background.
            if route.name == "NexusVisualComparison.kt":
                assert "ComponentDialog(activity)" in composition and "Color.TRANSPARENT" in composition
                assert re.search(r"setContent\s*\{\s*com\.ailm\.android\.ui\.theme\.AsterionTheme\{\s*com\.ailm\.android\.ui\.screens\.NexusSelectedExactCopies\(", composition)
                assert len(re.findall(r"\bsetContent\s*\{(?!\s*NexusSkin\s*\{)", composition)) == 1
            else:
                assert not re.search(r"\bsetContent\s*\{(?!\s*NexusSkin\s*\{)", composition), route
    assert icon.startswith(b"\x89PNG\r\n\x1a\n") and len(icon) > 50_000, "Approved raster launcher artwork missing"
    master = (ROOT / "branding/assets/nexus_icon_master.png").read_bytes()
    assert hashlib.sha256(master).hexdigest() == "c37f040a89abacf6ff579492245572cf63470c524b3479cd6b5efd14763412c0"
    for role, name in (("icon","ic_nexus_launcher"), ("roundIcon","ic_nexus_round")):
        assert attr(application,role) == f"@mipmap/{name}"
        for density, edge in (("mdpi",48), ("hdpi",72), ("xhdpi",96), ("xxhdpi",144), ("xxxhdpi",192)):
            layer = (APP / f"res/mipmap-{density}/{name}.png").read_bytes()
            assert layer[16:24] == edge.to_bytes(4,"big") * 2
        for api in (26,33):
            mask = ET.parse(APP / f"res/mipmap-anydpi-v{api}/{name}.xml").getroot()
            assert mask.tag == "adaptive-icon"
            assert attr(mask.find("background"), "drawable") == "@color/nexus_obsidian"
            assert attr(mask.find("foreground"), "drawable") == "@drawable/nexus_foreground"
            if api == 33:
                assert attr(mask.find("monochrome"), "drawable") == "@drawable/nexus_monochrome"
    assert (APP/"res/drawable-nodpi/nexus_wordmark.png").is_file()
    assert (APP/"res/drawable/ic_nexus_splash.xml").is_file()
    launch = (APP/"java/com/asterion/nexus/NexusColdOpen.kt").read_text(encoding="utf-8")
    assert all(v in launch for v in ("first.getAndSet(false)", "ValueAnimator.areAnimatorsEnabled()",
        "safeDrawingPadding()", "withTimeoutOrNull(1_600L)", "R.drawable.ic_asterion_nexus",
        "R.drawable.nexus_wordmark", "9f / 16f", "progress.animateTo"))
    assert "NexusColdLaunch.claim(intent,savedInstanceState!=null,activeSection)" in shell
    assert "onLocalHomeReady={coldLaunch=false}" in shell
    assert "if(localReady)onLocalHomeReady()" in (APP/"java/com/asterion/nexus/NexusLibraryHome.kt").read_text()

    assert 'aspectRatio(ratio)' in shell and 'contentScale=ContentScale.Fit' in shell, "Library must use native-ratio preview images"
    adaptive=(APP/"java/com/asterion/nexus/NexusAdaptiveGallery.kt").read_text(encoding="utf-8")
    assert 'else->3' in shell and 'NexusAdaptiveGallery(visible,columns' in shell and 'calculateZoom()' in adaptive and 'coerceIn(2,5)' in adaptive, "Image-first adaptive gallery and pinch density required"
    assert "GoldColor" not in shell and "C_GOLD" not in workspace
    assert "NexusVisual.silver" in workspace and "NexusVisual.silver" in shell
    assert 'NexusUnifiedTransfers(' in workspace, "Native transfer queue must remain in the single workspace"
    assert 'if(initial>=wide)' in adaptive and 'Row(first,first+1,initial)' in adaptive and 'width((height*proportions[i])' in adaptive, "Wide media must receive an adaptive full-width row"
    # Workspaces are directly selectable; Astra opens its tools without an intervening route.
    for destination in ("Library","Organising","Downloading","Astra"):
        assert f'"{destination}" to listOf(' in shell, "Primary navigation must expose every destination"
    menu=shell.split('@Composable fun SectionMenu(target:String){',1)[1].split('@Composable fun DestinationNavigation()',1)[0]
    assert 'onClick={showMore=false;select(target,choice,resume=target=="Library"&&choice=="Folders")}' in menu
    assert '"Transfers"->"Downloads"' in menu and '"Activity"->"Automation"' in menu
    downloads=workspace.split("private fun NexusUnifiedTransfers(",1)[1].split("private fun NexusCloudContentTile(",1)[0]
    assert 'var localView by rememberSaveable{mutableStateOf("Board")}' in downloads
    assert 'val filter=host?.downloadView?:localView' in downloads
    assert 'if(host!=null)host.showDownloadView(view) else localView=view' in downloads
    board=(APP/"java/com/asterion/nexus/NexusDownloadBoardPolicy.kt").read_text(encoding="utf-8")
    assert 'downloading&&!storageStage' in board and 'isBoardRow(row.downloading,row.storageStage)' in board, "Only genuine downloads appear on the board"
    assert '"ACTIVE" -> {' in board and '"Active"' in board
    assert all(x in downloads for x in ('"Downloaded"','"Failed"','"Queued"','"Back to board"'))
    recent,history=downloads.split("    if(showCounts){",1)
    assert 'val snapshot=ledger' in recent and 'else snapshot.rows(filter)' in recent
    assert 'snapshot.rows("All").filter{it.key=="nexus-direct:"+focusedJob}' in recent, "Selected direct job is found by its own exact ID in the same snapshot"
    assert 'NexusDownloadBoardPolicy.project(UnifiedDownloadsUi.snapshotForNexus(ctx))' in recent
    # Full source counts are independent from the bounded per-state history.
    # Never rescan every video descriptor on a live byte event.
    sources=(APP/"java/com/azrael/pixivdumpsync/UnifiedDownloadsUi.kt").read_text(encoding="utf-8")
    assert "UnifiedDownloadsUi.sourceLedgerForNexus(ctx,checkStorage)" in recent
    assert 'sourceHistory' in history and 'recorded.acquisitions' in history
    assert 'counts.filterKeys{it!="TeraBox"}' in sources and 'if(recheckStorage)db.missingSavedCount() else 0' in sources
    assert 'if(filter=="Board")active' in recent and 'snapshot.rows("Board").filter(::moving)' in recent
    assert 'inspectStorage=true;historyEvents.trySend(Unit)' in history and 'full?.downloaded' in recent
    assert all(f'snapshot.count("{name}")' in recent for name in ("Downloaded","Failed","Queued","Needs action"))
    assert 'if(fresh) rows(filter).size else null' in board and 'ledger=ledger.failed()' in recent
    assert '"HELD","PAUSED" -> "Needs action"' in board and 'if(row.state!="DONE" || row.hasAction)' in board
    assert 'groups.getValue("Needs action").add(item)' in board, "Keep storage recovery and pending cleanup"
    assert 'if(filter=="Board"&&!fresh) emptyList()' in board, "Stale rows must not claim to be downloading now"
    assert '"Recent records"' in recent and '"Source ledger counts"' in recent
    fixed_feedback,scrolling_lane=re.split(r'        LazyColumn\((?:state=transferList,)?modifier=Modifier\.weight\(1f\)', downloads, maxsplit=1)
    assert 'actionError?.let{error->' in fixed_feedback and 'actionError?.let{error->' not in scrolling_lane, (
        "Download action failures must stay visible outside a scrolled history"
    )
    assert 'liveRegion=LiveRegionMode.Polite' in fixed_feedback, "Announce new download action errors"
    assert '"Transfers"->NexusUnifiedTransfers()' in workspace, "Downloads must own its launch feedback"
    checked_open='performDownloadAction("Could not open this downloaded file.")'
    assert checked_open in downloads
    assert "check(currentRecord(item)!=null)" in downloads
    assert "it.sameSubject(row)" in downloads
    assert 'NexusDownloadMeter.observe(readings,ledger.rows("Board")' in downloads
    assert "repeatOnLifecycle(androidx.lifecycle.Lifecycle.State.STARTED)" in downloads
    open_block=downloads.split(checked_open,1)[1].split('if(item.perform!=null',1)[0]
    assert 'NexusFileOpen.openSaved(ctx,Uri.parse(item.savedUri),item.mime,item.title)' in open_block, (
        "The Downloads banner, not the generic workspace, must catch synchronous viewer launch errors"
    )

    following=(APP/"java/com/asterion/nexus/NexusFollowingPane.kt").read_text(encoding="utf-8")
    following_sources=(APP/"java/com/asterion/nexus/NexusFollowingSources.kt").read_text(encoding="utf-8")
    assert 'providers.keys.filterNot{it=="PERFORMERS"}' in following, "Saved profiles are excluded from global creator follows"
    performers=following_sources.split('"PERFORMERS"->NameWatchDb(a).use',1)[1].split('"KOIKATSU"->',1)[0]
    assert '"Saved profile · verify attribution in its specialist"' in performers and 'provider,null)' in performers
    assert 'sources.read(provider,candidate,account,target)' in following, "Directory uses the scoped source implementation"
    directory_menu=following.split('DropdownMenu(expanded=options',1)[1].split('if(loading||busy)',1)[0]
    assert '"Source tools"' in directory_menu and '"Pixiv account"' not in directory_menu
    legacy_following=(APP/"java/com/azrael/pixivdumpsync/AsterionUnifiedFollowing.kt").read_text(encoding="utf-8")
    assert 'if(creatorsOnly && followed.isEmpty()){' in legacy_following and '"No followed gallery creators.' in legacy_following

    # Both recorded website attempts reached the same file-only dialog.
    # A website needs an explicit module choice and distinct retained result.
    admit=shell.split("internal fun NexusAcquireDialog(",1)[1].split("internal object NexusContentThumbnail",1)[0]
    assert shell.count('Text("Add website or video link")')==2
    assert 'var url by remember{mutableStateOf(initialAddress)}' in admit and 'onQuery' not in admit
    assert 'var url by rememberSaveable' not in admit and 'var receipt by rememberSaveable' in admit
    assert 'initialAddress=term.trim()' in search and 'ctx.openDirectDownload(id)' in search
    assert 'var term by rememberSaveable(stateSaver=draftSaver)' in search and search.count('it.takeIf(AsterionSearchHub::publicDraft)')>=2
    hub=(APP/"java/com/azrael/pixivdumpsync/AsterionSearchHub.kt").read_text()
    assert 'publicDraft(text:String)=text.length<=180&&publicText(text)' in hub and 'privateLocator.containsMatchIn(inspected)' in hub
    assert 'var reviewVideo by rememberSaveable' in search
    assert 'val area=module?:return@TextButton' in admit
    assert 'AdaptiveProviderActions.prepareWebsite(app,seed,area)' in admit
    assert 'NexusDirectAcquisitionWorker.submit(app,selected,proposed)' in admit
    recover=admit.split('LaunchedEffect(restoring,reread)',1)[1].split('val problem=',1)[0]
    assert 'onRetained(site)' in recover and 'prepareWebsite' not in recover and 'resumeWebsite' not in recover
    reopen=shell.split('internal fun openRegisteredWebsite(',1)[1].split('internal fun openAcceptedWebsite(',1)[0]
    assert 'NexusWebsiteOpen.key(site.url)' in reopen and 'navigate(route)' in reopen
    assert 'NexusWebsiteOpen.savedRoute(site)' in reopen
    assert 'prepareWebsite' not in reopen and 'resumeWebsite' not in reopen
    saved_action=admit.split('else if(retainedSite!=null)TextButton',1)[1].split('else if(website!=null)TextButton',1)[0]
    assert 'registeredChoices(app,address).singleOrNull()' in saved_action
    assert 'NexusWebsiteOpen.sameTarget(retainedSite,current)' in saved_action and 'onRetained(current)' in saved_action
    assert 'Open saved website' in saved_action
    assert all(term not in saved_action for term in ('prepareWebsite','resumeWebsite','submitSelected','NexusDownloadStaging'))
    assert 'if(site.adapter!=AdaptiveProviderActions.PENDING)return' in shell
    assert '.putString("website_focus",websiteFocus.takeIf' in shell
    assert 'val focused=host?.websiteFocus' in modules
    assert modules.index('renderAdaptive(activity,body,adaptiveAreas,focusedWebsite)') < modules.index('when (module) {')
    restore=shell.split('private fun restore(target:NexusNavigationFrame){',1)[1].split('private val destinationContext',1)[0]
    assert 'NexusNavigationFrame.checkedFocus(target.section,target.focus)' in restore
    assert 'downloadFocus=if(target.section=="Transfers")checked?:"Board" else "Board"' in restore
    assert 'internal val focusedDirectDownload:String? get()=NexusNavigationFrame.selectedJob(downloadFocus)' in shell
    assert 'outState.putString("nexus_download_focus",downloadFocus.takeIf{activeSection=="Transfers"})' in shell
    assert 'if(savedInstanceState!=null){\n            // Never replay an old launch Intent over a later filter or retry.\n            downloadOpenVersion=savedInstanceState.getLong("nexus_download_open",0L)\n        }else if(intent?.action==NexusDownloadNotice.ACTION_OPEN)' in shell
    assert 'downloadOpenVersion=0L' not in shell, "Leaving Transfers must not reuse a consumed open version"
    for action in ('com.ailm.android.MainActivity.ACTION_OPEN_AUTOMATION',
                   'NexusResearchReviewNotice.ACTION_OPEN_REVIEW', 'NexusReferenceInbox.ACTION_OPEN_REVIEW'):
        assert f'if(savedInstanceState==null&&intent?.action=={action})' in shell, "Recreation must not replay old startup notices over a restored job"
    assert 'fun select(target:String,choice:String,resume:Boolean=false)' in shell and 'onRoute("Cloud")' in shell and 'onRoute("CloudConnect")' in shell and '"CloudConnect","Review:files"->onRoute(target)' in shell, "Source workflows must remain reachable"
    assert shell.count('AnimatedVisibility(visible=immersiveChrome&&!showSearch&&chromeVisible') >= 2
    assert 'nestedScroll(scrollObserver)' in shell and 'fun closeMenus(){showMore=false;showTools=false;toolGroup=""}' in nav
    idle=shell.split('LaunchedEffect(section,chromeVisible,showMore,showTools,showSearch,focused,timeout){',1)[1].split('LaunchedEffect(immersiveChrome,',1)[0]
    assert 'snapshotFlow{interaction to inContact}.collectLatest' in idle and 'if(!inContact&&epoch==interaction' in idle
    assert 'calculateRecommendedTimeoutMillis(4000L,containsIcons=true,containsText=true,containsControls=true)' in shell
    assert 'chromeVisible&&!showMore&&!showTools&&!showSearch&&focused' in idle
    assert idle.index('delay(timeout)') < idle.index('chromeVisible=false') and 'requestChrome()' not in idle
    assert 'safeDrawingPadding()' in shell and 'Column(Modifier.fillMaxSize().nestedScroll(scrollObserver))' in shell
    assert 'transientBottom' not in shell and 'lastMovement.get()' not in shell
    assert 'modifier=Modifier.align(Alignment.BottomStart)' in shell and 'modifier=Modifier.align(Alignment.BottomEnd)' in shell
    assert 'allowInward=!startedVisible' in gesture and 'CustomAccessibilityAction("Open navigation")' in shell
    assert 'val destination=NexusNavigationFrame.destination(section)' in shell and 'visible=immersiveChrome&&!showSearch&&chromeVisible&&destination!="Astra"' in shell
    assert 'val folderTools=canFloat&&LocalNexusChromeVisible.current' in cloud_media
    assert 'padding(top=if(canFloat&&hasQueueAction)64.dp else 0.dp)' in cloud_media
    assert 'if(folderTools){ NexusFloatingPill(Modifier.align(Alignment.TopEnd)' in ' '.join(cloud_media.split())
    # The device path is now in a dedicated layout row outside the tile grid.
    assert '@Composable fun RowScope.DevicePath()' in device_folders and 'Text("Connect folder")' in device_folders
    folder_bar=device_folders.split('else if(!selecting)Row(Modifier.fillMaxWidth().padding(horizontal=6.dp)',1)[1]
    assert folder_bar.index('NexusFloatingAction("Back","Parent folder")') < folder_bar.index('DevicePath()')
    assert 'if(shown.isNotEmpty())TextButton(onClick=' in folder_bar and 'picking=true' in folder_bar
    assert 'contentPadding=PaddingValues(bottom=4.dp)' in device_folders, "Floating folder controls must not reserve a permanent top strip"
    assert 'val ratio=thumbnail?.let{' in shell, "Media tiles must preserve original aspect ratio"
    home=(APP/"java/com/asterion/nexus/NexusLibraryHome.kt").read_text(encoding="utf-8")
    assert 'registry.searchDevicePage("",0,48,category)' in home, "Never surface publication staging on Home"
    # D008/D013: null is not success, and retry is scoped to the displayed original.
    registered=home.split("internal fun registeredPreview(",1)[1].split("private fun HomeRegistryMediaTile(",1)[0]
    assert 'NexusLibraryProvider.uriForItem(context,entry)' in registered and 'revision=NexusPreviewRestoration.version(uri)' in registered
    assert 'homePreview(NexusContentThumbnail.identity(entry)+":restore:"+revision,null)' in registered
    assert 'NexusContentThumbnail.loadChecked(context,entry)}?.let(publish)' in registered
    assert 'if(image==null&&!loading){loading=true;attempt++}' in home
    assert 'NexusLibraryProvider.selectedOriginal(context,uri)' in home
    assert 'NexusRegistry(context).find(uri.lastPathSegment)' not in home
    grid=shell.split("NexusTwoColumnVideoGrid(visible,",1)[1].split("}else Box(Modifier.fillMaxSize())",1)[0]
    assert 'val state=registeredPreview(item)' in grid and 'poster=NexusPosterControls(phase,state.retry)' in grid
    card=shell.split("private fun NexusContentCard(",1)[1].split("// File labels",1)[0]
    recovery=shell.split("internal fun NexusPreviewRecovery(",1)[1].split("private fun NexusContentCard(",1)[0]
    assert 'NexusAnimatedTile.isGif(item.mime,item.displayName)' in card and 'NexusAnimatedTile.Render(uri,item.displayName' in card
    assert 'val state=if(!animate)registeredPreview(item) else null' in card and 'val thumbnail=state?.image' in card
    assert 'val visual=image||video' in card and card.index('else if(thumbnail!=null)') < card.index('else if(visual&&!selecting&&!selected&&state!=null)') < card.index('NexusPreviewRecovery(item.displayName,state)')
    assert 'TextButton(onClick=state.retry' in recovery
    assert not any(token in card for token in ('▶', 'PlayArrow', 'PlayCircle', 'NexusActionMark("Play"')), "No play glyph over the poster retry"
    assert 'NexusContentThumbnail.loadChecked(context,entry)' in home
    assert 'catch(_:AbsentArtwork){null}' in shell and 'if(completed==null&&image==null)failed=true' in home
    assert 'NexusVideoHandoff.phase(state.image!=null,!state.loading,state.failed)' in grid
    assert 'if(state.failed)"Failed" else "Unavailable"' in recovery
    history=home.split("private fun homeHistory(",1)[1].split("private fun homeShelf(",1)[0]
    assert 'if(!enabled||!refresh)return HomeHistory()' in history and 'key(registry,watching,resume,retry)' in history
    assert 'HomeHistory(loading=true)' in history and 'if(rows==null)HomeHistory(failed=true)' in history
    assert 'readingState.loading||watchingState.loading' in home and '!readingState.failed&&!watchingState.failed' in home
    assert 'if(!checking)TextButton(onClick={readingRetry++;watchingRetry++})' in home
    assert 'TextButton(onClick=onCustomize)' in home and 'onCustomize={customizeHome=true}' in shell
    assert 'BrowseReconnectAction(access){_,verified->onBrowseAccount(verified.scope)}' in home
    assert 'if(mediaLead)recentShelves()' in home and 'if(!mediaLead)recentShelves()' in home
    assert 'first_shelf' in home and 'if(previousFirst!=firstShelf)' in home
    assert 'sourceLedgerForNexus(activity)' in home and 'lifecycle.repeatOnLifecycle(Lifecycle.State.STARTED)' in home
    assert 'AcquisitionModule.Models.route to "Followed models"' in home and 'AcquisitionModule.Models.route->openSpecialist(route)' in shell
    assert 'recentRegistry("Videos",watching,cloudVideos)' in home
    assert 'recentRegistry("Books",reading,cloudBooks)' in home
    strip=home.split('item(key="continuing")',1)[1].split('item(key="locations")',1)[0]
    assert 'if(mixed)historyFilter else HomeHistoryFilter.All' in strip
    assert 'visibleFilter.includes(video)' in strip and '.sortedByDescending{it.first.updatedAt()}' in home.split('val continuing=',1)[1].split('fun resume(',1)[0]
    assert 'onOpen={resume(entry,video)}' in strip
    resume=home.split('fun resume(entry:NexusRegistry.Continuation,video:Boolean){',1)[1].split('item(key="continuing")',1)[0]
    assert 'Text(resumeFailure' in strip and 'Text("Refresh history")' in strip
    assert resume.index("homePlaybackBinding(activity,entry)") < resume.index("NexusPlaybackQueueStore.resume")
    assert resume.index("NexusPlaybackQueueStore.resume") < resume.index("NexusFileOpen.openPlaybackQueue")
    assert 'entries?:listOf(original)' in resume and 'queue?.continuation()' in resume
    assert 'entry.position()' in resume and 'NexusFileOpen.resumeReading(activity,entry)' in resume
    assert 'NexusMediaCaption.resumePosition(video,entry.position(),entry.total())' in home
    assert 'val excludedCloud=cloud.map(::homeCloudLocation).toSet()+continuedCloud(continuing)' in home
    assert 'it.item.sha256 !in continuingHashes&&(it.remoteKey==null||it.remoteKey !in excludedCloud)' in home
    assert 'recentVideos.isNotEmpty()&&watching.isEmpty()' not in home
    assert 'recentBooks.isNotEmpty()&&reading.isEmpty()' not in home
    assert 'if(showRecent&&(homeLoading||(recentMedia==null&&!localMediaFailed)))' in home
    registry=(APP/"java/com/asterion/nexus/NexusRegistry.java").read_text(encoding="utf-8")
    # Back can race an asynchronous reader/player save. Observe before taking the snapshot.
    assert history.index("registerContentObserver(registry.historyChanges(watching)") < history.index("registry.recentContinuation(watching,4)")
    assert "Channel.CONFLATED" in history and "for(update in updates)" in history
    assert "updates.close()" in history and "resolver.unregisterContentObserver(observer)" in history
    assert "notifyChange(historyChanges(watching),null,false)" in registry
    for method,kind in (("Playback","true"),("Reading","false"),("Cloud","video"),("Device","video")):
        writer=registry.split("public void note"+method+"Progress(",1)[1].split("\n    }",1)[0]
        assert "committed=helper.getWritableDatabase().insertWithOnConflict" in writer and "!=-1L;" in writer
        assert writer.index("finally{helper.close();}") < writer.index("if(committed)publishHistoryChange("+kind+");")
    assert 'searchPage(String query,int offset,int limit,String category)' in registry
    assert 'val chosenCategory=category' in shell and 'loadPage(reset=true)' in shell
    assert '"Audio"->m.startsWith("audio/")' in shell
    assert 'case "Assets":' in registry
    reader=(APP/"java/com/asterion/nexus/NexusReaderActivity.java").read_text(encoding="utf-8")
    pdf_session=(APP/"java/com/asterion/nexus/NexusPdfSession.java").read_text(encoding="utf-8")
    assert 'startActivity(Intent(this,NexusReaderActivity::class.java)' in shell
    assert 'NexusPdfSession.open(this,source,password)' in reader and 'pdf.render(index,viewportPixels,horizontal)' in reader
    assert 'new NexusContinuousReader(this,count,anchor,requestedPage,Math.max(0,offset),relative,horizontal,' in reader
    assert 'new PdfRenderer(fd)' in pdf_session and 'PdfRenderer(fd)' in shell
    assert 'BookArchive(context,uri,false)' in shell
    assert 'NexusRarBook.scopedDocument(context,uri)' in shell and 'NexusCloudRetention.openRar(context,item,true)).use(NexusBookCovers::raster)' in shell
    pane=(ROOT/"fusion/src/main/java/com/ailm/android/ui/screens/NexusCorePane.kt").read_text(encoding="utf-8")
    assert '"Review"->AppDestination.ReviewQueue' in pane
    assert '"Taxonomy"->AppDestination.Tags' in pane
    assert '"CoreGallery"->AppDestination.LibraryBrowser' in pane
    assert 'ScreenScaffold(destination=screen' in pane
    assert 'AppNavHost(' not in pane
    assert 'NexusCorePane(section,onCoreRoute)' in workspace
    core=(ROOT/"fusion/src/main/java/com/ailm/android/ui/screens/Screens.kt").read_text(encoding="utf-8")
    assert '(!queueLoaded || queueLoading || queueError!=null)' in core
    review=core.split("private fun ReviewQueueScreen(",1)[1].split("\n@Composable",1)[0]
    assert "lowRatingSuggestions" not in review
    assert 'Text(if (embeddedCore) "Open Library folders" else "Gallery")' in review
    assert 'if(section=="Review"&&screen==AppDestination.ReviewQueue) "CoreGallery" else "Core:LibraryBrowser"' in pane
    assert '"CoreGallery"->select("Library","Folders")' in shell
    assert 'NexusNavigationFrame.explicitRoute(previous,route,retained)' in shell
    assert 'NexusNavigationFrame.resumeDestination(requested,saved)' in shell
    assert 'choice==NexusNavigationFrame.libraryChoice(section)' in shell
    assert 'AppDestination.ImageViewer->returnFromScreen()' in pane
    assert 'if(trail.size>1)trail=ArrayList(trail.dropLast(1)) else onRoute("Back")' in pane
    assert 'AppDestination.FolderBrowser,AppDestination.BulkOperations->onRoute("CoreGallery")' in pane
    assert 'if(route=="Core:LibraryBrowser"&&index>=0)trail=ArrayList(trail.take(index+1))' in pane
    assert 'AppDestination.LibraryBrowser->openGallery(' in pane
    assert core.count('Text(if (LocalEmbeddedCore.current) "Indexed artwork" else "Library")') >= 2
    assert core.count('Text(if (LocalEmbeddedCore.current) "Library folders" else "Dashboard")') >= 2
    assert 'val activeError = state.errorMessage?.takeIf(String::isNotBlank)' in core, "A blank Core error must not draw a floating red pill or eclipse real cloud feedback"
    scan_vm=(ROOT/"fusion/src/main/java/com/ailm/android/ui/viewmodel/AppViewModel.kt").read_text(encoding="utf-8")
    rating_write=scan_vm.split("fun rateArtwork(",1)[1].split("fun rateArtworkDimension(",1)[0]
    assert rating_write.count("StandaloneRuntime.setSelectedArtworkRating(")==1
    assert "StandaloneRuntime.manualArtworkRating(imageId)==stars" in rating_write
    assert "if(!isActive)throw cancelled" in rating_write and "catch(_:OutOfMemoryError)" in rating_write
    assert '"write_state" to "unconfirmed"' in rating_write and 'now?.get("uri")!=source' in rating_write
    scan=scan_vm.split("private suspend fun updateScanState()",1)[1].split("private fun Any?.asDoubleOrZero",1)[0]
    assert 'errorMessage = status["error"]?.toString()?.takeIf(String::isNotBlank),' in scan
    gallery=core.split("private fun LibraryBrowserScreen(",1)[1].split("private fun LegacyLibraryBrowserScreen(",1)[0]
    assert '?: cloudOpenFeedback.takeIf(String::isNotBlank)' in gallery
    assert 'state.searchPagingError == null' in gallery.split("snapshotFlow",1)[0]
    page_notice=gallery.split('state.searchPagingError?.takeIf{matching}?.let { rawError ->',1)[1].split('val activeError =',1)[0]
    assert 'val error = rawError.ifBlank {' in page_notice and 'TextButton(onClick=::refresh) { Text("Retry") }' in page_notice
    assert 'fun refresh()=onAdvancedSearch(request+("page" to 1))' in gallery
    assert '!state.searchLoadingMore&&state.searchPagingError==null' in gallery
    assert 'onAdvancedSearch(request+mapOf("page" to page,"append" to true))' in gallery
    assert "ArtworkPreferenceSuggestions(" in core
    source=ROOT/"fusion/src/main/assets/nexus_reference_knowledge/series_1623_entries.json"
    records=json.loads(source.read_text(encoding="utf-8"))
    assert len(records)==1623
    assert len({x["series_code"] for x in records})==1623
    assert all(x["canonical_name"] and isinstance(x["aliases"],list) for x in records)
    runtime=(ROOT/"fusion/src/main/java/com/ailm/android/runtime/StandaloneRuntime.kt").read_text(encoding="utf-8")
    assert "seedBundledReferenceKnowledge()" in runtime
    assert "owner_taxonomy_20261128" in runtime and "parsed.tags.size == 1278" in runtime
    owner_taxonomy_regression()
    automation_execution_regression()
    preview_cursor_regression()
    review_uri_regression()
    catalogue_scope_regression()
    viewer=(APP/"java/com/asterion/nexus/NexusImageViewerActivity.kt").read_text(encoding="utf-8")
    router=(APP/"java/com/asterion/nexus/NexusFileOpen.java").read_text(encoding="utf-8")
    assert 'NexusImageViewerActivity.class' in router, "Pictures must open inside Nexus"
    assert 'NexusImageViewerActivity' in [attr(x,"name").split(".")[-1] for x in application.findall("activity")], "Integrated viewer not registered"
    shared=(APP/"java/com/asterion/nexus/NexusGalleryViewer.kt").read_text(encoding="utf-8")
    assert 'NexusImageSurface(item' in viewer and 'event.calculateZoom()' in shared and 'PointerEventPass.Initial' in shared, "One shared original viewer required"
    assert 'originalPin=remember(item.key,item.uri){NexusViewerOriginalPin()}' in shared
    assert 'NexusOriginalImage.decode(context,item.uri,decodeViewport,originalPin,item.deviceImage,recovery)' in shared
    assert 'ImageDecoder.createSource(context.contentResolver,uri)' in shared
    progressive=(ROOT/"app/src/main/java/com/asterion/nexus/NexusMediaPreviews.kt").read_text(encoding="utf-8")
    observed=progressive.split('suspend fun observePreview(',1)[1].split('fun load(',1)[0]
    assert observed.index("if(current==null)") < observed.index("current=kotlinx.coroutines.withTimeoutOrNull(5_000L){attempt(false)}") < observed.index("current?.let(onPreview)")
    assert observed.index('current?.let(onPreview)') < observed.index('if(!allowOriginal||') < observed.index('if(cloudStill&&warm!=null)return') < observed.index('val upgraded=attempt(true)') < observed.index('onPreview(upgraded)')
    assert "originalDispatcher=Dispatchers.IO.limitedParallelism(1)" in progressive
    pane=(ROOT/"app/src/main/java/com/asterion/nexus/NexusCloudMediaPane.kt").read_text(encoding="utf-8")
    assert "NexusMediaPreviews.observePreview(context,item.uri,item.version,item.size,item.modified," in pane
    assert "item.parent,item.listingPage,item.objectId,warm,allowOriginal,onFailure,publish)" in pane
    assert pane.count("NexusPreviewRecovery(item.name,guardedRetry(item,state))")>=2, "Cloud book and mixed grids need scoped retry"
    original_previews=(ROOT/"rounder/src/main/java/com/openlocal/office/core/FgRounderOriginalPreviews.java").read_text(encoding="utf-8")
    viewer_pin=(APP/"java/com/asterion/nexus/NexusViewerOriginalPin.kt").read_text(encoding="utf-8")
    verified=(APP/"java/com/asterion/nexus/NexusVerifiedImageSource.kt").read_text()
    image_read=(APP/"java/com/asterion/nexus/NexusImageRead.kt").read_text()
    assert 'NexusVerifiedImageSource(context,client,selected)' in shared and 'sourceReader.open(complete,byParts=recovery,confirm=::confirm)' in shared
    assert 'client.openVerificationStream(revision.path, revision.size, revision)' in verified and 'stageOriginal(context,checked,revision.size)' in shared
    assert 'client.readOriginalVerificationRange(revision, position, count)' in verified and 'client.openCompleteVerificationStream(revision.path, revision)' in verified
    assert 'FgTeraboxDocumentsProvider.revisionForUri(uri)' in shared and 'pin.bind(scope,path,hint,requested,row)' in shared
    assert 'client.requireScope(scope)' in shared and 'requested?.requireDetails(row)' in viewer_pin
    assert 'previous.revision.requireDetails(row)' in viewer_pin and 'previous.requireSame(scope, checksum)' in viewer_pin, "Retry must retain the original account, revision and digest"
    assert 'FgTeraboxDocumentsProvider.uriForAccountSelection(selected.account,revision)' in shared and 'ImageDecoder.createSource(context.contentResolver,pinnedUri)' in shared
    assert 'NexusImageRead.checked(raw, revision.size, selected.md5, row?.sha256' in verified
    assert 'hex(provider.digest()) != md5' in image_read and 'hex(retained.digest()) != sha256' in image_read
    assert '!= md5' in viewer_pin and 'Original image checksum mismatch' in viewer_pin
    assert 'received!=expectedSize' in original_previews and 'MAX_ORIGINAL_PREVIEW_BYTES' in original_previews
    assert 'tryLock()' in original_previews and 'slot<2' in original_previews and 'OriginalSourceLease' in original_previews
    assert 'nexus-image-' not in shared, "Unbounded random original staging is forbidden"
    assert 'HorizontalPager(state=pager' in shared and 'pager.settledPage' in shared
    assert 'NexusGalleryDialog(images,chosen' in cloud_media
    region=(APP/"java/com/asterion/nexus/NexusImageRegion.kt").read_text(encoding="utf-8")
    assert 'NexusImageRegion.window(decoded,request)' in shared
    region_window=region.split('fun window(original:NexusOriginalImage.Decoded,requested:Request):Window{',1)[1].split('fun decode(',1)[0]
    assert 'original.withSource{source->' in region_window and 'ready.add(decode(source,part))' in region_window
    assert 'val budget=NexusDecodeBudget.region()' in region_window
    assert 'for(tile in ready)tile.bitmap.recycle()' in region_window
    assert 'active?.close()' in shared and 'lease?.close()' in shared, "Source lease must outlive tiles and close when its viewer is disposed"
    assert 'NexusArtworkMetadataActivity.open(activity,item.uri' in shared
    assert 'case "Books":' in registry and 'case "Other":' in registry
    video_grid=(APP/"java/com/asterion/nexus/NexusVideoGrid.kt").read_text(encoding="utf-8")
    media_preview=(ROOT/"rounder/src/main/java/com/openlocal/office/core/FgMediaPreview.java").read_text(encoding="utf-8")
    assert "VerticalPager(state=pager" in shell and "NexusVideoPage(item.displayName,uri" in shell
    assert 'if(active&&!failed)' in video_grid and 'FgMediaPreview(context,uri' in video_grid and 'engine?.close()' in video_grid
    assert 'player.setVolume(0f);' in media_preview and 'FgApplicationAudio.volume(muted,true)' in media_preview
    assert 'player.setAudioAttributes(AudioAttributes.DEFAULT, false)' in media_preview and 'player.release()' in media_preview
    assert "!pager.isScrollInProgress" in shell and "previewEnabled=false" in shell
    assert "nexus_position_ms" in router and "openAt(" in router
    assert "NexusCloudContentTile(" in workspace and "NexusMediaPreviews.observePreview(ctx,uri,revisionKey,entry.size,entry.modified," in workspace
    assert "entry.objectId,warm,true,onFailure,publish)" in workspace and "NexusPreviewRecovery(entry.title,state)" in workspace
    cloud_rows=(APP/"java/com/asterion/nexus/NexusSourceCloudRows.kt").read_text()
    assert "uri=version?.let{FgTeraboxDocumentsProvider.uriForAccountSelection(scope,it)}" in cloud_rows
    current=workspace.split("fun currentCloudFile(",1)[1].split("fun browseTree(",1)[0]
    assert 'val uri=entry.uri' in current and 'entry.listingPage!=page' in current
    assert 'canBrowse(entry.account,accountScope)!=true' in current and 'return uri' in current
    assert "FgTeraboxDocumentsProvider.clientForUri(context, uri)" in progressive and "cloud.requireScope(scope)" in progressive
    assert "NexusFileDetails.show(" in shared and "file_ratings" in registry
    registry_migration_regression(registry)
    artwork_ingress_regression(registry)
    assert "score BETWEEN 0 AND 100" in registry and "if(score==-1)" in registry
    taxonomy_revision_regression()
    cloud_account_regression()
    assembly=(APP/"java/com/asterion/nexus/NexusEpisodeAssembly.java").read_text(encoding="utf-8")
    assert 'NexusEpisodeAssemblyPane(onLibraryRefresh)' in workspace
    assert 'MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4' in assembly and 'evidence.verify(actual)' in assembly
    assert 'NexusOriginalStore.matches(inputs.get(i),sources.getJSONObject(i).getLong("bytes"),ids.get(i))' in assembly
    artwork_routing=(APP/"java/com/asterion/nexus/NexusArtworkOrganization.kt").read_text(encoding="utf-8")
    assert 'existingFolder(c,cloud,selected.scope,target,segment,::stop)' in artwork_routing
    assert 'NexusOrganizationListing.walk(c,cloud,selected.scope,target,::stop)' in artwork_routing
    assert '"destination_missing"' in artwork_routing and "cloud.createDirectory" not in artwork_routing
    assert 'organizationStatus == "destination_missing"' in runtime
    assert '?: if (nexusCloudArtworkMover == null)' in runtime
    print("PASS: one Nexus launcher; approved navigation; native transfer routes; real cover flow; taxonomy revision SQL fixture")

def registry_migration_regression(registry):
    # Execute production registry DDL, including direct upgrade from v1.
    def ddl(method):
        start = registry.index(method)
        end = registry.index("\n        }", start)
        return re.findall(r'db\.execSQL\("([^"\n]+)"\)', registry[start:end])
    assert 'if(old==1)createFileRatings(db)' in registry
    assert 'if(old<3)createRemoteLocations(db)' in registry
    assert 'if(old<4)createCollections(db)' in registry
    assert 'createEvictions(db);createPlayback(db);createBookmarks(db);createCloudProofs(db);' in registry
    sha = "a" * 64
    with sqlite3.connect(":memory:") as db:
        db.execute("PRAGMA foreign_keys=ON")
        for sql in ddl("void onCreate("):
            db.execute(sql)
        db.execute("INSERT INTO originals VALUES(?,?,?,?)", (sha, 12, "video/mp4", 1))
        db.execute("INSERT INTO locations(sha256,source_kind,account_key,origin_key,display_name,created_at) VALUES(?,?,?,?,?,?)", (sha,"local","device","origin","Original",1))
        methods = ["createFileRatings","createRemoteLocations","createCollections","createEvictions","createPlayback","createBookmarks","createCloudProofs","createPublicationStaging"]
        for method in methods:
            for sql in ddl("void "+method+"("):
                db.execute(sql)
        db.execute("INSERT INTO file_ratings VALUES(?,?,?)",(sha,87,1))
        for method in methods:
            for sql in ddl("void "+method+"("):
                db.execute(sql)
        assert db.execute("SELECT score FROM file_ratings WHERE sha256=?",(sha,)).fetchone()==(87,)
        assert db.execute("SELECT display_name FROM locations").fetchall()==[("Original",)]
        assert db.execute("PRAGMA foreign_key_check").fetchall()==[]
        actual={row[0] for row in db.execute("SELECT name FROM sqlite_master WHERE type='table'")}
        assert {"file_ratings","remote_locations","collection_members","local_evictions","playback_progress","reader_bookmarks","remote_content_proofs","publication_staging"} <= actual

        staged = "b" * 64
        cloud = "c" * 64
        db.execute("INSERT INTO originals VALUES(?,?,?,?)", (staged, 12, "video/mp4", 2))
        db.execute("INSERT INTO originals VALUES(?,?,?,?)", (cloud, 20, "video/mp4", 3))
        db.execute("INSERT INTO locations(sha256,source_kind,account_key,origin_key,display_name,created_at) VALUES(?,?,?,?,?,?)",
                   (staged,"downloader/videos","device","new-origin","Pending video",2))
        db.execute("INSERT INTO locations(sha256,source_kind,account_key,origin_key,display_name,created_at) VALUES(?,?,?,?,?,?)",
                   (cloud,"cloud-verified","account","cloud-origin","Cloud stream",3))
        db.execute("INSERT INTO publication_staging VALUES(?)", (staged,))
        device_filter = re.search(
            r'\(deviceOnly\?"([^"\n]+)"\+\s*"([^"\n]+)":""', registry
        )
        assert device_filter is not None
        device_sql = ("SELECT l.display_name FROM locations l JOIN originals o ON o.sha256=l.sha256 WHERE 1"
                      + "".join(device_filter.groups()))
        assert db.execute(device_sql).fetchall()==[("Original",)]
        db.execute("DELETE FROM publication_staging WHERE sha256=?", (staged,))
        assert sorted(db.execute(device_sql).fetchall())==[("Original",),("Pending video",)]
    print("PASS: additive registry v1-to-v9 schema, preserved legacy original and rating, transient staging hidden on device")

def artwork_ingress_regression(registry):
    # Exercise exact production SQL for the target-source selector and for
    # accounting of private image staging; cloud-only and explicit local
    # originals are not a reason to block new artwork acquisitions.
    queue=(APP/"java/com/azrael/pixivdumpsync/XPhotoQueue.kt").read_text(encoding="utf-8")
    selector=queue.split("fun next(targetSource:",1)[1].split("fun recover()",1)[0]
    sql=re.search(r'val sql="""(SELECT.*?)"""',selector,re.S).group(1)
    assert '" AND photos.source=?"' in selector and '" AND photos.id=?"' in selector
    assert '" ORDER BY photos.id LIMIT 96"' in selector
    assert "val owner=if(run.captured)captureOwner() else null" in selector
    assert "allowsModes(c.getInt(8),live,run.history&&c.getInt(10)==1)" in selector
    assert "run.live&&c.getInt(9)==1" in selector and "(!run.captured||c.getInt(11)!=1)" in selector
    assert "listOf(owner.orEmpty(),after.toString(),owner.orEmpty())+listOfNotNull(targetSource,run.photo?.toString())" in selector
    assert "if(count<96)return null" in selector
    assert "acquisition_modes" in queue and "if(oldVersion<5)" in queue
    assert "if(modes==0)live && backfill" in queue
    assert "modes and 1 != 0 && live" in queue and "modes and 2 != 0 && backfill" in queue
    assert "id=? AND status='running'" in queue
    with sqlite3.connect(":memory:") as db:
        db.execute("CREATE TABLE sources(url TEXT PRIMARY KEY,state TEXT,live_enabled INTEGER,backfill_enabled INTEGER)")
        db.execute("CREATE TABLE photos(id INTEGER PRIMARY KEY,source TEXT,photo_url TEXT,status TEXT,saved_uri TEXT,attempts INTEGER,error TEXT,updated INTEGER,acquisition_modes INTEGER)")
        db.executemany("INSERT INTO sources VALUES(?,?,?,?)",[("a","queued",1,0),("b","queued",0,1),("c","disabled",1,1),("d","queued",0,0)])
        for i,(source,modes) in enumerate((("a",1),("b",2),("c",3),("d",3)),1):
            db.execute("INSERT INTO photos VALUES(?,?,?,'queued',NULL,0,NULL,0,?)",(i,source,"https://example.test/"+source,modes))
        # The production selector now includes explicit, owner-bound
        # capture grants. Execute its actual DDL and bind both owner slots.
        capture_schema=re.search(r'db\.execSQL\("""(CREATE TABLE IF NOT EXISTS x_capture_grants.*?)"""\)',queue,re.S).group(1)
        db.execute(capture_schema)
        owner="account-a"
        def selected(source=None,who=owner,modes=3,after=0,photo=None):
            assert modes in (1,2,3)
            # XPhotoRun.captured is true only for the all-mode request.
            scoped_owner=who if modes==3 else ""
            query=sql.replace("${run.modes}",str(modes))+(" AND photos.source=?" if source is not None else "")+(" AND photos.id=?" if photo is not None else "")+" ORDER BY photos.id LIMIT 96"
            args=(scoped_owner,after,scoped_owner)+((source,) if source is not None else ())+((photo,) if photo is not None else ())
            return db.execute(query,args).fetchone()
        assert selected()[0]==1
        assert selected(after=1)[0]==2 and selected(photo=2)[0]==2
        assert selected("a",modes=1)[0]==1 and selected("a",modes=2) is None
        assert selected("b",modes=2)[0]==2 and selected("b",modes=1) is None
        assert selected("b")[0]==2
        assert selected("c") is None
        assert selected("d") is None
        db.execute("INSERT INTO x_capture_grants VALUES(?,?,?,?,?)",(4,owner,"selected","https://example.test/d",1))
        assert selected("d")[0]==4 and selected("d")[11]==1
        assert selected("d","account-b") is None
        assert selected("d","") is None
        assert selected("d",modes=1) is None and selected("d",modes=2) is None
        assert selected("d",photo=3) is None
        db.execute("DELETE FROM x_capture_grants WHERE owner=?",(owner,))
        assert selected("d") is None
    usage=registry.split("long[] artworkStagingUsage()",1)[1].split("public List<Item> publicationStaging",1)[0]
    sql=re.search(r'"(SELECT COUNT\(\*\).*?)",null',usage).group(1)
    with sqlite3.connect(":memory:") as db:
        db.execute("CREATE TABLE originals(sha256 TEXT PRIMARY KEY,byte_length INTEGER,mime TEXT)")
        db.execute("CREATE TABLE publication_staging(sha256 TEXT PRIMARY KEY)")
        db.execute("CREATE TABLE local_evictions(sha256 TEXT PRIMARY KEY,state TEXT)")
        db.executemany("INSERT INTO originals VALUES(?,?,?)",[("staged",700,"image/png"),("local",900,"image/jpeg"),("video",8000,"video/mp4"),("evicted",400,"image/png"),("prepared",300,"image/png")])
        db.executemany("INSERT INTO publication_staging VALUES(?)",[(x,) for x in ("staged","video","evicted","prepared")])
        db.executemany("INSERT INTO local_evictions VALUES(?,?)",[("evicted","EVICTED"),("prepared","PREPARED")])
        assert db.execute(sql).fetchone()==(2,1000)
    publication=(APP/"java/com/asterion/nexus/NexusCloudPublication.kt").read_text(encoding="utf-8")
    admission=publication.split("fun artworkIngressScope(",1)[1].split("private data class GalleryFolder",1)[0]
    assert "artworkStagingUsage()" in admission and "account.scope!=scope" in admission
    assert "NexusPublicationFolders.resolveForAccount" not in admission
    # The publisher can deliver bytes during a destination lookup failure,
    # but the same cloud worker must still resolve and bind the actual folder.
    upload=(APP/"java/com/azrael/pixivdumpsync/NduUploadEngine.kt").read_text(encoding="utf-8")
    scoped=upload.split("private fun drainScopedNexus(",1)[1]
    assert scoped.index("NexusPublicationFolders.forJob(") < scoped.index("publishScopedRecorded(")
    assert scoped.index("cloud.directoryIdentity(") < scoped.index("queue.bindResolvedDestination(")
    assert "NduSettings.stillAuthorized" in admission and "ArtworkIngressDeferred" in admission
    x=(APP/"java/com/azrael/pixivdumpsync/XPhotoEngine.kt").read_text(encoding="utf-8")
    assert 'db.next(targetSource,automatic,selection)' in x and 'requestImmediate(context,automatic,targetSource,selection)' in x
    assert x.index('artworkIngressScope(context,"x",photo.photo)') < x.index('fetchPhoto(context,photo.photo,uploadScope,gate)')
    assert 'requestedUploadScope=uploadScope' in x
    assert 'sourceAllowsTransfer(photo.source,automatic,photo.id,selection)' in x
    assert 'enqueuePhotos(db,source,post,newestModes())' in x
    assert 'db.commitTimelinePage(source,identity,latest.route,null,latest.next,starting,modes,latest.observations)' in x
    assert 'db.commitTimelinePage(source,identity,pinned.route,pinned.next,page.next,true,2,page.observations)' in x
    assert 'require(pinned.userId==identity)' in x and 'getPage(pinned.route,pinned.next)' in x
    pixiv=(APP/"java/com/azrael/pixivdumpsync/FileStore.kt").read_text(encoding="utf-8")
    ingress=pixiv.split("private fun saveImageForFilename(",1)[1].split("fun extensionFromUrl(",1)[0]
    assert ingress.index('artworkIngressScope(context,"kuroha",imageUrl)') < ingress.index("NetworkRoute.acquisitionConnection(context,referer,imageUrl)")
    assert 'requestedUploadScope!=null&&requestedUploadScope!=uploadScope' in ingress
    assert 'db.sourceAllowed(grant)' in ingress and 'db.commitPublicationGrant(' in ingress
    assert 'requestedUploadScope=uploadScope' in ingress and 'stop=::stopped,publicationGate=gate' in ingress
    assert 'URL(imageUrl).openConnection()' not in ingress, "Pixiv must retain the admitted acquisition network route"
    print("PASS: artwork acquisition scope isolation and staging accounting SQL fixtures")

def taxonomy_revision_regression():
    # Execute exact SQL from the Kotlin schema using SQLite. This is a
    # source/SQL regression, not an Android SQLiteOpenHelper migration test.
    schema=(ROOT/"fusion/src/main/java/com/ailm/android/runtime/FusionDatabaseSchema.kt").read_text(encoding="utf-8")
    ensure=schema.split("fun ensureArtifacts(",1)[1].split("private fun createVisualLearningTables",1)[0]
    assert "createTaxonomyRevision(db)" in ensure, "Legacy database repair must create taxonomy revision artifacts"
    body=schema.split("private fun createTaxonomyRevision(",1)[1].split("private fun createCharacterSheetTable(",1)[0]
    statements=re.findall(r'db\.execSQL\("([^"\n]+)"\)',body)
    trigger=re.search(r'db\.execSQL\("""(CREATE TRIGGER.*?)"""\)',body,re.S)
    assert len(statements)==2 and trigger
    with sqlite3.connect(":memory:") as db:
        db.execute("CREATE TABLE fusion_tags(id TEXT PRIMARY KEY)")
        db.execute("CREATE TABLE fusion_tag_aliases(id TEXT PRIMARY KEY)")
        db.execute("CREATE TABLE images(image_id INTEGER PRIMARY KEY, rating INTEGER)")
        db.execute("INSERT INTO images VALUES(1,87)")
        db.execute("INSERT INTO fusion_tags VALUES('existing')")
        def repair():
            for sql in statements:
                db.execute(sql)
            for table in ("fusion_tags","fusion_tag_aliases"):
                for operation in ("INSERT","UPDATE","DELETE"):
                    sql=trigger.group(1).replace("${table}",table).replace("$table",table).replace("$operation",operation)
                    db.execute(sql)
        repair()
        assert db.execute("SELECT revision FROM fusion_taxonomy_revision WHERE id=1").fetchone()==(0,)
        db.execute("INSERT INTO fusion_tags VALUES('new')")
        db.execute("UPDATE fusion_tags SET id='updated' WHERE id='new'")
        db.execute("DELETE FROM fusion_tags WHERE id='updated'")
        db.execute("INSERT INTO fusion_tag_aliases VALUES('alias')")
        repair()
        assert db.execute("SELECT revision FROM fusion_taxonomy_revision WHERE id=1").fetchone()==(4,)
        assert db.execute("SELECT rating FROM images WHERE image_id=1").fetchone()==(87,)
        assert db.execute("SELECT id FROM fusion_tags").fetchall()==[("existing",)]
        assert db.execute("SELECT COUNT(*) FROM sqlite_master WHERE type='trigger'").fetchone()==(6,)

def cloud_account_regression():
    # SQLite fixture exercises the actual new DDL and legacy migration shape.
    donor=APP/"java/com/azrael/pixivdumpsync"
    for filename,table,pk,legacy_pk,values in (
        ("TeraBoxRemoteOriginals.kt","remote_originals","account_scope,id","id",
         {"id":"same","url_cipher":"encrypted","category":"book","filename":"book.epub",
          "destination":"/Books","created_at":1,"updated_at":1,"state":"VERIFIED","remote_path":"/Books/book.epub"}),
        ("NduCloudQueue.kt","jobs","category,content_uri,account_scope,obligation_key","category,content_uri,obligation_key",
         {"category":"book","name":"book.epub","content_uri":"content://local/book","state":"VERIFIED",
          "remote_path":"/Books/book.epub","remote_size":12}),
    ):
        source=(donor/filename).read_text(encoding="utf-8")
        ddl=re.search(r'db\.execSQL\("""(CREATE TABLE '+table+r'\(.*?)"""\)',source,re.S).group(1)
        legacy=re.sub(r"\s*account_scope TEXT NOT NULL DEFAULT '',","",ddl).replace("PRIMARY KEY("+pk+")","PRIMARY KEY("+legacy_pk+")")
        with sqlite3.connect(":memory:") as db:
            db.execute(legacy)
            fields=",".join(values)
            placeholders=",".join("?" for _ in values)
            db.execute(f"INSERT INTO {table}({fields}) VALUES({placeholders})",tuple(values.values()))
            db.execute(f"ALTER TABLE {table} RENAME TO {table}_legacy")
            db.execute(ddl)
            db.execute(f"INSERT INTO {table}({fields}) SELECT {fields} FROM {table}_legacy")
            db.execute(f"DROP TABLE {table}_legacy")
            assert db.execute(f"SELECT account_scope,remote_path FROM {table}").fetchall()==[("","/Books/book.epub")]
            for scope in ("account-a","account-b"):
                db.execute(f"INSERT INTO {table}({fields},account_scope) VALUES({placeholders},?)",(*values.values(),scope))
            db.execute(f"UPDATE {table} SET state='ERROR' WHERE account_scope=?",("account-a",))
            assert db.execute(f"SELECT account_scope,state FROM {table} ORDER BY account_scope").fetchall()==[
                ("","VERIFIED"),("account-a","ERROR"),("account-b","VERIFIED")]
            assert db.execute(f"SELECT count(*) FROM {table} WHERE account_scope=? AND account_scope<>''",("",)).fetchone()==(0,)
    rounder=ROOT/"rounder/src/main/java/com/openlocal/office/core"
    client=(rounder/"FgTeraboxClient.java").read_text(encoding="utf-8")
    index=(rounder/"FgTeraboxSearchIndex.java").read_text(encoding="utf-8")
    provider=(rounder/"FgTeraboxDocumentsProvider.java").read_text(encoding="utf-8")
    assert 'fixedScope.equals(scope)' in client and 'scope.equals(snapshot.get("preview_scope"))' in client
    assert 'requireScope(fixedScope)' in client and 'accountDirectoryContains(scope)' in client
    assert 'FgTeraboxClient.forScope(context,scope)' in index
    assert 'DELETE FROM objects WHERE scope<>?' not in index
    assert 'return FgTeraboxClient.forScope(context,pinned)' in provider
    # Exercise preserved historical destination binding on a populated ledger.
    queue=(donor/"NduCloudQueue.kt").read_text(encoding="utf-8")
    ddl=re.search(r'db\.execSQL\("""(CREATE TABLE jobs\(.*?)"""\)',queue,re.S).group(1)
    # Version 6 rebuilds additively to separate destination/name obligations.
    # Exercise the historical v4 destination addition and the current schema.
    migration="ALTER TABLE jobs ADD COLUMN destination_folder TEXT"
    with sqlite3.connect(":memory:") as db:
        db.execute(ddl.replace("destination_folder TEXT,",""))
        for account,state in (("account-a","VERIFIED"),("account-b","PENDING")):
            db.execute("INSERT INTO jobs(category,name,content_uri,account_scope,state,remote_path) VALUES(?,?,?,?,?,?)",
                ("images","art.png","content://local/art",account,state,"/Art/art.png" if state=="VERIFIED" else None))
        db.execute(migration)
        db.execute("UPDATE jobs SET destination_folder=? WHERE category=? AND content_uri=? AND account_scope=? AND destination_folder IS NULL",
            ("/Art/Artworks","images","content://local/art","account-b"))
        db.execute("UPDATE jobs SET destination_folder=? WHERE category=? AND content_uri=? AND account_scope=? AND destination_folder IS NULL",
            ("/Other","images","content://local/art","account-b"))
        assert db.execute("SELECT account_scope,state,remote_path,destination_folder FROM jobs ORDER BY account_scope").fetchall()==[
            ("account-a","VERIFIED","/Art/art.png",None),("account-b","PENDING",None,"/Art/Artworks")]
    print("PASS: account-scoped ledger migration, durable destinations and isolation SQL fixtures")

def catalogue_scope_regression():
    store=(ROOT/"fusion/src/main/java/com/ailm/android/runtime/NexusArtworkCatalogStore.kt").read_text(encoding="utf-8")
    source=(ROOT/"fusion/src/main/java/com/ailm/android/runtime/FusionResolutionStore.kt").read_text(encoding="utf-8")
    scope=re.search(r'ELIGIBLE_SCOPE = """(.*?)"""',store,re.S).group(1)
    selection=source.split("private fun eligibleAutomationRows",1)[1].split("fun countAutomationImages",1)[0]
    pending=re.search(r'else -> """(.*?)"""',selection,re.S).group(1)
    count_method=source.split("fun countAutomationImages",1)[1].split("fun automationImageBatch",1)[0]
    policy=(ROOT/"fusion/src/main/java/com/ailm/android/runtime/AutomationSourcePolicy.kt").read_text()
    assert 'val suffix = position?.selection()' in count_method and '" AND " + suffix.where' in count_method
    assert 'args.addAll(listOf(order, order, order, position.id.toString()))' in policy
    cursor=" AND "+re.search(r'return "(\(i.imported_order>=\? AND.*?)"',policy).group(1)
    with sqlite3.connect(":memory:") as db:
        db.executescript("""
        CREATE TABLE images(image_id INTEGER PRIMARY KEY,active INTEGER,folder_uri TEXT,imported_order INTEGER,modified_at_ms INTEGER,last_modified_ms INTEGER);
        CREATE TABLE library_folders(folder_uri TEXT PRIMARY KEY,enabled INTEGER);
        CREATE TABLE nexus_artwork_catalog_accounts(account TEXT PRIMARY KEY,authorized INTEGER);
        CREATE TABLE nexus_artwork_catalog_bindings(image_id INTEGER PRIMARY KEY,account TEXT,path TEXT,authorized INTEGER,conflicted INTEGER);
        CREATE TABLE nexus_artwork_catalog_exclusions(image_id INTEGER PRIMARY KEY);
        CREATE TABLE nexus_artwork_catalog_roots(folder_uri TEXT PRIMARY KEY,account TEXT,path TEXT);
        CREATE TABLE fusion_automation_state(image_id INTEGER PRIMARY KEY,state TEXT,source_modified_at_ms INTEGER);
        CREATE TABLE fusion_image_fingerprints(image_id INTEGER PRIMARY KEY,source_size_bytes INTEGER DEFAULT 50,source_modified_ms INTEGER DEFAULT 100,updated_at_ms INTEGER DEFAULT 150);
        INSERT INTO library_folders VALUES('a-root',1),('a-art',1),('local-disabled',0);
        INSERT INTO nexus_artwork_catalog_accounts VALUES('a',1),('b',0);
        INSERT INTO nexus_artwork_catalog_roots VALUES('a-root','a','/'),('a-art','a','/Art');
        """)
        db.executemany("INSERT INTO images VALUES(?,?,?,?,100,100)",[(i,0 if i==6 else 1,"local-disabled" if i==7 else "a-root",100 if i<8 else 200) for i in range(1,10)])
        db.executemany("INSERT INTO nexus_artwork_catalog_bindings VALUES(?,?,?,?,?)",[(i,"b" if i==4 else "a","/Other/8" if i==8 else f"/Art/{i}",1,int(i==5)) for i in [1,2,3,4,5,6,8]])
        db.execute("INSERT INTO nexus_artwork_catalog_exclusions VALUES(9)")
        db.executemany("INSERT INTO fusion_automation_state VALUES(?,?,100)",[(2,"failed"),(3,"complete"),(8,"retry_required")])
        db.execute("ALTER TABLE images ADD COLUMN size_bytes INTEGER DEFAULT 50")
        db.execute("ALTER TABLE images ADD COLUMN scanned_at_ms INTEGER DEFAULT 150")
        db.execute("ALTER TABLE fusion_automation_state ADD COLUMN updated_at_ms INTEGER DEFAULT 150")
        db.executemany("INSERT INTO fusion_image_fingerprints(image_id) VALUES(?)",[(2,),(3,),(8,)])
        joins=" LEFT JOIN fusion_automation_state s ON s.image_id=i.image_id LEFT JOIN fusion_image_fingerprints fp ON fp.image_id=i.image_id "
        for base,expected,remaining in [(pending,3,1),("i.active=1",4,2),("i.active=1 AND s.state IN ('failed','retry_required')",2,1)]:
            sql="SELECT COUNT(*) FROM images i"+joins+"WHERE ("+base+") AND ("+scope+")"
            assert db.execute(sql).fetchone()[0]==expected
            assert db.execute(sql+cursor,(100,100,100,2)).fetchone()[0]==remaining
        single="SELECT COUNT(*) FROM images i"+joins+"WHERE i.image_id=3 AND ("+pending+") AND ("+scope+")"
        for mutation in ("UPDATE images SET modified_at_ms=99 WHERE image_id=3",
                         "UPDATE images SET size_bytes=51 WHERE image_id=3",
                         "UPDATE fusion_image_fingerprints SET source_modified_ms=NULL,updated_at_ms=149 WHERE image_id=3",
                         "UPDATE fusion_image_fingerprints SET source_modified_ms=-1 WHERE image_id=3"):
            db.execute("SAVEPOINT changed")
            db.execute(mutation)
            assert db.execute(single).fetchone()[0]==1
            db.execute("ROLLBACK TO changed")
            db.execute("RELEASE changed")
        db.execute("UPDATE library_folders SET enabled=0 WHERE folder_uri='a-art'")
        sql="SELECT COUNT(*) FROM images i"+joins+"WHERE ("+pending+") AND ("+scope+")"
        assert db.execute(sql).fetchone()[0]==1, "A disabled child must exclude already indexed descendants immediately"
        db.execute("UPDATE nexus_artwork_catalog_accounts SET authorized=0")
        assert db.execute(sql).fetchone()[0]==0
    runtime=(ROOT/"fusion/src/main/java/com/ailm/android/runtime/StandaloneRuntime.kt").read_text(encoding="utf-8")
    workflow=runtime.split("private fun runAutonomousImageWorkflowLocked",1)[1]
    assert workflow.index("hasSourceConflict(imageId)") < workflow.index("stageAiImageSource(")
    assert "hasSourceConflict(direct)" in runtime.split("fun nexusArtworkId",1)[1].split("fun nexusArtworkCatalogStore",1)[0]
    print("PASS: catalogue account/folder/conflict eligibility and exact post-cursor count SQL")

def review_uri_regression():
    source=(ROOT/"fusion/src/main/java/com/ailm/android/runtime/LocalRepository.kt").read_text(encoding="utf-8")
    store=(ROOT/"fusion/src/main/java/com/ailm/android/runtime/NexusArtworkCatalogStore.kt").read_text(encoding="utf-8")
    scope=re.search(r'ELIGIBLE_SCOPE = """(.*?)"""',store,re.S).group(1)
    method=source.split("fun reviewQueue(",1)[1]
    expression=re.search(r"SELECT r\.review_id, (CASE .*?), COALESCE\(r\.image_id, 0\)",method).group(1)
    marker="${NexusArtworkCatalogStore.ELIGIBLE_SCOPE}"
    assert expression.count(marker)==1, "Review must use the actual shared library eligibility predicate"
    expression=expression.replace(marker,scope)
    with sqlite3.connect(":memory:") as db:
        db.executescript("""
        CREATE TABLE images(image_id INTEGER PRIMARY KEY,active INTEGER,uri TEXT,folder_uri TEXT);
        CREATE TABLE review_items(review_id INTEGER PRIMARY KEY,image_id INTEGER,image_uri TEXT);
        CREATE TABLE library_folders(folder_uri TEXT PRIMARY KEY,enabled INTEGER);
        CREATE TABLE nexus_artwork_catalog_accounts(account TEXT PRIMARY KEY,authorized INTEGER);
        CREATE TABLE nexus_artwork_catalog_bindings(image_id INTEGER PRIMARY KEY,account TEXT,path TEXT,authorized INTEGER,conflicted INTEGER);
        CREATE TABLE nexus_artwork_catalog_exclusions(image_id INTEGER PRIMARY KEY);
        CREATE TABLE nexus_artwork_catalog_roots(folder_uri TEXT PRIMARY KEY,account TEXT,path TEXT);
        INSERT INTO library_folders VALUES('a-root',1),('a-art',1);
        INSERT INTO nexus_artwork_catalog_accounts VALUES('a',1);
        INSERT INTO nexus_artwork_catalog_roots VALUES('a-root','a','/'),('a-art','a','/Art');
        """)
        db.executemany("INSERT INTO images VALUES(?,?,?,?)",[(1,1,"content://current","a-root"),(2,0,"content://inactive","a-root")])
        db.executemany("INSERT INTO review_items VALUES(?,?,?)",[(10,1,"content://old"),(11,2,"content://stale"),(12,9,"content://missing"),(13,None,"content://legacy")])
        db.execute("INSERT INTO nexus_artwork_catalog_bindings VALUES(1,'a','/Art/current.png',1,0)")
        sql="SELECT r.review_id, "+expression+" FROM review_items r LEFT JOIN images i ON i.image_id=r.image_id"
        assert db.execute(sql+" ORDER BY r.review_id").fetchall()==[(10,"content://current"),(11,""),(12,""),(13,"content://legacy")]
        for table,field,value in [
            ("nexus_artwork_catalog_bindings","conflicted",1),
            ("nexus_artwork_catalog_bindings","authorized",0),
            ("nexus_artwork_catalog_accounts","authorized",0),
            ("library_folders","enabled",0)
        ]:
            db.execute("SAVEPOINT restricted_scope")
            where=" WHERE folder_uri='a-art'" if table=="library_folders" else ""
            db.execute(f"UPDATE {table} SET {field}=?"+where,(value,))
            assert db.execute(sql+" WHERE r.review_id=10").fetchone()==(10,""), (table,field)
            db.execute("ROLLBACK TO restricted_scope")
            db.execute("RELEASE restricted_scope")
        db.execute("INSERT INTO nexus_artwork_catalog_exclusions VALUES(1)")
        assert db.execute(sql+" WHERE r.review_id=10").fetchone()==(10,"")
    print("PASS: Review resolves live image identity and shared authorized scope without reopening stale or excluded originals")


def preview_cursor_regression():
    # Execute the production SQL against a representative concurrent backfill
    # state, proving a catalog preview cannot rewrite cursor/completion.
    source=(APP/"java/com/azrael/pixivdumpsync/SourceIndex.kt").read_text(encoding="utf-8")
    method=source.split("fun recordPreview(",1)[1].split("fun clearStaleNativePreviewError",1)[0]
    sql=re.search(r'execSQL\("([^"\n]+)"',method).group(1)
    db=sqlite3.connect(":memory:")
    db.execute("CREATE TABLE sources(url TEXT PRIMARY KEY, discovered INTEGER, last_check INTEGER, cursor TEXT, history_complete INTEGER, error TEXT)")
    db.execute("INSERT INTO sources VALUES(?,?,?,?,?,?)",("https://example.test/",22,1,"newer-backfill",1,"history issue"))
    db.execute(sql,(3,100,"https://example.test/"))
    assert db.execute("SELECT discovered,last_check,cursor,history_complete,error FROM sources").fetchone()==(25,100,"newer-backfill",1,"history issue")
    discovery=source.split("fun refreshNexusDiscovery(",1)[1].split("fun scanSourceNow(",1)[0]
    assert "AppPower.enabled(context)" in discovery and "AsterionSearchHub.refreshPublicDiscovery(context,area,force=true" in discovery
    hub=(APP/"java/com/azrael/pixivdumpsync/AsterionSearchHub.kt").read_text(encoding="utf-8")
    refresh=hub.split("fun refreshPublicDiscovery(",1)[1].split("fun searchForNexus(",1)[0]
    assert "dueDiscoverySeeds(modes" in refresh and "saveManualHistory=false,externalOnly=true" in refresh
    assert "externalResults(context,search(" in refresh and "saveDiscovery(context,seed.term,seed.mode,answer)" in refresh
    assert "NexusSourceScope.registeredHosts(context)" in hub and "NexusSourceScope.covered(hosts,it.url,it.referer)" in hub
    save=hub.split("fun saveDiscovery(",1)[1].split("fun refreshPublicDiscovery(",1)[0]
    retained=hub.split('fun retainedResult(',1)[1].split('fun saveDiscovery(',1)[0]
    assert 'ProviderRetirement.isRetired(url)||ProviderRetirement.isRetired(hit.referer)' in retained
    assert 'retainedResult(hit,mode)' in retained and 'mapNotNull{savedMatch(it,term,mode,now)}' in save
    assert "it.upsertDiscovery(items)" in save and 'it.upsertDiscovery(items,answer.watch)' in save
    upsert=source.split("fun upsertDiscovery(",1)[1].split("\n    }",1)[0]
    assert "writeDiscoveryRows(db,items.asSequence(),watch)" in upsert
    rows=source.split("fun writeDiscoveryRows(",1)[1].split("private val watchSelect",1)[0]
    assert 'put("discovery_only",1)' in rows and '"url=? AND source=? AND area=? AND kind=? AND discovery_only=1 AND queued=0"' in rows
    for part in (discovery,refresh,save,upsert,rows):
        assert not any(token in part for token in ("submitOriginal(","scanSourceNow(","addVideo(","VideoEngine.launch(","ResourceDownloads.")), "Public discovery must not submit acquisition"
    print("PASS: online discovery preserves backfill state and cannot submit originals")

def automation_execution_regression():
    runtime=(ROOT/"fusion/src/main/java/com/ailm/android/runtime/StandaloneRuntime.kt").read_text(encoding="utf-8")
    inspection=runtime.split("private fun applyAutomationImageInspection(",1)[1].split("private data class NativeTaggerModel",1)[0]
    duplicate=inspection.split("if (duplicate != null)",1)[1].split("\n        resolutionStore.upsertImageFingerprint(",1)[0]
    assert 'queueExactComparison(imageId,first,duplicate.imageId,second)' in duplicate
    notice=inspection.split("internal fun queueExactComparison(",1)[1]
    assert 'reviewType = "duplicate_candidate"' in notice and 'comparison_key=?' in notice
    assert '"owner_approval_required" to true' in notice
    assert "nexusRatingSource(firstId)!=first" in notice and "nexusRatingSource(secondId)!=second" in notice
    assert 'state = "review_pending"' in duplicate
    assert 'pipelineComplete = false, organizationComplete = false' in duplicate
    assert not any(token in inspection for token in (
        "organizeContentCategory(", "storageProvider.delete(", "storageProvider.move(", "hostArtworkMove(",
    )), "Duplicate discovery cannot move or delete an original before owner approval"
    workflow=runtime.split("private fun runAutonomousImageWorkflowLocked(",1)[1].split("private fun automationImagePreflight(",1)[0]
    assert 'payload["automation_generation"]' in workflow and 'automationRunIsCurrent(generation)' in workflow
    assert 'CoreArtworkFallbackPolicy.Ticket(fallback, authority, generation)' in workflow
    assert 'commitOwnedResult(action: () -> T): T? = withCoreArtworkAuthority(ticket)' in workflow
    assert 'val workflow = commitOwnedResult {' in workflow and 'input.matchesRevision(nexusRatingSource(imageId))' in workflow
    assert 'if (ticket.generation != null && !state.isCurrent(ticket.generation)) return@inspect null' in runtime
    assert 'AutomationEnrichmentRunner.run(' in workflow
    assert 'AutomationContentRatingPolicy.stages(availableEarlyStages, fusionClassifier)' in workflow
    rating_policy=(ROOT/"fusion/src/main/java/com/ailm/android/runtime/AutomationContentRatingPolicy.kt").read_text(encoding="utf-8")
    assert 'FusionNsfwRatingPolicy.hasEvaluatedArtworkHead(nativeResult)' in rating_policy
    assert 'availableEnrichment + "nsfw_classification"' in rating_policy, "Missing actual rating-head output cannot erase the safety obligation"
    assert 'AutomationContentRatingPolicy.missingModel(stages, nativeContentHeadAvailable)' in runtime
    worker=(ROOT/"fusion/src/main/java/com/ailm/android/workers/SetupWorkers.kt").read_text(encoding="utf-8")
    assert 'StandaloneRuntime.runAutomationOriginal(imageId, generation, selected, completeStep)' in worker
    original=runtime.split('fun runAutomationOriginal(',1)[1].split('fun runSelectedArtworkWorkflow(',1)[0]
    assert '"automation_generation" to generation' in original and 'commitAutomationResult(generation)' in original
    assert 'expectedGeneration = generation' in worker
    assert 'registerAutomationWork(generation)' in worker
    assert 'finishAutomationControl(generation)' in worker
    recovery=worker.split("class AutomationRecoveryWorker(",1)[1].split("class LibraryAutomationWorker(",1)[0]
    assert 'AutomationAdmission.recoverContinuation(applicationContext, generation, predecessor, successor)' in recovery
    assert 'AutomationAdmission.admit(applicationContext, automatic = true)' in recovery
    admission=(ROOT/"fusion/src/main/java/com/ailm/android/workers/AutomationAdmission.kt").read_text()
    start_gate=admission.split('suspend fun admit(',1)[1].split('suspend fun recoverContinuation(',1)[0]
    resume=admission.split('suspend fun recoverContinuation(',1)[1].split('suspend fun restoreLostWorker(',1)[0]
    assert 'StandaloneRuntime.withAutomationAdmission' in start_gate and 'StandaloneRuntime.withAutomationAdmission' in resume
    assert 'previous["automation_generation"] != expected' in start_gate and 'observed["automation_status"] != displayedStatus' in start_gate
    assert 'AutomationStartPolicy.backgroundPlan(state, StandaloneRuntime.automationPauseRequested(), saved)' in start_gate
    assert 'if (active) return@withAutomationAdmission Outcome.ACTIVE' in start_gate
    assert 'it["automation_generation"] == expected' in resume and '!StandaloneRuntime.automationPauseRequested()' in resume
    assert resume.index('if (pending() == null)') < resume.index('liveWork(context)') < resume.index('val current = pending()')
    viewmodel=(ROOT/"fusion/src/main/java/com/ailm/android/ui/viewmodel/AppViewModel.kt").read_text(encoding="utf-8")
    start=viewmodel.split("fun startLibraryAutomation(",1)[1].split("fun pauseLibraryAutomation(",1)[0]
    assert 'AutomationAdmission.admit(' in start and 'AutomationAdmission.resumePaused(app, generation)' in start
    assert start_gate.index('ensureCurrentWatchdog(')<start_gate.index('prepareAutomationRun(')<start_gate.index('enqueueConfirmed(')
    assert 'prepareNexusArtworkCatalog(' not in start, "Remote catalogue intake must run after durable Start/WorkManager registration"
    library_worker=worker.split("class LibraryAutomationWorker(",1)[1]
    assert library_worker.index('prepareNexusArtworkCatalog(')<library_worker.index('val firstBatch =')
    assert library_worker.index('safeForeground(')<library_worker.index('prepareNexusArtworkCatalog(')
    assert 'if (total <= 0 && cursorId == 0)' not in library_worker, "A verified zero-match catalogue count must retain its exact saved scope"
    assert 'runInterruptible(Dispatchers.IO) { StandaloneRuntime.prepareNexusArtworkCatalog(generation) }' in library_worker
    assert 'beforeCatalog["catalog_prepared"] != true || catalogueNeedsReconciliation()' in library_worker
    assert 'failedOnly = beforeCatalog["failed_only"] == true' in library_worker
    assert 'pass = AutomationSourcePolicy.cursor(beforeCatalog)' in library_worker
    policy=(ROOT/"fusion/src/main/java/com/ailm/android/runtime/AutomationSourcePolicy.kt").read_text()
    assert all(f'checkpoint["{key}"]' in policy for key in ("cursor_order","cursor_id","independent_order","independent_id"))
    assert 'markAutomationCatalogPrepared(generation,' in library_worker
    preparation=runtime.split("fun prepareAutomationRun(",1)[1].split("fun requestAutomationPause(",1)[0]
    assert preparation.count('.commit()')==1
    for token in ('automationRuns.begin(expectedGeneration, expectedStatus)', 'automationControlEditor(state, message)',
                  'putInt(AUTOMATION_CURSOR_IMAGE_KEY, 0)', 'putBoolean(AUTOMATION_FORCE_ALL_KEY, forceAll)',
                  'putBoolean(AUTOMATION_CATALOG_PREPARED_KEY, false)',
                  'putBoolean("failed_only", failedOnly)', 'putInt(AUTOMATION_TOTAL_KEY, total.coerceAtLeast(0))'):
        assert token in preparation, "Queued run generation, scope, cursor and counters must commit together"
    detector=(ROOT/"fusion/src/main/java/com/ailm/android/runtime/AnimePersonDetector.kt").read_text(encoding="utf-8")
    korean=(ROOT/"fusion/src/main/java/com/ailm/android/runtime/ai/NexusKoreanBookOcr.kt").read_text(encoding="utf-8")
    for source in (detector,korean):
        assert 'runBlocking(Dispatchers.IO)' in source
        assert 'NativeInferenceCancellation.withRequest(request)' in source
        assert not re.search(r'\b(?:session|det|rec)\.run\(',source), "Specialist JNI must use the shared cancellable RunOptions"
    assert 'NativeInferenceCancellation.run(session,' in detector
    assert 'timeoutMs.coerceIn(1L, 6_000L)' in detector
    assert 'automationGeneration = if (stopOnAutomationCancel) generation else null' in runtime
    assert 'NativeInferenceCancellation.run(det,' in korean and 'NativeInferenceCancellation.run(rec,' in korean
    assert '"independent_request" to true' in korean and 'System.currentTimeMillis()+180_000L' in korean
    print("PASS: automation generation barriers, required safety dispatch, and owner-approved duplicate resolution contract")

def owner_taxonomy_regression():
    import hashlib
    root=ROOT/"fusion/src/main/assets/nexus_reference_knowledge/owner_taxonomy_20261128"
    manifest=json.loads((root/"manifest.json").read_text(encoding="utf-8"))
    ids=set()
    series=set()
    relations=[]
    for name,expected in manifest["files"].items():
        raw=(root/name).read_bytes()
        assert hashlib.sha256(raw).hexdigest()==expected["sha256"], name
        doc=json.loads(raw)
        rows=doc if isinstance(doc,list) else [x for v in doc.values() for x in v]
        assert len(rows)==expected["entries"],name
        for row in rows:
            if "series_code" in row:
                key=row["series_code"]
                assert key not in series
                series.add(key)
            else:
                key=row.get("tag_id",row.get("id"))
                assert key and key not in ids
                ids.add(key)
                for field in ("parent_action","parent_tag","parent_outfit","parent_weapon",
                              "related_species","primary_eye_state","primary_mouth_state"):
                    value=row.get(field)
                    relations.extend(value if isinstance(value,list) else [value] if value else [])
    assert len(ids)==1278 and len(series)==1621
    assert set(relations)<=ids
    assert not manifest["character_knowledge_complete"]
    print("PASS: exact owner taxonomy archive documents and relationship closure")

if __name__=="__main__":
    check()
