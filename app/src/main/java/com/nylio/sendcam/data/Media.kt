package com.nylio.sendcam.data

import android.content.ContentUris
import android.content.ContentValues
import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Matrix
import android.media.MediaCodec
import android.media.MediaExtractor
import android.media.MediaFormat
import android.media.MediaMetadataRetriever
import android.media.MediaMuxer
import android.net.Uri
import android.provider.MediaStore
import android.util.Log
import android.util.LruCache
import androidx.annotation.OptIn
import androidx.core.content.FileProvider
import androidx.media3.common.Effect
import androidx.media3.common.MediaItem
import androidx.media3.common.MimeTypes
import androidx.media3.common.util.UnstableApi
import androidx.media3.common.util.Size
import androidx.media3.effect.Crop
import androidx.media3.effect.MatrixTransformation
import androidx.media3.effect.Presentation
import androidx.media3.transformer.Composition
import androidx.media3.transformer.EditedMediaItem
import androidx.media3.transformer.Effects
import androidx.media3.transformer.ExportException
import androidx.media3.transformer.ExportResult
import androidx.media3.transformer.ProgressHolder
import androidx.media3.transformer.Transformer
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.launch
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import java.io.File
import java.nio.ByteBuffer
import java.time.LocalDateTime
import java.time.ZoneId
import java.time.ZoneOffset
import java.time.format.DateTimeFormatter
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException
import kotlin.math.min
import kotlin.math.roundToInt

private inline fun <T> retriever(block: (MediaMetadataRetriever) -> T): T {
    val r = MediaMetadataRetriever()
    try { return block(r) } finally { r.release() }
}

private val thumbs = object : LruCache<String, Bitmap>(24 * 1024 * 1024) {
    override fun sizeOf(key: String, value: Bitmap) = value.byteCount
}

suspend fun loadThumb(clip: Clip): Bitmap? = withContext(Dispatchers.IO) {
    thumbs[clip.thumb.path] ?: runCatching {
        if (!clip.thumb.exists()) makeThumb(clip.file, clip.trimEndMs - 1000)
        BitmapFactory.decodeFile(clip.thumb.path)
    }.getOrNull()?.also { thumbs.put(clip.thumb.path, it) }
}

/** A picture from near the end of the climb, where the climber is highest. */
fun makeThumb(video: File, atMs: Long) = retriever { r ->
    r.setDataSource(video.path)
    val frame = r.getScaledFrameAtTime(maxOf(0, atMs) * 1000, MediaMetadataRetriever.OPTION_CLOSEST, 360, 640)
    if (frame != null) File(video.parentFile, video.nameWithoutExtension + ".jpg").outputStream().use {
        frame.compress(Bitmap.CompressFormat.JPEG, 85, it)
    }
}

data class VideoInfo(val uri: Uri, val takenAt: Long, val dateKnown: Boolean, val durationMs: Long, val thumb: Bitmap?)

suspend fun readVideo(context: Context, uri: Uri): VideoInfo? = withContext(Dispatchers.IO) {
    runCatching {
        retriever { r ->
            r.setDataSource(context, uri)
            val date = parseVideoDate(r.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DATE)) ?: dateTaken(context, uri)
            val duration = r.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)?.toLong() ?: 0
            val thumb = r.getScaledFrameAtTime(duration * 500, MediaMetadataRetriever.OPTION_CLOSEST_SYNC, 180, 320)
            VideoInfo(uri, date ?: System.currentTimeMillis(), date != null, duration, thumb)
        }
    }.getOrNull()
}

/** Video files store their date in UTC. Editors that drop it leave 1904 or 1970. */
fun parseVideoDate(text: String?): Long? = runCatching {
    LocalDateTime.parse(text!!.take(15), DateTimeFormatter.ofPattern("yyyyMMdd'T'HHmmss"))
        .toInstant(ZoneOffset.UTC).toEpochMilli()
}.getOrNull()?.takeIf { it > 1_000_000_000_000 }

private fun dateTaken(context: Context, uri: Uri): Long? = runCatching {
    context.contentResolver.query(uri, arrayOf(MediaStore.MediaColumns.DATE_TAKEN), null, null, null)?.use {
        if (it.moveToFirst()) it.getLong(0).takeIf { ms -> ms > 1_000_000_000_000 } else null
    }
}.getOrNull()

