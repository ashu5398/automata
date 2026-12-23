package com.automata.ui

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Bundle
import android.os.SystemClock
import android.provider.Settings
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.result.contract.ActivityResultContracts
import com.automata.service.AutomataAccessibilityService

/**
 * Asks for the microphone on behalf of the Talk button in the floating bar. Only an activity can
 * ask for a permission, and the bar belongs to a service, so this see-through one shows nothing
 * but the system's own question and goes away with the answer. On yes, listening starts: that is
 * what the tap on Talk was for.
 */
class MicPermissionActivity : ComponentActivity() {
    private var askedAt = 0L

    private val ask = registerForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        when {
            granted -> AutomataAccessibilityService.instance?.startMic()
            // Android stops showing its question after it has been refused twice and answers no
            // at once. The only way left is the app's page in Settings, so go there.
            SystemClock.uptimeMillis() - askedAt < ANSWERED_BY_SYSTEM_MS -> {
                Toast.makeText(this, "Allow the microphone for Automata under Permissions.", Toast.LENGTH_LONG).show()
                startActivity(
                    Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.fromParts("package", packageName, null))
                        .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
                )
            }
        }
        finish()
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        if (checkSelfPermission(Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED) {
            AutomataAccessibilityService.instance?.startMic()
            finish()
            return
        }
        // A rotation recreates this activity while the question is still up: do not ask twice.
        if (savedInstanceState == null) {
            askedAt = SystemClock.uptimeMillis()
            ask.launch(Manifest.permission.RECORD_AUDIO)
        }
    }

    private companion object {
        const val ANSWERED_BY_SYSTEM_MS = 350L
    }
}
