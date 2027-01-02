package tw.daybook.pocket

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.provider.DocumentsContract
import android.provider.OpenableColumns
import androidx.core.content.edit
import java.io.IOException
import java.time.LocalDate
import java.time.YearMonth
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/** Only direct, validated Daybook children of the SAF grant. No overwrite or model-supplied paths. */
class Vault(context: Context) {
    private companion object { val reflectionLock=Mutex() }
    class Changed: Exception()
    class TooManyFiles: Exception()
    private val app = context.applicationContext
    private val resolver = app.contentResolver
    private val prefs = app.getSharedPreferences("vault", Context.MODE_PRIVATE)
    private val access = Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION
    private val authority = "com.android.externalstorage.documents"
    val tree: Uri?
        get() {
            val saved = prefs.getString("tree",null) ?: return null
            return resolver.persistedUriPermissions.firstOrNull {
                it.uri.toString()==saved && it.isWritePermission && it.isReadPermission
            }?.uri
        }
    val title: String?
        get() = tree?.let { DocumentsContract.getTreeDocumentId(it).substringAfter(':') }

    fun picker() = Intent(Intent.ACTION_OPEN_DOCUMENT_TREE).apply {
        addFlags(access or Intent.FLAG_GRANT_PERSISTABLE_URI_PERMISSION or Intent.FLAG_GRANT_PREFIX_URI_PERMISSION)
        putExtra(Intent.EXTRA_LOCAL_ONLY,true)
        putExtra(DocumentsContract.EXTRA_INITIAL_URI, tree?.let {
            DocumentsContract.buildDocumentUriUsingTree(it, DocumentsContract.getTreeDocumentId(it))
        } ?: DocumentsContract.buildDocumentUri(authority,"primary:Documents"))
    }
    fun select(result: Intent) {
        val uri = requireNotNull(result.data)
        require(uri.scheme=="content" && uri.authority==authority && DocumentsContract.isTreeUri(uri))
        require(result.flags and access == access)
        val id = DocumentsContract.getTreeDocumentId(uri).substringAfter(':')
        require(id.isNotBlank() && !id.split("/").any { it.startsWith(".") })
        val old = tree
        resolver.takePersistableUriPermission(uri, access)
        prefs.edit {
            if(old!=uri) {
                remove("home.v1");remove("autoHour");remove("lastRun");remove("weekHour");remove("weekRun")
                remove("monthHour");remove("monthRun")
            }
            putString("tree",uri.toString())
        }
        if (old!=null && old!=uri) runCatching { resolver.releasePersistableUriPermission(old, access) }
    }
    fun forget() {
        val old = tree
        if (old!=null) resolver.releasePersistableUriPermission(old,access)
        prefs.edit {
            remove("home.v1");remove("tree");remove("autoHour");remove("lastRun");remove("weekHour");remove("weekRun")
            remove("monthHour");remove("monthRun")
        }
    }

    internal var homeChoice:HomeChoice
        get()=HomeChoice.restore(if(tree==null)null else runCatching { prefs.getString("home.v1",null) }.getOrNull())
        set(value) {
            val encoded=value.encode()
            prefs.edit {
                if(encoded==null || tree==null)remove("home.v1") else putString("home.v1",encoded)
            }
        }

    var autoHour:Int?
        get()=prefs.getInt("autoHour",-1).takeIf { it in 0..23 && tree!=null }
        set(value) {
            if(value==null) prefs.edit { remove("autoHour") }
            else {
                require(value in 0..23 && tree!=null)
                prefs.edit { putInt("autoHour",value) }
            }
        }
    val lastRun:LocalDate?
        get()=prefs.getString("lastRun",null)?.let { runCatching { LocalDate.parse(it) }.getOrNull() }
    fun markRun(day:LocalDate) { prefs.edit { putString("lastRun",day.toString()) } }

    var weekHour:Int?
        get()=prefs.getInt("weekHour",-1).takeIf {it in 0..23 && tree!=null}
        set(value) {
            if(value==null)prefs.edit {remove("weekHour")}
            else {
                require(value in 0..23 && tree!=null)
                prefs.edit {putInt("weekHour",value)}
            }
        }
    val weekRun:LocalDate?
        get()=prefs.getString("weekRun",null)?.let {runCatching {LocalDate.parse(it)}.getOrNull()}
    internal fun markWeek(week:BookWeek){prefs.edit {putString("weekRun",week.start.toString())}}
    var monthHour:Int?
        get()=prefs.getInt("monthHour",-1).takeIf {it in 0..23 && tree!=null}
        set(value) {
            if(value==null)prefs.edit {remove("monthHour")}
            else {
                require(value in 0..23 && tree!=null)
                prefs.edit {putInt("monthHour",value)}
            }
        }
    val monthRun:YearMonth?
        get()=prefs.getString("monthRun",null)?.let {runCatching {YearMonth.parse(it)}.getOrNull()}
    internal fun markMonth(month:YearMonth){prefs.edit {putString("monthRun",month.toString())}}

    fun linkForObsidian(filename: String): String? {
        val directory = tree ?: return null
        val id = DocumentsContract.getTreeDocumentId(directory)
        // Constructing a link only needs the settings directory type, never its contents.
        val marker = DocumentsContract.buildDocumentUriUsingTree(directory, "$id/.obsidian")
        val root = runCatching { resolver.getType(marker) }.getOrNull() == DocumentsContract.Document.MIME_TYPE_DIR
        val volume = if (!root && id.startsWith("primary:"))
            app.getSystemService(android.os.storage.StorageManager::class.java)
                .primaryStorageVolume.directory?.absolutePath else null
        return obsidianLink(id.substringAfter(':'), filename, root, volume)
    }

