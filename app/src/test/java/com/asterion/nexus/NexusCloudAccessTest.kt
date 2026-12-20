package com.asterion.nexus

import org.junit.Assert.*
import org.junit.Test
import com.openlocal.office.core.FgTeraboxClient
import java.io.IOException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.runBlocking

class NexusCloudAccessTest {
    private val savedScope="aaaaaaaa-aaaa-4aaa-8aaa-aaaaaaaaaaaa"
    private val otherScope="bbbbbbbb-bbbb-4bbb-8bbb-bbbbbbbbbbbb"
    private fun account(scope:String,label:String="Primary")=FgTeraboxClient.Account::class.java
        .getDeclaredConstructor(String::class.java,String::class.java,Boolean::class.javaPrimitiveType)
        .apply{isAccessible=true}.newInstance(scope,label,true)
    private fun healthy(accounts:List<FgTeraboxClient.Account>,epoch:Long=7L)=NexusCloudAccess.Snapshot(
        accounts,savedScope,true,setOf(savedScope),epoch,true,mapOf(savedScope to "opaque-upload"))

    @Test fun brokenUploadSlotLeavesTheProvenBrowserAndItsFolderIdentityUsable()=runBlocking{
        val browser=listOf(account(savedScope))
        val fallback=NexusCloudAccess.managedSnapshot({7L},{browser}){observed,epoch->
            assertSame(browser,observed.accounts)
            assertEquals(7L,epoch)
            throw IllegalStateException("A saved upload account is incomplete or ambiguous")
        }
        assertSame(browser,fallback.accounts)
        assertTrue(fallback.canBrowse(savedScope,savedScope))
        assertFalse(fallback.canBrowse(otherScope,savedScope))
        assertFalse(fallback.uploadSettingsAvailable)
        assertFalse(fallback.activeFor(savedScope))
        assertFalse(fallback.firstConnection(true,0))
        assertEquals(NexusCloudAccess.UploadChoice.REVIEW_SOURCES,fallback.uploadChoice())
        assertFalse(healthy(browser).sameDownloadSettings(fallback))
        assertSame(browser,NexusCloudAccess.keepDirectory(healthy(browser),fallback.copy(accounts=listOf(account(savedScope)))).accounts)
    }

    @Test fun policyEpochFailureDoesNotOfferEnrollmentEvenForAProvenEmptyDirectory()=runBlocking{
        val fallback=NexusCloudAccess.managedSnapshot({throw IOException("policy epoch unavailable")},{emptyList()}){_,_->
            throw AssertionError("Policy read must not run without an epoch")
        }
        assertFalse(fallback.uploadSettingsAvailable)
        assertFalse(fallback.firstConnection(true,0))
        assertEquals(NexusCloudAccess.UploadChoice.REVIEW_SOURCES,fallback.uploadChoice())
    }

    @Test fun aChangedSavingEpochCannotAuthorizeTheOldUploadOrReplaceTheBrowser()=runBlocking{
        val row=account(savedScope)
        val fallback=NexusCloudAccess.managedSnapshot({7L},{listOf(row)}){directory,_->healthy(directory.accounts,8L)}
        assertSame(row,fallback.accounts.single())
        assertTrue(fallback.canBrowse(savedScope,savedScope))
        assertFalse(fallback.activeFor(savedScope))
        assertFalse(fallback.sameDownloadSettings(healthy(listOf(row))))
        val current=NexusCloudAccess.managedSnapshot({7L},{listOf(row)}){directory,epoch->healthy(directory.accounts,epoch)}
        assertTrue(current.activeFor(savedScope))
    }

