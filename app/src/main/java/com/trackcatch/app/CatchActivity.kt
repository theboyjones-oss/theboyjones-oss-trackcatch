package com.trackcatch.app

import android.Manifest
import android.app.Activity
import android.content.Intent
import android.content.pm.PackageManager
import android.media.projection.MediaProjectionConfig
import android.media.projection.MediaProjectionManager
import android.os.Build
import android.os.Bundle
import android.widget.Toast

/**
 * Invisible activity that every Catch Song tap goes through (app button and home-screen widget).
 * It handles the runtime permissions and Android's screen-audio consent dialog, starts
 * [CatchService] while TrackCatch is in the foreground (required by Android 14+), then closes.
 */
class CatchActivity : Activity() {
    private val reqPerms = 11
    private val reqProjection = 12
    private lateinit var settings: Settings
    private var identifyOnly = false

    companion object {
        /** Starts Identify Song: find the song, then ask before saving it. */
        const val EXTRA_IDENTIFY_ONLY = "identifyOnly"
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        settings = Settings(this)
        identifyOnly = intent.getBooleanExtra(EXTRA_IDENTIFY_ONLY, false)
        if (savedInstanceState != null) return

        if (CatchState.isBusy) {
            // Second tap while listening = stop.
            startService(Intent(this, CatchService::class.java).setAction(CatchService.ACTION_STOP))
            finish(); return
        }
        if (!settings.isBackendConfigured) {
            Toast.makeText(this, "Set your TrackCatch backend URL first", Toast.LENGTH_LONG).show()
            startActivity(Intent(this, SettingsActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
            finish(); return
        }
        val needed = buildList {
            if (checkSelfPermission(Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) add(Manifest.permission.RECORD_AUDIO)
            if (Build.VERSION.SDK_INT >= 33 && checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED)
                add(Manifest.permission.POST_NOTIFICATIONS)
        }
        if (needed.isNotEmpty()) requestPermissions(needed.toTypedArray(), reqPerms) else afterPermissions()
    }

    override fun onRequestPermissionsResult(requestCode: Int, permissions: Array<out String>, grantResults: IntArray) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        if (requestCode == reqPerms) afterPermissions()
    }

    private fun micGranted() = checkSelfPermission(Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED

    private fun afterPermissions() {
        if (!micGranted()) {
            // Android requires RECORD_AUDIO even for capturing other apps' playback.
            Toast.makeText(this, "TrackCatch needs audio permission to hear music", Toast.LENGTH_LONG).show()
            CatchState.update(CatchState.Snapshot(CatchState.Phase.FAILED, 0, "Audio permission was declined."))
            finish(); return
        }
        if (settings.captureMode == "mic") { startCatch(0, null); return }
        val mpm = getSystemService(MediaProjectionManager::class.java)!!
        val consent = if (Build.VERSION.SDK_INT >= 34)
            mpm.createScreenCaptureIntent(MediaProjectionConfig.createConfigForDefaultDisplay())
        else mpm.createScreenCaptureIntent()
        @Suppress("DEPRECATION")
        startActivityForResult(consent, reqProjection)
    }

    @Deprecated("Activity result API kept framework-only")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        if (requestCode != reqProjection) return
        if (resultCode == RESULT_OK && data != null) startCatch(resultCode, data)
        else {
            Toast.makeText(this, "Phone audio not allowed — using the microphone", Toast.LENGTH_SHORT).show()
            startCatch(0, null)
        }
    }

    private fun startCatch(resultCode: Int, data: Intent?) {
        CatchState.update(CatchState.Snapshot(CatchState.Phase.LISTENING, 30, "Starting…", identifyOnly = identifyOnly))
        val i = Intent(this, CatchService::class.java)
            .setAction(CatchService.ACTION_START)
            .putExtra(CatchService.EXTRA_RESULT_CODE, resultCode)
            .putExtra(CatchService.EXTRA_IDENTIFY_ONLY, identifyOnly)
        if (data != null) i.putExtra(CatchService.EXTRA_PROJECTION_DATA, data)
        startForegroundService(i)
        // Stay (invisibly) in the foreground a moment so Android grants the service "while in use" mic access.
        window.decorView.postDelayed({ finish() }, 700)
    }
}