/** onProgress: from 0 to 1, on another thread. */
suspend fun importVideo(context: Context, video: VideoInfo, sessionId: Long, kind: Kind, onProgress: (Float) -> Unit = {}) = withContext(Dispatchers.IO) {
    val library = Library.get(context)
    val file = File(library.folder, "import_${System.nanoTime()}.mp4")
    try {
        val size = runCatching { context.contentResolver.openAssetFileDescriptor(video.uri, "r")!!.use { it.length } }.getOrDefault(-1)
        context.contentResolver.openInputStream(video.uri)!!.use { input ->
            file.outputStream().use { output ->
                val part = ByteArray(1 shl 18)
                var copied = 0L
                while (true) {
                    val n = input.read(part)
                    if (n < 0) break
                    output.write(part, 0, n)
                    copied += n
                    onProgress(if (size > 0) min(1f, copied.toFloat() / size) else copied / (copied + 5e7f)) // not every app tells the size
                }
            }
        }
        runCatching { makeThumb(file, video.durationMs / 2) }
        library.addClip(sessionId, file, video.takenAt, video.durationMs, 0, video.durationMs, kind, imported = true)
    } catch (e: Exception) {
        file.delete()
        throw e
    }
}

/** Trims the clip, crops it to 4:5 and saves it in the gallery. Returns its address. onProgress: from 0 to 1, on the main thread. */
@OptIn(UnstableApi::class)
suspend fun saveForInstagram(context: Context, clip: Clip, onProgress: (Float) -> Unit = {}): Uri {
    clip.savedUri?.takeIf { !clip.savedOld }?.let { saved ->
        val uri = Uri.parse(saved)
        val exists = withContext(Dispatchers.IO) {
            runCatching { context.contentResolver.openFileDescriptor(uri, "r")!!.close() }.isSuccess
        }
        if (exists) return uri
    }
    val (width, height) = withContext(Dispatchers.IO) { uprightSize(clip.file) }
    val library = Library.get(context)
    val path = if (clip.follows) withContext(Dispatchers.IO) { CropPath.read(clip.path) } else null
    return export(context, clip, if (path != null) followEffects(path, clip.trimStartMs) else cropEffects(width, height, clip.cropCenter), library.albums.value.instagram, INSTAGRAM_NAME, onProgress) {
        library.setSaved(clip.id, it.toString())
    }
}

/** How the names of the copies for Instagram begin, and of the full copies of each kind. */
private const val INSTAGRAM_NAME = "SendCam"
private val Kind.fileName get() = when (this) { Kind.SEND -> "Send"; Kind.GOOD -> "GoodTry"; Kind.ATTEMPT -> "Attempt" }

/**
 * Moves the copies in the old common album to their own albums, also those of deleted clips. Those for which the user chose
 * an album stay. The videos keep their addresses. False if some could not be moved.
 */
internal fun sortCopies(context: Context, albums: Albums): Boolean = runCatching {
    val resolver = context.contentResolver
    val all = MediaStore.Video.Media.EXTERNAL_CONTENT_URI
    val copies = resolver.query(
        all, arrayOf(MediaStore.Video.Media._ID, MediaStore.Video.Media.DISPLAY_NAME), "${MediaStore.Video.Media.RELATIVE_PATH}=?", arrayOf("$OLD_ALBUM/"), null,
    )!!.use { c -> buildList { while (c.moveToNext()) add(c.getLong(0) to c.getString(1)) } }
    copies.map { (id, name) ->
        val album: (Albums) -> String? = if (name.startsWith(INSTAGRAM_NAME + "_")) Albums::instagram else {
            val kind = Kind.entries.find { name.startsWith(it.fileName + "_") } ?: return@map true
            { it.of(kind) }
        }
        val to = album(albums)
        if (to == null || to != album(Albums())) return@map true
        runCatching { resolver.update(ContentUris.withAppendedId(all, id), ContentValues().apply { put(MediaStore.Video.Media.RELATIVE_PATH, to) }, null, null) }
            .onFailure { Log.e("Media", "move $name", it) }.isSuccess
    }.all { it }
}.onFailure { Log.e("Media", "sort copies", it) }.getOrDefault(false)

/**
 * Deletes copies of attempts from the album for attempts: those of the clips that are [gone], and older ones that no clip uses,
 * as their attempt was deleted before. Copies that the user moved to another album stay, and so do all other videos.
 */
