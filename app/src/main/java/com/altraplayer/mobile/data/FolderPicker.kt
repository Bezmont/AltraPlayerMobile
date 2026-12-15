package com.altraplayer.mobile.data

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Environment
import android.provider.DocumentsContract

/** The chosen music folder, resolved to the pieces needed to filter MediaStore. */
data class FolderSelection(
    val uri: String,
    val name: String,
    /** MediaStore RELATIVE_PATH prefix ("Music/Sub/") — used on Android 10+. */
    val relativePath: String?,
    /** Absolute path ("/storage/emulated/0/Music/Sub") — legacy DATA fallback. */
    val absolutePath: String?,
)

/**
 * Turn a Storage Access Framework tree uri (from ACTION_OPEN_DOCUMENT_TREE)
 * into a [FolderSelection], and persist read/write access so it survives reboots.
 *
 * Works for primary shared storage; secondary volumes (SD cards) are handled
 * best-effort since MediaStore's primary collection may not index them.
 */
fun resolveFolderSelection(context: Context, treeUri: Uri): FolderSelection? {
    // Read+write so library playlists (<folder>/Playlists/*.m3u8) can be edited; fall back to
    // read-only if the provider won't grant write, which leaves those playlists read-only.
    val resolver = context.contentResolver
    runCatching {
        resolver.takePersistableUriPermission(
            treeUri,
            Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION,
        )
    }.recoverCatching {
        resolver.takePersistableUriPermission(treeUri, Intent.FLAG_GRANT_READ_URI_PERMISSION)
    }

    val docId = DocumentsContract.getTreeDocumentId(treeUri)
    val parts = docId.split(":", limit = 2)
    val volume = parts.getOrNull(0).orEmpty()
    val path = parts.getOrNull(1).orEmpty().trim('/')

    val relativePath = if (path.isEmpty()) null else "$path/"

    val absolutePath = when {
        volume.equals("primary", ignoreCase = true) -> {
            val root = Environment.getExternalStorageDirectory().absolutePath
            if (path.isEmpty()) root else "$root/$path"
        }
        volume.isNotEmpty() -> if (path.isEmpty()) "/storage/$volume" else "/storage/$volume/$path"
        else -> null
    }

    val name = when {
        path.isNotEmpty() -> path.substringAfterLast('/')
        volume.equals("primary", ignoreCase = true) -> "Internal storage"
        else -> volume.ifEmpty { "Selected folder" }
    }

    return FolderSelection(
        uri = treeUri.toString(),
        name = name,
        relativePath = relativePath,
        absolutePath = absolutePath,
    )
}
