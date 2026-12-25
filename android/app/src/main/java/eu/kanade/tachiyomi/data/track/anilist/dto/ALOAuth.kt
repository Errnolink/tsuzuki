package eu.kanade.tachiyomi.data.track.anilist.dto

import dev.errnolink.tsuzuki.data.track.TrackerToken
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable

@Serializable
data class ALOAuth(
    @SerialName("access_token")
    val accessToken: String,
    @SerialName("token_type")
    val tokenType: String,
    val expires: Long,
    @SerialName("expires_in")
    val expiresIn: Long,
    // Tsuzuki: the app that got this login
    @SerialName("client_id")
    override val clientId: String? = null,
) : TrackerToken {
    override val refreshToken: String? get() = null
}

fun ALOAuth.isExpired() = System.currentTimeMillis() > expires