internal fun deleteAttemptCopies(context: Context, albums: Albums, gone: Set<String>, used: Set<String>, before: Long) {
    val all = MediaStore.Video.Media.EXTERNAL_CONTENT_URI
    fun ids(uris: Set<String>) = uris.mapTo(mutableSetOf()) { ContentUris.parseId(Uri.parse(it)) }
    setOfNotNull(albums.attempts, ATTEMPTS_ALBUM).forEach { album ->
        runCatching {
            val goneIds = ids(gone)
            val usedIds = ids(used)
            context.contentResolver.query(
                all, arrayOf(MediaStore.Video.Media._ID, MediaStore.Video.Media.DISPLAY_NAME, MediaStore.Video.Media.DATE_ADDED),
                "${MediaStore.Video.Media.RELATIVE_PATH}=?", arrayOf("$album/"), null,
            )!!.use { c ->
                buildList {
                    while (c.moveToNext()) {
                        val id = c.getLong(0)
                        val old = id !in usedIds && c.getLong(2) * 1000 <= before
                        if (c.getString(1).startsWith(Kind.ATTEMPT.fileName + "_") && (id in goneIds || old)) add(id)
                    }
                }
            }.forEach { id ->
                runCatching { context.contentResolver.delete(ContentUris.withAppendedId(all, id), null, null) }.onFailure { Log.e("Media", "delete copy $id", it) }
            }
        }.onFailure { Log.e("Media", "delete copies", it) }
    }
}

/** Makes, replaces or removes the full copy of a clip in the gallery, as the settings and the clip ask for now. */
internal suspend fun updateCopy(
    context: Context, library: Library, clip: Clip,
    export: suspend (Context, Clip, String, suspend (Uri) -> Unit) -> Unit =
        { c, it, folder, done -> export(c, it, emptyList(), folder, it.kind.fileName, null, done) },
) {
    val album = library.albums.value.of(clip.kind)
    val old = clip.copyUri?.let(Uri::parse)
    suspend fun remove(uri: Uri) = withContext(Dispatchers.IO) { runCatching { context.contentResolver.delete(uri, null, null) } }
    if (album == null) {
        if (library.setCopied(clip, null) && old != null) remove(old)
        return
    }
    if (clip.copyPending == REFRESH_COPY && (old == null || !withContext(Dispatchers.IO) { inGallery(context, old) })) {
        library.setCopied(clip, clip.copyUri) // the user removed the copy, so it stays away
        return
    }
    export(context, clip, album) { new ->
        // The old copy goes only when the new one is complete
        if (library.setCopied(clip, new.toString())) old?.let { remove(it) } else remove(new)
    }
}

/** The copy in the gallery, if it shows the clip as it is now. It can be shared right away. */
internal suspend fun sharedCopy(context: Context, clip: Clip): Uri? = withContext(Dispatchers.IO) {
    clip.copyUri?.takeIf { clip.copyPending == NO_COPY }?.let(Uri::parse)?.takeIf { uri -> runCatching { inGallery(context, uri) }.getOrDefault(false) }
}

/** The address of [fileToShare], with which another app can read it. */
internal suspend fun videoToShare(context: Context, clip: Clip, onProgress: (Float) -> Unit = {}): Uri =
    FileProvider.getUriForFile(context, "${context.packageName}.share", fileToShare(context, clip) { render(context, clip, emptyList(), it, onProgress) })

/**
 * The trimmed clip as a file for other apps, with the whole picture. It stays out of the gallery, and until
 * the next day it can be shared again without waiting.
 */
internal suspend fun fileToShare(context: Context, clip: Clip, render: suspend (File) -> Unit): File = withContext(Dispatchers.IO) {
    val all = File(context.cacheDir, "share")
    all.listFiles()?.filter { System.currentTimeMillis() - it.lastModified() > DAY_MS }?.forEach { it.deleteRecursively() }
    val folder = File(all, "${clip.file.nameWithoutExtension}_${clip.trimStartMs}_${clip.trimEndMs}${if (clip.muted) "_muted" else ""}")
    val file = File(folder, fileName(clip, clip.kind.fileName))
    if (!file.exists()) {
        folder.mkdirs()
        val part = File(folder, "part")
        try {
            render(part)
            check(part.renameTo(file)) { "not renamed" }
        } finally { part.delete() }
    }
    file
}

private const val DAY_MS = 24 * 3_600_000L

private fun inGallery(context: Context, uri: Uri) =
    context.contentResolver.query(uri, arrayOf(MediaStore.MediaColumns._ID), null, null, null)?.use { it.moveToFirst() } == true

/** From the moment the video is in the gallery until [done] has run it can't be cancelled, so none is left behind. */
@OptIn(UnstableApi::class)
private suspend fun export(context: Context, clip: Clip, effects: List<Effect>, album: String, name: String, onProgress: ((Float) -> Unit)?, done: suspend (Uri) -> Unit): Uri {
    val out = File(context.cacheDir, "export_${name}_${clip.id}.mp4")
    try {
        render(context, clip, effects, out, onProgress)
        return withContext(NonCancellable + Dispatchers.IO) { addToGallery(context, clip, out, album, name).also { done(it) } }
    } finally {
        out.delete()
    }
}

