package bobko.webshortcuts

import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.content.pm.ShortcutInfo
import android.content.pm.ShortcutManager
import android.os.Bundle
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.Image
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ExposedDropdownMenuAnchorType
import androidx.compose.material3.ExposedDropdownMenuBox
import androidx.compose.material3.ExposedDropdownMenuDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TextFieldDefaults
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.core.content.getSystemService
import androidx.core.graphics.drawable.toBitmap
import androidx.core.net.toUri
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.util.UUID

private const val SHORTCUT_ID_PREFIX = "bobko-web-shortcut-"

private data class WebShortcut(val id: String, val name: String, val url: String, val packageName: String?)

private data class EditorState(val id: String?, val name: String, val url: String, val packageName: String?)

private data class AppChoice(val packageName: String, val label: String)

class MainActivity : ComponentActivity() {
    private val refreshKey = mutableIntStateOf(0)

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        setContent {
            val colorScheme = if (isSystemInDarkTheme()) darkColorScheme() else lightColorScheme()
            MaterialTheme(colorScheme = colorScheme) {
                Surface(modifier = Modifier.fillMaxSize()) {
                    ShortcutsScreen(refreshKey = refreshKey.intValue)
                }
            }
        }
    }

    // Pinning is confirmed by the user in a system dialog, so a freshly created shortcut only
    // shows up in pinnedShortcuts once we come back to the foreground. Reload the list then.
    override fun onResume() {
        super.onResume()
        refreshKey.intValue++
    }
}

@Composable private fun ShortcutsScreen(refreshKey: Int) {
    val context = LocalContext.current
    var shortcuts by remember { mutableStateOf(emptyList<WebShortcut>()) }
    var editor by remember { mutableStateOf<EditorState?>(null) }
    val scope = rememberCoroutineScope()

    LaunchedEffect(refreshKey) {
        shortcuts = loadShortcuts(context)
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .safeDrawingPadding()
            .padding(24.dp),
        verticalArrangement = Arrangement.spacedBy(16.dp),
    ) {
        Text("Web Shortcuts", style = MaterialTheme.typography.headlineSmall)

        Button(
            onClick = { editor = EditorState(id = null, name = "", url = "", packageName = null) },
            modifier = Modifier.fillMaxWidth(),
        ) {
            Text("New shortcut")
        }

        if (shortcuts.isEmpty()) {
            Text(
                "No shortcuts yet. Tap \"New shortcut\" to create one.",
                style = MaterialTheme.typography.bodyMedium,
            )
        } else {
            LazyColumn(
                modifier = Modifier
                    .fillMaxWidth()
                    .weight(1f),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                items(shortcuts, key = { it.id }) { shortcut ->
                    Card(
                        onClick = { editor = EditorState(shortcut.id, shortcut.name, shortcut.url, shortcut.packageName) },
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Column(modifier = Modifier.padding(16.dp)) {
                            Text(shortcut.name, style = MaterialTheme.typography.titleMedium)
                            Text(shortcut.url, style = MaterialTheme.typography.bodySmall)
                        }
                    }
                }
            }
        }
    }

    editor?.let { state ->
        ShortcutEditorDialog(
            state = state,
            onDismiss = {
                editor = null
            },
            onSave = { name, url, scheme, packageName ->
                scope.launch {
                    if (upsertShortcut(context, state.id, name.trim(), url.trim(), scheme, packageName)) {
                        editor = null
                        shortcuts = loadShortcuts(context)
                    } else {
                        // todo show the error
                    }
                }
            },
        )
    }
}

@Composable private fun ShortcutEditorDialog(
    state: EditorState,
    onDismiss: () -> Unit,
    onSave: (name: String, url: String, scheme: Scheme, packageName: String?) -> Unit,
) {
    val context = LocalContext.current
    var name by remember(state) { mutableStateOf(state.name) }
    var url by remember(state) { mutableStateOf(state.url) }
    var packageName by remember(state) { mutableStateOf(state.packageName) }
    val scheme = Scheme.deduceFromUri(url.trim())
    val apps = remember(scheme, url.trim()) {
        scheme?.let { queryApps(context, it.createIntent(url.trim())) }.orEmpty()
    }
    val selectedApp = apps.find { it.packageName == packageName }
    val creating = state.id == null

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(if (creating) "New shortcut" else "Edit shortcut") },
        text = {
            Column {
                OutlinedTextField(
                    value = name,
                    onValueChange = { name = it },
                    label = { Text("Shortcut name") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                )
                Spacer(Modifier.height(16.dp))

                Text("Supported URL schemes: ${Scheme.entries.joinToString()}", color = disabledTextColor)
                Spacer(Modifier.height(4.dp))
                val isError = url.isNotBlank() && scheme == null
                OutlinedTextField(
                    value = url,
                    onValueChange = { url = it },
                    label = { Text("Shortcut URL") },
                    isError = isError,
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                    supportingText = {
                        Text(
                            "Unrecognized URL scheme",
                            color = MaterialTheme.colorScheme.error,
                            modifier = Modifier.visible(isError)
                        )
                    }
                )
                AppPicker(
                    apps = apps,
                    selected = selectedApp,
                    onSelect = { packageName = it?.packageName },
                )
            }
        },
        confirmButton = {
            TextButton(
                onClick = { scheme?.let { onSave(name, url, it, selectedApp?.packageName) } },
                enabled = name.isNotBlank() && url.isNotBlank() && scheme != null,
            ) {
                Text(if (creating) "Create" else "Save")
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) { Text("Cancel") }
        },
    )
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable private fun AppPicker(
    apps: List<AppChoice>,
    selected: AppChoice?,
    onSelect: (AppChoice?) -> Unit,
) {
    var expanded by remember { mutableStateOf(false) }
    ExposedDropdownMenuBox(expanded = expanded, onExpandedChange = { expanded = it }) {
        OutlinedTextField(
            value = selected?.label ?: "System default",
            onValueChange = {},
            readOnly = true,
            singleLine = true,
            label = { Text("Open with") },
            leadingIcon = selected?.let { { AppIcon(it.packageName) } },
            trailingIcon = { ExposedDropdownMenuDefaults.TrailingIcon(expanded = expanded) },
            modifier = Modifier
                .menuAnchor(ExposedDropdownMenuAnchorType.PrimaryNotEditable)
                .fillMaxWidth(),
        )
        ExposedDropdownMenu(expanded = expanded, onDismissRequest = { expanded = false }) {
            DropdownMenuItem(
                text = { Text("System default") },
                onClick = {
                    onSelect(null)
                    expanded = false
                },
            )
            apps.forEach { app ->
                DropdownMenuItem(
                    text = { Text(app.label) },
                    leadingIcon = { AppIcon(app.packageName) },
                    onClick = {
                        onSelect(app)
                        expanded = false
                    },
                )
            }
        }
    }
}

