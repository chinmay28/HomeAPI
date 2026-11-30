package io.github.chinmay28.homeapi.phone

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.HorizontalDivider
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
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import io.github.chinmay28.homeapi.core.BulkDeleteParams
import io.github.chinmay28.homeapi.core.CategoryInfo
import io.github.chinmay28.homeapi.core.EntryPage
import io.github.chinmay28.homeapi.core.EntryValue
import io.github.chinmay28.homeapi.core.HomeApi
import kotlinx.coroutines.launch
import java.text.DateFormat
import java.util.Date

/**
 * The web GUI's Entries page: the create form (opened by the + button), the
 * category filter and search, the list fifty to a page, and delete. Bulk
 * delete — the API's `DELETE /api/entries` — is offered for whatever the
 * filters match, with the count first, as a dry run would give it.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun EntriesScreen(
    model: PhoneModel,
    initialCategory: String,
    formOpen: Boolean,
    setFormOpen: (Boolean) -> Unit,
    openEntry: (Long) -> Unit,
) {
    val t = Tokens.current
    val scope = rememberCoroutineScope()
    var category by rememberSaveable { mutableStateOf(initialCategory) }
    var search by rememberSaveable { mutableStateOf("") }
    var page by rememberSaveable { mutableStateOf(1) }
    var data by remember { mutableStateOf<EntryPage?>(null) }
    var categories by remember { mutableStateOf<List<CategoryInfo>>(emptyList()) }
    var notice by remember { mutableStateOf<Pair<Boolean, String>?>(null) }
    var confirmDelete by remember { mutableStateOf<Long?>(null) }
    var confirmBulk by remember { mutableStateOf<Int?>(null) }

    var newCategory by rememberSaveable { mutableStateOf("") }
    var newKey by rememberSaveable { mutableStateOf("") }
    var newValue by rememberSaveable { mutableStateOf("") }
    var keyError by remember { mutableStateOf<String?>(null) }

    LaunchedEffect(category, search, page, model.revision) {
        data = model.read { list(category = category, search = search, page = page, perPage = 50) }
    }
    LaunchedEffect(model.revision) { categories = model.read { categories() } }

    Notice(notice) { notice = null }

    confirmDelete?.let { id ->
        Confirm("Delete this entry?", "Delete", onConfirm = {
            scope.launch {
                model.write { delete(id) }
                notice = true to "Entry deleted"
            }
        }, onDismiss = { confirmDelete = null })
    }
    confirmBulk?.let { n ->
        Confirm(
            "Delete the $n ${if (n == 1) "entry" else "entries"} matching these filters? This cannot be undone.",
            "Delete $n",
            onConfirm = {
                scope.launch {
                    val r = model.write { bulkDelete(BulkDeleteParams(category = category, search = search)) }
                    page = 1
                    notice = true to "Deleted ${r.deleted} ${if (r.deleted == 1) "entry" else "entries"}"
                }
            },
            onDismiss = { confirmBulk = null },
        )
    }

    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        Box(Modifier.weight(1f)) { PageTitle("Entries") }
        if (formOpen) HButton("Cancel", { setFormOpen(false) })
    }
    Spacer(Modifier.height(14.dp))

    if (formOpen) {
        HCard {
            Field("Category", newCategory, { newCategory = it }, placeholder = HomeApi.DEFAULT_CATEGORY)
            Field("Key *", newKey, { newKey = it; keyError = null }, placeholder = "e.g. AAPL", mono = true, error = keyError)
            ValueField(newValue, { newValue = it }, minRows = 3, placeholder = "e.g. Apple Inc.\nor {\"ticker\": \"AAPL\"}")
            HButton("Save", {
                if (newKey.isEmpty()) {
                    keyError = "Fill in this field."
                    return@HButton
                }
                scope.launch {
                    try {
                        model.write { create(newCategory.ifEmpty { HomeApi.DEFAULT_CATEGORY }, newKey, newValue) }
                        notice = true to "Entry created"
                        newCategory = ""; newKey = ""; newValue = ""
                        setFormOpen(false)
                    } catch (e: Exception) {
                        notice = false to (e.message ?: "Failed to create entry")
                    }
                }
            }, kind = Kind.PRIMARY)
        }
        Spacer(Modifier.height(14.dp))
    }

    // Filters: category, then search.
    var menu by remember { mutableStateOf(false) }
    Box {
        HButton(
            if (category.isEmpty()) "All Categories" else "$category (${categories.firstOrNull { it.name == category }?.count ?: 0})",
            { menu = true },
            modifier = Modifier.fillMaxWidth(),
        )
        DropdownMenu(menu, { menu = false }) {
            DropdownMenuItem({ Text("All Categories") }, { category = ""; page = 1; menu = false })
            for (c in categories) DropdownMenuItem({ Text("${c.name} (${c.count})") }, { category = c.name; page = 1; menu = false })
        }
    }
    Spacer(Modifier.height(8.dp))
    Field("", search, { search = it; page = 1 }, placeholder = "Search entries...")

    HCard {
        val d = data
        when {
            d == null -> Text("Loading...", color = t.muted)
            d.entries.isEmpty() -> Text("No entries found.", color = t.muted, modifier = Modifier.fillMaxWidth().padding(vertical = 24.dp))
            else -> {
                d.entries.forEachIndexed { i, e ->
                    if (i > 0) HorizontalDivider(color = t.border)
                    Column(Modifier.fillMaxWidth().clickable { openEntry(e.id) }.padding(vertical = 10.dp)) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Badge(e.category)
                            Spacer(Modifier.weight(1f))
                            HButton("Delete", { confirmDelete = e.id }, kind = Kind.DANGER, small = true)
                        }
                        Text(e.key, color = t.accent, fontFamily = Mono, fontSize = 15.sp, modifier = Modifier.padding(top = 6.dp))
                        Text(EntryValue.preview(e.value), color = t.text, fontSize = 14.sp, maxLines = 2, overflow = TextOverflow.Ellipsis)
                        Text(DateFormat.getDateTimeInstance().format(Date.from(e.updatedAt)), color = t.muted, fontSize = 12.sp)
                    }
                }
                if (d.totalPages > 1) {
                    FlowRow(Modifier.fillMaxWidth().padding(top = 12.dp), horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        for (p in 1..d.totalPages) HButton(p.toString(), { page = p }, kind = if (p == d.page) Kind.ACTIVE else Kind.PLAIN, small = true)
                    }
                }
            }
        }
    }

    // Bulk delete, only for a narrowed list: the server's rule that a bulk
    // delete needs a selector, applied to what is on screen.
    val d = data
    if (d != null && d.total > 0 && (category.isNotEmpty() || search.isNotEmpty())) {
        Spacer(Modifier.height(12.dp))
        HButton("Delete all ${d.total} matching…", {
            scope.launch {
                confirmBulk = model.read { bulkDelete(BulkDeleteParams(category = category, search = search, dryRun = true)).matched }
            }
        }, kind = Kind.DANGER, modifier = Modifier.fillMaxWidth())
    }
}
