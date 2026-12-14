package com.example.audiograbber

import android.app.*
import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.media.*
import android.media.projection.MediaProjection
import android.media.projection.MediaProjectionManager
import android.os.*
import android.provider.MediaStore
import androidx.core.app.NotificationCompat
import androidx.core.app.ServiceCompat
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.io.RandomAccessFile
import java.nio.ByteBuffer

class RecordService : Service() {

    companion object {
        const val ACTION_STOP = "com.example.audiograbber.STOP"
        const val ACTION_STATE = "com.example.audiograbber.STATE"
        const val EXTRA_FORMAT = "FORMAT"
        @Volatile var isRunning = false; private set
    }

    private var projection: MediaProjection? = null
    private var recorder: AudioRecord? = null
    @Volatile private var recording = false
    private var thread: Thread? = null

    override fun onBind(i: Intent?) = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == ACTION_STOP) { stopAll(); stopSelf(); return START_NOT_STICKY }

        val rc = intent?.getIntExtra("RESULT_CODE", Activity.RESULT_CANCELED) ?: return START_NOT_STICKY
        val data: Intent? = if (Build.VERSION.SDK_INT >= 33)
            intent.getParcelableExtra("DATA", Intent::class.java)
        else @Suppress("DEPRECATION") intent.getParcelableExtra("DATA")

        if (data != null && rc == Activity.RESULT_OK && !recording) {
            val fmt = intent.getStringExtra(EXTRA_FORMAT) ?: "m4a"
            startFg()
            startCapture(rc, data, fmt)
        }
        return START_NOT_STICKY
    }

    private fun startFg() {
        val ch = "ch_audio"
        val nm = getSystemService(NotificationManager::class.java)
        if (Build.VERSION.SDK_INT >= 26)
            nm.createNotificationChannel(NotificationChannel(ch, "Capture", NotificationManager.IMPORTANCE_LOW))

        val stop = PendingIntent.getService(this, 0,
            Intent(this, RecordService::class.java).apply { action = ACTION_STOP },
            PendingIntent.FLAG_IMMUTABLE)

        val n = NotificationCompat.Builder(this, ch)
            .setContentTitle("Запись звука")
            .setContentText("M4A / WAV → Downloads")
            .setSmallIcon(android.R.drawable.ic_btn_speak_now)
            .addAction(android.R.drawable.ic_menu_close_clear_cancel, "Стоп", stop)
            .setOngoing(true).build()

        ServiceCompat.startForeground(this, 1, n,
            if (Build.VERSION.SDK_INT >= 29) ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PROJECTION else 0)
    }

    private fun startCapture(rc: Int, data: Intent, fmt: String) {
        if (Build.VERSION.SDK_INT < 29) { stopSelf(); return }

        projection = (getSystemService(MEDIA_PROJECTION_SERVICE) as MediaProjectionManager)
            .getMediaProjection(rc, data)

        val cfg = AudioPlaybackCaptureConfiguration.Builder(projection!!)
            .addMatchingUsage(AudioAttributes.USAGE_MEDIA)
            .addMatchingUsage(AudioAttributes.USAGE_GAME)
            .addMatchingUsage(AudioAttributes.USAGE_UNKNOWN)
            .build()

        val sr = 44100; val ch = 2
        val buf = maxOf(AudioRecord.getMinBufferSize(sr, AudioFormat.CHANNEL_IN_STEREO,
            AudioFormat.ENCODING_PCM_16BIT) * 2, 8192)

        recorder = AudioRecord.Builder()
            .setAudioPlaybackCaptureConfig(cfg)
            .setAudioFormat(AudioFormat.Builder()
                .setSampleRate(sr).setChannelMask(AudioFormat.CHANNEL_IN_STEREO)
                .setEncoding(AudioFormat.ENCODING_PCM_16BIT).build())
            .setBufferSizeInBytes(buf).build()

        val tmp = File(cacheDir, "tmp_${System.currentTimeMillis()}.$fmt")
        recording = true; isRunning = true; broadcast()
        recorder!!.startRecording()

        thread = Thread {
            if (fmt == "wav") writeWav(tmp, buf, sr, ch) else writeM4a(tmp, buf, sr, ch)
            saveToDownloads(tmp, fmt)
            tmp.delete()
        }.also { it.start() }
    }

    private fun writeWav(file: File, buf: Int, sr: Int, ch: Int) {
        val data = ByteArray(buf)
        val fos = FileOutputStream(file)
        fos.write(ByteArray(44))
        var total = 0L
        while (recording) {
            val r = recorder?.read(data, 0, buf) ?: 0
            if (r > 0) { fos.write(data, 0, r); total += r }
        }
        fos.close()
        patchWavHeader(file, total, sr, ch)
    }

    private fun patchWavHeader(f: File, audioLen: Long, sr: Int, ch: Int) {
        val h = ByteArray(44)
        val dLen = audioLen + 36; val br = sr * ch * 2
        "RIFF".toByteArray().copyInto(h, 0)
        intToBytes(dLen.toInt()).copyInto(h, 4)
        "WAVEfmt ".toByteArray().copyInto(h, 8)
        intToBytes(16).copyInto(h, 16)
        shortToBytes(1).copyInto(h, 20)
        shortToBytes(ch).copyInto(h, 22)
        intToBytes(sr).copyInto(h, 24)
        intToBytes(br).copyInto(h, 28)
        shortToBytes(ch * 2).copyInto(h, 32)
        shortToBytes(16).copyInto(h, 34)
        "data".toByteArray().copyInto(h, 36)
        intToBytes(audioLen.toInt()).copyInto(h, 40)
        RandomAccessFile(f, "rw").use { it.write(h) }
    }

    private fun writeM4a(file: File, buf: Int, sr: Int, ch: Int) {
        val fmt = MediaFormat.createAudioFormat(MediaFormat.MIMETYPE_AUDIO_AAC, sr, ch).apply {
            setInteger(MediaFormat.KEY_AAC_PROFILE, MediaCodecInfo.CodecProfileLevel.AACObjectLC)
            setInteger(MediaFormat.KEY_BIT_RATE, 192_000)
            setInteger(MediaFormat.KEY_MAX_INPUT_SIZE, buf)
        }
        val codec = MediaCodec.createEncoderByType(MediaFormat.MIMETYPE_AUDIO_AAC)
        codec.configure(fmt, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE)
        codec.start()

        val muxer = MediaMuxer(file.absolutePath, MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4)
        var track = -1; var muxStarted = false
        val pcm = ByteArray(buf); val info = MediaCodec.BufferInfo()
        var sent = 0L; var inDone = false; var outDone = false

        try {
            while (!outDone) {
                if (!inDone) {
                    val r = if (recording) recorder?.read(pcm, 0, pcm.size) ?: 0 else 0
                    if (!recording || r < 0) {
                        val idx = codec.dequeueInputBuffer(10_000)
                        if (idx >= 0) {
                            codec.queueInputBuffer(idx, 0, 0,
                                sent / (ch * 2) * 1_000_000L / sr,
                                MediaCodec.BUFFER_FLAG_END_OF_STREAM)
                            inDone = true
                        }
                    } else if (r > 0) {
                        var off = 0
                        while (off < r) {
                            val idx = codec.dequeueInputBuffer(10_000)
                            if (idx >= 0) {
                                val b = codec.getInputBuffer(idx)!!; b.clear()
                                val n = minOf(r - off, b.remaining())
                                b.put(pcm, off, n)
                                codec.queueInputBuffer(idx, 0, n,
                                    sent / (ch * 2) * 1_000_000L / sr, 0)
                                off += n; sent += n
                            } else drain(codec, muxer, info) { t -> track = t; muxer.start(); muxStarted = true }
                        }
                    }
                }
                if (drain(codec, muxer, info) { t -> track = t; muxer.start(); muxStarted = true }) outDone = true
            }
        } finally {
            try { codec.stop() } catch (_: Exception) {}
            try { codec.release() } catch (_: Exception) {}
            if (muxStarted) try { muxer.stop() } catch (_: Exception) {}
            try { muxer.release() } catch (_: Exception) {}
        }
    }

    private fun drain(c: MediaCodec, m: MediaMuxer, info: MediaCodec.BufferInfo,
                      onTrack: (Int) -> Unit): Boolean {
        while (true) {
            when (val o = c.dequeueOutputBuffer(info, 10_000)) {
                MediaCodec.INFO_TRY_AGAIN_LATER -> return false
                MediaCodec.INFO_OUTPUT_FORMAT_CHANGED -> onTrack(m.addTrack(c.outputFormat))
                else -> if (o >= 0) {
                    val b = c.getOutputBuffer(o)
                    if (b != null && info.size > 0 &&
                        info.flags and MediaCodec.BUFFER_FLAG_CODEC_CONFIG == 0) {
                        b.position(info.offset); b.limit(info.offset + info.size)
                        m.writeSampleData(0, b, info)
                    }
                    val eos = info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM != 0
                    c.releaseOutputBuffer(o, false)
                    if (eos) return true
                }
            }
        }
    }

    private fun saveToDownloads(src: File, fmt: String) {
        if (Build.VERSION.SDK_INT < 29) return
        val name = "AudioGrab_${System.currentTimeMillis()}.$fmt"
        val mime = if (fmt == "wav") "audio/wav" else "audio/mp4"
        val cv = ContentValues().apply {
            put(MediaStore.Downloads.DISPLAY_NAME, name)
            put(MediaStore.Downloads.MIME_TYPE, mime)
            put(MediaStore.Downloads.IS_PENDING, 1)
        }
        val uri = contentResolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, cv) ?: return
        contentResolver.openOutputStream(uri)?.use { out ->
            FileInputStream(src).use { it.copyTo(out) }
        }
        cv.clear(); cv.put(MediaStore.Downloads.IS_PENDING, 0)
        contentResolver.update(uri, cv, null, null)
    }

    private fun stopAll() {
        if (!recording) return
        recording = false
        try { thread?.join(5000) } catch (_: Exception) {}
        try { recorder?.stop() } catch (_: Exception) {}
        try { recorder?.release() } catch (_: Exception) {}
        try { projection?.stop() } catch (_: Exception) {}
        recorder = null; projection = null
        isRunning = false; broadcast()
    }

    private fun broadcast() = sendBroadcast(Intent(ACTION_STATE).setPackage(packageName))

    override fun onDestroy() { stopAll(); super.onDestroy() }

    private fun intToBytes(v: Int) = byteArrayOf(
        v.toByte(), (v shr 8).toByte(), (v shr 16).toByte(), (v shr 24).toByte())
    private fun shortToBytes(v: Int) = byteArrayOf(v.toByte(), (v shr 8).toByte())
}
