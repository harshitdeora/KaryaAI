package app.karyaai.phone

import android.Manifest
import android.content.ContentUris
import android.content.Context
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.net.Uri
import android.os.BatteryManager
import android.os.Build
import android.os.PowerManager
import android.provider.MediaStore
import android.util.Log
import android.util.Size
import app.karyaai.Prefs
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.flow.updateAndGet
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withTimeoutOrNull
import java.io.File
import java.io.IOException
import java.nio.ByteBuffer
import java.time.DayOfWeek
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.format.DateTimeParseException
import java.time.temporal.TemporalAdjusters
import java.util.concurrent.atomic.AtomicInteger

data class Photo(val id: Long, val takenAt: Long, val fromCamera: Boolean = true) {
    val uri: Uri get() = ContentUris.withAppendedId(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, id)
    val day: LocalDate get() = Instant.ofEpochMilli(takenAt).atZone(ZoneId.systemDefault()).toLocalDate()
}

/** What to look for. [about] is empty if only the date matters: then the newest photos are meant. */
data class PhotoQuery(val about: String, val from: LocalDate? = null, val to: LocalDate? = null, val oldestFirst: Boolean = false) {
    fun covers(day: LocalDate) = (from == null || day >= from) && (to == null || day <= to)

    /** For a search by date alone. Photos the user took come before pictures that were saved, such as screenshots. */
    fun inOrder(photos: List<Photo>): List<Photo> {
        val byTime = if (oldestFirst) photos.sortedBy { it.takenAt } else photos.sortedByDescending { it.takenAt }
        val taken = byTime.filter { it.fromCamera }
        // "My latest photo" is one they took.
        return if (from == null && to == null && taken.isNotEmpty()) taken else taken + byTime.filterNot { it.fromCamera }
    }

    companion object {
        private val NO_WORDS = setOf("any", "latest", "photo", "a photo")

        /** Days come as a date, as a weekday, or as "any" where the user said nothing. */
        fun of(about: String, from: String, to: String, order: String = "", today: LocalDate = LocalDate.now()): PhotoQuery {
            val first = date(from, today)
            val last = date(to, today)
            val swapped = first != null && last != null && first > last
            return PhotoQuery(about.trim().takeUnless { it.lowercase() in NO_WORDS }.orEmpty(), if (swapped) last else first, if (swapped) first else last, order == "oldest")
        }

        private fun date(text: String, today: LocalDate): LocalDate? {
            val weekday = DayOfWeek.entries.find { it.name.equals(text.trim(), ignoreCase = true) }
            if (weekday != null) return today.with(TemporalAdjusters.previous(weekday))
            return try {
                LocalDate.parse(text.trim())
            } catch (e: DateTimeParseException) {
                null
            }
        }
    }
}

data class Ready(val done: Int, val total: Int)

data class PhotoSearch(val query: String = "", val done: Int = 0, val total: Int = 0, val results: List<Photo> = emptyList(), val searching: Boolean = false)

/**
 * Finds photos from a description. Everything happens on this phone. Each photo is looked at once,
 * and what the model made of it is kept in the app's own storage.
 */
class PhotoFinder(private val context: Context, private val prefs: Prefs) {
    private val _state = MutableStateFlow(PhotoSearch())
    val state: StateFlow<PhotoSearch> = _state
    private val _ready = MutableStateFlow<Ready?>(null)

    /** How far getting the photos ready is, or null when it is not going on. */
    val ready: StateFlow<Ready?> = _ready
    private val file = File(context.filesDir, "photo_index")
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    @Volatile private var running: Deferred<Unit>? = null

    init {
        // An earlier version kept descriptions made by a server.
        File(context.filesDir, "photo_notes.json").delete()
    }

    val allowed: Boolean
        get() = permissions.any { context.checkSelfPermission(it) == PackageManager.PERMISSION_GRANTED }

    /** The user let us see only the photos they picked. */
    val onlySome: Boolean
        get() = allowed && context.checkSelfPermission(permissions.first()) != PackageManager.PERMISSION_GRANTED

