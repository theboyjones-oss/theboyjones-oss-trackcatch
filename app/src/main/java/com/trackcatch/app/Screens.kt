package com.trackcatch.app

import android.app.Activity
import android.app.AlertDialog
import android.content.ClipData
import android.content.ClipboardManager
import android.os.Bundle
import android.text.InputType
import android.view.View
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import org.json.JSONObject

/** Base for the simple scrolling screens: title bar with back button. */
abstract class ScreenActivity : Activity() {
    protected lateinit var content: LinearLayout

    protected fun setup(title: String) {
        val c = this
        val root = LinearLayout(c).apply {
            orientation = LinearLayout.VERTICAL
            val p = Ui.dp(c, 20)
            setPadding(p, Ui.dp(c, 24), p, Ui.dp(c, 28))
        }
        val bar = Ui.row(c)
        bar.addView(Ui.button(c, "‹ Back") { finish() })
        bar.addView(Ui.text(c, title, 22f, Ui.TEXT, bold = true).apply { setPadding(Ui.dp(c, 14), 0, 0, 0) }, Ui.weighted())
        root.addView(bar)
        content = LinearLayout(c).apply { orientation = LinearLayout.VERTICAL }
        root.addView(content, Ui.vlp(c, 16))
        setContentView(ScrollView(c).apply { setBackgroundColor(Ui.BLACK); isFillViewport = true; addView(root) })
    }

    protected fun bg(work: () -> Unit) = Thread(work).start()
}

class PlaylistActivity : ScreenActivity() {
    private lateinit var settings: Settings

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        settings = Settings(this)
        setup("YouTube Music playlist")
        load()
    }

    private fun load() {
        content.removeAllViews()
        content.addView(Ui.button(this, "+ Create a new playlist", primary = true) { createDialog() })
        val loading = Ui.text(this, "Loading your playlists…", 14f, Ui.MUTED)
        content.addView(loading, Ui.vlp(this, 16))
        bg {
            val result = runCatching { YouTubeApi(this).myPlaylists() }
            runOnUiThread {
                content.removeView(loading)
                result.onSuccess { list ->
                    if (list.isEmpty()) content.addView(Ui.text(this, "You don't have any playlists yet — create one above.", 14f, Ui.MUTED), Ui.vlp(this, 16))
                    list.forEach { p -> content.addView(playlistRow(p), Ui.vlp(this, 10)) }
                }.onFailure {
                    val msg = when {
                        it is YouTubeNotConnected || it is YouTubeQuotaExceeded || it is YouTubeNoChannel -> it.message ?: "Couldn't load playlists"
                        it is HttpException && it.code == 403 -> "YouTube refused access (403). Make sure your Google account is a test user on the TrackCatch consent screen in Google Cloud Console."
                        else -> "Couldn't load playlists: ${it.message}"
                    }
                    content.addView(Ui.text(this, msg, 14f, Ui.RED), Ui.vlp(this, 16))
                }
            }
        }
    }

    private fun playlistRow(p: YtPlaylist): View {
        val card = Ui.card(this)
        val selected = p.id == settings.playlistId
        card.addView(Ui.singleLine(Ui.text(this, (if (selected) "✓  " else "") + p.name, 16f, if (selected) Ui.BRIGHT else Ui.TEXT, bold = true)))
        card.addView(Ui.text(this, "${p.total} songs", 12f, Ui.MUTED))
        card.isClickable = true
        card.setOnClickListener { choose(p) }
        return card
    }

    private fun choose(p: YtPlaylist) {
        settings.playlistId = p.id
        settings.playlistName = p.name
        Toast.makeText(this, "Songs will be saved to ${p.name}", Toast.LENGTH_SHORT).show()
        finish()
    }

    private fun createDialog() {
        val input = EditText(this).apply {
            setText("Songs I've Discovered"); setSelectAllOnFocus(true)
            setTextColor(Ui.TEXT); inputType = InputType.TYPE_TEXT_FLAG_CAP_SENTENCES
        }
        val wrap = LinearLayout(this).apply { setPadding(Ui.dp(context, 20), Ui.dp(context, 8), Ui.dp(context, 20), 0); addView(input, Ui.vlp(context)) }
        AlertDialog.Builder(this).setTitle("New playlist name").setView(wrap)
            .setPositiveButton("Create") { _, _ ->
                val name = input.text.toString().trim().ifBlank { "Songs I've Discovered" }
                bg {
                    val r = runCatching { YouTubeApi(this).createPlaylist(name) }
                    runOnUiThread {
                        r.onSuccess { choose(it) }.onFailure { Toast.makeText(this, "Couldn't create playlist: ${it.message}", Toast.LENGTH_LONG).show() }
                    }
                }
            }.setNegativeButton("Cancel", null).show()
    }
}

