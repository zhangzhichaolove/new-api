package peak.chao.newapi.data

import okio.BufferedSource
import org.json.JSONObject
import org.json.JSONTokener

private const val MAX_LINE = 2L * 1024 * 1024
private const val MAX_EXPORT = 128L * 1024 * 1024

// Only the server's final receipt commits the export. HTTP 200 alone can mean a partial stream.
internal fun readLogStream(source: BufferedSource, sink: (JSONObject) -> Unit): JSONObject {
    var bytes = 0L
    var count = 0
    while (!source.exhausted()) {
        val newline = source.indexOf('\n'.code.toByte(), 0, MAX_LINE + 1)
        if (newline == -1L && source.request(MAX_LINE + 1)) throw ApiError(Problem.TOO_LARGE)
        val line = if (newline == -1L) source.readUtf8() else source.readUtf8LineStrict(MAX_LINE)
        bytes += line.toByteArray().size + 1
        if (bytes > MAX_EXPORT) throw ApiError(Problem.TOO_LARGE)
        val parser = JSONTokener(line)
        val row = parser.nextValue() as? JSONObject ?: throw ApiError(Problem.RESPONSE)
        if (parser.nextClean() != '\u0000') throw ApiError(Problem.RESPONSE)
        if (row.has("success")) {
            if (row.opt("success") != true) throw ApiError(Problem.REQUEST, row.text("message").take(240))
            if (row.optJSONObject("data")?.opt("count") != count || !source.exhausted()) throw ApiError(Problem.RESPONSE)
            return row
        }
        if (row.opt("type") !is Number || row.opt("created_at") !is Number) throw ApiError(Problem.RESPONSE)
        sink(row)
        count++
    }
    throw ApiError(Problem.RESPONSE)
}

internal suspend fun Gateway.exportLogs(site: Site, all: Boolean, filters: Map<String, String>, sink: (JSONObject) -> Unit): Int {
    val route = if (all) "api/log/export" else "api/log/self/export"
    val reply = authorized(route, query = filters, logSink = sink) { user ->
        if (all) Area.LOGS.allowed(site, user) else user.admin || site.logExport
    }
    return reply.getJSONObject("data").getInt("count")
}

private val decimal = Regex("-?[0-9]+(\\.[0-9]+)?")
internal fun csvLine(cells: List<String>) = cells.joinToString(",", postfix = "\r\n") { cell ->
    val first = cell.firstOrNull { !it.isWhitespace() && !it.isISOControl() && it != '\uFEFF' }
    val escape = first != null && first in "=+-@＝＋－＠" && !decimal.matches(cell)
    val value = if (escape) "'$cell" else cell
    "\"${value.replace("\"", "\"\"")}\""
}
