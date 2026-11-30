package io.github.chinmay28.homeapi.phone

import androidx.compose.foundation.background
import androidx.compose.foundation.border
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
import androidx.compose.foundation.layout.width
import androidx.compose.material3.Checkbox
import androidx.compose.material3.CheckboxDefaults
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import io.github.chinmay28.homeapi.BuildConfig
import io.github.chinmay28.homeapi.core.CategoryInfo
import io.github.chinmay28.homeapi.core.Entry
import io.github.chinmay28.homeapi.core.FeaturedStats

/** The web GUI's Dashboard: featured stats, then the categories. (No Minion card: that display is the server's.) */
@Composable
fun DashboardScreen(model: PhoneModel, openEntry: (Long) -> Unit, openCategory: (String) -> Unit, newEntry: () -> Unit) {
    val t = Tokens.current
    var categories by remember { mutableStateOf<List<CategoryInfo>?>(null) }
    var pinned by remember { mutableStateOf<Map<String, Entry?>>(emptyMap()) }
    var customizing by rememberSaveable { mutableStateOf(false) }
    var pickerFilter by rememberSaveable { mutableStateOf("") }
    var pickerEntries by remember { mutableStateOf<List<Entry>?>(null) }
    var pickerTotal by remember { mutableStateOf(0) }

    LaunchedEffect(model.revision) { categories = model.read { categories() } }
    val pinnedKeys = model.featured.mapNotNull(FeaturedStats::entryKey)
    LaunchedEffect(model.revision, pinnedKeys) {
        pinned = model.read { pinnedKeys.associateWith { byKey(it) } }
    }
    LaunchedEffect(customizing, pickerFilter, model.revision) {
        if (customizing) {
            val page = model.read { list(search = pickerFilter, perPage = 200) }
            pickerEntries = page.entries
            pickerTotal = page.total
        }
    }

    val cats = categories ?: run {
        HCard { Text("Loading...", color = t.muted) }
        return
    }

    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        Box(Modifier.weight(1f)) { PageTitle("Dashboard") }
        HButton(if (customizing) "Done" else "Customize stats", { customizing = !customizing }, small = true)
    }
    Spacer(Modifier.height(14.dp))

    if (customizing) {
        HCard {
            CardTitle("Featured stats")
            CardHint("Pick what this dashboard shows. Saved on this phone.")
            Picker("Overview", FeaturedStats.CORE.map { it.id to it.label }, model)
            if (cats.isNotEmpty()) Picker("Category counts", cats.map { FeaturedStats.categoryId(it.name) to "${it.name} (${it.count})" }, model)
            val listed = pickerEntries.orEmpty().map { it.key }.toSet()
            val elsewhere = pinnedKeys.filter { it !in listed }
            val choices = elsewhere + pickerEntries.orEmpty().map { it.key }
            PickerGroup("Entry values") {
                if (pickerTotal >= 12 || pickerFilter.isNotEmpty()) {
                    Field("", pickerFilter, { pickerFilter = it }, placeholder = "Search entries...")
                }
                when {
                    pickerEntries == null -> CardHint("Loading entries...")
                    choices.isEmpty() -> CardHint(if (pickerFilter.isNotEmpty()) "No entries match that search." else "No entries yet.")
                    else -> choices.distinct().forEach { key -> Tick(FeaturedStats.entryId(key), key, model, mono = true) }
                }
                if (pickerTotal > pickerEntries.orEmpty().size) CardHint("Showing ${pickerEntries.orEmpty().size} of $pickerTotal entries — search to narrow.")
            }
            HButton("Reset to default", { model.resetFeatured() }, small = true)
        }
        Spacer(Modifier.height(14.dp))
    }

    val cards = FeaturedStats.cards(model.featured, cats, pinned, BuildConfig.VERSION_NAME)
    if (cards.isNotEmpty()) {
        StatGrid(cards, openEntry)
    } else if (!customizing) {
        HCard {
            Column(Modifier.fillMaxWidth().padding(vertical = 24.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                Text("No stats featured.", color = t.muted)
                Spacer(Modifier.height(10.dp))
                HButton("Choose stats", { customizing = true }, kind = Kind.PRIMARY)
            }
        }
    }
    Spacer(Modifier.height(14.dp))

    HCard {
        CardTitle("Categories")
        Spacer(Modifier.height(8.dp))
        if (cats.isEmpty()) {
            Column(Modifier.fillMaxWidth().padding(vertical = 24.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                Text("No entries yet.", color = t.muted)
                Spacer(Modifier.height(10.dp))
                HButton("Create your first entry", newEntry, kind = Kind.PRIMARY)
            }
        } else {
            Row(Modifier.fillMaxWidth().padding(vertical = 6.dp)) {
                Text("Category", Modifier.weight(1f), color = t.muted, fontSize = 13.sp, fontWeight = FontWeight.SemiBold)
                Text("Entries", color = t.muted, fontSize = 13.sp, fontWeight = FontWeight.SemiBold)
            }
            for (c in cats) {
                HorizontalDivider(color = t.border)
                Row(Modifier.fillMaxWidth().clickable { openCategory(c.name) }.padding(vertical = 12.dp)) {
                    Text(c.name, Modifier.weight(1f), color = t.accent, fontFamily = Mono, fontSize = 14.sp)
                    Text(c.count.toString(), color = t.text, fontSize = 14.sp)
                }
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun StatGrid(cards: List<FeaturedStats.Card>, openEntry: (Long) -> Unit) {
    val t = Tokens.current
    FlowRow(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(12.dp), verticalArrangement = Arrangement.spacedBy(12.dp), maxItemsInEachRow = 2) {
        for (card in cards) {
            Surface(
                modifier = Modifier.weight(1f).let { m -> card.entryId?.let { id -> m.clickable { openEntry(id) } } ?: m },
                shape = Radius,
                color = t.surface,
                shadowElevation = 1.dp,
            ) {
                Column(Modifier.border(1.dp, t.border, Radius)) {
                    Box(Modifier.fillMaxWidth().height(4.dp).background(t.primary))
                    Column(Modifier.padding(horizontal = 14.dp, vertical = 12.dp)) {
                        Text(card.label, fontSize = 13.sp, color = t.muted, maxLines = 1, overflow = TextOverflow.Ellipsis, fontFamily = if (card.entryId != null) Mono else null)
                        Text(
                            card.value,
                            fontSize = if (card.long) 15.sp else 26.sp,
                            fontWeight = if (card.long) FontWeight.Normal else FontWeight.Bold,
                            fontFamily = if (card.long || card.entryId != null) Mono else null,
                            color = when (card.tone) {
                                FeaturedStats.Tone.OK -> t.success
                                FeaturedStats.Tone.BAD -> t.danger
                                null -> t.text
                            },
                            maxLines = if (card.long) 4 else 2,
                            overflow = TextOverflow.Ellipsis,
                        )
                        card.sub?.let { Text(it, fontSize = 12.sp, color = t.muted, fontFamily = Mono, maxLines = 1, overflow = TextOverflow.Ellipsis) }
                    }
                }
            }
        }
        if (cards.size % 2 == 1) Spacer(Modifier.weight(1f))
    }
}

@Composable
private fun PickerGroup(legend: String, content: @Composable () -> Unit) {
    val t = Tokens.current
    Column(Modifier.fillMaxWidth().padding(bottom = 12.dp).border(1.dp, t.border, Radius).padding(12.dp)) {
        Text(legend, fontSize = 13.sp, fontWeight = FontWeight.SemiBold, color = t.muted, modifier = Modifier.padding(bottom = 4.dp))
        content()
    }
}

@Composable
private fun Picker(legend: String, options: List<Pair<String, String>>, model: PhoneModel) = PickerGroup(legend) {
    for ((id, label) in options) Tick(id, label, model)
}

@Composable
private fun Tick(id: String, label: String, model: PhoneModel, mono: Boolean = false) {
    val t = Tokens.current
    val checked = id in model.featured
    Row(
        Modifier.fillMaxWidth().clickable { model.feature(FeaturedStats.toggle(model.featured, id)) },
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Checkbox(checked, { model.feature(FeaturedStats.toggle(model.featured, id)) }, colors = CheckboxDefaults.colors(checkedColor = t.primary, checkmarkColor = t.primaryInk))
        Spacer(Modifier.width(2.dp))
        Text(label, color = t.text, fontSize = 14.sp, fontFamily = if (mono) Mono else null)
    }
}
