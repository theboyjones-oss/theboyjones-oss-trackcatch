package com.trackcatch.app

import android.app.Activity
import android.content.Intent
import android.os.Bundle
import android.widget.Toast

/** Receives trackcatch://callback?code=…&state=… after Google sign-in and finishes the PKCE exchange. */
class AuthCallbackActivity : Activity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        handle(intent)
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        handle(intent)
    }

    private fun handle(intent: Intent?) {
        val uri = intent?.data
        val error = uri?.getQueryParameter("error")
        val code = uri?.getQueryParameter("code")
        if (uri == null || error != null || code == null) {
            Toast.makeText(this, "Google sign-in cancelled${error?.let { " ($it)" } ?: ""}", Toast.LENGTH_LONG).show()
            openMain(); return
        }
        val state = uri.getQueryParameter("state")
        Thread {
            val result = runCatching { YouTubeAuth(this).completeAuthorization(code, state) }
            runOnUiThread {
                result.onSuccess {
                    Toast.makeText(this, "YouTube Music connected", Toast.LENGTH_SHORT).show()
                    if (Settings(this).playlistId == null)
                        startActivity(Intent(this, PlaylistActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
                    else openMain()
                    finish()
                }.onFailure {
                    val msg = (it as? HttpException)?.body?.take(200) ?: it.message
                    Toast.makeText(this, "Google sign-in failed: $msg", Toast.LENGTH_LONG).show()
                    openMain()
                }
            }
        }.start()
    }

    private fun openMain() {
        startActivity(Intent(this, MainActivity::class.java)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP))
        finish()
    }
}
