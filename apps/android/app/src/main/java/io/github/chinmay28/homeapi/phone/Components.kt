package io.github.chinmay28.homeapi.phone

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import io.github.chinmay28.homeapi.core.EntryValue
import kotlinx.coroutines.delay

/** The web GUI's 12px radius. */
val Radius = RoundedCornerShape(12.dp)

/** `.card`. */
@Composable
fun HCard(modifier: Modifier = Modifier, content: @Composable ColumnScope.() -> Unit) {
    val t = Tokens.current
    Surface(
        modifier = modifier.fillMaxWidth(),
        shape = Radius,
        color = t.surface,
        border = BorderStroke(1.dp, t.border),
        shadowElevation = 1.dp,
    ) {
        Column(Modifier.padding(16.dp), content = content)
    }
}

/** `.card__title` and `.card__hint`. */
@Composable
fun CardTitle(text: String) = Text(text, fontSize = 17.sp, fontWeight = FontWeight.SemiBold, color = Tokens.current.text)

@Composable
fun CardHint(text: String) = Text(text, fontSize = 13.sp, color = Tokens.current.muted, modifier = Modifier.padding(top = 4.dp, bottom = 10.dp))

/** `.page-title`. */
@Composable
fun PageTitle(text: String) = Text(text, fontSize = 24.sp, fontWeight = FontWeight.Bold, color = Tokens.current.text)

/** `.badge`: a category, as a pill. */
@Composable
fun Badge(text: String) {
    val t = Tokens.current
    Text(
        text,
        fontSize = 12.sp,
        fontWeight = FontWeight.Medium,
        color = t.accent,
        modifier = Modifier
            .background(t.primary.copy(alpha = 0.22f), RoundedCornerShape(999.dp))
            .border(1.dp, t.primary.copy(alpha = 0.40f), RoundedCornerShape(999.dp))
            .padding(horizontal = 9.dp, vertical = 2.dp),
    )
}

/** `.value-badge`: "JSON". */
@Composable
fun JsonBadge() {
    val t = Tokens.current
    Text(
        "JSON",
        fontSize = 10.sp,
        fontWeight = FontWeight.Bold,
        color = t.accent,
        modifier = Modifier.padding(start = 8.dp).background(t.primary.copy(alpha = 0.25f), RoundedCornerShape(4.dp)).padding(horizontal = 6.dp),
    )
}

enum class Kind { PLAIN, PRIMARY, DANGER, GHOST, ACTIVE }

/** `.btn` and its variants. */
@Composable
fun HButton(text: String, onClick: () -> Unit, modifier: Modifier = Modifier, kind: Kind = Kind.PLAIN, small: Boolean = false, enabled: Boolean = true) {
    val t = Tokens.current
    val (bg, fg, border) = when (kind) {
        Kind.PLAIN -> Triple(t.surface, t.text, t.border)
        Kind.PRIMARY, Kind.ACTIVE -> Triple(t.primary, t.primaryInk, Color.Transparent)
        Kind.DANGER -> Triple(t.surface, t.danger, t.danger)
        Kind.GHOST -> Triple(Color.Transparent, t.muted, Color.Transparent)
    }
    OutlinedButton(
        onClick = onClick,
        enabled = enabled,
        shape = Radius,
        border = BorderStroke(1.dp, border),
        colors = androidx.compose.material3.ButtonDefaults.outlinedButtonColors(
            containerColor = bg, contentColor = fg,
            disabledContainerColor = bg.copy(alpha = bg.alpha * 0.55f), disabledContentColor = fg.copy(alpha = 0.55f),
        ),
        contentPadding = if (small) PaddingValues(horizontal = 10.dp, vertical = 2.dp) else PaddingValues(horizontal = 14.dp, vertical = 8.dp),
        modifier = modifier.heightIn(min = if (small) 32.dp else 40.dp),
    ) {
        Text(text, fontSize = if (small) 13.sp else 14.sp, fontWeight = if (kind == Kind.PRIMARY || kind == Kind.ACTIVE) FontWeight.SemiBold else FontWeight.Normal)
    }
}

