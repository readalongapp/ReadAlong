package com.example.readalong.watch

import android.content.Context
import android.media.AudioManager
import androidx.compose.ui.graphics.toArgb
import com.example.readalong.ReadAlongApplication
import com.example.readalong.playback.mediaOutputs
import com.example.readalong.domain.model.Book
import com.example.readalong.domain.model.LibrarySection
import com.google.android.gms.tasks.Task
import com.google.android.gms.tasks.TaskCompletionSource
import com.google.android.gms.tasks.Tasks
import com.google.android.gms.wearable.Asset
import com.google.android.gms.wearable.DataMap
import com.google.android.gms.wearable.MessageEvent
import com.google.android.gms.wearable.PutDataMapRequest
import com.google.android.gms.wearable.Wearable
import com.google.android.gms.wearable.WearableListenerService
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull

/**
 * The watch app's view of the phone's player, sent over the Wearable data layer as one data item
 * ([PATH_STATE]): book, chapter, position, speed, sleep timer, colours, cover, chapters and the library.
 * The watch sends buttons back as messages (see [WatchListenerService]).
 */
object WatchBridge {
    const val PATH_STATE = "/readalong/state"
    const val PATH_COMMAND = "/readalong/command/"
    private val lock = Mutex()
    private var lastCover: Pair<String, Asset?>? = null

    /** Sends the state at once on play, pause, a new book or chapter, speed or sleep, and every 30 seconds while playing. */
    fun follow(app: ReadAlongApplication) {
        app.applicationScope.launch {
            // No watch paired, or no Play services: nothing to do, ever.
            val paired = runCatching { withContext(Dispatchers.IO) { Tasks.await(Wearable.getNodeClient(app).connectedNodes).isNotEmpty() } }.getOrDefault(false)
            if (!paired) return@launch
            combine(
                app.playbackStore.state.map { s -> listOf(s.bookId, s.isPlaying, s.chapterIndex, s.chapters.size, s.speed, s.sleepEndsAt, s.sleepAtChapterEnd, if (s.isPlaying) s.positionMs / 30_000 else s.positionMs / 1_000) }.distinctUntilChanged(),
                app.appPreferences.preferences.map { it.alwaysBasicColor to it.basicColor }.distinctUntilChanged(),
            ) { _, _ -> }.collect { send(app) }
        }
    }

    suspend fun send(app: ReadAlongApplication) = lock.withLock {
        try { withContext(Dispatchers.IO) { put(app) } }
        catch (cancelled: CancellationException) { throw cancelled }
        catch (_: Exception) { }
    }

    private suspend fun put(app: ReadAlongApplication) {
        val state = app.playbackStore.state.value
        val settings = app.appPreferences.preferences.first()
        val books = app.database.bookDao().observeBooks().first().map { it.toBook() }
        val currentId = state.bookId ?: app.database.bookDao().metadata("current_book")
        val book = books.firstOrNull { it.id == currentId }
        val live = book != null && state.bookId == book.id
        val palette = book?.let { com.example.readalong.ui.components.coverPaletteFor(app, it, settings.alwaysBasicColor, settings.basicColor) }
            ?: com.example.readalong.ui.theme.basicPalette(settings.basicColor)
        val request = PutDataMapRequest.create(PATH_STATE)
        request.dataMap.apply {
            putBoolean("thumbnails", true)
            putBoolean("audioOutputs", true)
            putLong("stamp", System.currentTimeMillis())
            putString("bookId", book?.id.orEmpty())
            putString("title", book?.title.orEmpty())
            putString("author", book?.author.orEmpty())
            putLong("positionMs", if (live) state.positionMs else book?.positionMs ?: 0)
            putLong("durationMs", (if (live) state.durationMs else 0).takeIf { it > 0 } ?: book?.durationMs ?: 0)
            putBoolean("playing", live && state.isPlaying)
            putFloat("speed", if (live) state.speed else 1f)
            putLong("sleepEndsAt", if (live) state.sleepEndsAt ?: 0 else 0)
            putBoolean("sleepAtChapterEnd", live && state.sleepAtChapterEnd)
            putInt("chapterIndex", if (live) state.chapterIndex else 0)
            putStringArray("chapters", if (live) state.chapters.map { it.title }.toTypedArray() else emptyArray())
            putLongArray("chapterStarts", if (live) state.chapters.map { it.startMs }.toLongArray() else LongArray(0))
            putInt("background", palette.background.toArgb())
            putInt("accent", palette.accent.toArgb())
            // Keep large libraries outside the data item's 100 KB limit.
            val library = watchLibrary(books)
            val catalog = DataMap().apply {
                putStringArray("ids", library.map { it.id }.toTypedArray())
                putStringArray("titles", library.map { it.title }.toTypedArray())
            }
            putAsset("library", Asset.createFromBytes(catalog.toByteArray()))
            // Older watches still read the Started shelf.
            val started = library.filter { it.section == LibrarySection.CURRENT }.take(12)
            putStringArray("startedIds", started.map { it.id }.toTypedArray())
            putStringArray("startedTitles", started.map { it.title }.toTypedArray())
            cover(app, book)?.let { putAsset("cover", it) }
        }
        Tasks.await(Wearable.getDataClient(app).putDataItem(request.asPutDataRequest().setUrgent()))
    }

