package com.remodex.mobile.ui.settings

import android.content.ClipData
import android.content.ComponentName
import android.content.ContentProvider
import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.database.MatrixCursor
import android.net.Uri
import android.os.Handler
import android.os.Looper
import android.os.ParcelFileDescriptor
import android.os.ProxyFileDescriptorCallback
import android.os.SystemClock
import android.os.storage.StorageManager
import android.provider.OpenableColumns
import android.system.ErrnoException
import android.system.OsConstants
import android.util.Log
import com.remodex.mobile.MainActivity
import com.remodex.mobile.services.FileTransferFailure
import java.io.FileNotFoundException
import java.io.IOException
import java.util.UUID
import kotlinx.coroutines.CancellationException

// Keep only the latest share. Even an already-open descriptor must present its own key on each read.
internal class AuthShareBuffer(private val clock: () -> Long) {
    private var key: String? = null
    private var expires = 0L
    private var data = byteArrayOf()

    @Synchronized fun replace(uri: String, bytes: ByteArray) {
        require(bytes.size in 1..65536)
        data.fill(0)
        key = uri
        expires = clock() + LIFETIME_MS
        data = bytes.copyOf()
    }

    @Synchronized fun clear(uri: String) {
        if (key != uri) return
        key = null
        data.fill(0)
        data = byteArrayOf()
    }

    @Synchronized fun size(uri: String): Int? {
        if (key != uri) return null
        if (clock() < expires) return data.size
        clear(uri)
        return null
    }

    @Synchronized fun read(uri: String, offset: Long, count: Int, target: ByteArray): Int? {
        val length = size(uri) ?: return null
        if (offset < 0 || count < 0) return null
        if (offset >= length) return 0
        val start = offset.toInt()
        val n = minOf(length - start, count, target.size)
        data.copyInto(target, 0, start, start + n)
        return n
    }

    companion object { const val LIFETIME_MS = 5 * 60_000L }
}

/** Read-only JSON without a credential file in app storage or a public downloads folder. */
class AuthShareProvider : ContentProvider() {
    override fun onCreate() = true
    override fun getType(uri: Uri) = if (buffer.size(uri.toString()) != null) MIME else null

    override fun query(uri: Uri, projection: Array<out String>?, selection: String?,
                       selectionArgs: Array<out String>?, sortOrder: String?): MatrixCursor {
        val columns = projection ?: arrayOf(OpenableColumns.DISPLAY_NAME, OpenableColumns.SIZE)
        val cursor = MatrixCursor(columns, 1)
        val size = buffer.size(uri.toString()) ?: return cursor
        cursor.addRow(columns.map { column -> when (column) {
            OpenableColumns.DISPLAY_NAME -> NAME
            OpenableColumns.SIZE -> size.toLong()
            else -> null
        } })
        return cursor
    }

    override fun openFile(uri: Uri, mode: String): ParcelFileDescriptor {
        val key = uri.toString()
        if (mode != "r" || buffer.size(key) == null) throw FileNotFoundException("Authorization share unavailable")
        val storage = checkNotNull(context?.getSystemService(StorageManager::class.java))
        val reader = object : ProxyFileDescriptorCallback() {
            override fun onGetSize() = buffer.size(key)?.toLong() ?: throw ErrnoException("size", OsConstants.ENOENT)
            override fun onRead(offset: Long, size: Int, data: ByteArray) =
                buffer.read(key, offset, size, data) ?: throw ErrnoException("read", OsConstants.ENOENT)
            override fun onRelease() = Unit
        }
        // Prefer seekable reads. Android environments without AppFuse can still use a read-only stream.
        return try {
            storage.openProxyFileDescriptor(ParcelFileDescriptor.MODE_READ_ONLY, reader, handler)
        } catch (error: Exception) {
            if (error is CancellationException || (error !is IOException && error !is IllegalStateException)) throw error
            Log.w("RemodexAuthShare", "stage=proxy_open fallback=stream", error)
            try { openStream(key) } catch (streamError: Exception) {
                streamError.addSuppressed(error)
                throw streamError
            }
        }
    }

    private fun openStream(key: String): ParcelFileDescriptor {
        val pipe = ParcelFileDescriptor.createReliablePipe()
        val write = pipe[1]
        val timeout = Runnable {
            try { write.closeWithError("Read timed out") }
            catch (error: IOException) { Log.w("RemodexAuthShare", "stage=stream_timeout_close", error) }
        }
        handler.postDelayed(timeout, 30_000)
        kotlinx.coroutines.Dispatchers.IO.dispatch(kotlin.coroutines.EmptyCoroutineContext) {
            val chunk = ByteArray(4096)
            try {
                val output = ParcelFileDescriptor.AutoCloseOutputStream(write)
                var offset = 0L
                while (true) {
                    val n = buffer.read(key, offset, chunk.size, chunk) ?: throw IOException("Share expired")
                    if (n == 0) break
                    output.write(chunk, 0, n)
                    offset += n
                }
                output.close()
            } catch (error: IOException) {
                try { write.closeWithError("Authorization stream unavailable") }
                catch (cleanup: IOException) { error.addSuppressed(cleanup) }
                Log.w("RemodexAuthShare", "stage=stream_write", error)
            } finally {
                handler.removeCallbacks(timeout)
                chunk.fill(0)
            }
        }
        return pipe[0]
    }

    override fun insert(uri: Uri, values: ContentValues?): Nothing = throw UnsupportedOperationException()
    override fun delete(uri: Uri, selection: String?, selectionArgs: Array<out String>?): Nothing = throw UnsupportedOperationException()
    override fun update(uri: Uri, values: ContentValues?, selection: String?, selectionArgs: Array<out String>?): Nothing =
        throw UnsupportedOperationException()

    companion object {
        private const val NAME = "auth.json"
        private const val MIME = "application/json"
        private val buffer = AuthShareBuffer(SystemClock::elapsedRealtime)
        private val handler by lazy { Handler(Looper.getMainLooper()) }

        internal fun openChooser(context: Context, bytes: ByteArray) {
            val uri = Uri.Builder().scheme("content").authority("${context.packageName}.auth-share")
                .appendPath(UUID.randomUUID().toString()).appendPath(NAME).build()
            val key = uri.toString()
            val send = Intent(Intent.ACTION_SEND).apply {
                type = MIME
                putExtra(Intent.EXTRA_STREAM, uri)
                clipData = ClipData.newRawUri(NAME, uri)
                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            }
            val chooser = Intent.createChooser(send, null).putExtra(
                Intent.EXTRA_EXCLUDE_COMPONENTS, arrayOf(ComponentName(context, MainActivity::class.java)))
            buffer.replace(key, bytes)
            try {
                // Some receivers read after the chooser has returned. Never rely on its result code.
                check(handler.postDelayed({ buffer.clear(key) }, AuthShareBuffer.LIFETIME_MS))
                context.startActivity(chooser)
            } catch (error: Exception) {
                buffer.clear(key)
                if (error is CancellationException) throw error
                throw FileTransferFailure("auth_share_chooser", "launch_failed", "Cannot open the share sheet", error)
            }
        }
    }
}
