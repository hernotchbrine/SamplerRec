package com.sampler.rec

import android.Manifest
import android.app.AlertDialog
import android.content.Context
import android.content.Intent
import android.media.MediaPlayer
import android.media.projection.MediaProjectionManager
import android.os.*
import android.view.ViewGroup
import android.widget.*
import androidx.activity.ComponentActivity
import androidx.activity.result.contract.ActivityResultContracts
import androidx.core.content.ContextCompat
import androidx.core.content.FileProvider
import androidx.documentfile.provider.DocumentFile
import android.net.Uri
import java.io.File

class MainActivity : ComponentActivity() {

    private lateinit var cbPhone: CheckBox
    private lateinit var cbMic: CheckBox
    private lateinit var btnRec: Button
    private lateinit var btnDicta: Button
    private lateinit var status: TextView
    private lateinit var list: ListView
    private lateinit var adapter: ArrayAdapter<String>
    private val files = mutableListOf<File>()
    private val ui = Handler(Looper.getMainLooper())
    private var player: MediaPlayer? = null
    private var afterPerms: (() -> Unit)? = null
    private var pendingMode = "sampler"
    private var wasRecording = false

    private val prefs by lazy { getSharedPreferences("p", Context.MODE_PRIVATE) }

    private val permLauncher = registerForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) {
        if (it[Manifest.permission.RECORD_AUDIO] == true) afterPerms?.invoke()
        else toast("Permission micro refusée")
    }
    private val projLauncher = registerForActivityResult(ActivityResultContracts.StartActivityForResult()) { r ->
        if (r.resultCode == RESULT_OK && r.data != null) startRec(r.resultCode, r.data)
        else toast("Capture du son interne refusée")
    }
    private val treeLauncher = registerForActivityResult(ActivityResultContracts.OpenDocumentTree()) { uri ->
        if (uri != null) {
            contentResolver.takePersistableUriPermission(uri,
                Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION)
            prefs.edit().putString("tree", uri.toString()).apply()
            toast("Dossier MPC enregistré")
        }
    }

    private fun dp(v: Int) = (v * resources.displayMetrics.density).toInt()
    private fun toast(s: String) = Toast.makeText(this, s, Toast.LENGTH_SHORT).show()

    override fun onCreate(b: Bundle?) {
        super.onCreate(b)
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(16), dp(32), dp(16), dp(16))
        }
        fun lp() = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)

        root.addView(TextView(this).apply { text = "SAMPLER REC"; textSize = 24f })
        cbPhone = CheckBox(this).apply { text = "Son du téléphone (interne)"; isChecked = true }
        cbMic = CheckBox(this).apply { text = "Micro"; isChecked = true }
        btnRec = Button(this).apply { text = "● ENREGISTRER (sampler)"; setOnClickListener { onSampler() } }
        btnDicta = Button(this).apply { text = "🎙 DICTAPHONE"; setOnClickListener { onDicta() } }
        status = TextView(this).apply { text = "Prêt"; textSize = 16f; setPadding(0, dp(8), 0, dp(8)) }
        val btnTree = Button(this).apply { text = "Choisir dossier MPC (USB / SD)"; setOnClickListener { treeLauncher.launch(null) } }
        val btnAll = Button(this).apply { text = "Tout exporter vers le MPC"; setOnClickListener { exportAll() } }
        listOf(cbPhone, cbMic, btnRec, btnDicta, status, btnTree, btnAll).forEach { root.addView(it, lp()) }

        adapter = ArrayAdapter(this, android.R.layout.simple_list_item_1, mutableListOf())
        list = ListView(this).apply {
            this.adapter = this@MainActivity.adapter
            setOnItemClickListener { _, _, pos, _ -> fileMenu(files[pos]) }
        }
        root.addView(list, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f))
        setContentView(root)
        refreshList()
        tick()
    }

    private fun tick() {
        val rec = RecorderService.recording
        if (rec) {
            val s = (SystemClock.elapsedRealtime() - RecorderService.startMs) / 1000
            status.text = "● REC %02d:%02d".format(s / 60, s % 60)
            btnRec.text = "■ STOP"; btnDicta.text = "■ STOP"
        } else {
            status.text = "Prêt"
            btnRec.text = "● ENREGISTRER (sampler)"; btnDicta.text = "🎙 DICTAPHONE"
        }
        if (wasRecording && !rec) refreshList()
        wasRecording = rec
        ui.postDelayed({ tick() }, 500)
    }

    private fun ensurePerms(then: () -> Unit) {
        afterPerms = then
        val p = mutableListOf(Manifest.permission.RECORD_AUDIO)
        if (Build.VERSION.SDK_INT >= 33) p += Manifest.permission.POST_NOTIFICATIONS
        permLauncher.launch(p.toTypedArray())
    }

    private fun stopRec() {
        startService(Intent(this, RecorderService::class.java).setAction(RecorderService.STOP))
    }

    private fun onSampler() {
        if (RecorderService.recording) { stopRec(); return }
        if (!cbPhone.isChecked && !cbMic.isChecked) { toast("Coche au moins une source"); return }
        pendingMode = "sampler"
        ensurePerms {
            if (cbPhone.isChecked) {
                val m = getSystemService(Context.MEDIA_PROJECTION_SERVICE) as MediaProjectionManager
                projLauncher.launch(m.createScreenCaptureIntent())
            } else startRec(0, null)
        }
    }

    private fun onDicta() {
        if (RecorderService.recording) { stopRec(); return }
        pendingMode = "dicta"
        ensurePerms { startRec(0, null) }
    }

    private fun startRec(rc: Int, data: Intent?) {
        val i = Intent(this, RecorderService::class.java)
            .setAction(RecorderService.START)
            .putExtra("mode", pendingMode)
            .putExtra("phone", cbPhone.isChecked)
            .putExtra("mic", cbMic.isChecked)
        if (data != null) i.putExtra("rc", rc).putExtra("data", data)
        ContextCompat.startForegroundService(this, i)
    }

    private fun refreshList() {
        files.clear()
        files += (recDir(this).listFiles() ?: emptyArray()).sortedByDescending { it.lastModified() }
        adapter.clear()
        adapter.addAll(files.map { "${it.name}  (${it.length() / 1024} Ko)" })
    }

    private fun fileMenu(f: File) {
        val items = arrayOf("▶ Écouter / Stop", "Exporter vers le MPC", "Partager", "Renommer", "Supprimer")
        AlertDialog.Builder(this).setTitle(f.name).setItems(items) { _, w ->
            when (w) {
                0 -> play(f)
                1 -> if (export(f)) toast("Exporté : ${f.name}")
                2 -> share(f)
                3 -> rename(f)
                4 -> { f.delete(); refreshList() }
            }
        }.show()
    }

    private fun play(f: File) {
        if (player != null) { player?.release(); player = null; return }
        try {
            player = MediaPlayer().apply {
                setDataSource(f.absolutePath); prepare(); start()
                setOnCompletionListener { it.release(); player = null }
            }
        } catch (e: Exception) { toast("Lecture impossible") }
    }

    private fun share(f: File) {
        val uri = FileProvider.getUriForFile(this, "com.sampler.rec.fileprovider", f)
        val i = Intent(Intent.ACTION_SEND).setType("audio/*")
            .putExtra(Intent.EXTRA_STREAM, uri)
            .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        startActivity(Intent.createChooser(i, "Partager"))
    }

    private fun rename(f: File) {
        val et = EditText(this).apply { setText(f.nameWithoutExtension) }
        AlertDialog.Builder(this).setTitle("Renommer").setView(et)
            .setPositiveButton("OK") { _, _ ->
                val n = et.text.toString().trim().replace(Regex("[^A-Za-z0-9_\\- ]"), "_")
                if (n.isNotEmpty()) { f.renameTo(File(f.parentFile, n + "." + f.extension)); refreshList() }
            }.setNegativeButton("Annuler", null).show()
    }

    private fun export(f: File): Boolean {
        val s = prefs.getString("tree", null)
        if (s == null) { toast("Choisis d'abord le dossier MPC"); treeLauncher.launch(null); return false }
        return try {
            val dir = DocumentFile.fromTreeUri(this, Uri.parse(s))!!
            dir.findFile(f.name)?.delete()
            val mime = if (f.extension == "wav") "audio/wav" else "audio/mp4"
            val out = dir.createFile(mime, f.name)!!
            contentResolver.openOutputStream(out.uri)!!.use { o -> f.inputStream().use { it.copyTo(o) } }
            true
        } catch (e: Exception) { toast("Échec export : ${e.message}"); false }
    }

    private fun exportAll() {
        if (files.isEmpty()) { toast("Rien à exporter"); return }
        var ok = 0
        for (f in files) { if (export(f)) ok++ else break }
        if (ok > 0) toast("$ok fichier(s) exporté(s)")
    }

    override fun onDestroy() { player?.release(); ui.removeCallbacksAndMessages(null); super.onDestroy() }
}
