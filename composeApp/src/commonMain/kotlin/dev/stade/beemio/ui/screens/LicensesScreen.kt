package dev.stade.beemio.ui.screens

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import dev.stade.beemio.ui.SystemBackHandler
import dev.stade.beemio.ui.components.SubpageTopBar
import dev.stade.beemio.ui.i18n.LocalStrings
import dev.stade.beemio.ui.licenses.LicenseComponent
import dev.stade.beemio.ui.licenses.LicenseInventory
import dev.stade.beemio.ui.licenses.loadLicenseInventory
import dev.stade.beemio.ui.licenses.loadLicenseText

private sealed interface InventoryState {
    data object Loading : InventoryState
    data class Ready(val inventory: LicenseInventory) : InventoryState
    data object Failed : InventoryState
}

@Composable
internal fun LicensesPage(bottomPadding: Dp, onBack: () -> Unit) {
    val strings = LocalStrings.current.licenses
    var component by remember { mutableStateOf<LicenseComponent?>(null) }
    var textPath by remember { mutableStateOf<String?>(null) }
    val state by produceState<InventoryState>(InventoryState.Loading) {
        value = runCatching { InventoryState.Ready(loadLicenseInventory()) }.getOrElse { InventoryState.Failed }
    }
    SystemBackHandler(enabled = component != null) {
        if (textPath != null) textPath = null else component = null
    }
    val selected = component
    val path = textPath
    when {
        selected != null && path != null -> LicenseTextPage(path, bottomPadding) { textPath = null }
        selected != null -> LicenseComponentPage(selected, bottomPadding, onOpenText = { textPath = it }) { component = null }
        else -> Column(Modifier.fillMaxSize()) {
            SubpageTopBar(strings.title, onBack)
            when (val current = state) {
                InventoryState.Loading -> Message(strings.loading)
                InventoryState.Failed -> Message(strings.unavailable)
                is InventoryState.Ready -> LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(bottom = bottomPadding + 24.dp)) {
                    item {
                        Text(
                            strings.intro,
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.padding(horizontal = 20.dp, vertical = 12.dp)
                        )
                    }
                    items(current.inventory.components, key = { it.id }) { entry ->
                        Column(
                            Modifier.fillMaxWidth().clickable { component = entry }.padding(horizontal = 20.dp, vertical = 12.dp)
                        ) {
                            Text(entry.name, style = MaterialTheme.typography.bodyLarge)
                            Text(entry.license, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        }
                        HorizontalDivider()
                    }
                }
            }
        }
    }
}

@Composable
private fun Message(text: String) {
    Text(text, style = MaterialTheme.typography.bodyMedium, modifier = Modifier.padding(20.dp))
}

@Composable
private fun LicenseComponentPage(component: LicenseComponent, bottomPadding: Dp, onOpenText: (String) -> Unit, onBack: () -> Unit) {
    val strings = LocalStrings.current.licenses
    val included = component.modules + component.platformModules + component.crates
    Column(Modifier.fillMaxSize()) {
        SubpageTopBar(component.name, onBack)
        LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(bottom = bottomPadding + 24.dp)) {
            item { Field(strings.licenseLabel, component.license) }
            item { Field(strings.copyrightLabel, component.copyright) }
            item { Field(strings.sourceLabel, component.source) }
            if (component.natives.isNotEmpty()) {
                item { Field(strings.nativeLabel, component.natives.joinToString("\n")) }
            }
            if (included.isNotEmpty()) {
                item { Field(strings.includesLabel, included.joinToString("\n")) }
            }
            item {
                Text(
                    strings.textsLabel,
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.primary,
                    modifier = Modifier.padding(start = 20.dp, end = 20.dp, top = 16.dp, bottom = 4.dp)
                )
            }
            items(component.texts) { text ->
                Text(
                    text,
                    style = MaterialTheme.typography.bodyLarge,
                    modifier = Modifier.fillMaxWidth().clickable { onOpenText(text) }.padding(horizontal = 20.dp, vertical = 12.dp)
                )
                HorizontalDivider()
            }
        }
    }
}

@Composable
private fun Field(label: String, value: String) {
    Column(Modifier.fillMaxWidth().padding(horizontal = 20.dp, vertical = 8.dp)) {
        Text(label, style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.primary)
        SelectionContainer { Text(value, style = MaterialTheme.typography.bodyMedium) }
    }
}

@Composable
private fun LicenseTextPage(path: String, bottomPadding: Dp, onBack: () -> Unit) {
    val strings = LocalStrings.current.licenses
    val text by produceState<String?>(null, path) {
        value = runCatching { loadLicenseText(path) }.getOrElse { strings.unavailable }
    }
    Column(Modifier.fillMaxSize()) {
        SubpageTopBar(path.substringAfterLast('/'), onBack)
        LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(bottom = bottomPadding + 24.dp)) {
            item {
                SelectionContainer {
                    Text(
                        text ?: strings.loading,
                        style = MaterialTheme.typography.bodySmall.copy(fontFamily = FontFamily.Monospace),
                        modifier = Modifier.padding(20.dp)
                    )
                }
            }
        }
    }
}
