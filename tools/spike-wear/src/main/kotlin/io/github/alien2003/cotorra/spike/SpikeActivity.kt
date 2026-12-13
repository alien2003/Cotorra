package io.github.alien2003.cotorra.spike

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.setValue
import androidx.wear.compose.material3.AppScaffold
import androidx.wear.compose.material3.MaterialTheme

/** Stage 1 spike entry point: the seven probe screens of docs/research/x3-spike.md. */
class SpikeActivity : ComponentActivity() {
    private var permissionRevision by mutableIntStateOf(0)

    private val permissionLauncher =
        registerForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) { result ->
            SpikeLog.event(this, "permission_result", result)
            permissionRevision++
        }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        SpikeLog.event(this, "app_open", DeviceState.read(this).asMap())
        setContent {
            MaterialTheme {
                AppScaffold {
                    SpikeApp(
                        permissionRevision = permissionRevision,
                        requestPermissions = { permissions -> permissionLauncher.launch(permissions) },
                    )
                }
            }
        }
    }

    override fun onResume() {
        super.onResume()
        // Permissions may change in the system settings while the spike is in the background.
        permissionRevision++
    }
}