    /**
     * Looking at every photo for the first time takes minutes. So this returns what it has after [patienceMs], as soon
     * as there is something, and goes on in the background: [state] has the rest.
     */
    suspend fun find(query: PhotoQuery, patienceMs: Long): List<Photo> {
        running?.cancelAndJoin()
        _state.value = PhotoSearch(query.about, searching = true)
        val search = scope.async {
            try {
                search(query)
            } finally {
                _state.update { it.copy(searching = false) }
            }
        }
        running = search
        // A search may have looked at one day only. Go on with the rest.
        search.invokeOnCompletion { problem -> if (problem == null) prepare() }
        try {
            if (withTimeoutOrNull(patienceMs) { search.await() } == null) {
                state.first { it.results.isNotEmpty() || !it.searching }
                if (!state.value.searching) search.await()
            }
        } catch (e: CancellationException) {
            search.cancel() // the user stopped it
            throw e
        }
        return state.value.results
    }

    suspend fun forget() {
        running?.cancelAndJoin()
        file.delete()
        _state.value = PhotoSearch()
    }

    /**
     * Look at new photos ahead of time, so that the user does not have to wait when they ask. A search takes over
     * from it. Returns the work, or null if there is none to do now.
     */
    fun prepare(fullPower: Boolean = false): Job? {
        running?.takeIf { it.isActive }?.let { return it }
        val saving = context.getSystemService(PowerManager::class.java).isPowerSaveMode
        if (!allowed || saving || (prefs.onlyInUse.value && !open)) return null
        val charging = context.getSystemService(BatteryManager::class.java).isCharging
        return scope.async {
            val index = load()
            val missing = toLookAt(photos(PhotoQuery("")).take(MAX_PHOTOS), index)
            if (missing.isEmpty()) return@async
            if (!fullPower && !prefs.onlyInUse.value) PhotoJob.schedule(context)
            _ready.value = Ready(index.size, index.size + missing.size)
            try {
                PhotoModel(context).use { model ->
                    lookAt(missing, model, index, if (fullPower || charging) MOST else MOST.coerceAtMost(4)) { _ready.update { it?.copy(done = it.done + 1) } }
                }
            } finally {
                _ready.value = null
            }
        }.also { running = it }
    }

    fun pause() {
        running?.cancel()
    }

    /** Our own screen is open. */
    @Volatile private var open = false

    fun come() {
        open = true
        prepare()
    }

    /** The user has left our screen. A search they asked for goes on, but getting ready does not. */
    fun leave() {
        open = false
        if (prefs.onlyInUse.value && _ready.value != null) pause()
    }

    /** What the user took comes first: they ask for that most. Then screenshots and saved pictures. Newest first. */
    private fun toLookAt(photos: List<Photo>, index: Map<Long, FloatArray>) = photos.filter { it.id !in index }.sortedByDescending { it.fromCamera }

    private suspend fun search(query: PhotoQuery) {
        val photos = photos(query)
        if (query.about.isEmpty()) return show(query.inOrder(photos).take(MAX_BY_DATE))
        if (photos.isEmpty()) return
        val start = System.nanoTime()
        val index = load()
        val missing = toLookAt(photos, index)
        PhotoModel(context).use { model ->
            val wanted = model.read(query.about)
            val scores = HashMap<Photo, Double>()
            fun score(photo: Photo) = index[photo.id]?.let { v -> scores[photo] = dot(v, wanted) }
            fun showBest() = show(best(scores).let { found -> if (query.oldestFirst) found.sortedBy { it.takenAt } else found })
            photos.forEach(::score)
            _state.update { it.copy(total = missing.size) }
            showBest()
            lookAt(missing, model, index, MOST) { photo ->
                score(photo)
                val done = _state.updateAndGet { it.copy(done = it.done + 1) }.done
                if (done % 25 == 0) showBest()
            }
            showBest()
        }
        // Only counts and times. Never what was searched for or found.
        Log.i("KaryaPhotos", "looked at ${missing.size} new of ${photos.size} photos in ${(System.nanoTime() - start) / 1_000_000} ms, ${state.value.results.size} found")
    }

    /** Several photos at once, one on each core: much faster than all cores on one photo. [seen] is called for one at a time. */
    private suspend fun lookAt(photos: List<Photo>, model: PhotoModel, index: MutableMap<Long, FloatArray>, workers: Int, seen: (Photo) -> Unit) {
        val next = AtomicInteger()
        val lock = Mutex()
        var done = 0
        try {
            coroutineScope {
                repeat(workers) {
                    launch {
                        while (true) {
                            ensureActive()
                            val photo = photos.getOrNull(next.getAndIncrement()) ?: break
                            val numbers = thumbnail(photo)?.let(model::look)
                            lock.withLock {
                                if (numbers != null) index[photo.id] = numbers
                                seen(photo)
                                if (++done % 500 == 0) save(index)
                            }
                        }
                    }
                }
            }
        } finally {
            // Also after Stop, so that the next search goes on from here.
            if (done > 0) save(index)
        }
    }

