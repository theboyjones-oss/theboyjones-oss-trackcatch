package com.trackcatch.app

import android.app.Activity
import android.app.AlertDialog
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.view.Gravity
import android.view.View
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import java.text.DateFormat
import java.util.Date

class MainActivity : Activity() {
    private lateinit var settings: Settings
    private lateinit var auth: YouTubeAuth
    private lateinit var catchButton: CatchButtonView
    private lateinit var identifyButton: TextView
    private lateinit var resultSave: TextView
    private var saving = false
    private var askOnResume = false
    private lateinit var status: TextView
    private lateinit var resultCard: LinearLayout
    private lateinit var resultStatus: TextView
    private lateinit var resultTitle: TextView
    private lateinit var resultArtist: TextView
    private lateinit var resultAlbum: TextView
    private lateinit var resultOpen: TextView
    private lateinit var setupCard: LinearLayout
    private lateinit var updateCard: LinearLayout
    private lateinit var updateText: TextView
    private lateinit var updateButton: TextView
    private lateinit var accountLine: TextView
    private lateinit var accountButton: TextView
    private lateinit var playlistLine: TextView
    private lateinit var playlistButton: TextView
    private lateinit var exportButton: TextView
    private var pendingCsv: String? = null
    private val reqSaveCsv = 21
    private lateinit var sourceLine: TextView
    private lateinit var historyBox: LinearLayout