    private fun cover(context: Context, book: Book?): Asset? {
        val key = book?.id + "|" + book?.coverUri
        lastCover?.takeIf { it.first == key }?.let { return it.second }
        val bitmap = book?.coverUri?.let { com.example.readalong.ui.widget.Widgets.loadCover(context, it, 200) }
        val asset = bitmap?.let { b -> java.io.ByteArrayOutputStream().use { out -> b.compress(android.graphics.Bitmap.CompressFormat.JPEG, 80, out); Asset.createFromBytes(out.toByteArray()) } }
        lastCover = key to asset
        return asset
    }

    /** A button pressed on the watch. Paths are [PATH_COMMAND] plus toggle, back, forward, speed, sleep, chapter, book, volume or hello. */
    suspend fun handle(app: ReadAlongApplication, command: String, data: String) {
        val playback = app.playback
        val settings = app.appPreferences.preferences.first()
        suspend fun ready(bookId: String? = null): Boolean {
            val target = bookId ?: playback.state.value.bookId ?: app.database.bookDao().metadata("current_book") ?: return false
            if (playback.state.value.bookId == target) return true
            val book = app.bookRepository.observeBook(target).first() ?: return false
            withContext(Dispatchers.Main) { playback.select(book) }
            return withTimeoutOrNull(6_000) { playback.state.first { it.bookId == target && !it.isLoading } } != null
        }
        when (command) {
            "pause" -> withContext(Dispatchers.Main) { playback.pause() }
            "toggle" -> if (ready()) withContext(Dispatchers.Main) { if (playback.state.value.isPlaying) playback.pause() else playback.play() }
            "back" -> if (ready()) withContext(Dispatchers.Main) { playback.skip(-settings.playerBack * 1000L) }
            "forward" -> if (ready()) withContext(Dispatchers.Main) { playback.skip(settings.playerForward * 1000L) }
            "speed" -> data.toFloatOrNull()?.let { if (ready()) withContext(Dispatchers.Main) { playback.speed(com.example.readalong.domain.model.roundSpeed(it)) } }
            "sleep" -> data.toIntOrNull()?.let { minutes -> if (ready()) withContext(Dispatchers.Main) { if (minutes < 0) playback.sleepAtChapterEnd() else playback.sleep(minutes.takeIf { it > 0 }) } }
            "chapter" -> data.toIntOrNull()?.let { if (ready()) withContext(Dispatchers.Main) { playback.chapter(it) } }
            "book" -> if (data.isNotBlank() && ready(data)) withContext(Dispatchers.Main) { playback.play() }
            "volume" -> (app.getSystemService(Context.AUDIO_SERVICE) as AudioManager).adjustStreamVolume(AudioManager.STREAM_MUSIC,
                if (data == "up") AudioManager.ADJUST_RAISE else AudioManager.ADJUST_LOWER, 0)
            "hello" -> Unit
        }
        send(app)
    }
}

/** Receives the watch's buttons, and a "hello" when the watch app opens so it gets the state at once. */
class WatchListenerService : WearableListenerService() {
    // Resolve the ID locally. The watch never provides a file path or receives audio.
    override fun onRequest(nodeId: String, path: String, data: ByteArray): Task<ByteArray> {
        if (path == "/readalong/outputs") {
            val outputs = mediaOutputs()
            return Tasks.forResult(DataMap().apply {
                putStringArray("names", outputs.map { it.second }.toTypedArray())
                putStringArray("ids", outputs.map { it.first.id.toString() }.toTypedArray())
            }.toByteArray())
        }
        if (path !in listOf("/readalong/playOn", "/readalong/thumbnail") || data.isEmpty())
            return Tasks.forResult(ByteArray(0))
        val app = application as ReadAlongApplication
        val result = TaskCompletionSource<ByteArray>()
        app.applicationScope.launch(Dispatchers.IO) {
            try {
                if (path == "/readalong/playOn") {
                    val args = DataMap.fromByteArray(data)
                    val id = args.getString("bookId", "")
                    val played = id.isNotBlank() && app.playback.playOnOutput(id, args.getInt("output", -1))
                    result.setResult(byteArrayOf(if (played) 1 else 0))
                    WatchBridge.send(app)
                    return@launch
                }
                val uri = app.database.bookDao().findBook(data.decodeToString())?.coverUri
                val bitmap = uri?.let { com.example.readalong.ui.widget.Widgets.loadCover(app, it, 144) }
                val bytes = java.io.ByteArrayOutputStream().use { out ->
                    bitmap?.compress(android.graphics.Bitmap.CompressFormat.JPEG, 82, out)
                    out.toByteArray()
                }
                result.setResult(bytes)
            } catch (e: Exception) {
                result.setException(e)
                if (e is CancellationException) throw e
            }
        }
        return result.task
    }

    override fun onMessageReceived(event: MessageEvent) {
        if (!event.path.startsWith(WatchBridge.PATH_COMMAND)) return
        val app = application as? ReadAlongApplication ?: return
        // The listener runs on a background thread; finish the command before it returns, but never hang.
        runBlocking { withTimeoutOrNull(9_000) { WatchBridge.handle(app, event.path.removePrefix(WatchBridge.PATH_COMMAND), String(event.data)) } }
    }
}

internal fun watchLibrary(books: List<Book>): List<Book> =
    books.filterNot { it.isDemo }
        .sortedWith(compareBy<Book> { it.section }.thenByDescending { it.lastPlayedAt ?: 0L }.thenBy { it.title.lowercase() })
