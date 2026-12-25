package com.henrylumis.mediaprayer.data

import android.Manifest
import android.content.ContentUris
import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import android.database.Cursor
import android.media.MediaMetadataRetriever
import android.provider.MediaStore
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.withContext
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * Scans the device MediaStore for playable audio.
 * Uses scoped-storage-safe MediaStore queries only -- no raw file path access,
 * so this works correctly on Android 10 through 14+.
 */
object MusicScanner {

    /** Fail explicitly when access is absent; callers must never interpret a denied
     * permission as an empty library and erase their last successful snapshot. */
    fun hasAudioPermission(context: Context): Boolean {
        val permission = if (Build.VERSION.SDK_INT >= 33) {
            Manifest.permission.READ_MEDIA_AUDIO
        } else {
            Manifest.permission.READ_EXTERNAL_STORAGE
        }
        return context.checkSelfPermission(permission) == PackageManager.PERMISSION_GRANTED
    }

    fun hasVideoPermission(context: Context): Boolean = when {
        Build.VERSION.SDK_INT >= 34 ->
            context.checkSelfPermission(Manifest.permission.READ_MEDIA_VIDEO) == PackageManager.PERMISSION_GRANTED ||
                context.checkSelfPermission(Manifest.permission.READ_MEDIA_VISUAL_USER_SELECTED) == PackageManager.PERMISSION_GRANTED
        Build.VERSION.SDK_INT >= 33 ->
            context.checkSelfPermission(Manifest.permission.READ_MEDIA_VIDEO) == PackageManager.PERMISSION_GRANTED
        else -> true
    }