    private val listener: (CatchState.Snapshot) -> Unit = { render(it) }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        settings = Settings(this)
        auth = YouTubeAuth(this)
        CatchService.ensureChannels(this)
        setContentView(build())
        askOnResume = intent?.action == ACTION_ASK_SAVE
    }

    override fun onNewIntent(intent: Intent?) {
        super.onNewIntent(intent)
        if (intent?.action == ACTION_ASK_SAVE) askSave()
    }

    private fun build(): View {
        val c = this
        val root = LinearLayout(c).apply {
            orientation = LinearLayout.VERTICAL
            val p = Ui.dp(c, 20)
            setPadding(p, Ui.dp(c, 28), p, Ui.dp(c, 28))
        }

        // Header
        val header = Ui.row(c)
        header.addView(LinearLayout(c).apply {
            orientation = LinearLayout.VERTICAL
            addView(Ui.text(c, "TrackCatch", 28f, Ui.TEXT, bold = true))
            addView(Ui.text(c, "Catch it. Identify it. Save it.", 13f, Ui.MUTED))
        }, Ui.weighted())
        header.addView(Ui.button(c, "Settings") { startActivity(Intent(c, SettingsActivity::class.java)) })
        root.addView(header)

        // Update banner (hidden until a newer build exists)
        updateCard = Ui.card(c).apply { visibility = View.GONE }
        val ur = Ui.row(c)
        updateText = Ui.text(c, "", 14f, Ui.TEXT)
        ur.addView(updateText, Ui.weighted())
        updateButton = Ui.button(c, "Install", primary = true) {
            updateButton.isEnabled = false
            Updater.install(this) { msg -> updateText.text = msg; if (msg.startsWith("Update failed")) updateButton.isEnabled = true }
        }
        ur.addView(updateButton)
        updateCard.addView(ur)
        root.addView(updateCard, Ui.vlp(c, 16))

        // Setup warning (backend missing)
        setupCard = Ui.card(c).apply {
            addView(Ui.text(c, "Finish setup", 16f, Ui.BRIGHT, bold = true))
            addView(Ui.text(c, "Add your TrackCatch backend URL in Settings so songs can be identified.", 14f, Ui.TEXT).apply { setPadding(0, Ui.dp(c, 4), 0, Ui.dp(c, 10)) })
            addView(Ui.button(c, "Open Settings", primary = true) { startActivity(Intent(c, SettingsActivity::class.java)) })
        }
        root.addView(setupCard, Ui.vlp(c, 16))

        // Big catch button
        catchButton = CatchButtonView(c).apply {
            setOnClickListener { startActivity(Intent(c, CatchActivity::class.java)) }
        }
        root.addView(catchButton, Ui.vlp(c, 18))

        // Identify only: find the song, then ask before saving it
        identifyButton = Ui.button(c, "Identify Song") {
            startActivity(Intent(c, CatchActivity::class.java).putExtra(CatchActivity.EXTRA_IDENTIFY_ONLY, true))
        }
        root.addView(identifyButton, LinearLayout.LayoutParams(-2, -2).apply {
            topMargin = Ui.dp(c, 12); gravity = Gravity.CENTER_HORIZONTAL
        })

        status = Ui.text(c, "", 15f, Ui.TEXT).apply { gravity = Gravity.CENTER; setPadding(0, Ui.dp(c, 6), 0, 0) }
        root.addView(status, Ui.vlp(c, 4))

        // Result card
        resultCard = Ui.card(c).apply { visibility = View.GONE }
        resultStatus = Ui.text(c, "", 12f, Ui.BRIGHT, bold = true)
        resultTitle = Ui.text(c, "", 22f, Ui.TEXT, bold = true).apply { setPadding(0, Ui.dp(c, 4), 0, 0) }
        resultArtist = Ui.text(c, "", 16f, Ui.TEXT)
        resultAlbum = Ui.text(c, "", 14f, Ui.MUTED)
        resultOpen = Ui.button(c, "Open in YouTube Music") {}
        resultSave = Ui.button(c, "Save to playlist", primary = true) { askSave() }
        resultCard.addView(resultStatus)
        resultCard.addView(resultTitle)
        resultCard.addView(resultArtist)
        resultCard.addView(resultAlbum)
        resultCard.addView(resultSave, LinearLayout.LayoutParams(-2, -2).apply { topMargin = Ui.dp(c, 12) })
        resultCard.addView(resultOpen, LinearLayout.LayoutParams(-2, -2).apply { topMargin = Ui.dp(c, 12) })
        root.addView(resultCard, Ui.vlp(c, 16))

        // YouTube Music + playlist card
        val sp = Ui.card(c)
        val r1 = Ui.row(c)
        accountLine = Ui.singleLine(Ui.text(c, "", 15f))
        r1.addView(accountLine, Ui.weighted())
        accountButton = Ui.button(c, "Connect") { toggleAccount() }
        r1.addView(accountButton)
        sp.addView(r1)
        val r2 = Ui.row(c).apply { setPadding(0, Ui.dp(c, 12), 0, 0) }
        playlistLine = Ui.singleLine(Ui.text(c, "", 15f))
        r2.addView(playlistLine, Ui.weighted())
        playlistButton = Ui.button(c, "Choose") { startActivity(Intent(c, PlaylistActivity::class.java)) }
        r2.addView(playlistButton)
        sp.addView(r2)
        exportButton = Ui.button(c, "Export playlist for Spotify") { exportPlaylist() }
        sp.addView(exportButton, LinearLayout.LayoutParams(-2, -2).apply { topMargin = Ui.dp(c, 14); gravity = Gravity.CENTER_HORIZONTAL })
        val r3 = Ui.row(c).apply { setPadding(0, Ui.dp(c, 12), 0, 0) }
        sourceLine = Ui.text(c, "", 15f)
        r3.addView(sourceLine, Ui.weighted())
        r3.addView(Ui.button(c, "Change") { chooseSource() })
        sp.addView(r3)
        root.addView(sp, Ui.vlp(c, 16))

        // Recent history
        val histHeader = Ui.row(c)
        histHeader.addView(Ui.text(c, "Recent catches", 17f, Ui.TEXT, bold = true), Ui.weighted())
        histHeader.addView(Ui.button(c, "See all") { startActivity(Intent(c, HistoryActivity::class.java)) })
        root.addView(histHeader, Ui.vlp(c, 22))
        historyBox = LinearLayout(c).apply { orientation = LinearLayout.VERTICAL }
        root.addView(historyBox, Ui.vlp(c, 6))

        return ScrollView(c).apply { isFillViewport = true; setBackgroundColor(Ui.BLACK); addView(root) }
    }

    override fun onResume() {
        super.onResume()
        refreshStatic()
        CatchState.observe(listener)
        if (!CatchState.isBusy) CatchWidgetProvider.refresh(this, settings.lastWidgetText, busy = false)
        if (askOnResume) { askOnResume = false; askSave() }
        Thread {
            val r = Updater.autoCheck(this)
            runOnUiThread {
                if (r != null) {
                    updateText.text = "Update available: build ${r.build} (you have ${Updater.current()})"
                    updateCard.visibility = View.VISIBLE
                } else updateCard.visibility = View.GONE
            }
        }.start()
    }

    override fun onPause() {
        CatchState.remove(listener)
        super.onPause()
    }

    private fun refreshStatic() {
        setupCard.visibility = if (settings.isBackendConfigured) View.GONE else View.VISIBLE
        if (auth.isConnected) {
            accountLine.text = "YouTube Music: ${auth.displayName ?: "connected"}"
            accountButton.text = "Disconnect"
            playlistLine.text = "Saving to: ${settings.playlistName ?: "no playlist chosen"}"
            playlistButton.visibility = View.VISIBLE
            exportButton.visibility = if (settings.playlistId != null) View.VISIBLE else View.GONE
        } else {
            accountLine.text = "YouTube Music: not connected"
            accountButton.text = "Connect"
            playlistLine.text = "Connect YouTube Music to auto-save songs"
            playlistButton.visibility = View.GONE
            exportButton.visibility = View.GONE
        }
        sourceLine.text = if (settings.captureMode == "mic") "Listen via: microphone" else "Listen via: phone audio + mic fallback"
        renderHistory()
    }

    private fun render(s: CatchState.Snapshot) {
        catchButton.busy = CatchState.isBusy
        catchButton.secondsLeft = s.secondsLeft
        catchButton.caption = when {
            s.phase == CatchState.Phase.SAVING -> "SAVING"
            s.identifyOnly -> "IDENTIFY · TAP TO STOP"
            s.phase == CatchState.Phase.IDENTIFYING -> "IDENTIFYING"
            else -> "LISTENING · TAP TO STOP"
        }
        identifyButton.visibility = if (CatchState.isBusy) View.GONE else View.VISIBLE
        status.text = when (s.phase) {
            CatchState.Phase.IDLE -> s.message.ifBlank { "Play music, then tap Catch Song to identify and save it, or Identify Song to choose afterwards." }
            else -> s.message
        }
        status.setTextColor(if (s.phase == CatchState.Phase.FAILED) Ui.RED else Ui.TEXT)
        val e = s.result
        if (e != null && e.title.isNotBlank()) {
            resultCard.visibility = View.VISIBLE
            resultStatus.text = Ui.statusLabel(e.status).uppercase()
            resultStatus.setTextColor(Ui.statusColor(e.status))
            resultTitle.text = e.title
            resultArtist.text = e.artist
            resultAlbum.text = e.album
            resultAlbum.visibility = if (e.album.isBlank()) View.GONE else View.VISIBLE
            resultOpen.visibility = if (e.videoId.isBlank()) View.GONE else View.VISIBLE
            resultOpen.setOnClickListener { openVideo(this, e.videoId) }
            val pending = PendingSave.get(this)
            val waiting = e.status == "IDENTIFIED" && pending?.entry?.time == e.time
            resultSave.visibility = if (waiting) View.VISIBLE else View.GONE
            resultSave.text = if (saving) "Saving…" else "Save to playlist"
            resultSave.isEnabled = !saving
            // Identify Song just found this: ask once whether to save it.
            if (waiting && s.identifyOnly && s.phase == CatchState.Phase.DONE && pending?.asked == false) askSave()
        } else if (s.phase != CatchState.Phase.DONE) {
            resultCard.visibility = View.GONE
        }
        if (s.phase == CatchState.Phase.DONE || s.phase == CatchState.Phase.FAILED) renderHistory()
    }

    private fun renderHistory() {
        historyBox.removeAllViews()
        val list = History.all(this).take(5)
        if (list.isEmpty()) {
            historyBox.addView(Ui.text(this, "Nothing caught yet.", 14f, Ui.MUTED))
            return
        }
        list.forEach { historyBox.addView(historyRow(this, it), Ui.vlp(this, 8)) }
    }

    private fun toggleAccount() {
        if (auth.isConnected) {
            AlertDialog.Builder(this).setTitle("Disconnect YouTube Music?")
                .setMessage("TrackCatch will forget your Google sign-in and playlist choice.")
                .setPositiveButton("Disconnect") { _, _ -> auth.disconnect(); refreshStatic() }
                .setNegativeButton("Cancel", null).show()
            return
        }
        connect(this, settings, auth)
    }

    private fun exportPlaylist() {
        val id = settings.playlistId ?: return
        val name = settings.playlistName ?: "TrackCatch"
        Toast.makeText(this, "Reading $name…", Toast.LENGTH_SHORT).show()
        Thread {
            val r = runCatching { PlaylistExport.songs(this, id) }
            runOnUiThread {
                r.onSuccess { songs ->
                    if (songs.isEmpty()) { Toast.makeText(this, "$name is empty", Toast.LENGTH_LONG).show(); return@onSuccess }
                    AlertDialog.Builder(this).setTitle("Export ${songs.size} songs")
                        .setMessage("Spotify can't import files itself. Use a free transfer site such as tunemymusic.com or soundiiz.com: choose \"file\" (CSV) or \"text\" as the source and Spotify as the destination.")
                        .setPositiveButton("Save CSV file") { _, _ -> saveCsv(name, PlaylistExport.csv(songs)) }
                        .setNeutralButton("Share as text") { _, _ -> shareText(name, PlaylistExport.text(songs)) }
                        .setNegativeButton("Cancel", null).show()
                }.onFailure {
                    Toast.makeText(this, "Couldn't read the playlist: ${it.message}", Toast.LENGTH_LONG).show()
                }
            }
        }.start()
    }

    private fun saveCsv(name: String, csv: String) {
        pendingCsv = csv
        val i = Intent(Intent.ACTION_CREATE_DOCUMENT).addCategory(Intent.CATEGORY_OPENABLE)
            .setType("text/csv")
            .putExtra(Intent.EXTRA_TITLE, name.replace(Regex("[^\\p{L}\\p{N} ._-]"), "").trim().ifBlank { "TrackCatch" } + ".csv")
        @Suppress("DEPRECATION")
        startActivityForResult(i, reqSaveCsv)
    }

    @Deprecated("Activity result API kept framework-only")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        if (requestCode != reqSaveCsv) return
        val csv = pendingCsv; pendingCsv = null
        val uri = data?.data
        if (resultCode != RESULT_OK || uri == null || csv == null) return
        try {
            contentResolver.openOutputStream(uri)?.use { it.write(csv.toByteArray(Charsets.UTF_8)) }
            Toast.makeText(this, "Saved. Upload it at tunemymusic.com → From file → Spotify", Toast.LENGTH_LONG).show()
        } catch (e: Exception) {
            Toast.makeText(this, "Couldn't save: ${e.message}", Toast.LENGTH_LONG).show()
        }
    }

    private fun shareText(name: String, text: String) {
        val send = Intent(Intent.ACTION_SEND).setType("text/plain")
            .putExtra(Intent.EXTRA_SUBJECT, name)
            .putExtra(Intent.EXTRA_TEXT, text)
        startActivity(Intent.createChooser(send, "Share $name"))
    }

    private fun chooseSource() {
        val options = arrayOf("Phone audio, with microphone fallback (recommended)", "Microphone only")
        AlertDialog.Builder(this).setTitle("Listen via")
            .setSingleChoiceItems(options, if (settings.captureMode == "mic") 1 else 0) { d, which ->
                settings.captureMode = if (which == 1) "mic" else "auto"
                d.dismiss(); refreshStatic()
            }.show()
    }

    /** "Save to playlist?" for the song from the last Identify Song. */
    private fun askSave() {
        if (isFinishing || saving) return
        val p = PendingSave.get(this)
        if (p == null) { Toast.makeText(this, "No identified song is waiting to be saved", Toast.LENGTH_SHORT).show(); return }
        PendingSave.markAsked(this)
        val song = "${p.entry.title} — ${p.entry.artist}"
        val d = AlertDialog.Builder(this).setTitle("Save this song?")
        when {
            !auth.isConnected -> d.setMessage("$song\n\nConnect YouTube Music first, then tap Save to playlist.")
                .setPositiveButton("Connect") { _, _ -> connect(this, settings, auth) }
            settings.playlistId == null -> d.setMessage("$song\n\nChoose a YouTube Music playlist first, then tap Save to playlist.")
                .setPositiveButton("Choose playlist") { _, _ -> startActivity(Intent(this, PlaylistActivity::class.java)) }
            else -> d.setMessage("$song\n\nAdd it to ${settings.playlistName}?")
                .setPositiveButton("Save") { _, _ -> saveNow(p) }
        }
        d.setNegativeButton("Not now", null).show()
    }

    private fun saveNow(p: PendingSave.Item) {
        saving = true
        render(CatchState.current)
        status.text = "Saving to ${settings.playlistName}…"
        Thread {
            val r = SongSaver.save(this, p.entry, p.youtubeHint)
            History.replace(this, p.entry.time, r)
            if (r.status != "IDENTIFIED") PendingSave.clear(this)
            runOnUiThread {
                saving = false
                CatchState.update(CatchState.Snapshot(CatchState.Phase.DONE, 0, r.message, r, identifyOnly = true))
                Settings(this).lastWidgetText = "${r.title} — ${r.artist}"
                CatchWidgetProvider.refresh(this, Settings(this).lastWidgetText, busy = false)
                Toast.makeText(this, r.message, Toast.LENGTH_LONG).show()
            }
        }.start()
    }

    companion object {
        const val ACTION_ASK_SAVE = "com.trackcatch.app.ASK_SAVE"

        fun connect(a: Activity, settings: Settings, auth: YouTubeAuth) {
            if (!settings.isBackendConfigured) {
                Toast.makeText(a, "Set the backend URL in Settings first (it handles Google sign-in)", Toast.LENGTH_LONG).show()
                a.startActivity(Intent(a, SettingsActivity::class.java))
                return
            }
            Toast.makeText(a, "Opening Google sign-in…", Toast.LENGTH_SHORT).show()
            Thread {
                val uri = runCatching { auth.buildAuthorizeUri() }
                a.runOnUiThread {
                    uri.onSuccess {
                        try { a.startActivity(Intent(Intent.ACTION_VIEW, it)) }
                        catch (e: Exception) { Toast.makeText(a, "No browser available to sign in", Toast.LENGTH_LONG).show() }
                    }.onFailure {
                        val msg = if (it is HttpException && it.code == 401) "The backend rejected the app key (check Settings)." else it.message
                        Toast.makeText(a, "Couldn't start sign-in: $msg", Toast.LENGTH_LONG).show()
                    }
                }
            }.start()
        }

        fun openVideo(a: Activity, videoId: String) {
            try {
                a.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(youTubeMusicLink(videoId))))
            } catch (e: Exception) {
                Toast.makeText(a, "No app can open YouTube Music links", Toast.LENGTH_SHORT).show()
            }
        }

        fun historyRow(a: Activity, e: HistoryEntry): View {
            val row = Ui.card(a).apply { setPadding(Ui.dp(a, 14), Ui.dp(a, 10), Ui.dp(a, 14), Ui.dp(a, 10)) }
            val title = if (e.title.isNotBlank()) "${e.title} — ${e.artist}" else Ui.statusLabel(e.status)
            row.addView(Ui.singleLine(Ui.text(a, title, 15f, Ui.TEXT, bold = true)))
            val whenText = DateFormat.getDateTimeInstance(DateFormat.SHORT, DateFormat.SHORT).format(Date(e.time))
            val sub = listOf(Ui.statusLabel(e.status), whenText, e.source).filter { it.isNotBlank() }.joinToString(" · ")
            row.addView(Ui.singleLine(Ui.text(a, sub, 12f, Ui.statusColor(e.status))))
            if (e.message.isNotBlank() && e.title.isBlank()) row.addView(Ui.text(a, e.message, 13f, Ui.MUTED))
            if (e.videoId.isNotBlank()) {
                row.isClickable = true
                row.setOnClickListener { openVideo(a, e.videoId) }
            }
            return row
        }
    }
}
