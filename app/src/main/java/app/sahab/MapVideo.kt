package app.sahab

import android.content.ContentProvider
import android.content.ContentValues
import android.database.Cursor
import android.database.MatrixCursor
import android.graphics.Bitmap
import android.media.MediaCodec
import android.media.MediaCodecInfo
import android.media.MediaFormat
import android.media.MediaMuxer
import android.net.Uri
import android.os.ParcelFileDescriptor
import android.provider.OpenableColumns
import android.view.Surface
import java.io.File
import java.io.FileNotFoundException

/** Turns the map, drawn frame by frame, into an MP4 that WhatsApp and other apps can take. */
class VideoRecorder(private val file: File, val width: Int, val height: Int) {
    private val codec = MediaCodec.createEncoderByType(MediaFormat.MIMETYPE_VIDEO_AVC)
    private val muxer: MediaMuxer
    private val surface: Surface
    private var track = -1
    @Volatile private var stop = false
    @Volatile private var failed = false
    private val drainer: Thread

    init {
        val fmt = MediaFormat.createVideoFormat(MediaFormat.MIMETYPE_VIDEO_AVC, width, height)
        fmt.setInteger(MediaFormat.KEY_COLOR_FORMAT, MediaCodecInfo.CodecCapabilities.COLOR_FormatSurface)
        fmt.setInteger(MediaFormat.KEY_BIT_RATE, 2_500_000)
        fmt.setInteger(MediaFormat.KEY_FRAME_RATE, FPS)
        fmt.setInteger(MediaFormat.KEY_I_FRAME_INTERVAL, 1)
        codec.configure(fmt, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE)
        surface = codec.createInputSurface()
        codec.start()
        muxer = MediaMuxer(file.path, MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4)
        drainer = Thread { try { drain() } catch (e: Throwable) { failed = true } }
        drainer.start()
    }

    /** Called at the video's own pace: each frame gets the time it is sent. */
    fun frame(b: Bitmap) {
        val c = surface.lockHardwareCanvas()
        try { c.drawBitmap(b, 0f, 0f, null) } finally { surface.unlockCanvasAndPost(c) }
    }

    private fun drain() {
        val info = MediaCodec.BufferInfo()
        while (true) {
            val i = codec.dequeueOutputBuffer(info, 10_000)
            if (i == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED) {
                track = muxer.addTrack(codec.outputFormat); muxer.start()
            } else if (i >= 0) {
                val buf = codec.getOutputBuffer(i)
                if (info.flags and MediaCodec.BUFFER_FLAG_CODEC_CONFIG != 0) info.size = 0
                if (buf != null && info.size > 0 && track >= 0) {
                    buf.position(info.offset); buf.limit(info.offset + info.size)
                    muxer.writeSampleData(track, buf, info)
                }
                codec.releaseOutputBuffer(i, false)
                if (info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM != 0) return
            } else if (stop) return
        }
    }

    /** Ends the video. Runs off the main thread; true when the file is ready to send. */
    fun finish(keep: Boolean): Boolean {
        try { codec.signalEndOfInputStream() } catch (e: Throwable) { failed = true }
        drainer.join(6000)
        stop = true; drainer.join(1000)
        try { codec.stop() } catch (e: Throwable) {}
        codec.release(); surface.release()
        try { if (track >= 0) muxer.stop() } catch (e: Throwable) { failed = true }
        try { muxer.release() } catch (e: Throwable) {}
        val ok = keep && !failed && track >= 0 && file.length() > 0
        if (!ok) file.delete()
        return ok
    }

    companion object {
        const val FPS = 30
        const val WIDTH = 720
    }
}

/** Lets the share sheet read the finished video, and the installer the downloaded update, from this app's cache. */
class ShareProvider : ContentProvider() {
    override fun onCreate() = true

    private fun file(uri: Uri): File? {
        val name = uri.lastPathSegment ?: return null
        if (name.contains('/') || name.startsWith(".")) return null
        val f = File(File(context!!.cacheDir, "share"), name)
        return f.takeIf { it.isFile }
    }

    override fun openFile(uri: Uri, mode: String): ParcelFileDescriptor {
        val f = file(uri) ?: throw FileNotFoundException()
        return ParcelFileDescriptor.open(f, ParcelFileDescriptor.MODE_READ_ONLY)
    }

    override fun getType(uri: Uri): String =
        if (uri.lastPathSegment?.endsWith(".apk") == true) "application/vnd.android.package-archive" else "video/mp4"

    override fun query(uri: Uri, projection: Array<String>?, selection: String?, selectionArgs: Array<String>?, sortOrder: String?): Cursor? {
        val f = file(uri) ?: return null
        val cols = projection ?: arrayOf(OpenableColumns.DISPLAY_NAME, OpenableColumns.SIZE)
        val c = MatrixCursor(cols)
        c.addRow(cols.map<String, Any?> { when (it) { OpenableColumns.DISPLAY_NAME -> f.name; OpenableColumns.SIZE -> f.length(); else -> null } }.toTypedArray())
        return c
    }

    override fun insert(uri: Uri, values: ContentValues?): Uri? = null
    override fun delete(uri: Uri, selection: String?, selectionArgs: Array<String>?) = 0
    override fun update(uri: Uri, values: ContentValues?, selection: String?, selectionArgs: Array<String>?) = 0
}
