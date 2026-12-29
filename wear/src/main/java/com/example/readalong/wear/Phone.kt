package com.example.readalong.wear

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.util.LruCache
import java.util.concurrent.TimeUnit
import com.google.android.gms.tasks.Tasks
import com.google.android.gms.wearable.Asset
import com.google.android.gms.wearable.DataClient
import com.google.android.gms.wearable.DataEvent
import com.google.android.gms.wearable.DataEventBuffer
import com.google.android.gms.wearable.DataMap
import com.google.android.gms.wearable.DataMapItem
import com.google.android.gms.wearable.Wearable
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext

/** What the phone's player is doing, as the phone last sent it. */
data class PhoneState(
    val stamp: Long = 0,
    val bookId: String = "",
    val title: String = "",
    val author: String = "",
    val positionMs: Long = 0,
    val durationMs: Long = 0,
    val playing: Boolean = false,
    val speed: Float = 1f,
    val sleepEndsAt: Long = 0,
    val sleepAtChapterEnd: Boolean = false,
    val chapterIndex: Int = 0,
    val chapters: List<String> = emptyList(),
    val chapterStarts: List<Long> = emptyList(),
    val background: Int = 0xFF182A3B.toInt(),
    val accent: Int = 0xFFB9D3EA.toInt(),
    val books: List<Pair<String, String>> = emptyList(),
    val audioNode: String? = null,
    val thumbnailNode: String? = null,
    val cover: Bitmap? = null,
    val connected: Boolean = false,
) {
    /** Where playback is now, moving on from the phone's last report while it plays. */
    fun positionAt(now: Long): Long = if (playing) (positionMs + ((now - stamp) * speed).toLong()).coerceIn(0, durationMs.takeIf { it > 0 } ?: Long.MAX_VALUE) else positionMs
    val chapter get() = chapters.getOrNull(chapterIndex).orEmpty()
}

/** The phone link: reads the phone's state data item and sends buttons as messages. */
class Phone(private val context: Context, private val scope: CoroutineScope) : DataClient.OnDataChangedListener {
    private val mutable = MutableStateFlow(PhoneState())
    val state = mutable.asStateFlow()

    fun start() {
        Wearable.getDataClient(context).addListener(this)
        scope.launch(Dispatchers.IO) {
            runCatching {
                val items = Tasks.await(Wearable.getDataClient(context).dataItems)
                try { items.firstOrNull { it.uri.path == PATH_STATE }?.let { read(DataMapItem.fromDataItem(it)) } } finally { items.release() }
            }
            send("hello")
        }
    }

    fun stop() { Wearable.getDataClient(context).removeListener(this) }

    override fun onDataChanged(events: DataEventBuffer) {
        val changed = events.filter { it.type == DataEvent.TYPE_CHANGED && it.dataItem.uri.path == PATH_STATE }.map { DataMapItem.fromDataItem(it.dataItem) }
        events.release()
        changed.lastOrNull()?.let { map -> scope.launch(Dispatchers.IO) { read(map) } }
    }

    @Volatile private var cachedLibrary: Pair<String, List<Pair<String, String>>>? = null

    private fun library(asset: Asset): List<Pair<String, String>> {
        val digest = asset.digest
        cachedLibrary?.takeIf { it.first == digest }?.let { return it.second }
        val catalog = Tasks.await(Wearable.getDataClient(context).getFdForAsset(asset)).inputStream.use {
            DataMap.fromByteArray(it.readBytes())
        }
        val books = catalog.getStringArray("ids")!!.zip(catalog.getStringArray("titles")!!)
        if (digest != null) cachedLibrary = digest to books
        return books
    }

    // Up to 32 decoded 144px covers (~2.5 MiB). Limit concurrent requests during fast scrolling.
    private val thumbnails = LruCache<Pair<String, String>, Bitmap>(32)
    private val requests = Semaphore(3)

