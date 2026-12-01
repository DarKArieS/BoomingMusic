package com.mardous.booming.ui.dialogs.playlists

import android.net.Uri
import androidx.activity.result.contract.ActivityResultContracts
import androidx.fragment.app.Fragment
import com.mardous.booming.R
import com.mardous.booming.data.model.Song
import com.mardous.booming.extensions.showToast
import com.mardous.booming.ui.screen.library.LibraryViewModel
import com.mardous.booming.util.DocumentTreeAccess
import java.io.File

sealed interface FolderScanResult {
    class Songs(val songs: List<Song>) : FolderScanResult
    class NeedsFolderAccess(val folderPath: String, val initialUri: Uri?) : FolderScanResult
}

/**
 * Scans a folder for songs to add to a playlist. Songs inside ".hidden" folders aren't
 * indexed by MediaStore and can only be read through a folder the user grants, so when
 * needed this asks for it with the system folder picker and then scans.
 *
 * Must be created while the fragment is initializing (it registers an activity result).
 */
class PlaylistFolderScanner(
    private val fragment: Fragment,
    private val libraryViewModel: () -> LibraryViewModel,
    private val onSongs: (List<Song>) -> Unit
) {

    private var pendingPath: String? = null

    private val folderPicker = fragment.registerForActivityResult(
        ActivityResultContracts.OpenDocumentTree()
    ) { treeUri ->
        val path = pendingPath ?: return@registerForActivityResult
        pendingPath = null
        if (treeUri != null) {
            DocumentTreeAccess.persist(fragment.requireContext(), treeUri)
            if (DocumentTreeAccess.needsReadAccess(File(path))) {
                fragment.showToast(fragment.getString(R.string.playlist_wrong_folder, path))
            }
        }
        scan(path, requestAccess = false)
    }

    fun scan(path: String, requestAccess: Boolean = true) {
        libraryViewModel().scanFolderForPlaylist(path, requestAccess).observe(fragment) { result ->
            when (result) {
                is FolderScanResult.Songs -> onSongs(result.songs)
                is FolderScanResult.NeedsFolderAccess -> {
                    pendingPath = result.folderPath
                    fragment.showToast(
                        fragment.getString(R.string.playlist_grant_folder_access, result.folderPath)
                    )
                    folderPicker.launch(result.initialUri)
                }
            }
        }
    }
}
