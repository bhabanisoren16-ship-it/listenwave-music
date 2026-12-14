package com.wave

import android.app.AlertDialog
import android.os.Bundle
import android.view.WindowManager
import androidx.activity.ComponentActivity
import androidx.lifecycle.lifecycleScope
import com.wave.data.addons.FirstPartyAddonAuth
import kotlinx.coroutines.launch

/** An explicit native approval; opening a link never authorizes a browser. */
class AddonApprovalActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.addFlags(WindowManager.LayoutParams.FLAG_SECURE)
        FirstPartyAddonAuth.init(this)
        val uri = intent?.data
        val id = uri?.getQueryParameter("id").orEmpty()
        if ((uri?.scheme != "wave" && uri?.scheme != "opentune") || uri.host != "addon-approve" || !id.matches(Regex("[A-Za-z0-9_-]{43}"))) { finish(); return }
        val waiting = AlertDialog.Builder(this).setTitle(com.wave.i18n.Tr.t("Verify Wave")).setMessage(com.wave.i18n.Tr.t("Checking this device and browser request…"))
            .setNegativeButton("Cancel") { _, _ -> finish() }.setOnCancelListener { finish() }.show()
        lifecycleScope.launch {
            try {
                val info = FirstPartyAddonAuth.pairingInfo(id)
                if (isFinishing) return@launch
                waiting.dismiss()
                if (info.optBoolean("approved")) { showResult("This browser request was already approved."); return@launch }
                // Wave Classic for computers pairs the same way, under its legacy desktop origin.
                val desktop = info.getString("origin") == DESKTOP_ORIGIN
                val asker = if (desktop) "Wave on your computer" else "your web player"
                val dialog = AlertDialog.Builder(this@AddonApprovalActivity).setTitle(if (desktop) "Allow Wave for computers?" else "Allow Wave web player?")
                    .setMessage("${if (desktop) "Wave for computers" else info.getString("origin")}\n\nCode: ${info.getString("code")}\n\nOnly allow if you started this request and this exact code is visible in $asker. Access lasts up to 12 hours.")
                    .setNegativeButton("Deny") { _, _ -> finish() }.setPositiveButton("Allow", null)
                    .setOnCancelListener { finish() }.create()
                dialog.setOnShowListener {
                    dialog.getButton(AlertDialog.BUTTON_POSITIVE).apply {
                        filterTouchesWhenObscured = true
                        setOnClickListener {
                            isEnabled = false
                            lifecycleScope.launch {
                                try { FirstPartyAddonAuth.approveBrowser(id); dialog.dismiss(); showResult(if (desktop) "Computer approved. Return to Wave on your computer." else "Browser approved. Return to the web player.") }
                                catch (e: Exception) { dialog.dismiss(); showResult(e.message ?: "Approval failed") }
                            }
                        }
                    }
                }
                dialog.show()
            } catch (e: Exception) { waiting.dismiss(); if (!isFinishing) showResult(e.message ?: "Verification failed") }
        }
    }
    private fun showResult(message: String) {
        AlertDialog.Builder(this).setTitle(com.wave.i18n.Tr.t("Wave verification")).setMessage(com.wave.i18n.Tr.t(message))
            .setPositiveButton("Done") { _, _ -> finish() }.setOnCancelListener { finish() }.show()
    }
}

/** The origin Wave Classic pairs under (services/lossless-addon/auth.mjs). */
private const val DESKTOP_ORIGIN = "opentune-desktop://app"