    suspend fun thumbnail(node: String, id: String): Bitmap? = withContext(Dispatchers.IO) {
        val key = node to id
        thumbnails.get(key) ?: requests.withPermit {
            thumbnails.get(key) ?: try {
                val request = Wearable.getMessageClient(context)
                    .sendRequest(node, "/readalong/thumbnail", id.encodeToByteArray())
                val data = Tasks.await(request, 8, TimeUnit.SECONDS)
                if (data.isEmpty()) null else BitmapFactory.decodeByteArray(data, 0, data.size)
                    ?.also { thumbnails.put(key, it) }
            } catch (e: Exception) {
                if (e is kotlinx.coroutines.CancellationException) throw e
                null
            }
        }
    }

    private fun read(item: DataMapItem) {
        val map = item.dataMap
        val cover = map.getAsset("cover")?.let { asset ->
            runCatching { Tasks.await(Wearable.getDataClient(context).getFdForAsset(asset)).inputStream.use { BitmapFactory.decodeStream(it) } }.getOrNull()
        }
        val books = map.getAsset("library")?.let { runCatching { library(it) }.getOrNull() }
            ?: map.getStringArray("startedIds").orEmpty().zip(map.getStringArray("startedTitles").orEmpty())
        val current = map.getString("bookId", "") to map.getString("title", "")
        val next = PhoneState(
            stamp = map.getLong("stamp"), bookId = map.getString("bookId", ""), title = map.getString("title", ""), author = map.getString("author", ""),
            positionMs = map.getLong("positionMs"), durationMs = map.getLong("durationMs"), playing = map.getBoolean("playing"),
            speed = map.getFloat("speed", 1f), sleepEndsAt = map.getLong("sleepEndsAt"), sleepAtChapterEnd = map.getBoolean("sleepAtChapterEnd"),
            chapterIndex = map.getInt("chapterIndex"), chapters = map.getStringArray("chapters")?.toList().orEmpty(),
            chapterStarts = map.getLongArray("chapterStarts")?.toList().orEmpty(),
            background = map.getInt("background", 0xFF182A3B.toInt()), accent = map.getInt("accent", 0xFFB9D3EA.toInt()),
            audioNode = item.uri.host.takeIf { map.getBoolean("audioOutputs") },
            thumbnailNode = item.uri.host.takeIf { map.getBoolean("thumbnails") },
            books = currentFirst(current, books), cover = cover, connected = true)
        // A slower asset read must not undo a newer book selection.
        mutable.update { if (it.stamp > next.stamp) it else next }
    }

    private suspend fun request(node: String, path: String, data: ByteArray) = withContext(Dispatchers.IO) {
        val task = Wearable.getMessageClient(context).sendRequest(node, "/readalong/$path", data)
        Tasks.await(task, 12, TimeUnit.SECONDS)
    }

    suspend fun outputs(node: String): List<Pair<String, String>> {
        val map = DataMap.fromByteArray(request(node, "outputs", ByteArray(0)))
        return map.getStringArray("names").orEmpty().zip(map.getStringArray("ids").orEmpty())
    }

    suspend fun playOn(node: String, book: String, output: String): Boolean {
        val args = DataMap().apply {
            putString("bookId", book)
            putInt("output", output.toInt())
        }
        return request(node, "playOn", args.toByteArray()).singleOrNull()?.toInt() == 1
    }

    /** Sends a button to the phone: toggle, back, forward, speed, sleep, chapter, book, volume or hello. */
    fun send(command: String, data: String = "") {
        scope.launch(Dispatchers.IO) {
            runCatching {
                val nodes = Tasks.await(Wearable.getNodeClient(context).connectedNodes)
                if (nodes.isEmpty()) mutable.value = mutable.value.copy(connected = false)
                nodes.forEach { node -> Tasks.await(Wearable.getMessageClient(context).sendMessage(node.id, PATH_COMMAND + command, data.toByteArray())) }
            }
        }
    }

    companion object {
        const val PATH_STATE = "/readalong/state"
        const val PATH_COMMAND = "/readalong/command/"
    }
}

internal fun currentFirst(current: Pair<String, String>, books: List<Pair<String, String>>): List<Pair<String, String>> =
    if (current.first.isBlank() || current.second.isBlank()) books
    else listOf(current) + books.filterNot { it.first == current.first }
