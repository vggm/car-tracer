package dev.lnk.cartrace.dtc

import android.content.Context
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json

data class DtcLine(
    val code: String,
    val text: String,
    /** Only pending: detected, not confirmed yet. */
    val watching: Boolean,
)

data class DtcGroup(
    val title: String,
    val subtitle: String,
    val steps: List<String>,
    val note: String?,
    val codes: List<DtcLine>,
)

/** The fault-code catalogue shared with the server (server/app/dtc_catalog.json). */
class DtcCatalog private constructor(private val file: CatalogFile) {
    @Serializable
    private data class CatalogFile(val groups: Map<String, GroupEntry>, val codes: Map<String, CodeEntry>)

    @Serializable
    private data class GroupEntry(
        val title: String,
        val summary: String? = null,
        val steps: List<String> = emptyList(),
        val note: String? = null,
    )

    @Serializable
    private data class CodeEntry(val desc: String, val short: String? = null, val group: String)

    /** Groups in catalogue order, codes in the order read, each listed once. */
    fun group(active: List<String>, pending: List<String>): List<DtcGroup> {
        val byGroup = (active + pending).distinct().groupBy { file.codes[it]?.group ?: OTHER }
        return file.groups.mapNotNull { (id, g) ->
            val codes = byGroup[id] ?: return@mapNotNull null
            val count = plural(codes.size, "código", "códigos")
            DtcGroup(
                title = g.title,
                subtitle = if (codes.size > 1 && g.summary != null) "$count ${g.summary}" else count,
                steps = g.steps,
                note = g.note,
                codes = codes.map { DtcLine(it, text(it), watching = it !in active) },
            )
        }
    }

    private fun text(code: String): String {
        val entry = file.codes[code]
        val text = entry?.short ?: entry?.desc
        return if (code.startsWith("P1")) {
            text?.let { "$it (código de Peugeot)" } ?: "Código de Peugeot sin descripción en el catálogo"
        } else {
            text ?: "Código sin descripción en el catálogo"
        }
    }

    companion object {
        private const val ASSET = "dtc_catalog.json"
        private const val OTHER = "otros"

        fun parse(json: String) = DtcCatalog(Json.decodeFromString(CatalogFile.serializer(), json))

        fun load(context: Context) = parse(context.assets.open(ASSET).bufferedReader().use { it.readText() })
    }
}

fun plural(n: Int, one: String, many: String) = if (n == 1) "1 $one" else "$n $many"
