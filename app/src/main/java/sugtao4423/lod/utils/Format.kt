package sugtao4423.lod.utils

import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Date
import java.util.Locale

fun Int.withComma(): String = "%,d".format(this)

private fun formatterOf(pattern: String) = DateTimeFormatter.ofPattern(pattern, Locale.JAPAN)
private val dateFormatter = formatterOf("yyyy/MM/dd")
private val dateTimeFormatter = formatterOf("yyyy/MM/dd HH:mm:ss")
private val dateTimeMillisFormatter = formatterOf("yyyy/MM/dd HH:mm:ss.SSS")

private fun Date.formatWith(formatter: DateTimeFormatter): String =
    formatter.format(toInstant().atZone(ZoneId.systemDefault()))

fun Date.formatDate(): String = formatWith(dateFormatter)
fun Date.formatDateTime(showMillis: Boolean = false): String =
    formatWith(if (showMillis) dateTimeMillisFormatter else dateTimeFormatter)
