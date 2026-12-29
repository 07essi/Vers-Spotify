package com.my.kizzy.gateway.entities.presence

import kotlinx.serialization.EncodeDefault
import kotlinx.serialization.ExperimentalSerializationApi
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable

@OptIn(ExperimentalSerializationApi::class)
@Serializable
data class Metadata(
    @EncodeDefault(EncodeDefault.Mode.NEVER)
    @SerialName("button_urls")
    val buttonUrls: List<String?>? = null,
    @EncodeDefault(EncodeDefault.Mode.NEVER)
    @SerialName("album_id")
    val albumId: String? = null,
    @EncodeDefault(EncodeDefault.Mode.NEVER)
    @SerialName("artist_ids")
    val artistIds: List<String>? = null,
    @EncodeDefault(EncodeDefault.Mode.NEVER)
    @SerialName("context_uri")
    val contextUri: String? = null,
)
