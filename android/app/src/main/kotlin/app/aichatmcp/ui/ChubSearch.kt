@file:OptIn(androidx.compose.foundation.layout.ExperimentalLayoutApi::class)

package app.aichatmcp.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.Checkbox
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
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
 * wie der Import von einer Adresse (Werkzeuge aus, Kürzen bei sehr langen Figuren angeboten).
 */
@Composable
fun ChubSearchPanel(vm: ChatViewModel, onImport: (CardSources.ChubHit) -> Unit) {
    var query by remember { mutableStateOf("") }
    var filter by remember { mutableStateOf(true) }
    var sort by remember { mutableStateOf("download_count") }
    var full by remember { mutableStateOf<CardSources.ChubHit?>(null) }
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
    Button(onClick = { search(1) }, enabled = !vm.chubSearching, modifier = Modifier.fillMaxWidth()) { IconLabel("🔍", if (vm.chubSearching) "Suche …" else "Suchen") }
    if (vm.chubError.isNotEmpty()) Text(vm.chubError, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error)
    val results = vm.chubResults ?: return
    Text(
        if (results.hits.isEmpty()) "Keine Treffer" else "Seite ${vm.chubPage}, ${results.count} Treffer" + if (filter) " (Inhaltsfilter an)" else "",
        style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.outline,
    )
    results.hits.forEach { hit ->
        val picture = vm.chubPictures[hit.fullPath]
        Card(Modifier.fillMaxWidth()) { Row(Modifier.padding(10.dp), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            AvatarView(picture, hit.name, 84.dp, onClick = { full = hit })
            Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Text(hit.name, style = MaterialTheme.typography.titleSmall)
                if (hit.tagline.isNotEmpty()) Text(hit.tagline, style = MaterialTheme.typography.bodySmall)
                Text(
                    "★ ${hit.stars} · ${hit.chats} Chats · ${hit.tokens} Token" + if (hit.topics.isNotEmpty()) " · " + hit.topics.take(5).joinToString(", ") else "",
                    style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.outline,
                )
                IconButtonOutlined("📥", if (vm.cardLoading) "Lädt …" else "Importieren", { onImport(hit) }, enabled = !vm.cardLoading)
            }
        } }
    }
    full?.let { hit -> vm.chubPictures[hit.fullPath]?.let { AvatarFullscreen(it, hit.name) { full = null } } }
    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        OutlinedButton(onClick = { search(vm.chubPage - 1) }, enabled = vm.chubPage > 1 && !vm.chubSearching) { Text("◀ Zurück") }
        OutlinedButton(
            onClick = { search(vm.chubPage + 1) },
            enabled = vm.chubPage * CardSources.PAGE_SIZE < results.count && !vm.chubSearching,
        ) { Text("Weiter ▶") }
    }
}