class HistoryActivity : ScreenActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setup("History")
        render()
    }

    private fun render() {
        content.removeAllViews()
        val all = History.all(this)
        if (all.isEmpty()) { content.addView(Ui.text(this, "No catches yet.", 15f, Ui.MUTED)); return }
        val found = all.count { it.title.isNotBlank() }
        content.addView(Ui.text(this, "$found songs identified · ${all.size} attempts", 13f, Ui.MUTED))
        all.forEach { content.addView(MainActivity.historyRow(this, it), Ui.vlp(this, 8)) }
        content.addView(Ui.button(this, "Clear history") {
            AlertDialog.Builder(this).setTitle("Clear history?")
                .setMessage("This only clears TrackCatch's list. Songs stay in your YouTube Music playlist.")
                .setPositiveButton("Clear") { _, _ -> History.clear(this); render() }
                .setNegativeButton("Cancel", null).show()
        }, Ui.vlp(this, 20))
    }
}

class SettingsActivity : ScreenActivity() {
    private lateinit var settings: Settings
    private lateinit var backend: EditText
    private lateinit var appKey: EditText
    private lateinit var redirect: TextView
    private lateinit var testResult: TextView

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        settings = Settings(this)
        setup("Settings")
        val c = this

        content.addView(section("Recognition backend",
            "Your own server (the Supabase function in this project) holds the AudD / ACRCloud key, so no secret is stored on the phone."))
        backend = field("Backend URL", settings.backendUrl, "https://xxxx.supabase.co/functions/v1/trackcatch")
        appKey = field("App key (optional, must match TRACKCATCH_APP_KEY on the backend)", settings.appKey, "")
        testResult = Ui.text(c, "", 13f, Ui.MUTED)
        content.addView(Ui.button(c, "Test backend") { save(); test() }, Ui.vlp(c, 10))
        content.addView(testResult, Ui.vlp(c, 6))

        content.addView(section("YouTube Music", "Google sign-in is handled by your backend, so there's nothing else to enter here."), Ui.vlp(c, 24))
        content.addView(Ui.text(c, "Authorised redirect URI for your Google OAuth client (tap to copy):", 13f, Ui.MUTED), Ui.vlp(c, 12))
        redirect = Ui.text(c, "", 14f, Ui.BRIGHT).apply {
            setTextIsSelectable(false)
            setOnClickListener {
                getSystemService(ClipboardManager::class.java)!!.setPrimaryClip(ClipData.newPlainText("Redirect URI", text))
                Toast.makeText(c, "Copied", Toast.LENGTH_SHORT).show()
            }
        }
        content.addView(redirect, Ui.vlp(c, 4))
        updateRedirect()

