package com.aditya.houseledger.android.platform

import android.app.Activity
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.provider.OpenableColumns
import androidx.activity.ComponentActivity
import androidx.activity.result.ActivityResultLauncher
import androidx.activity.result.contract.ActivityResultContract
import com.aditya.houseledger.platform.FileGateway
import com.aditya.houseledger.platform.FileRef
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.IOException

/**
 * The Storage Access Framework picker. It belongs to the app, not to an activity: a rotation while the picker is open
 * recreates the activity, whose new registration (same keys) receives the result and completes the waiting call.
 */
class AndroidFileGateway(context: Context) : FileGateway {
    private class NewFile(val name: String, val mime: String)

    private val resolver = context.applicationContext.contentResolver
    private val onePicker = Mutex()
    private var pending: CompletableDeferred<Uri?>? = null
    private var create: ActivityResultLauncher<NewFile>? = null
    private var open: ActivityResultLauncher<List<String>>? = null

    /** Call from the activity's onCreate; the registrations end with that activity. */
    fun attach(activity: ComponentActivity) {
        create = activity.activityResultRegistry.register("houseledger.create", activity, CreateContract()) { pending?.complete(it) }
        open = activity.activityResultRegistry.register("houseledger.open", activity, OpenContract()) { pending?.complete(it) }
    }

    override suspend fun createDocument(suggestedName: String, mime: String): FileRef? =
        pick { (create ?: throw IOException("no activity")).launch(NewFile(suggestedName, mime)) }

    override suspend fun openDocument(mimes: List<String>): FileRef? =
        pick { (open ?: throw IOException("no activity")).launch(mimes) }

    private suspend fun pick(launch: () -> Unit): FileRef? {
        val uri = onePicker.withLock {
            withContext(Dispatchers.Main.immediate) {
                val result = CompletableDeferred<Uri?>()
                pending = result
                try {
                    launch()
                    result.await()
                } finally {
                    pending = null
                }
            }
        } ?: return null
        return FileRef(uri.toString(), withContext(Dispatchers.IO) { nameOf(uri) })
    }

    override suspend fun write(ref: FileRef, bytes: ByteArray) = withContext(Dispatchers.IO) {
        // "wt" truncates, so saving over a longer old file can't leave its tail behind.
        val out = resolver.openOutputStream(Uri.parse(ref.uri), "wt") ?: throw IOException("could not open the file for writing")
        out.use { it.write(bytes) }
    }

    override suspend fun read(ref: FileRef): ByteArray = withContext(Dispatchers.IO) {
        val input = resolver.openInputStream(Uri.parse(ref.uri)) ?: throw IOException("could not open the file")
        input.use { it.readBytes() }
    }

    private fun nameOf(uri: Uri): String {
        val name = try {
            resolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { c -> if (c.moveToFirst()) c.getString(0) else null }
        } catch (e: RuntimeException) {
            null // the provider won't say; the file itself still works
        }
        return name ?: "the file"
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
