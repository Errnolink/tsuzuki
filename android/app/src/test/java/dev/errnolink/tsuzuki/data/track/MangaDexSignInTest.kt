package dev.errnolink.tsuzuki.data.track

import android.net.Uri
import dev.errnolink.tsuzuki.data.backup.WholeApplication
import exh.md.utils.MdConstants
import exh.md.utils.MdUtil
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.ConscryptMode

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = WholeApplication::class)
@ConscryptMode(ConscryptMode.Mode.OFF)
class MangaDexSignInTest {
    @Test
    fun `a process restart keeps only the unexpired verifier and does not erase the current account`() {
        val host = "mangadex-auth"
        val store = tachiyomi.core.common.preference.AndroidPreferenceStore(org.robolectric.RuntimeEnvironment.getApplication())
        val token = store.getString(tachiyomi.core.common.preference.Preference.privateKey("track_token_60"))
        token.set("original")
        val active = Uri.parse(MdConstants.Login.authUrl(MdUtil.getPkceChallengeCode()))
        val session = TrackerOAuth(store).consume(host, active.getQueryParameter("state"))
        val verifier = checkNotNull(session).verifier
        val digest = java.security.MessageDigest.getInstance("SHA-256").digest(verifier.toByteArray())
        org.junit.Assert.assertEquals(active.getQueryParameter("code_challenge"), java.util.Base64.getUrlEncoder().withoutPadding().encodeToString(digest))
        val expired = Uri.parse(MdConstants.Login.authUrl(MdUtil.getPkceChallengeCode()))
        assertNull(TrackerOAuth(store) { System.currentTimeMillis() + 601_000 }.consume(host, expired.getQueryParameter("state")))
        assertNull(TrackerOAuth(store).consume(host, expired.getQueryParameter("state")))
        org.junit.Assert.assertEquals("original", token.get())
    }

    @Test
    fun `a Drive response cannot be consumed under another redirect or with duplicate state`() {
        val redirect = eu.kanade.tachiyomi.data.sync.service.GoogleDriveService.REDIRECT_URI
        val host = eu.kanade.tachiyomi.data.sync.service.GoogleDriveService.LOGIN
        val oauth = TrackerOAuth.instance
        val session = oauth.begin(host, "verifier")
        val response = Uri.parse("$redirect?code=one&state=${session.state}")
        assertNull(oauth.consumeRedirect(host, redirect, Uri.parse("eu.kanade.google.oauth:/wrong?state=${session.state}")))
        assertNull(oauth.consumeRedirect(host, redirect, response.buildUpon().appendQueryParameter("state", "other").build()))
        assertNull(oauth.consumeRedirect(host, redirect, Uri.parse("$redirect?code=one")))
        org.junit.Assert.assertEquals(session, oauth.consumeRedirect(host, redirect, response))
        assertNull(oauth.consumeRedirect(host, redirect, response))
    }

    @Test
    fun `only the latest browser response can consume its verifier, once`() {
        fun start() = Uri.parse(MdConstants.Login.authUrl(MdUtil.getPkceChallengeCode()))
        val old = start()
        val fresh = start()
        val state = fresh.getQueryParameter("state")
        assertFalse(state.isNullOrBlank())
        assertNotEquals(old.getQueryParameter("code_challenge"), fresh.getQueryParameter("code_challenge"))
        val sessions = TrackerOAuth.instance
        assertNull(sessions.consume("mangadex-auth", old.getQueryParameter("state")))
        assertNull(sessions.consume("mangadex-auth", null))
        assertNotNull(sessions.consume("mangadex-auth", state))
        assertNull(sessions.consume("mangadex-auth", state))
    }
}
