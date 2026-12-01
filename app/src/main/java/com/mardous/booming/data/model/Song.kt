/*
 * Copyright (c) 2024 Christians Martínez Alvarado
 *
 * This program is free software: you can redistribute it and/or modify
 * it under the terms of the GNU General Public License as published by
 * the Free Software Foundation, either version 3 of the License, or
 * (at your option) any later version.
 *
 * This program is distributed in the hope that it will be useful,
 * but WITHOUT ANY WARRANTY; without even the implied warranty of
 * MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE.  See the
 * GNU General Public License for more details.
 *
 * You should have received a copy of the GNU General Public License
 * along with this program.  If not, see <http://www.gnu.org/licenses/>.
 */

package com.mardous.booming.data.model

import android.content.ContentUris
import android.net.Uri
import android.os.Parcelable
import android.provider.MediaStore
import androidx.media3.common.MediaItem
import com.mardous.booming.core.model.filesystem.FileSystemItem
import com.mardous.booming.data.repository.RealSongRepository.Companion.getAudioContentUri
import com.mardous.booming.extensions.hasQ
import com.mardous.booming.playback.buildPlayableMediaItem
import com.mardous.booming.util.DocumentTreeAccess
import kotlinx.parcelize.IgnoredOnParcel
import kotlinx.parcelize.Parcelize
import java.io.File
import java.util.Date
import java.util.Objects

