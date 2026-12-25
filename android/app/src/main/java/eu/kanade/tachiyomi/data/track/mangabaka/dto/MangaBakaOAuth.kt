package eu.kanade.tachiyomi.data.track.mangabaka.dto

import dev.errnolink.tsuzuki.data.track.TrackerToken
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable

@Serializable
data class MangaBakaOAuth(
    @SerialName("access_token")
    val accessToken: String,
    @SerialName("refresh_token")
    override val refreshToken: String? = null,
    /** In seconds. Without it the site's own refusal is what ends a token. */
    @SerialName("expires_at")
    val expiresAt: Long? = null,
    @SerialName("client_id")
    override val clientId: String? = null,
) : TrackerToken {
    fun isExpired(): Boolean = expiresAt != null && System.currentTimeMillis() / 1000 + 60 > expiresAt
}
