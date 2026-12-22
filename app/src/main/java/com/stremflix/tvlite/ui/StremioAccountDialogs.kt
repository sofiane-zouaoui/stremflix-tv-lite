package com.stremflix.tvlite.ui

import android.content.Context
import android.view.LayoutInflater
import android.widget.EditText
import android.widget.Toast
import androidx.appcompat.app.AlertDialog
import com.stremflix.tvlite.R
import com.stremflix.tvlite.StremflixApp
import com.stremflix.tvlite.data.StremioSync
import com.stremflix.tvlite.model.SyncResult
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * Shared TV-friendly Stremio account login & one-way sync dialogs.
 * Supports:
 * 1) Link Code (easiest with a TV remote — approve on your phone)
 * 2) Email & Password (official api.strem.io/api/login)
 * 3) Auth Key (for Google / Facebook accounts)
 */
object StremioAccountDialogs {

    fun showAccountMenu(
        context: Context,
        scope: CoroutineScope,
        onUpdated: () -> Unit
    ) {
        val prefs = StremflixApp.prefs
        if (prefs.stremioAuthKey.isBlank()) {
            showSignInChooser(context, scope, onUpdated)
        } else {
            val email = prefs.stremioEmail.ifBlank { "Signed in" }
            AlertDialog.Builder(context)
                .setTitle("Stremio Account ($email)")
                .setItems(
                    arrayOf(
                        "Sync Now (Import All Plugins & Library)",
                        "Sign Out"
                    )
                ) { _, which ->
                    when (which) {
                        0 -> runSyncNow(context, scope, onUpdated)
                        1 -> {
                            val oldKey = prefs.stremioAuthKey
                            prefs.clearStremioSession()
                            scope.launch(Dispatchers.IO) {
                                StremflixApp.sync.logoutBestEffort(oldKey)
                            }
                            Toast.makeText(context, "Signed out (local addons kept)", Toast.LENGTH_SHORT).show()
                            onUpdated()
                        }
                    }
                }
                .setNegativeButton("Close", null)
                .show()
        }
    }

    fun showSignInChooser(
        context: Context,
        scope: CoroutineScope,
        onUpdated: () -> Unit
    ) {
        AlertDialog.Builder(context)
            .setTitle("Sign in to Stremio (One-Way Sync)")
            .setItems(
                arrayOf(
                    "Link Code (Easy for TV Remote)",
                    "Email & Password",
                    "Paste Auth Key (Google/Facebook)"
                )
            ) { _, which ->
                when (which) {
                    0 -> showLinkCodeFlow(context, scope, onUpdated)
                    1 -> showEmailPasswordDialog(context, scope, onUpdated)
                    2 -> showAuthKeyDialog(context, scope, onUpdated)
                }
            }
            .setNegativeButton("Cancel", null)
            .show()
    }

    private fun showEmailPasswordDialog(
        context: Context,
        scope: CoroutineScope,
        onUpdated: () -> Unit
    ) {
        val view = LayoutInflater.from(context).inflate(R.layout.dialog_stremio_login, null)
        val etEmail = view.findViewById<EditText>(R.id.et_stremio_email)
        val etPass = view.findViewById<EditText>(R.id.et_stremio_password)

        AlertDialog.Builder(context)
            .setTitle("Stremio Email & Password")
            .setView(view)
            .setPositiveButton("Sign In & Import") { _, _ ->
                val email = etEmail.text.toString().trim()
                val pass = etPass.text.toString()
                if (email.isBlank() || pass.isBlank()) {
                    Toast.makeText(context, "Enter email and password", Toast.LENGTH_SHORT).show()
                    return@setPositiveButton
                }
                Toast.makeText(context, "Signing in…", Toast.LENGTH_SHORT).show()
                scope.launch {
                    val res = withContext(Dispatchers.IO) {
                        runCatching { StremflixApp.sync.loginWithPassword(email, pass) }
                    }
                    res.onSuccess { session ->
                        finishSignInAndSync(context, scope, session, onUpdated)
                    }.onFailure { err ->
                        Toast.makeText(context, "Login failed: ${err.message}", Toast.LENGTH_LONG).show()
                    }
                }
            }
            .setNegativeButton("Cancel", null)
            .show()
    }