    private fun dot(a: FloatArray, b: FloatArray): Double {
        var sum = 0f
        for (i in a.indices) sum += a[i] * b[i]
        return sum.toDouble()
    }

    private fun show(photos: List<Photo>) = _state.update { it.copy(results = photos) }

    /** Newest first, from every folder. */
    private fun photos(query: PhotoQuery): List<Photo> {
        val columns = arrayOf(
            MediaStore.Images.Media._ID, MediaStore.Images.Media.DATE_TAKEN, MediaStore.Images.Media.DATE_ADDED, MediaStore.Images.Media.BUCKET_DISPLAY_NAME,
        )
        val found = mutableListOf<Photo>()
        context.contentResolver.query(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, columns, null, null, "${MediaStore.Images.Media.DATE_ADDED} DESC")?.use { c ->
            while (c.moveToNext()) {
                val photo = Photo(c.getLong(0), c.getLong(1).takeIf { it > 0 } ?: (c.getLong(2) * 1000), c.getString(3) == "Camera")
                if (query.covers(photo.day)) found += photo
            }
        }
        return if (query.about.isEmpty()) found else found.take(MAX_PHOTOS)
    }

    private fun thumbnail(photo: Photo): Bitmap? = try {
        if (Build.VERSION.SDK_INT >= 29) {
            context.contentResolver.loadThumbnail(photo.uri, Size(512, 512), null)
        } else {
            @Suppress("DEPRECATION")
            MediaStore.Images.Thumbnails.getThumbnail(context.contentResolver, photo.id, MediaStore.Images.Thumbnails.MINI_KIND, null)
        }
    } catch (e: IOException) { // deleted, or not really an image
        null
    }

    // The file: how many photos, then for each its ID, how many numbers, and the numbers.
    private fun load(): MutableMap<Long, FloatArray> {
        val index = HashMap<Long, FloatArray>()
        try {
            if (file.exists()) {
                val bytes = ByteBuffer.wrap(file.readBytes())
                repeat(bytes.getInt()) {
                    val id = bytes.getLong()
                    val numbers = FloatArray(bytes.getInt())
                    bytes.asFloatBuffer().get(numbers)
                    bytes.position(bytes.position() + numbers.size * Float.SIZE_BYTES)
                    index[id] = numbers
                }
            }
        } catch (e: Exception) {
            index.clear() // a damaged file only means looking at the photos again
        }
        return index
    }

    private fun save(index: Map<Long, FloatArray>) {
        val bytes = ByteBuffer.allocate(Int.SIZE_BYTES + index.values.sumOf { Long.SIZE_BYTES + Int.SIZE_BYTES + it.size * Float.SIZE_BYTES })
        bytes.putInt(index.size)
        for ((id, numbers) in index) {
            bytes.putLong(id).putInt(numbers.size)
            numbers.forEach(bytes::putFloat)
        }
        // Not straight into the file: Android may end the app halfway.
        val fresh = File(file.path + ".new")
        fresh.writeBytes(bytes.array())
        fresh.renameTo(file)
    }

    companion object {
        private const val MAX_PHOTOS = 5000
        private const val MAX_RESULTS = 12
        private const val MAX_BY_DATE = 60
        private val MOST = (Runtime.getRuntime().availableProcessors() - 2).coerceAtLeast(1)

        // Chosen on the test searches in server/evals/photos.py, which must use the same two numbers.
        private const val MATCH = 0.05
        private const val NEAR_BEST = 0.6

        /** The photos that fit, best first: well enough, and not far behind the best one. */
        fun <T> best(scores: Map<T, Double>): List<T> {
            val top = scores.values.maxOrNull() ?: return emptyList()
            return scores.entries.filter { it.value >= maxOf(MATCH, top * NEAR_BEST) }.sortedByDescending { it.value }.take(MAX_RESULTS).map { it.key }
        }

        val permissions: Array<String> = when {
            Build.VERSION.SDK_INT >= 34 ->
                arrayOf(Manifest.permission.READ_MEDIA_IMAGES, Manifest.permission.READ_MEDIA_VISUAL_USER_SELECTED)
            Build.VERSION.SDK_INT >= 33 -> arrayOf(Manifest.permission.READ_MEDIA_IMAGES)
            else -> arrayOf(Manifest.permission.READ_EXTERNAL_STORAGE)
        }
    }
}
