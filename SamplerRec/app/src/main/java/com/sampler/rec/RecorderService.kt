package com.sampler.rec

import android.app.*
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.media.*
import android.media.projection.MediaProjection
import android.media.projection.MediaProjectionManager
import android.os.*
import android.widget.Toast
import androidx.core.app.ServiceCompat
import java.io.File
import java.text.SimpleDateFormat
import java.util.*
import kotlin.concurrent.thread

fun recDir(c: Context): File =
    File(c.getExternalFilesDir(null), "recordings").also { it.mkdirs() }

class RecorderService : Service() {

    companion object {
        const val START = "START"
        const val STOP = "STOP"
        @Volatile var recording = false
        @Volatile var startMs = 0L
        @Volatile var mode = ""
    }

    private var projection: MediaProjection? = null
    private var mr: MediaRecorder? = null
    private val threads = mutableListOf<Thread>()
    @Volatile private var running = false

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(i: Intent?, flags: Int, startId: Int): Int {
        if (i?.action == STOP) { cleanup(); stopSelf(); return START_NOT_STICKY }
        if (recording || i == null) return START_NOT_STICKY

        val m = i.getStringExtra("mode") ?: "sampler"
        val phone = m == "sampler" && i.getBooleanExtra("phone", false)
        val mic = m == "dicta" || i.getBooleanExtra("mic", false)

        var type = 0
        if (mic) type = type or ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE
        if (phone) type = type or ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PROJECTION
        ServiceCompat.startForeground(this, 1, buildNotif(), type)

        try {
            if (m == "dicta") startDicta() else startSampler(i, phone, mic)
            mode = m
            startMs = SystemClock.elapsedRealtime()
            recording = true
        } catch (e: Exception) {
            Toast.makeText(this, "Erreur : ${e.message}", Toast.LENGTH_LONG).show()
            cleanup(); stopSelf()
        }
        return START_NOT_STICKY
    }

    private fun buildNotif(): Notification {
        val nm = getSystemService(NotificationManager::class.java)
        nm.createNotificationChannel(NotificationChannel("rec", "Enregistrement", NotificationManager.IMPORTANCE_LOW))
        val stop = PendingIntent.getService(
            this, 0, Intent(this, RecorderService::class.java).setAction(STOP),
            PendingIntent.FLAG_IMMUTABLE
        )
        return Notification.Builder(this, "rec")
            .setContentTitle("Sampler Rec")
            .setContentText("Enregistrement en cours…")
            .setSmallIcon(android.R.drawable.ic_btn_speak_now)
            .addAction(Notification.Action.Builder(null, "STOP", stop).build())
            .build()
    }

    private fun stamp() = SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US).format(Date())

    private fun startDicta() {
        val f = File(recDir(this), "Dicta_${stamp()}.m4a")
        val r = if (Build.VERSION.SDK_INT >= 31) MediaRecorder(this) else @Suppress("DEPRECATION") MediaRecorder()
        r.setAudioSource(MediaRecorder.AudioSource.MIC)
        r.setOutputFormat(MediaRecorder.OutputFormat.MPEG_4)
        r.setAudioEncoder(MediaRecorder.AudioEncoder.AAC)
        r.setAudioEncodingBitRate(128000)
        r.setAudioSamplingRate(44100)
        r.setOutputFile(f.absolutePath)
        r.prepare(); r.start()
        mr = r
    }

    @Suppress("DEPRECATION")
    private fun startSampler(i: Intent, phone: Boolean, mic: Boolean) {
        val rate = 44100
        val name = "Sample_${stamp()}"
        val dir = recDir(this)
        val jobs = mutableListOf<Triple<AudioRecord, WavWriter, Int>>()

        if (phone) {
            val rc = i.getIntExtra("rc", 0)
            val data = i.getParcelableExtra<Intent>("data")!!
            val mpm = getSystemService(Context.MEDIA_PROJECTION_SERVICE) as MediaProjectionManager
            val p = mpm.getMediaProjection(rc, data)
            projection = p
            p.registerCallback(object : MediaProjection.Callback() {
                override fun onStop() { cleanup(); stopSelf() }
            }, Handler(Looper.getMainLooper()))

            val cfg = AudioPlaybackCaptureConfiguration.Builder(p)
                .addMatchingUsage(AudioAttributes.USAGE_MEDIA)
                .addMatchingUsage(AudioAttributes.USAGE_GAME)
                .addMatchingUsage(AudioAttributes.USAGE_UNKNOWN)
                .build()
            val fmt = AudioFormat.Builder()
                .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                .setSampleRate(rate)
                .setChannelMask(AudioFormat.CHANNEL_IN_STEREO)
                .build()
            val buf = AudioRecord.getMinBufferSize(rate, AudioFormat.CHANNEL_IN_STEREO, AudioFormat.ENCODING_PCM_16BIT) * 4
            val rec = AudioRecord.Builder()
                .setAudioFormat(fmt).setBufferSizeInBytes(buf)
                .setAudioPlaybackCaptureConfig(cfg).build()
            jobs += Triple(rec, WavWriter(File(dir, "${name}_PHONE.wav"), rate, 2), buf)
        }
        if (mic) {
            val buf = AudioRecord.getMinBufferSize(rate, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT) * 4
            val rec = AudioRecord(MediaRecorder.AudioSource.MIC, rate,
                AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT, buf)
            jobs += Triple(rec, WavWriter(File(dir, "${name}_MIC.wav"), rate, 1), buf)
        }

        running = true
        jobs.forEach { it.first.startRecording() }   // démarrage quasi simultané
        for ((rec, wav, size) in jobs) {
            threads += thread {
                val b = ByteArray(size)
                try {
                    while (running) {
                        val n = rec.read(b, 0, b.size)
                        if (n > 0) wav.write(b, n)
                    }
                } finally {
                    try { rec.stop() } catch (_: Exception) {}
                    rec.release()
                    wav.close()
                }
            }
        }
    }

    private fun cleanup() {
        running = false
        threads.forEach { try { it.join(3000) } catch (_: Exception) {} }
        threads.clear()
        mr?.let { try { it.stop() } catch (_: Exception) {}; it.release() }
        mr = null
        val p = projection; projection = null
        try { p?.stop() } catch (_: Exception) {}
        recording = false
    }

    override fun onDestroy() { cleanup(); super.onDestroy() }
}
