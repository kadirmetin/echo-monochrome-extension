package dev.brahmkshatriya.echo.extension

import kotlinx.serialization.Serializable

// Shapes follow https://docs.monochrome.st/openapi.yaml. Unknown fields are ignored.

@Serializable
data class MArtistRef(
    val id: String? = null,
    val artistId: String? = null,
    val name: String? = null,
    val displayName: String? = null,
    val avatar: String? = null,
)

@Serializable
data class MTrack(
    val id: String,
    val title: String = "",
    val artists: List<MArtistRef> = emptyList(),
    val releaseId: String? = null,
    val albumTitle: String? = null,
    val artwork: String? = null,
    val duration: Long? = null,
    val explicit: Boolean = false,
    val isrc: String? = null,
    val discNumber: Long? = null,
    val trackNumber: Long? = null,
    val releaseDate: String? = null,
    val playable: Boolean = true,
)

@Serializable
data class MRelease(
    val id: String,
    val title: String = "",
    val artists: List<MArtistRef> = emptyList(),
    val releaseType: String? = null,
    val releaseDate: String? = null,
    val label: String? = null,
    val artwork: String? = null,
    val explicit: Boolean = false,
    val description: String? = null,
    val trackCount: Long? = null,
    val tracks: List<MTrack> = emptyList(),
)

@Serializable
data class MArtist(
    val id: String,
    val name: String? = null,
    val displayName: String? = null,
    val avatar: String? = null,
    val banner: String? = null,
    val bio: String? = null,
    val topTracks: List<MTrack> = emptyList(),
    val albums: List<MRelease> = emptyList(),
    val singles: List<MRelease> = emptyList(),
    val compilations: List<MRelease> = emptyList(),
)

@Serializable
data class MSearch(
    val tracks: List<MTrack> = emptyList(),
    val releases: List<MRelease> = emptyList(),
    val artists: List<MArtistRef> = emptyList(),
)

@Serializable
data class MGenre(val id: Int, val name: String)

@Serializable
data class MGenres(val genres: List<MGenre> = emptyList())

@Serializable
data class MExplore(
    val newAlbums: List<MRelease> = emptyList(),
    val albums: List<MRelease> = emptyList(),
    val tracks: List<MTrack> = emptyList(),
)

@Serializable
data class MTracks(val tracks: List<MTrack> = emptyList())

@Serializable
data class MReleases(val albums: List<MRelease> = emptyList())

@Serializable
data class MArtists(val artists: List<MArtistRef> = emptyList())

@Serializable
data class MSession(val session: String = "", val expires: Long = 0)

@Serializable
data class MPlay(
    val url: String,
    val rid: String? = null,
    val lossless: Boolean? = null,
    val format: String? = null,
)