/** Writes the trimmed clip to a new file. */
@OptIn(UnstableApi::class)
private suspend fun render(context: Context, clip: Clip, effects: List<Effect>, out: File, onProgress: ((Float) -> Unit)?) = withContext(Dispatchers.Main) {
    var running: Transformer? = null
    val watch = onProgress?.let {
        launch {
            val part = ProgressHolder()
            val whole = clip.durationMs.toFloat() / (clip.trimEndMs - clip.trimStartMs).coerceAtLeast(1) // media3 counts from the whole file, not from the trim
            while (true) { delay(100); if (running?.getProgress(part) == Transformer.PROGRESS_STATE_AVAILABLE) it(min(1f, part.progress / 100f * whole)) }
        }
    }
    transform(context, clip, out, effects) { running = it }
    watch?.cancel()
    Unit
}

/** A shorter file. The chosen part begins at startMs, as a video can only begin with a key picture just before it. */
class Cut(val startMs: Long, val durationMs: Long)

/** Copies one part of a video to a new file, without loss of quality. Throws if anything is wrong with the new file. */
fun cutVideo(from: File, to: File, startMs: Long, endMs: Long): Cut {
    val source = MediaExtractor()
    var muxer: MediaMuxer? = null
    val base: Long
    try {
        source.setDataSource(from.path)
        val formats = (0 until source.trackCount).associateWith { source.getTrackFormat(it) }
        fun track(kind: String) = formats.entries.firstOrNull { it.value.getString(MediaFormat.KEY_MIME)!!.startsWith(kind) }?.key
        val video = track("video/")!!
        source.selectTrack(video)
        source.seekTo(startMs * 1000, MediaExtractor.SEEK_TO_PREVIOUS_SYNC)
        base = source.sampleTime
        check(base in 0..startMs * 1000) { "no key picture before $startMs ms, but at $base us" }
        val tracks = listOfNotNull(video, track("audio/"))
        muxer = MediaMuxer(to.path, MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4)
        muxer.setOrientationHint(formats[video]!!.getInteger(MediaFormat.KEY_ROTATION, 0))
        val out = tracks.associateWith { muxer.addTrack(formats[it]!!) }
        muxer.start()
        tracks.drop(1).forEach(source::selectTrack)
        source.seekTo(base, MediaExtractor.SEEK_TO_PREVIOUS_SYNC)
        var data = ByteBuffer.allocate(4 * 1024 * 1024)
        val info = MediaCodec.BufferInfo()
        while (source.sampleTime.let { it >= 0 && it <= endMs * 1000 + 200_000 }) { // a little more: pictures can be stored out of order
            if (source.sampleSize > data.capacity()) data = ByteBuffer.allocate(source.sampleSize.toInt())
            val size = source.readSampleData(data, 0)
            if (source.sampleTime >= base) {
                val key = source.sampleFlags and MediaExtractor.SAMPLE_FLAG_SYNC != 0
                info.set(0, size, source.sampleTime - base, if (key) MediaCodec.BUFFER_FLAG_KEY_FRAME else 0)
                muxer.writeSampleData(out[source.sampleTrackIndex]!!, data, info)
            }
            source.advance()
        }
        muxer.stop()
    } finally {
        source.release()
        runCatching { muxer?.release() }
    }
    val start = startMs - base / 1000
    return retriever { r ->
        r.setDataSource(to.path)
        val length = r.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)!!.toLong()
        check(length >= start + (endMs - startMs) - 300) { "only $length ms were written" }
        for (at in listOf(start, length - 300)) checkNotNull(r.getScaledFrameAtTime(maxOf(0, at) * 1000, MediaMetadataRetriever.OPTION_CLOSEST, 135, 240)) { "no picture at $at ms" }
        Cut(start, length)
    }
}

/** Up to [count] small pictures spread over the video, one after the other. */
fun frames(clip: Clip, count: Int): Flow<Bitmap> = flow {
    retriever { r ->
        r.setDataSource(clip.file.path)
        for (i in 0 until count) {
            val at = clip.durationMs * 1000 * (2 * i + 1) / (2 * count)
            emit(r.getScaledFrameAtTime(at, MediaMetadataRetriever.OPTION_CLOSEST_SYNC, 135, 240) ?: break)
        }
    }
}.flowOn(Dispatchers.IO)

