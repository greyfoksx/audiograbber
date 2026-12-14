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
import java.io.*

class RecordService : Service() {

    companion object {
        const val ACTION_STOP = "com.example.audiograbber.STOP"
        const val ACTION_STATE = "com.example.audiograbber.STATE"
        const val EXTRA_FORMAT = "FORMAT"
        const val EXTRA_TRIM = "TRIM"
        @Volatile var isRunning = false
        @Volatile var isProcessing = false
    }

    private var projection: MediaProjection? = null
    private var recorder: AudioRecord? = null
    @Volatile private var recording = false
    private var thread: Thread? = null

    override fun onBind(i: Intent?) = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == ACTION_STOP) {
            recording = false
            return START_NOT_STICKY
        }

        val rc = intent?.getIntExtra("RESULT_CODE", Activity.RESULT_CANCELED) ?: return START_NOT_STICKY
        val data: Intent? = if (Build.VERSION.SDK_INT >= 33)
            intent.getParcelableExtra("DATA", Intent::class.java)
        else @Suppress("DEPRECATION") intent.getParcelableExtra("DATA")

        if (data != null && rc == Activity.RESULT_OK && !isRunning) {
            val fmt = intent.getStringExtra(EXTRA_FORMAT) ?: "m4a"
            val doTrim = intent.getBooleanExtra(EXTRA_TRIM, true)
            startFg(fmt, doTrim)
            startCapture(rc, data, fmt, doTrim)
        }
        return START_NOT_STICKY
    }

    private fun startFg(fmt: String, doTrim: Boolean) {
        val ch = "ch_audio"
        val nm = getSystemService(NotificationManager::class.java)
        if (Build.VERSION.SDK_INT >= 26)
            nm.createNotificationChannel(NotificationChannel(ch, "Capture", NotificationManager.IMPORTANCE_LOW))

        val stop = PendingIntent.getService(this, 0,
            Intent(this, RecordService::class.java).apply { action = ACTION_STOP },
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)

        val txt = if (doTrim) "Запись ${fmt.uppercase()} + ✂️ автообрезка" else "Запись ${fmt.uppercase()}"
        val n = NotificationCompat.Builder(this, ch)
            .setContentTitle("AudioGrabber")
            .setContentText(txt)
            .setSmallIcon(android.R.drawable.ic_btn_speak_now)
            .addAction(android.R.drawable.ic_menu_close_clear_cancel, "Стоп", stop)
            .setOngoing(true).build()

        ServiceCompat.startForeground(this, 1, n,
            if (Build.VERSION.SDK_INT >= 29) ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PROJECTION else 0)
    }

    private fun updateNotification(text: String) {
        val ch = "ch_audio"
        val nm = getSystemService(NotificationManager::class.java)
        val n = NotificationCompat.Builder(this, ch)
            .setContentTitle("AudioGrabber")
            .setContentText(text)
            .setSmallIcon(android.R.drawable.ic_btn_speak_now)
            .setOngoing(true).build()
        nm.notify(1, n)
    }

    private fun startCapture(rc: Int, data: Intent, fmt: String, doTrim: Boolean) {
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

        try {
            recorder = AudioRecord.Builder()
                .setAudioPlaybackCaptureConfig(cfg)
                .setAudioFormat(AudioFormat.Builder()
                    .setSampleRate(sr).setChannelMask(AudioFormat.CHANNEL_IN_STEREO)
                    .setEncoding(AudioFormat.ENCODING_PCM_16BIT).build())
                .setBufferSizeInBytes(buf).build()
        } catch (e: Exception) { stopSelf(); return }

        val rawTmp = File(cacheDir, "raw_${System.currentTimeMillis()}.pcm")
        val outTmp = File(cacheDir, "out_${System.currentTimeMillis()}.$fmt")

        recording = true; isRunning = true; isProcessing = false; broadcast()
        try { recorder!!.startRecording() } catch (e: Exception) { stopSelf(); return }

        thread = Thread { worker(rawTmp, outTmp, fmt, doTrim, sr, ch, buf) }.also { it.start() }
    }

    private fun worker(rawTmp: File, outTmp: File, fmt: String, doTrim: Boolean, sr: Int, ch: Int, buf: Int) {
        captureLoop(rawTmp, buf)
        try { recorder?.stop() } catch (_: Exception) {}
        try { recorder?.release() } catch (_: Exception) {}
        recorder = null

        isProcessing = true; broadcast()
        updateNotification("✂️ Обрезка тишины и сохранение...")

        try {
            if (rawTmp.exists() && rawTmp.length() > 1000) {
                if (doTrim) {
                    val (s, e) = findTrimPoints(rawTmp, sr, ch)
                    if (fmt == "wav") convertRangeToWav(rawTmp, s, e, outTmp, sr, ch)
                    else encodeRangeToM4a(rawTmp, s, e, outTmp, sr, ch)
                } else {
                    val len = rawTmp.length()
                    if (fmt == "wav") convertRangeToWav(rawTmp, 0, len, outTmp, sr, ch)
                    else encodeRangeToM4a(rawTmp, 0, len, outTmp, sr, ch)
                }
                if (outTmp.exists() && outTmp.length() > 0) saveToDownloads(outTmp, fmt)
            }
        } catch (e: Exception) { e.printStackTrace() }
        finally {
            try { rawTmp.delete() } catch (_: Exception) {}
            try { outTmp.delete() } catch (_: Exception) {}
            try { projection?.stop() } catch (_: Exception) {}
            projection = null
            isProcessing = false; isRunning = false; recording = false
            broadcast()
            stopSelf()
        }
    }

    private fun captureLoop(raw: File, buf: Int) {
        try {
            FileOutputStream(raw).use { fos ->
                val data = ByteArray(buf)
                while (recording) {
                    val r = recorder?.read(data, 0, data.size) ?: 0
                    if (r > 0) fos.write(data, 0, r)
                    else if (r < 0) break
                }
            }
        } catch (_: Exception) {}
    }

    private fun findTrimPoints(raw: File, sr: Int, ch: Int): Pair<Long, Long> {
        val frameSize = ch * 2
        val fileLen = raw.length()
        if (fileLen < frameSize * 2) return 0L to fileLen

        val threshold = 600
        val windowBytes = (sr * 50 / 1000) * frameSize
        val marginBytes = (sr * 150 / 1000) * frameSize

        var firstLoud = -1L
        var lastLoudEnd = -1L
        var pos = 0L
        val buffer = ByteArray(windowBytes)

        try {
            FileInputStream(raw).use { fis ->
                BufferedInputStream(fis).use { bis ->
                    while (true) {
                        val read = bis.read(buffer)
                        if (read <= 0) break
                        var maxAbs = 0
                        var i = 0
                        while (i + 1 < read) {
                            var s = (buffer[i].toInt() and 0xFF) or (buffer[i + 1].toInt() shl 8)
                            if (s >= 32768) s -= 65536
                            val a = if (s < 0) -s else s
                            if (a > maxAbs) {
                                maxAbs = a
                                if (maxAbs > threshold) break
                            }
                            i += 2
                        }
                        if (maxAbs > threshold) {
                            if (firstLoud == -1L) firstLoud = pos
                            lastLoudEnd = pos + read
                        }
                        pos += read
                    }
                }
            }
        } catch (_: Exception) { return 0L to fileLen }

        if (firstLoud == -1L) return 0L to fileLen

        var start = firstLoud - marginBytes
        if (start < 0) start = 0
        start -= start % frameSize
        var end = lastLoudEnd + marginBytes
        if (end > fileLen) end = fileLen
        end -= end % frameSize
        if (end <= start) return 0L to fileLen
        return start to end
    }

    private fun convertRangeToWav(raw: File, start: Long, end: Long, outWav: File, sr: Int, ch: Int) {
        val total = end - start
        FileOutputStream(outWav).use { fos ->
            fos.write(ByteArray(44))
            RandomAccessFile(raw, "r").use { raf ->
                raf.seek(start)
                var left = total
                val buf = ByteArray(8192)
                while (left > 0) {
                    val toRead = minOf(buf.size.toLong(), left).toInt()
                    val r = raf.read(buf, 0, toRead)
                    if (r <= 0) break
                    fos.write(buf, 0, r)
                    left -= r
                }
            }
        }
        patchWavHeader(outWav, total, sr, ch)
    }

    private fun encodeRangeToM4a(raw: File, start: Long, end: Long, outFile: File, sr: Int, ch: Int) {
        val frameSize = ch * 2
        val fmt = MediaFormat.createAudioFormat(MediaFormat.MIMETYPE_AUDIO_AAC, sr, ch).apply {
            setInteger(MediaFormat.KEY_AAC_PROFILE, MediaCodecInfo.CodecProfileLevel.AACObjectLC)
            setInteger(MediaFormat.KEY_BIT_RATE, 192_000)
            setInteger(MediaFormat.KEY_MAX_INPUT_SIZE, 16384)
        }
        val codec = MediaCodec.createEncoderByType(MediaFormat.MIMETYPE_AUDIO_AAC)
        codec.configure(fmt, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE)
        codec.start()
        val muxer = MediaMuxer(outFile.absolutePath, MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4)
        var track = -1; var muxStarted = false
        val info = MediaCodec.BufferInfo()
        var sent = 0L; var inDone = false; var outDone = false
        val raf = RandomAccessFile(raw, "r")
        raf.seek(start)
        var remaining = end - start
        val tmp = ByteArray(8192 - (8192 % frameSize))

        try {
            while (!outDone) {
                if (!inDone) {
                    if (remaining <= 0) {
                        val idx = codec.dequeueInputBuffer(10_000)
                        if (idx >= 0) {
                            codec.queueInputBuffer(idx, 0, 0,
                                sent / (ch * 2) * 1_000_000L / sr,
                                MediaCodec.BUFFER_FLAG_END_OF_STREAM)
                            inDone = true
                        }
                    } else {
                        val idx = codec.dequeueInputBuffer(10_000)
                        if (idx >= 0) {
                            val b = codec.getInputBuffer(idx)!!; b.clear()
                            var toRead = minOf(b.remaining().toLong(), remaining, tmp.size.toLong()).toInt()
                            toRead -= toRead % frameSize
                            if (toRead > 0) {
                                raf.readFully(tmp, 0, toRead)
                                b.put(tmp, 0, toRead)
                                codec.queueInputBuffer(idx, 0, toRead,
                                    sent / (ch * 2) * 1_000_000L / sr, 0)
                                sent += toRead; remaining -= toRead
                            }
                        }
                    }
                }
                if (drainEncoder(codec, muxer, info,
                        getTrack = { track },
                        onTrack = { track = it; muxer.start(); muxStarted = true },
                        isStarted = { muxStarted })) outDone = true
            }
        } finally {
            try { raf.close() } catch (_: Exception) {}
            try { codec.stop() } catch (_: Exception) {}
            try { codec.release() } catch (_: Exception) {}
            if (muxStarted) try { muxer.stop() } catch (_: Exception) {}
            try { muxer.release() } catch (_: Exception) {}
        }
    }

    private fun drainEncoder(c: MediaCodec, m: MediaMuxer, info: MediaCodec.BufferInfo,
                             getTrack: () -> Int, onTrack: (Int) -> Unit, isStarted: () -> Boolean): Boolean {
        while (true) {
            when (val o = c.dequeueOutputBuffer(info, 10_000)) {
                MediaCodec.INFO_TRY_AGAIN_LATER -> return false
                MediaCodec.INFO_OUTPUT_FORMAT_CHANGED -> {
                    if (!isStarted()) onTrack(m.addTrack(c.outputFormat))
                }
                else -> if (o >= 0) {
                    val b = c.getOutputBuffer(o)
                    if (b != null && info.size > 0 &&
                        info.flags and MediaCodec.BUFFER_FLAG_CODEC_CONFIG == 0 && isStarted()) {
                        b.position(info.offset); b.limit(info.offset + info.size)
                        m.writeSampleData(getTrack(), b, info)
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

    private fun broadcast() = sendBroadcast(Intent(ACTION_STATE).setPackage(packageName))
    override fun onDestroy() { recording = false; super.onDestroy() }

    private fun intToBytes(v: Int) = byteArrayOf(
        v.toByte(), (v shr 8).toByte(), (v shr 16).toByte(), (v shr 24).toByte())
    private fun shortToBytes(v: Int) = byteArrayOf(v.toByte(), (v shr 8).toByte())
}