    @Test fun aChangedDirectoryLeavesTheOriginalScopeUnusableWithoutSelectingASubstitute()=runBlocking{
        val previous=healthy(listOf(account(savedScope)))
        val fresh=NexusCloudAccess.managedSnapshot({7L},{previous.accounts}){_,epoch->
            healthy(listOf(account(otherScope)),epoch)
        }
        assertEquals(otherScope,fresh.accounts.single().scope)
        assertFalse(fresh.canBrowse(savedScope,savedScope))
        assertFalse(fresh.canBrowse(otherScope,savedScope))
        assertTrue(fresh.canBrowse(otherScope,otherScope)) // only after explicit selection
        assertFalse(fresh.activeFor(savedScope))
        assertTrue(fresh.available.isEmpty())
        assertSame(fresh.accounts,NexusCloudAccess.keepDirectory(previous,fresh).accounts)
    }

    @Test fun aFailedBrowserOrCancellationIsNeverAnEmptyOrRetainedDirectory(){
        val failed=IOException("browser authority unavailable")
        val returned=assertThrows(IOException::class.java){runBlocking{
            NexusCloudAccess.managedSnapshot({7L},{throw failed}){_,_->throw AssertionError("No proved browser")}
        }}
        assertSame(failed,returned)
        assertThrows(CancellationException::class.java){runBlocking{
            NexusCloudAccess.managedSnapshot({7L},{listOf(account(savedScope))}){_,_->throw CancellationException("closed")}
        }}
    }

    @Test fun manualUploadsNeverTreatUnknownOrPreviousSettingsAsEnrollment(){
        val fresh=NexusCloudAccess.Snapshot(emptyList(),epoch=1L)
        assertEquals(NexusCloudAccess.UploadChoice.CONNECT_FIRST,fresh.uploadChoice())
        for(stale in listOf(fresh.copy(epoch=0L),fresh.copy(automatic=true),
            fresh.copy(uploadScopes=mapOf("manual" to "retained")),
            fresh.copy(previousUpload=true),fresh.copy(publicationScope="previous"),
            fresh.copy(available=setOf("previous")))){
            assertEquals(NexusCloudAccess.UploadChoice.REVIEW_SOURCES,stale.uploadChoice())
        }
    }

    @Test fun onlyAnExplicitFirstVisitToAnEmptyDirectoryCanPromptAutomatically(){
        val fresh=NexusCloudAccess.Snapshot(emptyList(),epoch=1L)
        assertFalse(fresh.copy(epoch=0L).firstConnection(true,0))
        assertTrue(fresh.firstConnection(true,0))
        assertFalse(fresh.firstConnection(false,0))
        assertFalse(fresh.firstConnection(true,1))
        for(stale in listOf(fresh.copy(automatic=true),fresh.copy(previousUpload=true),
            fresh.copy(publicationScope="prior"),fresh.copy(available=setOf("prior")))){
            assertFalse(stale.firstConnection(true,0))
        }
    }

    @Test fun aSavingFlagAndOldBindingCannotStandInForAnAccessibleBrowser(){
        val stale=NexusCloudAccess.Snapshot(emptyList(),"previous",true,setOf("previous"),1L,true)
        assertFalse(stale.activeFor("previous"))
        assertFalse(stale.activeFor(""))
        assertFalse(stale.activeFor("another"))
    }

    @Test fun aBlankDestinationCannotConcealChangesBeforeDownloadConfirmation(){
        val fresh=NexusCloudAccess.Snapshot(emptyList(),epoch=5L)
        assertTrue(fresh.sameDownloadSettings(fresh.copy()))
        val browserOnly=fresh.copy(epoch=0L)
        assertFalse(browserOnly.sameDownloadSettings(browserOnly))
        val manual=fresh.copy(available=setOf("browser"),previousUpload=true,uploadScopes=mapOf("browser" to "saved"))
        assertFalse(manual.sameDownloadSettings(manual.copy(uploadScopes=mapOf("browser" to "changed"))))
        for(changed in listOf(fresh.copy(epoch=6L),fresh.copy(automatic=true),
            fresh.copy(previousUpload=true),fresh.copy(publicationScope="other"),
            fresh.copy(available=setOf("other")))){
            assertFalse(fresh.sameDownloadSettings(changed))
            assertFalse(changed.sameDownloadSettings(fresh))
        }
    }
}
