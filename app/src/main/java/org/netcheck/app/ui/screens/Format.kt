package org.netcheck.app.ui.screens

import android.content.Context
import android.icu.text.MeasureFormat
import android.icu.util.Measure
import android.icu.util.MeasureUnit
import android.text.format.DateUtils
import android.text.format.Formatter
import java.text.NumberFormat

fun bytes(context: Context, value: Long): String = Formatter.formatShortFileSize(context, value)

/** Time for today, date for older days. [millis] is epoch time. */
fun time(context: Context, millis: Long): String = DateUtils.formatDateTime(
    context, millis,
    if (DateUtils.isToday(millis)) DateUtils.FORMAT_SHOW_TIME else DateUtils.FORMAT_SHOW_DATE or DateUtils.FORMAT_ABBREV_MONTH,
)

/** The two largest units of [millis], such as hours and minutes. */
fun duration(context: Context, millis: Long): String {
    val seconds = millis.coerceAtLeast(0) / 1000
    val parts = when {
        seconds >= 86_400 -> listOf(Measure(seconds / 86_400, MeasureUnit.DAY), Measure(seconds % 86_400 / 3600, MeasureUnit.HOUR))
        seconds >= 3600 -> listOf(Measure(seconds / 3600, MeasureUnit.HOUR), Measure(seconds % 3600 / 60, MeasureUnit.MINUTE))
        seconds >= 60 -> listOf(Measure(seconds / 60, MeasureUnit.MINUTE), Measure(seconds % 60, MeasureUnit.SECOND))
        else -> listOf(Measure(seconds, MeasureUnit.SECOND))
    }
    return MeasureFormat.getInstance(context.resources.configuration.locales[0], MeasureFormat.FormatWidth.SHORT)
        .formatMeasures(*parts.toTypedArray())
}

internal fun counted(n: Int, one: String, many: String) =
    "${NumberFormat.getIntegerInstance().format(n)} ${if (n == 1) one else many}"