    fun create(entry: Entry, draft: Draft, includeOriginal: Boolean): String {
        return createFile(requireNotNull(tree),entry.filename,entry.markdown(draft,includeOriginal))
    }

    /** Rebuild on a user action. Never descend into a subdirectory or enumerate parent storage. */
    internal suspend fun memory(directory:Uri=requireNotNull(tree),history:Boolean=false):MemoryShelf {
        check(directory==tree)
        val job=currentCoroutineContext()
        val folder=DocumentsContract.getTreeDocumentId(directory)
        val children=DocumentsContract.buildChildDocumentsUriUsingTree(directory,folder)
        val columns=arrayOf(DocumentsContract.Document.COLUMN_DOCUMENT_ID,OpenableColumns.DISPLAY_NAME,
            DocumentsContract.Document.COLUMN_MIME_TYPE,OpenableColumns.SIZE)
        val names=mutableMapOf<String,Long>()
        requireNotNull(resolver.query(children,columns,null,null,null)).use { cursor ->
            var rows=0
            while(cursor.moveToNext()) {
                job.ensureActive()
                if(++rows>MemoryShelf.MAX_LIST) throw TooManyFiles()
                val name=cursor.getString(1) ?: continue
                if(name.length>64 || !name.endsWith(".md") || '/' in name ||
                    cursor.getString(2)==DocumentsContract.Document.MIME_TYPE_DIR ||
                    cursor.getString(0)!="$folder/$name") continue
                names[name]=if(cursor.isNull(3)) -1 else cursor.getLong(3)
            }
        }
        return MemoryShelf.read(names.keys,history) { name ->
            job.ensureActive()
            if(names.getValue(name)>MemoryShelf.MAX_BYTES) return@read null
            val uri=DocumentsContract.buildDocumentUriUsingTree(directory,"$folder/$name")
            try {
                resolver.openInputStream(uri)?.use { stream ->
                    val bytes=ByteArray(MemoryShelf.MAX_BYTES+1)
                    var count=0
                    while(count<bytes.size) {
                        job.ensureActive()
                        val n=stream.read(bytes,count,bytes.size-count)
                        if(n<0) break
                        if(n==0) throw IOException()
                        count+=n
                    }
                    bytes.copyOf(count)
                }
            } catch(_:IOException) { null }
        }.let { shelf ->
            val visible=CardStore(app,directory.toString()).read().filter(shelf)
            check(directory==tree)
            visible
        }
    }

    internal suspend fun createReflection(directory:Uri,plan:ReflectionPlan,question:String,response:String):String =
        reflectionLock.withLock {
            if (directory!=tree) throw Changed()
            val refreshed=memory(directory)
            if (!plan.matches(LocalDate.now(),refreshed)) throw Changed()
            currentCoroutineContext().ensureActive()
            createFile(directory,plan.filename,plan.markdown(question,response))
        }

    internal suspend fun createWeek(directory:Uri,plan:WeekPlan,question:String,response:String,action:String):String =
        reflectionLock.withLock {
            if(directory!=tree)throw Changed()
            val refreshed=memory(directory)
            if(!plan.matches(LocalDate.now(),refreshed))throw Changed()
            currentCoroutineContext().ensureActive()
            createFile(directory,plan.week.filename,plan.markdown(question,response,action))
        }

    internal suspend fun createMonth(directory:Uri,plan:MonthPlan,question:String,response:String,action:String):String =
        reflectionLock.withLock {
            if(directory!=tree)throw Changed()
            val refreshed=memory(directory,history=true)
            if(!plan.matches(LocalDate.now(),refreshed))throw Changed()
            currentCoroutineContext().ensureActive()
            createFile(directory,plan.filename,plan.markdown(question,response,action))
        }

    internal suspend fun createPersonal(directory:Uri,review:PersonalReview,reply:String):String =
        reflectionLock.withLock {
            if(directory!=tree)throw Changed()
            val current=memory(directory,history=true)
            if(!review.plan.matches(LocalDate.now(),current))throw Changed()
            currentCoroutineContext().ensureActive()
            createFile(directory,review.filename,review.markdown(reply))
        }

    private fun createFile(directory:Uri,filename:String,markdown:String):String {
        check(directory==tree)
        val parent = DocumentsContract.buildDocumentUriUsingTree(directory,DocumentsContract.getTreeDocumentId(directory))
        val data = markdown.toByteArray()
        val uri = requireNotNull(DocumentsContract.createDocument(resolver,parent,"text/markdown",filename))
        // In an external race the provider can choose a suffixed name. Never populate a duplicate.
        if((filename.endsWith("-拾日反思.md") || filename.endsWith("-拾日週反思.md") ||
            filename.endsWith("-拾日月反思.md") || "-拾日記憶-" in filename) &&
            DocumentsContract.getDocumentId(uri).substringAfterLast('/')!=filename)
            throw Changed()
        requireNotNull(resolver.openOutputStream(uri,"w")).use { it.write(data) }
        requireNotNull(resolver.openInputStream(uri)).use {
            val bytes = ByteArray(data.size)
            var offset = 0
            while (offset<bytes.size) {
                val count=it.read(bytes,offset,bytes.size-offset)
                check(count>0)
                offset+=count
            }
            check(it.read()==-1 && bytes.contentEquals(data))
        }
        return resolver.query(uri,arrayOf(OpenableColumns.DISPLAY_NAME),null,null,null)?.use {
            if (it.moveToFirst()) it.getString(0) else null
        } ?: filename
    }
}
