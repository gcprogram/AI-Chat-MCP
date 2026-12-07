@file:OptIn(androidx.compose.foundation.layout.ExperimentalLayoutApi::class)

package app.aichatmcp.ui

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.Checkbox
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import app.aichatmcp.ChatViewModel
import app.aichatmcp.core.CardSources

/**
 * Suche bei Chub (ohne Anmeldung). Inhaltsfilter standardmäßig an (keine NSFW-Figuren). Ein Tipp auf „Importieren“ legt den Companion an
 * wie „Von Adresse…“ (Werkzeuge aus, Kürzen bei sehr langen Figuren angeboten).
 */
@Composable
fun ChubSearchPanel(vm: ChatViewModel, onImport: (CardSources.ChubHit) -> Unit) {
    var query by remember { mutableStateOf("") }
    var filter by remember { mutableStateOf(true) }
    var sort by remember { mutableStateOf("download_count") }
    fun search(page: Int) = vm.searchChub(query, page, allowNsfw = !filter, sort = sort)

    SectionTitle("Chub durchsuchen")
    TextSetting("Suchbegriff", query, { query = it })
    DropdownField("Sortierung", CardSources.CHUB_SORTS.values.toList(), CardSources.CHUB_SORTS[sort].orEmpty(), { picked ->
        sort = CardSources.CHUB_SORTS.entries.firstOrNull { it.value == picked }?.key ?: "download_count"
    })
    Row(verticalAlignment = Alignment.CenterVertically) {
        Checkbox(checked = filter, onCheckedChange = { filter = it })
        Text("Inhaltsfilter (keine NSFW-Figuren)")
    }
    Button(onClick = { search(1) }, enabled = !vm.chubSearching, modifier = Modifier.fillMaxWidth()) { Text(if (vm.chubSearching) "Suche …" else "Suchen") }
    if (vm.chubError.isNotEmpty()) Text(vm.chubError, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error)
    val results = vm.chubResults ?: return
    Text(
        if (results.hits.isEmpty()) "Keine Treffer" else "Seite ${vm.chubPage}, ${results.count} Treffer" + if (filter) " (Inhaltsfilter an)" else "",
        style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.outline,
    )
    results.hits.forEach { hit ->
        Card(Modifier.fillMaxWidth()) {
            Column(Modifier.padding(10.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Text(hit.name, style = MaterialTheme.typography.titleSmall)
                if (hit.tagline.isNotEmpty()) Text(hit.tagline, style = MaterialTheme.typography.bodySmall)
                Text(
                    "★ ${hit.stars} · ${hit.chats} Chats · ${hit.tokens} Token" + if (hit.topics.isNotEmpty()) " · " + hit.topics.take(5).joinToString(", ") else "",
                    style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.outline,
                )
                OutlinedButton(onClick = { onImport(hit) }, enabled = !vm.cardLoading) { Text(if (vm.cardLoading) "Lädt …" else "Importieren") }
            }
        }
    }
    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        OutlinedButton(onClick = { search(vm.chubPage - 1) }, enabled = vm.chubPage > 1 && !vm.chubSearching) { Text("◀ Zurück") }
        OutlinedButton(
            onClick = { search(vm.chubPage + 1) },
            enabled = vm.chubPage * CardSources.PAGE_SIZE < results.count && !vm.chubSearching,
        ) { Text("Weiter ▶") }
    }
}

/** Zugangsdaten der Portale (zurzeit: Chub-API-Schlüssel). Verschlüsselt gespeichert (Android Keystore), nie angezeigt. */
@Composable
fun CredentialsDialog(hasChubKey: Boolean, onSave: (String) -> Unit, onClose: () -> Unit) {
    var chubKey by remember { mutableStateOf("") }
    AlertDialog(
        onDismissRequest = onClose,
        title = { Text("Zugangsdaten") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                TextSetting("Chub-API-Schlüssel", chubKey, { chubKey = it }, secret = true)
                Text(
                    "Zurzeit: ${if (hasChubKey) "gespeichert" else "nicht gesetzt"}. Leer lassen und „Speichern“ behält ihn. " +
                        "Er wird verschlüsselt (Android Keystore) abgelegt und nur an api.chub.ai geschickt. " +
                        "Import und Suche gehen meist auch ohne.",
                    style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.outline,
                )
            }
        },
        confirmButton = { TextButton(onClick = { if (chubKey.isNotBlank()) onSave(chubKey); onClose() }) { Text("Speichern") } },
        dismissButton = {
            Row {
                if (hasChubKey) TextButton(onClick = { onSave(""); onClose() }) { Text("Entfernen") }
                TextButton(onClick = onClose) { Text("Abbrechen") }
            }
        },
    )
}
