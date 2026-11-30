package io.github.chinmay28.homeapi.phone

import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import io.github.chinmay28.homeapi.BuildConfig
import io.github.chinmay28.homeapi.R
import io.github.chinmay28.homeapi.core.ExportData
import io.github.chinmay28.homeapi.core.ImportFile
import io.github.chinmay28.homeapi.core.ImportMode
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * The web GUI's Settings: appearance, this app (the mode, and the switch to a
 * server), export, import — plus what the phone app does not do yet.
 */
@Composable
fun SettingsScreen(model: PhoneModel, modeAction: String, switchMode: () -> Unit, appSettings: () -> Unit, devBadge: () -> Unit) {
    val t = Tokens.current
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var notice by remember { mutableStateOf<Pair<Boolean, String>?>(null) }
    var pending by remember { mutableStateOf<ExportData?>(null) }
    var importMode by remember { mutableStateOf(ImportMode.MERGE) }
    var importFile by remember { mutableStateOf<Uri?>(null) }
    var importing by remember { mutableStateOf(false) }

    val save = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/json")) { uri ->
        val data = pending ?: return@rememberLauncherForActivityResult
        pending = null
        if (uri == null) return@rememberLauncherForActivityResult
        scope.launch {
            notice = try {
                withContext(Dispatchers.IO) {
                    context.contentResolver.openOutputStream(uri, "wt")!!.use { it.write(data.write().toByteArray(Charsets.UTF_8)) }
                }
                true to "Exported ${data.entries.size} entries"
            } catch (e: Exception) {
                false to (e.message ?: "Could not save the export")
            }
        }
    }
    val pick = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri -> if (uri != null) importFile = uri }

    Notice(notice) { notice = null }
    PageTitle("Settings")
    Spacer(Modifier.height(14.dp))

    HCard {
        CardTitle("Appearance")
        CardHint(
            "Saved on this phone. " + when (model.theme) {
                ThemePref.SYSTEM -> "Following your system."
                else -> "Pinned to ${model.theme.label.lowercase()}, ignoring your system setting."
            },
        )
        Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            for (p in ThemePref.entries) HButton(p.label, { model.chooseTheme(p) }, kind = if (model.theme == p) Kind.ACTIVE else Kind.PLAIN, small = true)
        }
    }
    Spacer(Modifier.height(14.dp))

    HCard {
        CardTitle("This app")
        CardHint("HomeAPI is running on this phone, with its data in this app's private storage. Switching to a server keeps it here, untouched, for when you switch back.")
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            HButton(modeAction, switchMode, kind = Kind.PRIMARY)
            HButton("App settings", appSettings)
        }
    }
    Spacer(Modifier.height(14.dp))

    HCard {
        CardTitle("Export Data")
        CardHint("Save all entries as a JSON file — the same file a HomeAPI server exports, so it imports on either.")
        HButton("Export Data", {
            scope.launch {
                val data = model.read { export() }
                pending = data
                save.launch(data.fileName())
            }
        }, kind = Kind.PRIMARY)
    }
    Spacer(Modifier.height(14.dp))

    HCard {
        CardTitle("Import Data")
        CardHint("Import entries from a file a HomeAPI server or this app exported.")
        Text("File", fontSize = 13.sp, color = t.text, modifier = Modifier.padding(bottom = 4.dp))
        HButton(importFile?.lastPathSegment?.substringAfterLast('/') ?: "Choose a file…", { pick.launch(arrayOf("application/json", "text/*", "application/octet-stream")) }, modifier = Modifier.fillMaxWidth())
        Spacer(Modifier.height(12.dp))
        Text("Import Mode", fontSize = 13.sp, color = t.text, modifier = Modifier.padding(bottom = 4.dp))
        Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            HButton("Merge (skip existing)", { importMode = ImportMode.MERGE }, kind = if (importMode == ImportMode.MERGE) Kind.ACTIVE else Kind.PLAIN, small = true)
            HButton("Replace (overwrite existing)", { importMode = ImportMode.REPLACE }, kind = if (importMode == ImportMode.REPLACE) Kind.ACTIVE else Kind.PLAIN, small = true)
        }
        Spacer(Modifier.height(12.dp))
        HButton(if (importing) "Importing..." else "Import", {
            val uri = importFile ?: return@HButton
            importing = true
            scope.launch {
                notice = try {
                    val text = withContext(Dispatchers.IO) {
                        context.contentResolver.openInputStream(uri)!!.use { it.readBytes().toString(Charsets.UTF_8) }
                    }
                    val entries = ImportFile.parse(text)
                    val r = model.write { import(entries, importMode) }
                    importFile = null
                    true to "Imported: ${r.imported}, Skipped: ${r.skipped}, Errors: ${r.errors}"
                } catch (e: Exception) {
                    false to (e.message ?: "Import failed")
                } finally {
                    importing = false
                }
            }
        }, kind = Kind.PRIMARY, enabled = importFile != null && !importing)
    }
    Spacer(Modifier.height(14.dp))

    HCard {
        CardTitle("About")
        CardHint("HomeAPI ${BuildConfig.VERSION_NAME}, on this phone.")
        Text(context.getString(R.string.not_on_phone_title), fontSize = 14.sp, color = t.text)
        Text(context.getString(R.string.not_on_phone_list), fontSize = 13.sp, color = t.muted, modifier = Modifier.padding(top = 4.dp, bottom = 12.dp))
        HButton("Developer · github.com/chinmay28", devBadge, kind = Kind.GHOST, small = true)
    }
}
