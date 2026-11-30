package openjoule.desktop

import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Window
import androidx.compose.ui.window.application
import androidx.compose.ui.window.rememberWindowState
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import openjoule.app.CookerHub
import openjoule.app.KeyValueStore
import openjoule.app.Platform
import openjoule.app.ui.OpenJouleScreen
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.Paths
import java.nio.file.StandardCopyOption
import java.util.Properties

/** Settings in a properties file, rewritten atomically on every change. */
class FileStore(private val file: Path) : KeyValueStore {
    private val props = Properties().apply { if (Files.exists(file)) Files.newBufferedReader(file).use { load(it) } }

    @Synchronized override fun get(key: String): String? = props.getProperty(key)

    @Synchronized override fun put(key: String, value: String?) {
        if (value == null) props.remove(key) else props.setProperty(key, value)
        Files.createDirectories(file.parent)
        val tmp = file.resolveSibling("${file.fileName}.tmp")
        Files.newBufferedWriter(tmp).use { props.store(it, "OpenJoule settings") }
        Files.move(tmp, file, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE)
    }
}

class DesktopPlatform : Platform {
    private val configDir = System.getenv("XDG_CONFIG_HOME")?.let { Paths.get(it) } ?: Paths.get(System.getProperty("user.home"), ".config")
    override val store = FileStore(configDir.resolve("openjoule/prefs.properties"))
    private var runner: Job? = null

    override fun scan() = scanBluez()

    override fun link(address: String) = BluezGattLink(address)

    override fun elapsedMillis() = System.nanoTime() / 1_000_000

    // The window owns the cook; closing it asks first (see main).
    override fun keepCookAlive(hub: CookerHub) {
        if (runner?.isActive != true) runner = hub.scope.launch { hub.runSession() }
    }

    override val pairingHint = "If this is the first time, accept the pairing request on the cooker or in your Bluetooth settings."
}

fun main() = application {
    val hub = remember { CookerHub(DesktopPlatform()) }
    var confirmClose by remember { mutableStateOf(false) }
    LaunchedEffect(Unit) { runCatching { hub.resumeIfInterrupted() } }
    Window(
        onCloseRequest = { if (hub.session.value != null) confirmClose = true else exitApplication() },
        title = "OpenJoule",
        state = rememberWindowState(width = 560.dp, height = 900.dp),
    ) {
        MaterialTheme(colorScheme = if (isSystemInDarkTheme()) darkColorScheme() else lightColorScheme()) {
            OpenJouleScreen(hub)
            if (confirmClose) {
                AlertDialog(
                    onDismissRequest = { confirmClose = false },
                    title = { Text("A cook is running") },
                    text = {
                        Text(
                            "Closing stops OpenJoule watching this cook. The cooker keeps heating at its current setpoint, " +
                                "so a Turbo preheat will not be turned down. Open OpenJoule again to pick the cook back up.",
                        )
                    },
                    confirmButton = { TextButton(onClick = { exitApplication() }) { Text("Close anyway") } },
                    dismissButton = { TextButton(onClick = { confirmClose = false }) { Text("Keep open") } },
                )
            }
        }
    }
}
