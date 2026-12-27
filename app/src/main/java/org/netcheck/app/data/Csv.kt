package org.netcheck.app.data

/** Spreadsheets run cells that start with these characters as formulas, so such cells get an apostrophe. */
internal fun csvCell(value: String): String {
    val safe = if (value.isNotEmpty() && value[0] in "=+-@\t\r") "'$value" else value
    return if (safe.any { it in ",\"\n\r" }) "\"${safe.replace("\"", "\"\"")}\"" else safe
}

internal fun csvLine(cells: List<Any?>) = cells.joinToString(",", postfix = "\r\n") { csvCell(it?.toString().orEmpty()) }
