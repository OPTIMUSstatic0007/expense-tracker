package com.aditya.houseledger.android.platform

import com.aditya.houseledger.lock.LockState
import android.app.Activity
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.provider.DocumentsContract
import android.provider.OpenableColumns
import androidx.activity.ComponentActivity
import androidx.activity.result.ActivityResultLauncher
import androidx.activity.result.contract.ActivityResultContract
import com.aditya.houseledger.platform.FileGateway
import com.aditya.houseledger.platform.FileRef
import com.aditya.houseledger.platform.FolderRef
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.ByteArrayOutputStream
import java.io.IOException

/**
 * The Storage Access Framework picker. It belongs to the app, not to an activity: a rotation while the picker is open
 * recreates the activity, whose new registration (same keys) receives the result and completes the waiting call.
 */
class AndroidFileGateway(context: Context, private val lock: LockState) : FileGateway {
    private class NewFile(val name: String, val mime: String)

    private val resolver = context.applicationContext.contentResolver
    private val onePicker = Mutex()
    private var pending: CompletableDeferred<Uri?>? = null
    private var create: ActivityResultLauncher<NewFile>? = null
    private var open: ActivityResultLauncher<List<String>>? = null
    private var tree: ActivityResultLauncher<Unit>? = null

    /** Call from the activity's onCreate; the registrations end with that activity. */
    fun attach(activity: ComponentActivity) {
        create = activity.activityResultRegistry.register("houseledger.create", activity, CreateContract()) { pending?.complete(it) }
        open = activity.activityResultRegistry.register("houseledger.open", activity, OpenContract()) { pending?.complete(it) }
        tree = activity.activityResultRegistry.register("houseledger.folder", activity, TreeContract()) { pending?.complete(it) }
    }

    override suspend fun createDocument(suggestedName: String, mime: String): FileRef? =
        pick { (create ?: throw IOException("no activity")).launch(NewFile(suggestedName, mime)) }

    override suspend fun openDocument(mimes: List<String>): FileRef? =
        pick { (open ?: throw IOException("no activity")).launch(mimes) }

    private suspend fun pick(launch: () -> Unit): FileRef? {
        val uri = pickUri(launch) ?: return null
        return FileRef(uri.toString(), withContext(Dispatchers.IO) { nameOf(uri) } ?: "the file")
    }

    private suspend fun pickUri(launch: () -> Unit): Uri? =
        onePicker.withLock {
            withContext(Dispatchers.Main.immediate) {
                val result = CompletableDeferred<Uri?>()
                pending = result
                try {
                    lock.visitingPicker()
                    launch()
                    result.await()
                } finally {
                    pending = null
                }
            }
        }

    override suspend fun pickFolder(): FolderRef? {
        val uri = pickUri { (tree ?: throw IOException("no activity")).launch(Unit) } ?: return null
        return withContext(Dispatchers.IO) {
            // Kept across restarts, so the weekly backup can write without the app being open.
            resolver.takePersistableUriPermission(uri, Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION)
            FolderRef(uri.toString(), nameOf(rootOf(uri)) ?: "the chosen folder")
        }
    }

    override suspend fun writeInFolder(folder: FolderRef, name: String, bytes: ByteArray) {
        val file = withContext(Dispatchers.IO) {
            DocumentsContract.createDocument(resolver, rootOf(Uri.parse(folder.uri)), "application/octet-stream", name)
        } ?: throw IOException("could not create a file in the folder")
        write(FileRef(file.toString(), name), bytes)
    }

    private fun rootOf(tree: Uri): Uri = DocumentsContract.buildDocumentUriUsingTree(tree, DocumentsContract.getTreeDocumentId(tree))

    override suspend fun write(ref: FileRef, bytes: ByteArray) = withContext(Dispatchers.IO) {
        // "wt" truncates, so saving over a longer old file can't leave its tail behind.
        val out = resolver.openOutputStream(Uri.parse(ref.uri), "wt") ?: throw IOException("could not open the file for writing")
        out.use { it.write(bytes) }
    }

    override suspend fun read(ref: FileRef): ByteArray = withContext(Dispatchers.IO) {
        val input = resolver.openInputStream(Uri.parse(ref.uri)) ?: throw IOException("could not open the file")
        // Any file can be picked; a video read whole would run the app out of memory.
        input.use {
            val out = ByteArrayOutputStream()
            val buffer = ByteArray(64 * 1024)
            while (true) {
                val n = it.read(buffer)
                if (n < 0) break
                if (out.size() + n > MAX_READ_BYTES) throw IOException("the file is too large to be one of ours")
                out.write(buffer, 0, n)
            }
            out.toByteArray()
        }
    }

    private fun nameOf(uri: Uri): String? =
        try {
            resolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { c -> if (c.moveToFirst()) c.getString(0) else null }
        } catch (e: RuntimeException) {
            null // the provider won't say; the file itself still works
        }

    private class TreeContract : ActivityResultContract<Unit, Uri?>() {
        override fun createIntent(context: Context, input: Unit): Intent = Intent(Intent.ACTION_OPEN_DOCUMENT_TREE).addFlags(
            Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION or Intent.FLAG_GRANT_PERSISTABLE_URI_PERMISSION,
        )
        override fun parseResult(resultCode: Int, intent: Intent?): Uri? = intent.takeIf { resultCode == Activity.RESULT_OK }?.data
    }

    private companion object {
        const val MAX_READ_BYTES = 64 * 1024 * 1024
    }

    private class CreateContract : ActivityResultContract<NewFile, Uri?>() {
        override fun createIntent(context: Context, input: NewFile): Intent = Intent(Intent.ACTION_CREATE_DOCUMENT)
            .addCategory(Intent.CATEGORY_OPENABLE).setType(input.mime).putExtra(Intent.EXTRA_TITLE, input.name)
        override fun parseResult(resultCode: Int, intent: Intent?): Uri? = intent.takeIf { resultCode == Activity.RESULT_OK }?.data
    }

    private class OpenContract : ActivityResultContract<List<String>, Uri?>() {
        override fun createIntent(context: Context, input: List<String>): Intent = Intent(Intent.ACTION_OPEN_DOCUMENT)
            .addCategory(Intent.CATEGORY_OPENABLE).setType("*/*").putExtra(Intent.EXTRA_MIME_TYPES, input.toTypedArray())
        override fun parseResult(resultCode: Int, intent: Intent?): Uri? = intent.takeIf { resultCode == Activity.RESULT_OK }?.data
    }
}
