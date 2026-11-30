package io.github.chinmay28.homeapi.phone

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import io.github.chinmay28.homeapi.core.Entry
import io.github.chinmay28.homeapi.core.EntryValue
import kotlinx.coroutines.launch
import java.text.DateFormat
import java.util.Date

/** The web GUI's Entry Detail: the fields, Edit (category, key, value) and Delete. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun EntryDetailScreen(model: PhoneModel, id: Long, back: () -> Unit) {
    val t = Tokens.current
    val scope = rememberCoroutineScope()
    var entry by remember { mutableStateOf<Entry?>(null) }
    var loaded by remember { mutableStateOf(false) }
    var editing by rememberSaveable { mutableStateOf(false) }
    var category by rememberSaveable { mutableStateOf("") }
    var key by rememberSaveable { mutableStateOf("") }
    var value by rememberSaveable { mutableStateOf("") }
    var keyError by remember { mutableStateOf<String?>(null) }
    var notice by remember { mutableStateOf<Pair<Boolean, String>?>(null) }
    var confirm by remember { mutableStateOf(false) }

    LaunchedEffect(id, model.revision) {
        val e = model.read { get(id) }
        entry = e
        loaded = true
        // Edit the stored text, not a reading of it: opening and saving an
        // entry never reflows JSON someone formatted by hand.
        if (e != null && !editing) {
            category = e.category; key = e.key; value = e.value
        }
    }

    Notice(notice) { notice = null }
    if (confirm) {
        Confirm("Delete this entry?", "Delete", onConfirm = {
            scope.launch {
                model.write { delete(id) }
                back()
            }
        }, onDismiss = { confirm = false })
    }

    val e = entry
    if (!loaded) { HCard { Text("Loading...", color = t.muted) }; return }
    if (e == null) { HCard { Text("Entry not found.", color = t.text) }; return }

    PageTitle("Entry Detail")
    Spacer(Modifier.height(10.dp))
    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        HButton("Back", back)
        if (!editing) HButton("Edit", { editing = true }, kind = Kind.PRIMARY)
        HButton("Delete", { confirm = true }, kind = Kind.DANGER)
    }
    Spacer(Modifier.height(14.dp))

    HCard {
        if (editing) {
            Field("Category", category, { category = it })
            Field("Key", key, { key = it; keyError = null }, mono = true, error = keyError)
            ValueField(value, { value = it })
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                HButton("Save", {
                    if (key.isEmpty()) { keyError = "Fill in this field."; return@HButton }
                    scope.launch {
                        try {
                            model.write { update(id, category = category, key = key, value = value) }
                            editing = false
                            notice = true to "Entry updated"
                        } catch (x: Exception) {
                            notice = false to (x.message ?: "Failed to update entry")
                        }
                    }
                }, kind = Kind.PRIMARY)
                HButton("Cancel", {
                    editing = false
                    category = e.category; key = e.key; value = e.value
                })
            }
        } else {
            Detail("ID") { Text(e.id.toString(), color = t.text, fontFamily = Mono) }
            Detail("Category") { Badge(e.category) }
            Detail("Key") { SelectionContainer { Text(e.key, color = t.text, fontFamily = Mono, fontSize = 17.sp, fontWeight = FontWeight.SemiBold) } }
            val json = EntryValue.isJson(e.value)
            Detail("Value", badge = json) {
                val shown = EntryValue.readable(e.value)
                SelectionContainer(
                    Modifier.fillMaxWidth().background(t.surfaceSunken, Radius).border(1.dp, t.border, Radius).padding(12.dp)
                        .let { if (json) it.horizontalScroll(rememberScrollState()) else it },
                ) {
                    if (shown.isEmpty()) {
                        Text("empty", color = t.muted, fontStyle = FontStyle.Italic)
                    } else {
                        Text(shown, color = t.text, fontSize = 14.sp, fontFamily = if (json) Mono else null, softWrap = !json)
                    }
                }
            }
            Detail("Created") { Text(DateFormat.getDateTimeInstance().format(Date.from(e.createdAt)), color = t.muted, fontSize = 14.sp) }
            Detail("Updated") { Text(DateFormat.getDateTimeInstance().format(Date.from(e.updatedAt)), color = t.muted, fontSize = 14.sp) }
        }
    }
}

@Composable
private fun Detail(label: String, badge: Boolean = false, content: @Composable () -> Unit) {
    val t = Tokens.current
    Column(Modifier.fillMaxWidth().padding(bottom = 14.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.padding(bottom = 4.dp)) {
            Text(label.uppercase(), color = t.muted, fontSize = 12.sp, fontWeight = FontWeight.SemiBold, letterSpacing = 0.5.sp)
            if (badge) JsonBadge()
        }
        content()
    }
}
