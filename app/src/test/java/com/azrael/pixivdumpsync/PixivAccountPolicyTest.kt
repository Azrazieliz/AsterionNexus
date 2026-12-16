package com.azrael.pixivdumpsync

import com.asterion.nexus.NexusDownloadBlocked
import com.asterion.nexus.NexusDownloadRequirement
import java.io.IOException
import java.net.URI
import java.net.UnknownHostException
import org.junit.Assert.*
import org.junit.Test

class PixivAccountPolicyTest{
    @Test fun dnsIsNotASignInAndRetainsNoProviderDiagnostic(){
        val privateSource="fixture.invalid/private?token=fixture-only"
        val error=IOException(privateSource,UnknownHostException(privateSource))
        val problem=PixivAccountPolicy.issue(error)
        assertEquals(PixivAccountIssue.DNS,problem)
        assertTrue(problem.needsRoute)
        assertFalse(problem.guidance.contains(privateSource))
        assertEquals(PixivAccountIssue.ACCOUNT,PixivAccountPolicy.issue(HttpStatusException(403,privateSource)))
        assertEquals(PixivAccountIssue.THROTTLED,PixivAccountPolicy.issue(HttpStatusException(429,privateSource)))
        assertEquals(PixivAccountIssue.ROUTE,PixivAccountPolicy.issue(
            NexusDownloadBlocked(NexusDownloadRequirement.ROUTE_CHANGED)))
    }

    @Test fun timeoutsAreRecoverableNetworkProblemsNotOwnerCancellation(){
        val timeout=java.net.SocketTimeoutException("fixture")
        assertFalse(PixivAccountPolicy.cancelled(timeout))
        assertEquals(PixivAccountIssue.NETWORK,PixivAccountPolicy.issue(timeout))
        assertTrue(PixivAccountPolicy.cancelled(java.io.InterruptedIOException("owner stop")))
        assertTrue(PixivAccountPolicy.cancelled(SyncCancelledException()))
    }

    @Test fun onlyRootHtmlCanFollowAFirstPartyLocaleRedirect(){
        val root=URI("https://www.pixiv.net/")
        val locale=URI("https://www.pixiv.net/en/")
        assertTrue(PixivAccountPolicy.landing(root,locale))
        assertFalse(PixivAccountPolicy.landing(root.resolve("ajax/user/1/following?offset=0"),locale))
        assertFalse(PixivAccountPolicy.landing(root,locale.resolve("?changed=1")))
        assertFalse(PixivAccountPolicy.landing(root,URI("http://www.pixiv.net/en/")))
        assertFalse(PixivAccountPolicy.landing(root,URI("https://www.pixiv.net:444/en/")))
        assertFalse(PixivAccountPolicy.landing(root,URI("https://www.pixiv.net.fixture.invalid/en/")))
        assertTrue(PixivAccountPolicy.loginRedirect(URI("https://accounts.pixiv.net/login")))
        assertFalse(PixivAccountPolicy.landing(root,URI("https://accounts.pixiv.net/login")))
    }
}
