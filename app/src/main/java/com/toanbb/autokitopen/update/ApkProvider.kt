package com.toanbb.autokitopen.update

import android.content.ContentProvider
import android.content.ContentValues
import android.database.Cursor
import android.net.Uri
import android.os.ParcelFileDescriptor
import java.io.File
import java.io.FileNotFoundException

class ApkProvider : ContentProvider() {
    companion object {
        const val AUTHORITY = "com.toanbb.autokitopen.apkprovider"
        private const val APK_MIME = "application/vnd.android.package-archive"

        fun uriFor(file: File): Uri =
            Uri.parse("content://$AUTHORITY/updates/${Uri.encode(file.name)}")
    }

    override fun onCreate(): Boolean = true

    override fun openFile(uri: Uri, mode: String): ParcelFileDescriptor {
        if (mode != "r") {
            throw SecurityException("Only read-only mode is allowed")
        }
        val ctx = context ?: throw FileNotFoundException("No context")
        val name = uri.lastPathSegment ?: throw FileNotFoundException("Missing file name")
        val dir = UpdateManager.updatesDir(ctx).canonicalFile
        val file = File(dir, name).canonicalFile
        if (!file.path.startsWith(dir.path + File.separator)) {
            throw SecurityException("Path traversal blocked")
        }
        if (!file.exists() || !file.isFile) {
            throw FileNotFoundException("File not found: $name")
        }
        return ParcelFileDescriptor.open(file, ParcelFileDescriptor.MODE_READ_ONLY)
    }

    override fun getType(uri: Uri): String = APK_MIME

    override fun query(
        uri: Uri,
        projection: Array<out String>?,
        selection: String?,
        selectionArgs: Array<out String>?,
        sortOrder: String?
    ): Cursor? = null

    override fun insert(uri: Uri, values: ContentValues?): Uri? = null

    override fun delete(uri: Uri, selection: String?, selectionArgs: Array<out String>?): Int = 0

    override fun update(
        uri: Uri,
        values: ContentValues?,
        selection: String?,
        selectionArgs: Array<out String>?
    ): Int = 0
}