@Composable private fun AppIcon(packageName: String) {
    val context = LocalContext.current
    val icon = remember(packageName) {
        runCatching { context.packageManager.getApplicationIcon(packageName).toBitmap().asImageBitmap() }.getOrNull()
    }
    if (icon != null) {
        Image(bitmap = icon, contentDescription = null, modifier = Modifier.size(24.dp))
    }
}

private fun queryApps(context: Context, intent: Intent): List<AppChoice> {
    val packageManager = context.packageManager
    return packageManager.queryIntentActivities(intent, PackageManager.MATCH_ALL)
        .distinctBy { it.activityInfo.packageName }
        .map { AppChoice(it.activityInfo.packageName, it.loadLabel(packageManager).toString()) }
        .sortedBy { it.label.lowercase() }
}

private suspend fun loadShortcuts(context: Context): List<WebShortcut> {
    val shortcutManager = context.getSystemService<ShortcutManager>() ?: return emptyList()
    return withContext(Dispatchers.IO) {
        // 'shortcutManager.pinnedShortcuts' may take several seconds to complete,
        // so it should only be called from a worker thread.
        shortcutManager.pinnedShortcuts
            .filter { it.id.startsWith(SHORTCUT_ID_PREFIX) }
            .map { info ->
                WebShortcut(
                    id = info.id,
                    name = info.shortLabel?.toString().orEmpty(),
                    // The publisher app keeps access to the intent, so we can recover the URL.
                    url = info.intent?.data?.toString().orEmpty(),
                    packageName = info.intent?.`package`,
                )
            }
    }
}

private enum class Scheme {
    http, mailto;

    companion object {
        fun deduceFromUri(uri: String): Scheme? = when {
            uri.startsWith("mailto:") -> mailto
            uri.startsWith("http://") || uri.startsWith("https://") -> http
            else -> null
        }
    }

    fun createIntent(url: String): Intent {
        val action = when (this) {
            http -> Intent.ACTION_VIEW
            mailto -> Intent.ACTION_SENDTO
        }
        return Intent(action, url.toUri())
    }
}

private fun upsertShortcut(
    context: Context,
    id: String?,
    name: String,
    url: String,
    scheme: Scheme,
    packageName: String?,
): Boolean {
    if (name.isBlank() || url.isBlank()) {
        Toast.makeText(context, "Please fill in both fields", Toast.LENGTH_SHORT).show()
        return false
    }

    val shortcutManager = context.getSystemService<ShortcutManager>()
    if (shortcutManager == null || !shortcutManager.isRequestPinShortcutSupported) {
        Toast.makeText(context, "Your launcher does not support pinning shortcuts", Toast.LENGTH_LONG).show()
        return false
    }

    val intent = scheme.createIntent(url)
        .setPackage(packageName)
        .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)

    val icon = when (scheme) {
        Scheme.http -> android.graphics.drawable.Icon.createWithResource(context, R.mipmap.ic_shortcut_http)
        Scheme.mailto -> android.graphics.drawable.Icon.createWithResource(context, R.mipmap.ic_shortcut_mailto)
    }

    val shortcut = ShortcutInfo.Builder(context, id ?: "$SHORTCUT_ID_PREFIX${UUID.randomUUID()}")
        .setShortLabel(name)
        .setLongLabel(name)
        .setIcon(icon)
        .setIntent(intent)
        .build()

    if (id == null) {
        shortcutManager.requestPinShortcut(shortcut, null)
    } else {
        val updated = shortcutManager.updateShortcuts(listOf(shortcut))
        if (!updated) {
            Toast.makeText(context, "Could not update the shortcut", Toast.LENGTH_LONG).show()
            return false
        }
    }
    return true
}

private val disabledTextColor: Color
    @Composable get() = TextFieldDefaults.colors().disabledTextColor

fun Modifier.visible(state: Boolean): Modifier = if (state) alpha(1f) else alpha(0f)