@Parcelize
open class Song(
    open val id: Long,
    open val data: String,
    open val title: String,
    open val trackNumber: Int,
    open val year: Int,
    open val size: Long,
    open val duration: Long,
    open val dateAdded: Long,
    open val rawDateModified: Long,
    open val albumId: Long,
    open val albumName: String,
    open val artistId: Long,
    open val artistName: String,
    open val albumArtistName: String?,
    open val genreName: String?,
    open val volumeName: String? = null,
    open val resolvedFromFile: Boolean = false
) : Parcelable, FileSystemItem {

    /**
     * True for songs that only exist on disk and are not indexed by MediaStore,
     * e.g. audio files inside ".hidden" folders. These use a negative synthetic id
     * (see [fileOnlyId]) and are played/resolved by their file path.
     */
    val isFileOnly: Boolean
        get() = id < -1 && data.startsWith("/")

    /** The id used as MediaItem.mediaId for this song. */
    val playbackId: String
        get() = if (isFileOnly) data else id.toString()

    open val uri: Uri
        get() = if (isFileOnly) {
            // Files in ".hidden" folders are invisible to the app unless read through a granted folder
            val file = File(data)
            if (file.canRead()) Uri.fromFile(file)
            else DocumentTreeAccess.findReadableDocumentUri(file) ?: Uri.fromFile(file)
        } else if (hasQ()) {
            volumeName.let { volume ->
                if (volume != null && volume != MediaStore.VOLUME_EXTERNAL) {
                    ContentUris.withAppendedId(MediaStore.Audio.Media.getContentUri(volume), id)
                } else {
                    ContentUris.withAppendedId(getAudioContentUri(), id)
                }
            }
        } else {
            ContentUris.withAppendedId(getAudioContentUri(), id)
        }

    @IgnoredOnParcel
    val dateModified by lazy { Date(rawDateModified * 1000) }

    override val fileName: String
        get() = data.substringAfterLast("/", title)

    override val filePath: String
        get() = data

    override val fileDateAdded: Long
        get() = dateAdded

    override val fileDateModified: Long
        get() = rawDateModified

    protected constructor(song: Song) : this(
        song.id,
        song.data,
        song.title,
        song.trackNumber,
        song.year,
        song.size,
        song.duration,
        song.dateAdded,
        song.rawDateModified,
        song.albumId,
        song.albumName,
        song.artistId,
        song.artistName,
        song.albumArtistName,
        song.genreName,
        song.volumeName,
        song.resolvedFromFile
    )

    fun copy(resolvedFromFile: Boolean): Song {
        return Song(
            id = id,
            data = data,
            title = title,
            trackNumber = trackNumber,
            year = year,
            size = size,
            duration = duration,
            dateAdded = dateAdded,
            rawDateModified = rawDateModified,
            albumId = albumId,
            albumName = albumName,
            artistId = artistId,
            artistName = artistName,
            albumArtistName = albumArtistName,
            genreName = genreName,
            volumeName = volumeName,
            resolvedFromFile = resolvedFromFile
        )
    }

    open fun toMediaItem(): MediaItem =
        if (this == emptySong) {
            MediaItem.EMPTY
        } else {
            if (resolvedFromFile || isFileOnly) {
                // resolvedFromFile=true means this song originated from
                // a user request to play an audio file from an external app.
                //
                // In that scenario, we prefer to return a complete MediaItem so that
                // LibraryProvider doesn't have to re-resolve the song by applying
                // rules that are typically only applicable to the app's library,
                // such as blacklist, minimum duration, etc.
                buildPlayableMediaItem(song = this)
            } else {
                // In this case, we return a minimal MediaItem because LibraryProvider
                // will handle it after resolving the complete data. This has several
                // implications, the most important being reducing the amount of data
                // sent through the Binder, making the transaction much more efficient.
                buildPlayableMediaItem(id = id.toString())
            }
        }

    override fun equals(other: Any?): Boolean {
        if (this === other) return true
        if (other == null || javaClass != other.javaClass) return false
        val song = other as Song
        if (id != song.id) return false
        if (trackNumber != song.trackNumber) return false
        if (year != song.year) return false
        if (size != song.size) return false
        if (duration != song.duration) return false
        if (dateAdded != song.dateAdded) return false
        if (rawDateModified != song.rawDateModified) return false
        if (albumId != song.albumId) return false
        if (albumName != song.albumName) return false
        if (artistId != song.artistId) return false
        if (artistName != song.artistName) return false
        if (data != song.data) return false
        if (title != song.title) return false
        if (albumArtistName != song.albumArtistName) return false
        if (genreName != song.genreName) return false
        return volumeName == song.volumeName
    }

    override fun hashCode(): Int {
        return Objects.hash(
            id,
            data,
            title,
            trackNumber,
            year,
            size,
            duration,
            dateAdded,
            rawDateModified,
            albumId,
            albumName,
            artistId,
            artistName,
            albumArtistName,
            genreName,
            volumeName
        )
    }

    override fun toString(): String {
        return "Song{" +
                "id=" + id +
                ", data='" + data + '\'' +
                ", title='" + title + '\'' +
                ", asReadableTrackNumber=" + trackNumber +
                ", year=" + year +
                ", size=" + size +
                ", duration=" + duration +
                ", dateAdded=" + dateAdded +
                ", rawDateModified=" + rawDateModified +
                ", albumId=" + albumId +
                ", albumName='" + albumName + '\'' +
                ", artistId=" + artistId +
                ", artistName='" + artistName + '\'' +
                ", albumArtistName='" + albumArtistName + '\'' +
                ", genreName='" + genreName + '\'' +
                ", volumeName='" + volumeName + '\'' +
                '}'
    }

    companion object {
        val emptySong = Song(-1, "", "", -1, -1, -1, -1, -1, -1, -1, "", -1, "", "", "", null)

        /**
         * Stable negative id for a file-only song, derived from its path (64-bit FNV-1a).
         * Never collides with MediaStore ids (always positive) nor with [emptySong] (-1).
         */
        fun fileOnlyId(path: String): Long {
            var hash = -0x340d631b7bdddcdbL
            for (c in path) {
                hash = hash xor c.code.toLong()
                hash *= 0x100000001b3L
            }
            val id = hash or Long.MIN_VALUE
            return if (id == -1L) -2L else id
        }
    }
}