    suspend fun scan(context: Context): List<Song> = withContext(Dispatchers.IO) {
        if (!hasAudioPermission(context)) {
            throw SecurityException("Music permission is required to scan this device")
        }
        val songs = mutableListOf<Song>()
        // EXTERNAL_CONTENT_URI maps to MediaStore's synthetic external volume. It
        // aggregates mounted shared external volumes (including indexed removable
        // SD storage) without creating per-volume IDs that would collide in the
        // app's stable MediaStore-ID based queue and playlist model.
        val collection = MediaStore.Audio.Media.EXTERNAL_CONTENT_URI

        val projection = arrayOf(
            MediaStore.Audio.Media._ID,
            MediaStore.Audio.Media.TITLE,
            MediaStore.Audio.Media.ARTIST,
            MediaStore.Audio.Media.ALBUM,
            MediaStore.Audio.Media.DURATION,
            MediaStore.Audio.Media.ALBUM_ID,
            MediaStore.Audio.Media.DATE_ADDED,
            MediaStore.Audio.Media.DATA,
            MediaStore.Audio.Media.MIME_TYPE
        )

        val selection = "${MediaStore.Audio.Media.IS_MUSIC} != 0 AND ${MediaStore.Audio.Media.DURATION} > 0"
        val sortOrder = "${MediaStore.Audio.Media.TITLE} ASC"

        val cursor: Cursor = context.contentResolver.query(
            collection, projection, selection, null, sortOrder
        ) ?: throw IllegalStateException("MediaStore did not return a music cursor")

        cursor.use { c ->
            fun required(column: String): Int = c.getColumnIndex(column).also {
                check(it >= 0) { "MediaStore is missing required column: $column" }
            }
            val idCol = required(MediaStore.Audio.Media._ID)
            val titleCol = required(MediaStore.Audio.Media.TITLE)
            val artistCol = required(MediaStore.Audio.Media.ARTIST)
            val albumCol = required(MediaStore.Audio.Media.ALBUM)
            val durationCol = required(MediaStore.Audio.Media.DURATION)
            val albumIdCol = required(MediaStore.Audio.Media.ALBUM_ID)
            val dateAddedCol = required(MediaStore.Audio.Media.DATE_ADDED)
            // DATA is deprecated and may be unavailable for some providers/storage
            // configurations. Playback uses the content URI, so this path is optional.
            val dataCol = c.getColumnIndex(MediaStore.Audio.Media.DATA)
            val mimeCol = c.getColumnIndex(MediaStore.Audio.Media.MIME_TYPE)

            var rowsSinceCancellationCheck = 0
            while (c.moveToNext()) {
                if (++rowsSinceCancellationCheck >= 128) {
                    currentCoroutineContext().ensureActive()
                    rowsSinceCancellationCheck = 0
                }
                val id = c.getLong(idCol)
                if (id <= 0L) continue
                if (mimeCol >= 0 && !c.isNull(mimeCol) &&
                    c.getString(mimeCol)?.startsWith("video/", ignoreCase = true) == true) continue
                val contentUri = ContentUris.withAppendedId(collection, id)
                songs.add(
                    Song(
                        id = id,
                        title = c.getString(titleCol)?.takeIf { it.isNotBlank() } ?: "Unknown",
                        artist = c.getString(artistCol)?.takeIf { it.isNotBlank() } ?: "Unknown Artist",
                        album = c.getString(albumCol)?.takeIf { it.isNotBlank() } ?: "Unknown Album",
                        durationMs = c.getLong(durationCol).coerceAtLeast(0L),
                        uriString = contentUri.toString(),
                        albumId = c.getLong(albumIdCol),
                        dateAdded = c.getLong(dateAddedCol),
                        dataPath = if (dataCol >= 0 && !c.isNull(dataCol)) c.getString(dataCol) else null
                    )
                )
            }
        }
        currentCoroutineContext().ensureActive()
        // Video rows join the same Songs collection. Video IDs are stored as
        // negative values so they cannot collide with positive audio MediaStore IDs;
        // the content URI remains the authoritative playback source.
        if (hasVideoPermission(context)) {
            val videoCollection = MediaStore.Video.Media.EXTERNAL_CONTENT_URI
            val videoProjection = arrayOf(
                MediaStore.Video.Media._ID,
                MediaStore.Video.Media.TITLE,
                MediaStore.Video.Media.DURATION,
                MediaStore.Video.Media.DATE_ADDED,
                MediaStore.Video.Media.DATA,
                MediaStore.MediaColumns.DISPLAY_NAME
            )
            try {
                val videoCursor = context.contentResolver.query(
                    videoCollection,
                    videoProjection,
                    "${MediaStore.Video.Media.DURATION} > 0",
                    null,
                    "${MediaStore.Video.Media.TITLE} ASC"
                )
                videoCursor?.use { c ->
                    val idCol = c.getColumnIndexOrThrow(MediaStore.Video.Media._ID)
                    val titleCol = c.getColumnIndexOrThrow(MediaStore.Video.Media.TITLE)
                    val durationCol = c.getColumnIndexOrThrow(MediaStore.Video.Media.DURATION)
                    val dateCol = c.getColumnIndexOrThrow(MediaStore.Video.Media.DATE_ADDED)
                    val dataCol = c.getColumnIndex(MediaStore.Video.Media.DATA)
                    val displayNameCol = c.getColumnIndex(MediaStore.MediaColumns.DISPLAY_NAME)
                    var rowsSinceCancellationCheck = 0
                    while (c.moveToNext()) {
                        if (++rowsSinceCancellationCheck >= 128) {
                            currentCoroutineContext().ensureActive()
                            rowsSinceCancellationCheck = 0
                        }
                        val rawId = c.getLong(idCol)
                        if (rawId <= 0L) continue
                        val uri = ContentUris.withAppendedId(videoCollection, rawId)
                        val displayName = if (displayNameCol >= 0 && !c.isNull(displayNameCol)) {
                            c.getString(displayNameCol)
                        } else null
                        val dateAdded = c.getLong(dateCol)
                        var embeddedTitle: String? = null
                        var embeddedArtist: String? = null
                        var embeddedAlbum: String? = null
                        val retriever = MediaMetadataRetriever()
                        try {
                            retriever.setDataSource(context, uri)
                            embeddedTitle = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_TITLE)
                            embeddedArtist = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_ARTIST)
                            embeddedAlbum = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_ALBUM)
                        } catch (_: Exception) {
                            // Some document/provider-backed videos expose no embedded metadata.
                        } finally {
                            try { retriever.release() } catch (_: Exception) {}
                        }

                        fun usable(value: String?): String? {
                            val candidate = value?.trim()
                                ?.replace(Regex("\\s+"), " ")
                                ?.takeIf { it.isNotEmpty() }
                                ?: return null
                            val normalized = candidate.lowercase(Locale.ROOT)
                            val genericValues = setOf(
                                "unknown", "<unknown>", "unknown artist", "artist unknown",
                                "various artists", "no artist", "not available", "n/a",
                                "none", "null", "untitled", "untitled video", "video",
                                "movie", "clip", "short", "shorts", "recording",
                                "screen recording", "camera", "camera recording",
                                "music video", "official video", "audio", "song", "lyrics",
                                "official music video", "official lyrics video"
                            )
                            if (normalized in genericValues) return null
                            if (candidate.matches(Regex("(?i)^(video|movie|clip|short|shorts|recording|screen recording|camera|untitled video)([ _-]*\\d*)?$"))) return null
                            val compact = candidate.substringBeforeLast('.', candidate)
                                .replace(Regex("[^A-Za-z0-9]"), "")
                            if (compact.length >= 16 && compact.all { it in "0123456789abcdefABCDEF" }) return null
                            if (candidate.matches(Regex("(?i)^[0-9a-f]{16,}$"))) return null
                            return candidate
                        }

                        fun isSocialOrGeneric(value: String): Boolean {
                            val normalized = value.lowercase(Locale.ROOT)
                            return Regex(
                                "(?i)\\b(shorts?|reels?|status|whatsapp|tiktok|instagram|facebook|snapchat|youtube|downloaded?|screen.?recording|camera|nature|outdoor|funny|comedy|meme|prank|clip|video)\\b"
                            ).containsMatchIn(normalized)
                        }

                        val embeddedSongTitle = usable(embeddedTitle)
                        val embeddedSongArtist = usable(embeddedArtist)
                        val filenameStem = displayName
                            ?.substringAfterLast('/')
                            ?.substringAfterLast('\\')
                            ?.substringBeforeLast('.')
                            ?.trim()
                        val usableFilename = usable(filenameStem)

                        // A generic title by itself is not enough: ordinary Shorts often
                        // carry descriptive title metadata. Require a credible title AND
                        // artist pair, or explicit music wording in the filename.
                        val hasCredibleEmbeddedMusicMetadata =
                            embeddedSongTitle != null &&
                                embeddedSongArtist != null &&
                                !isSocialOrGeneric(embeddedSongTitle) &&
                                !isSocialOrGeneric(embeddedSongArtist)

                        val musicMarkerRegex = Regex(
                            "(?i)\\b(official\\s+)?(music\\s+video|lyrics?\\s+video|lyrics|audio|song|visuali[sz]er|music\\s+clip|mv)\\b"
                        )
                        val musicFilenameMarker = filenameStem?.let {
                            musicMarkerRegex.containsMatchIn(it)
                        } == true
                        val cleanedMusicFilename = filenameStem
                            ?.replace(musicMarkerRegex, " ")
                            ?.replace(Regex("[()\\[\\]{}]"), " ")
                            ?.replace(Regex("\\s+"), " ")
                            ?.trim(' ', '-', '–', '—', '_')
                        val usableMusicFilename = usable(cleanedMusicFilename)

                        // Accept a conventional "Artist - Song title" filename only
                        // when both sides look like actual names, not generic clip labels.
                        val filenameParts = cleanedMusicFilename
                            ?.split(Regex("\\s+(?:-|–|—|\\|)\\s+"))
                            ?.mapNotNull { usable(it) }
                            ?: emptyList()
                        val hasCredibleArtistTitleFilename =
                            filenameParts.size == 2 &&
                                filenameParts[0].split(Regex("\\s+")).size in 1..5 &&
                                filenameParts[1].split(Regex("\\s+")).size in 1..10 &&
                                !isSocialOrGeneric(filenameParts[0]) &&
                                !isSocialOrGeneric(filenameParts[1])

                        val hasExplicitMusicFilename =
                            musicFilenameMarker && usableMusicFilename != null &&
                                !isSocialOrGeneric(cleanedMusicFilename.orEmpty())

                        val isIdentifiableMusicVideo =
                            hasCredibleEmbeddedMusicMetadata ||
                                hasExplicitMusicFilename ||
                                hasCredibleArtistTitleFilename

                        // Shorts, status clips, camera recordings, generic metadata,
                        // and opaque IDs remain out of the music collection.
                        if (!isIdentifiableMusicVideo) continue

                        val title = embeddedSongTitle
                            ?: filenameParts.getOrNull(1)
                            ?: usableMusicFilename
                            ?: usableFilename
                            ?: continue
                        val artist = embeddedSongArtist
                            ?: filenameParts.firstOrNull()
                            ?: "Unknown Artist"
                        val album = usable(embeddedAlbum) ?: "Music Videos"
                        songs.add(
                            Song(
                                id = -rawId,
                                title = title,
                                artist = artist,
                                album = album,
                                durationMs = c.getLong(durationCol).coerceAtLeast(0L),
                                uriString = uri.toString(),
                                albumId = -1L,
                                dateAdded = dateAdded,
                                dataPath = if (dataCol >= 0 && !c.isNull(dataCol)) c.getString(dataCol) else null,
                                isVideo = true
                            )
                        )
                    }
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: SecurityException) {
                // Optional video access must never make the existing audio library disappear.
            } catch (_: Exception) {
                // A video-provider failure is isolated; successfully scanned audio remains usable.
            }
        }
        songs.sortedBy { it.title.lowercase() }
    }
}