/** A labelled text input, as the web GUI's `.form-group`. */
@Composable
fun Field(
    label: String,
    value: String,
    onChange: (String) -> Unit,
    modifier: Modifier = Modifier,
    placeholder: String? = null,
    mono: Boolean = false,
    singleLine: Boolean = true,
    minLines: Int = 1,
    maxLines: Int = 1,
    error: String? = null,
) {
    val t = Tokens.current
    Column(modifier.fillMaxWidth().padding(bottom = 12.dp)) {
        if (label.isNotEmpty()) Text(label, fontSize = 13.sp, fontWeight = FontWeight.Medium, color = t.text, modifier = Modifier.padding(bottom = 4.dp))
        OutlinedTextField(
            value = value,
            onValueChange = onChange,
            modifier = Modifier.fillMaxWidth(),
            placeholder = placeholder?.let { { Text(it, color = t.muted, fontFamily = if (mono) Mono else null) } },
            textStyle = TextStyle(fontFamily = if (mono) Mono else null, fontSize = 14.sp, color = t.text),
            singleLine = singleLine,
            minLines = minLines,
            maxLines = if (singleLine) 1 else maxLines,
            shape = Radius,
            isError = error != null,
            supportingText = error?.let { { Text(it, color = t.danger) } },
            keyboardOptions = KeyboardOptions(capitalization = KeyboardCapitalization.None, autoCorrectEnabled = false),
            colors = OutlinedTextFieldDefaults.colors(
                focusedBorderColor = t.primary, unfocusedBorderColor = t.border,
                focusedContainerColor = t.surface, unfocusedContainerColor = t.surface,
            ),
        )
    }
}

/**
 * The value editor (ValueField.js): monospace, keeps whatever is typed, and
 * offers "Format JSON" only while the text parses as JSON.
 */
@Composable
fun ValueField(value: String, onChange: (String) -> Unit, minRows: Int = 4, placeholder: String? = null) {
    val t = Tokens.current
    Column(Modifier.fillMaxWidth()) {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.SpaceBetween) {
            Text("Value", fontSize = 13.sp, fontWeight = FontWeight.Medium, color = t.text)
            if (EntryValue.isJson(value)) {
                HButton("Format JSON", { EntryValue.formatJson(value)?.let(onChange) }, kind = Kind.GHOST, small = true)
            }
        }
        val lines = value.count { it == '\n' } + 1
        Field("", value, onChange, placeholder = placeholder, mono = true, singleLine = false, minLines = minOf(maxOf(lines, minRows), 20), maxLines = 20)
    }
}

/** `.notification`: a message across the top that clears itself. */
@Composable
fun Notice(message: Pair<Boolean, String>?, onClear: () -> Unit) {
    if (message == null) return
    val t = Tokens.current
    val (ok, text) = message
    LaunchedEffect(message) {
        delay(4_000)
        onClear()
    }
    Box(
        Modifier.fillMaxWidth().padding(bottom = 12.dp)
            .background(if (ok) t.success.copy(alpha = 0.12f) else t.danger.copy(alpha = 0.12f), Radius)
            .border(1.dp, if (ok) t.success else t.danger, Radius)
            .padding(12.dp),
    ) {
        Text(text, color = if (ok) t.success else t.danger, fontSize = 14.sp)
    }
}

/** window.confirm(), as a dialog. */
@Composable
fun Confirm(text: String, confirm: String, onConfirm: () -> Unit, onDismiss: () -> Unit) {
    val t = Tokens.current
    AlertDialog(
        onDismissRequest = onDismiss,
        text = { Text(text, color = t.text) },
        confirmButton = { TextButton(onClick = { onDismiss(); onConfirm() }) { Text(confirm, color = t.danger) } },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Cancel", color = t.muted) } },
        containerColor = t.surface,
    )
}
