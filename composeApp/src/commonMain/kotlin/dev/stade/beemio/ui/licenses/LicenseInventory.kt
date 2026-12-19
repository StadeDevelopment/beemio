package dev.stade.beemio.ui.licenses

import dev.stade.beemio.resources.Res
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import org.jetbrains.compose.resources.ExperimentalResourceApi

const val LICENSE_INVENTORY_ROOT = "files/licenses"

@Serializable
data class LicenseText(val sha256: String, val source: String)

@Serializable
data class LicenseComponent(
    val id: String,
    val name: String,
    val license: String,
    val copyright: String,
    val source: String,
    val texts: List<String>,
    val modules: List<String>,
    val platformModules: List<String>,
    val natives: List<String>,
    val crates: List<String>,
)

@Serializable
data class LicenseInventory(val format: Int, val texts: Map<String, LicenseText>, val components: List<LicenseComponent>)

private val inventoryJson = Json { ignoreUnknownKeys = false }

fun parseLicenseInventory(text: String): LicenseInventory {
    val inventory = inventoryJson.decodeFromString(LicenseInventory.serializer(), text)
    require(inventory.format == 1) { "Unsupported license inventory format ${inventory.format}" }
    inventory.components.forEach { component ->
        component.texts.forEach { path -> require(path in inventory.texts) { "Unknown license text $path" } }
    }
    return inventory
}

@OptIn(ExperimentalResourceApi::class)
suspend fun loadLicenseInventory(): LicenseInventory =
    parseLicenseInventory(Res.readBytes("$LICENSE_INVENTORY_ROOT/inventory.json").decodeToString())

@OptIn(ExperimentalResourceApi::class)
suspend fun loadLicenseText(path: String): String =
    Res.readBytes("$LICENSE_INVENTORY_ROOT/texts/$path").decodeToString()
