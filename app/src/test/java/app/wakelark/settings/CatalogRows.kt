package app.wakelark.settings

import java.io.File

/** The row keys in SettingsCatalog.kt, read from the source (the catalog needs Android to build). */
object CatalogRows {
    fun keys(): Set<String> {
        val src = listOf("src/main/java/app/wakelark/settings/SettingsCatalog.kt", "app/src/main/java/app/wakelark/settings/SettingsCatalog.kt").map(::File).first { it.exists() }
        return Regex("(?:row|switchRow)\\(\"([a-z_]+)\"").findAll(src.readText()).map { it.groupValues[1] }.toSet()
    }
}