        content.addView(Ui.button(c, "Save", primary = true) { save(); Toast.makeText(c, "Saved", Toast.LENGTH_SHORT).show(); finish() }, Ui.vlp(c, 24))
        content.addView(section("App updates", "You're on build ${Updater.current()}."), Ui.vlp(c, 24))
        val updStatus = Ui.text(c, "", 13f, Ui.MUTED)
        lateinit var updBtn: TextView
        updBtn = Ui.button(c, "Check for updates") {
            updStatus.setTextColor(Ui.MUTED); updStatus.text = "Checking…"
            bg {
                val r = runCatching { Updater.latest() }
                runOnUiThread {
                    val rel = r.getOrNull()
                    when {
                        r.isFailure || rel == null -> { updStatus.setTextColor(Ui.RED); updStatus.text = "Couldn't check: ${r.exceptionOrNull()?.message ?: "no release found"}" }
                        rel.build <= Updater.current() -> { updStatus.setTextColor(Ui.BRIGHT); updStatus.text = "You're up to date." }
                        else -> {
                            updStatus.setTextColor(Ui.BRIGHT); updStatus.text = "Build ${rel.build} is available."
                            updBtn.text = "Install build ${rel.build}"
                            updBtn.setOnClickListener {
                                updBtn.isEnabled = false
                                Updater.install(this) { msg -> updStatus.text = msg; if (msg.startsWith("Update failed")) updBtn.isEnabled = true }
                            }
                        }
                    }
                }
            }
        }
        content.addView(updBtn, Ui.vlp(c, 10))
        content.addView(updStatus, Ui.vlp(c, 6))
        content.addView(Ui.text(c, "Version ${BuildConfig.VERSION_NAME}", 12f, Ui.MUTED), Ui.vlp(c, 18))
    }

    private fun section(title: String, note: String) = LinearLayout(this).apply {
        orientation = LinearLayout.VERTICAL
        addView(Ui.text(context, title, 17f, Ui.BRIGHT, bold = true))
        addView(Ui.text(context, note, 13f, Ui.MUTED))
    }

    private fun field(label: String, value: String, hint: String): EditText {
        content.addView(Ui.text(this, label, 13f, Ui.TEXT), Ui.vlp(this, 14))
        val e = EditText(this).apply {
            setText(value); this.hint = hint
            setTextColor(Ui.TEXT); setHintTextColor(Ui.MUTED); textSize = 14f
            isSingleLine = true
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_URI or InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS
            background = Ui.rounded(Ui.SURFACE, Ui.dp(context, 12).toFloat(), Ui.BORDER, Ui.dp(context, 1))
            setPadding(Ui.dp(context, 12), Ui.dp(context, 10), Ui.dp(context, 12), Ui.dp(context, 10))
            setOnFocusChangeListener { _, _ -> updateRedirect() }
        }
        content.addView(e, Ui.vlp(this, 4))
        return e
    }

    private fun updateRedirect() {
        if (!::redirect.isInitialized) return
        val url = backend.text.toString().trim().trimEnd('/')
        redirect.text = if (url.startsWith("https://")) "$url/oauth-callback" else "(enter the backend URL first)"
    }

    private fun save() {
        settings.backendUrl = backend.text.toString()
        settings.appKey = appKey.text.toString()
        updateRedirect()
    }

    private fun test() {
        if (!settings.isBackendConfigured) { testResult.text = "The backend URL must start with https://"; return }
        testResult.setTextColor(Ui.MUTED); testResult.text = "Testing…"
        bg {
            val r = runCatching {
                val h = mutableMapOf<String, String>()
                if (settings.appKey.isNotBlank()) h["x-trackcatch-key"] = settings.appKey
                JSONObject(Http.request(settings.backendUrl + "/health", headers = h))
            }
            runOnUiThread {
                r.onSuccess {
                    val rec = it.optBoolean("providerConfigured")
                    val google = it.optBoolean("googleConfigured")
                    testResult.setTextColor(if (rec && google) Ui.BRIGHT else Ui.RED)
                    testResult.text = when {
                        rec && google -> "Backend OK · recognition: ${it.optString("provider")} · Google sign-in ready"
                        !rec -> "Backend reachable, but no recognition key is set on it (see setup guide)."
                        else -> "Backend reachable, but GOOGLE_CLIENT_ID / GOOGLE_CLIENT_SECRET aren't set on it."
                    }
                }.onFailure {
                    testResult.setTextColor(Ui.RED)
                    testResult.text = if (it is HttpException && it.code == 401) "Backend rejected the app key." else "Couldn't reach backend: ${it.message}"
                }
            }
        }
    }
}