    private fun showAuthKeyDialog(
        context: Context,
        scope: CoroutineScope,
        onUpdated: () -> Unit
    ) {
        val input = EditText(context).apply {
            hint = "Paste Stremio auth key"
            isSingleLine = true
            setPadding(36, 28, 36, 28)
        }
        AlertDialog.Builder(context)
            .setTitle("Stremio Auth Key")
            .setMessage("On web.stremio.com DevTools Console run:\nJSON.parse(localStorage.getItem(\"profile\")).auth.key")
            .setView(input)
            .setPositiveButton("Connect & Import") { _, _ ->
                val rawKey = input.text.toString().trim()
                if (rawKey.isBlank()) return@setPositiveButton
                scope.launch {
                    val res = withContext(Dispatchers.IO) {
                        runCatching { StremflixApp.sync.verifyAuthKey(rawKey) }
                    }
                    res.onSuccess { session ->
                        finishSignInAndSync(context, scope, session, onUpdated)
                    }.onFailure { err ->
                        Toast.makeText(context, "Invalid key: ${err.message}", Toast.LENGTH_LONG).show()
                    }
                }
            }
            .setNegativeButton("Cancel", null)
            .show()
    }

    private fun showLinkCodeFlow(
        context: Context,
        scope: CoroutineScope,
        onUpdated: () -> Unit
    ) {
        var pollJob: Job? = null
        val dialog = AlertDialog.Builder(context)
            .setTitle("Link Stremio Account")
            .setMessage("Requesting link code from link.stremio.com…")
            .setNegativeButton("Cancel") { _, _ -> pollJob?.cancel() }
            .setOnCancelListener { pollJob?.cancel() }
            .show()

        pollJob = scope.launch {
            val challengeRes = withContext(Dispatchers.IO) {
                runCatching { StremflixApp.sync.createLinkChallenge() }
            }
            val challenge = challengeRes.getOrElse { err ->
                dialog.setMessage("Failed to create link code:\n${err.message}")
                return@launch
            }
            dialog.setMessage(
                "On your phone or PC, open:\n\n" +
                    "${challenge.linkUrl}\n\n" +
                    "Code:  ${challenge.code}\n\n" +
                    "Waiting for approval…"
            )
            val deadline = System.currentTimeMillis() + 5 * 60_000L
            while (isActive && dialog.isShowing && System.currentTimeMillis() < deadline) {
                delay(3000L)
                val session = withContext(Dispatchers.IO) {
                    runCatching { StremflixApp.sync.pollLinkChallenge(challenge.code) }.getOrNull()
                }
                if (session != null) {
                    dialog.dismiss()
                    finishSignInAndSync(context, scope, session, onUpdated)
                    return@launch
                }
            }
            if (dialog.isShowing) {
                dialog.setMessage("Link code expired. Please try again.")
            }
        }
    }

    private fun finishSignInAndSync(
        context: Context,
        scope: CoroutineScope,
        session: StremioSync.AuthSession,
        onUpdated: () -> Unit
    ) {
        StremflixApp.prefs.stremioAuthKey = session.authKey
        StremflixApp.prefs.stremioEmail = session.email
        Toast.makeText(context, "Signed in as ${session.email}. Importing plugins…", Toast.LENGTH_SHORT).show()
        runSyncNow(context, scope, onUpdated)
    }

    fun runSyncNow(
        context: Context,
        scope: CoroutineScope,
        onUpdated: () -> Unit
    ) {
        val key = StremflixApp.prefs.stremioAuthKey
        if (key.isBlank()) {
            showSignInChooser(context, scope, onUpdated)
            return
        }
        scope.launch {
            val res = withContext(Dispatchers.IO) {
                runCatching { StremflixApp.sync.syncAllIntoDb(key, StremflixApp.db) }
            }
            res.onSuccess { summary ->
                StremflixApp.prefs.lastSyncAt = System.currentTimeMillis()
                Toast.makeText(context, formatSummary(summary), Toast.LENGTH_LONG).show()
                onUpdated()
            }.onFailure { err ->
                Toast.makeText(context, "Sync failed: ${err.message}", Toast.LENGTH_LONG).show()
            }
        }
    }

    private fun formatSummary(r: SyncResult): String =
        "Synced ${r.addonsTotal} plugins (+${r.addonsAdded} new), ${r.libraryTotal} library (+${r.libraryAdded} new)"
}
