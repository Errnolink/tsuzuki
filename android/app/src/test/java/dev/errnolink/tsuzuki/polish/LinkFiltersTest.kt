package dev.errnolink.tsuzuki.polish

import android.content.Intent
import android.content.pm.PackageManager
import androidx.core.net.toUri
import org.junit.Assert.assertEquals
import org.junit.Test

/** Which web addresses the built manifest gives to the link card, asked of the system the way a browser asks it. */
class LinkFiltersTest : RenderScenes() {
    private val card = "exh.ui.intercept.InterceptActivity"
    private val id = "f9c33607-9180-4ba6-b85c-e4b5faee7192"

    private fun takers(address: String) = app.packageManager.queryIntentActivities(
        Intent(Intent.ACTION_VIEW, address.toUri()).addCategory(Intent.CATEGORY_BROWSABLE).setPackage(app.packageName),
        PackageManager.MATCH_DEFAULT_ONLY,
    ).map { it.activityInfo.name }

    @Test
    fun `title pages open the card`() {
        val wrong = (
            (1..9).map { "https://mangabaka.org/$it" } + listOf(
                "https://mangabaka.org/60922",
                "https://mangabaka.org/60922/a-name",
                "https://mangabaka.org/title/10584/name",
                "https://anilist.co/manga/113138/An-Entry",
                "https://myanimelist.net/manga/2",
                "https://www.mangaupdates.com/series/6521",
                "https://mangadex.org/title/$id",
                "https://mangadex.org/chapter/$id",
                "https://e-hentai.org/g/1/abc/",
                "https://exhentai.org/g/1/abc/",
            )
            ).associateWith(::takers).filterValues { it != listOf(card) }
        assertEquals(emptyMap<String, List<String>>(), wrong)
    }

    @Test
    fun `sign-in and account pages stay in the browser`() {
        val taken = listOf(
            "https://mangabaka.org",
            "https://mangabaka.org/",
            "https://mangabaka.org/auth/oauth2/authorize?client_id=1&redirect_uri=tsuzuki%3A%2F%2Fmangabaka-auth",
            "https://mangabaka.org/auth/login",
            "https://mangabaka.org/login",
            "https://mangabaka.org/my",
            "https://mangabaka.org/my/consent",
            "https://mangabaka.org/my/library/1",
            "https://mangabaka.org/developers",
            "https://mangabaka.org/title/name",
            "https://anilist.co/login",
            "https://anilist.co/api/v2/oauth/authorize?client_id=1",
            "https://anilist.co/settings/developer",
            "https://myanimelist.net/login.php",
            "https://myanimelist.net/v1/oauth2/authorize?client_id=1",
            "https://myanimelist.net/mymangalist.php",
            "https://www.mangaupdates.com/account/login",
            "https://www.mangaupdates.com/login",
            "https://mangadex.org/login",
            "https://mangadex.org/auth/login",
            "https://mangadex.org/settings",
            "https://auth.mangadex.org/realms/mangadex/protocol/openid-connect/auth",
            "https://e-hentai.org/bounce_login.php",
            "https://e-hentai.org/uconfig.php",
            "https://forums.e-hentai.org/index.php?act=Login",
            "https://exhentai.org/uconfig.php",
        ).associateWith(::takers).filterValues { it.isNotEmpty() }
        assertEquals(emptyMap<String, List<String>>(), taken)
    }
}
