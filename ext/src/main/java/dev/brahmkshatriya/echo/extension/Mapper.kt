package dev.brahmkshatriya.echo.extension

import dev.brahmkshatriya.echo.common.models.Album
import dev.brahmkshatriya.echo.common.models.Artist
import dev.brahmkshatriya.echo.common.models.Date
import dev.brahmkshatriya.echo.common.models.ImageHolder
import dev.brahmkshatriya.echo.common.models.ImageHolder.Companion.toImageHolder
import dev.brahmkshatriya.echo.common.models.Playlist
import dev.brahmkshatriya.echo.common.models.Streamable
import dev.brahmkshatriya.echo.common.models.Track

object Mapper {
    const val QUALITY = "q"

    /** /v2/play `q` values, best first. */
    val QUALITIES = listOf("lossless" to "Lossless", "high" to "High", "low" to "Low")

    fun image(url: String?, crop: Boolean = false): ImageHolder? =
        url?.takeIf { it.isNotBlank() }?.toImageHolder(crop = crop)

    /** "2016-11-25T00:00:00.000Z" → Date(2016, 11, 25). */
    fun date(iso: String?): Date? {
        val parts = iso?.take(10)?.split("-")?.mapNotNull { it.toIntOrNull() } ?: return null
        if (parts.size != 3) return null
        return Date(parts[0], parts[1], parts[2])
    }

    fun artist(ref: MArtistRef): Artist? {
        val id = ref.artistId ?: ref.id ?: return null
        return Artist(id = id, name = ref.displayName ?: ref.name ?: "", cover = image(ref.avatar, crop = true))
    }

    fun artist(profile: MArtist): Artist = Artist(
        id = profile.id,
        name = profile.displayName ?: profile.name ?: "",
        cover = image(profile.avatar, crop = true),
        bio = profile.bio,
        banners = listOfNotNull(image(profile.banner, crop = true)),
    )

    private fun albumType(releaseType: String?) = when (releaseType) {
        "ALBUM" -> Album.Type.LP
        "EP" -> Album.Type.EP
        "SINGLE" -> Album.Type.Single
        "COMPILATION" -> Album.Type.Compilation
        else -> null
    }

    fun album(release: MRelease): Album = Album(
        id = release.id,
        title = release.title,
        type = albumType(release.releaseType),
        cover = image(release.artwork),
        artists = release.artists.mapNotNull(::artist),
        trackCount = release.trackCount,
        duration = release.tracks.sumOf { it.duration ?: 0 }.takeIf { it > 0 },
        releaseDate = date(release.releaseDate),
        description = release.description,
        label = release.label,
        isExplicit = release.explicit,
    )

    fun track(t: MTrack): Track = Track(
        id = t.id,
        title = t.title,
        cover = image(t.artwork),
        artists = t.artists.mapNotNull(::artist),
        album = t.releaseId?.let { Album(id = it, title = t.albumTitle ?: "", cover = image(t.artwork)) },
        duration = t.duration,
        releaseDate = date(t.releaseDate),
        isrc = t.isrc,
        albumOrderNumber = t.trackNumber,
        albumDiscNumber = t.discNumber,
        isExplicit = t.explicit,
        isPlayable = if (t.playable) Track.Playable.Yes else Track.Playable.No("Not available on Monochrome"),
        // One per API quality so Echo's stream quality settings pick; links are fetched at play time (short-lived).
        streamables = QUALITIES.mapIndexed { i, (q, title) ->
            Streamable.server(id = t.id, quality = QUALITIES.size - i, title = title, extras = mapOf(QUALITY to q))
        },
    )

    const val DEEZER_PREFIX = "dz:"

    /** A Deezer editorial playlist; its tracks are matched to Monochrome's catalog when loaded. */
    fun playlist(p: DzPlaylist): Playlist = Playlist(
        id = DEEZER_PREFIX + p.id,
        title = p.title,
        isEditable = false,
        isPrivate = false,
        cover = image(p.picture),
        trackCount = p.trackCount,
        duration = p.duration?.times(1000),
        description = p.description?.takeIf { it.isNotBlank() },
        subtitle = "Deezer",
    )
}