private fun uprightSize(file: File): Pair<Int, Int> = retriever { r ->
    r.setDataSource(file.path)
    fun int(key: Int) = r.extractMetadata(key)?.toInt() ?: 0
    val w = int(MediaMetadataRetriever.METADATA_KEY_VIDEO_WIDTH)
    val h = int(MediaMetadataRetriever.METADATA_KEY_VIDEO_HEIGHT)
    if (int(MediaMetadataRetriever.METADATA_KEY_VIDEO_ROTATION) % 180 == 90) h to w else w to h
}

@OptIn(UnstableApi::class)
private fun cropEffects(width: Int, height: Int, center: Float): List<Effect> {
    val target = 4f / 5f
    val aspect = width.toFloat() / height
    val crop = if (aspect <= target) {
        val part = aspect / target // share of the height that is kept
        val top = (center - part / 2).coerceIn(0f, 1f - part)
        Crop(-1f, 1f, 1f - 2f * (top + part), 1f - 2f * top)
    } else {
        val part = target / aspect
        Crop(-part, part, -1f, 1f)
    }
    return listOf(crop, Presentation.createForWidthAndHeight(1080, 1350, Presentation.LAYOUT_SCALE_TO_FIT_WITH_CROP))
}

/** Moves the crop along the path. The export counts the time from the start of the trim. */
@OptIn(UnstableApi::class)
internal class FollowCrop(private val path: CropPath, private val fromMs: Long) : MatrixTransformation {
    override fun configure(inputWidth: Int, inputHeight: Int) = Size((inputWidth * path.width).roundToInt(), (inputHeight * path.height).roundToInt())

    /** The picture goes from -1 to 1 in both directions, y up. */
    override fun getMatrix(presentationTimeUs: Long) = path.at(fromMs + presentationTimeUs / 1000).let { middle ->
        Matrix().apply {
            postTranslate(1 - 2 * middle.x, 2 * middle.y - 1)
            postScale(1 / path.width, 1 / path.height)
        }
    }
}

@OptIn(UnstableApi::class)
private fun followEffects(path: CropPath, fromMs: Long): List<Effect> =
    listOf(FollowCrop(path, fromMs), Presentation.createForWidthAndHeight(1080, 1350, Presentation.LAYOUT_SCALE_TO_FIT_WITH_CROP))

@OptIn(UnstableApi::class)
private suspend fun transform(context: Context, clip: Clip, out: File, effects: List<Effect>, onStart: (Transformer) -> Unit) =
    suspendCancellableCoroutine { done ->
        val item = MediaItem.Builder().setUri(Uri.fromFile(clip.file)).setClippingConfiguration(
            MediaItem.ClippingConfiguration.Builder().setStartPositionMs(clip.trimStartMs).setEndPositionMs(clip.trimEndMs).build(),
        ).build()
        val transformer = Transformer.Builder(context)
            .setVideoMimeType(MimeTypes.VIDEO_H264)
            .addListener(object : Transformer.Listener {
                override fun onCompleted(composition: Composition, result: ExportResult) = done.resume(Unit)
                override fun onError(composition: Composition, result: ExportResult, e: ExportException) =
                    done.resumeWithException(e)
            })
            .build()
        transformer.start(EditedMediaItem.Builder(item).setEffects(Effects(emptyList(), effects)).setRemoveAudio(clip.muted).build(), out.path)
        onStart(transformer)
        done.invokeOnCancellation {
            android.os.Handler(android.os.Looper.getMainLooper()).post { transformer.cancel() }
        }
    }

private fun fileName(clip: Clip, name: String) = "${name}_" +
    LocalDateTime.ofInstant(java.time.Instant.ofEpochMilli(clip.takenAt), ZoneId.systemDefault()).format(DateTimeFormatter.ofPattern("yyyyMMdd_HHmmss")) + ".mp4"

private fun addToGallery(context: Context, clip: Clip, file: File, album: String, name: String): Uri {
    val values = ContentValues().apply {
        put(MediaStore.Video.Media.DISPLAY_NAME, fileName(clip, name))
        put(MediaStore.Video.Media.MIME_TYPE, "video/mp4")
        put(MediaStore.Video.Media.RELATIVE_PATH, album)
        put(MediaStore.Video.Media.DATE_TAKEN, clip.takenAt)
        put(MediaStore.Video.Media.IS_PENDING, 1)
    }
    val resolver = context.contentResolver
    val uri = resolver.insert(MediaStore.Video.Media.EXTERNAL_CONTENT_URI, values)!!
    try {
        resolver.openOutputStream(uri)!!.use { o -> file.inputStream().use { it.copyTo(o) } }
        resolver.update(uri, ContentValues().apply { put(MediaStore.Video.Media.IS_PENDING, 0) }, null, null)
    } catch (e: Exception) {
        resolver.delete(uri, null, null)
        throw e
    }
    return uri
}
