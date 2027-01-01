package tw.daybook.pocket

import android.content.Context
import android.net.Uri
import java.io.File
import java.io.InputStream
import java.io.OutputStream
import java.security.MessageDigest
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/** Pin exactly the model used for the device evaluation. Imports never replace a valid file. */
object ModelFile {
    // A cold launch and a due reflection can reach the same 2.41 GiB file together.
    private val fileLock=Mutex()
    private var verified: Pair<Long,Long>? = null
    private suspend fun hash(source: InputStream, copy: OutputStream? = null): String {
        val digest = MessageDigest.getInstance("SHA-256")
        val buffer = ByteArray(256*1024)
        var total = 0L
        while (true) {
            currentCoroutineContext().ensureActive()
            val n = source.read(buffer)
            if (n<0) break
            total += n
            require(total<=LocalModel.SIZE)
            digest.update(buffer,0,n)
            copy?.write(buffer,0,n)
        }
        require(total==LocalModel.SIZE)
        return digest.digest().joinToString("") { "%02x".format(it) }
    }
    /** Import retains its byte-by-byte copy check. The installed file uses the
     * same pinned whole-file digest while overlapping the next read with hashing. */
    private suspend fun verifyBytes(file:File)=ModelDigest.read(file,LocalModel.SIZE)
        .joinToString(""){"%02x".format(it)}==LocalModel.SHA

    suspend fun verify(context: Context):Unit = fileLock.withLock {
        val file = LocalModel.path(context)
        val stamp = file.length() to file.lastModified()
        require(stamp.first == LocalModel.SIZE)
        if (verified == stamp) return@withLock
        require(verifyBytes(file) && stamp==(file.length() to file.lastModified()))
        verified = stamp
    }
    suspend fun import(context: Context, uri: Uri):Unit = fileLock.withLock {
        require(uri.scheme=="content" && uri.authority=="com.android.externalstorage.documents")
        val target = LocalModel.path(context)
        val tmp = File.createTempFile("e2b", ".tmp", target.parentFile)
        try {
            val digest = requireNotNull(context.contentResolver.openInputStream(uri)).use { source ->
                tmp.outputStream().use { output -> hash(source,output) }
            }
            require(digest==LocalModel.SHA)
            if (target.exists()) {
                if (target.length()==LocalModel.SIZE && target.inputStream().use { hash(it) }==digest) return@withLock
                throw IllegalStateException("different model")
            }
            check(tmp.renameTo(target))
            verified = target.length() to target.lastModified()
        } finally { if (tmp.exists()) tmp.delete() }
    }
}
