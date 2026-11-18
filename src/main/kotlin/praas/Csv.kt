package praas

import java.io.BufferedReader
import java.io.File
import java.util.zip.GZIPInputStream

object Csv {
    fun reader(file: File): BufferedReader =
        if (file.name.endsWith(".gz")) GZIPInputStream(file.inputStream()).bufferedReader() else file.bufferedReader()

    /** Header plus rows as maps, for small files. */
    fun read(file: File): List<Map<String, String>> = reader(file).useLines { seq ->
        val it = seq.iterator()
        val header = parseLine(it.next())
        it.asSequence().filter { it.isNotBlank() }.map { l -> header.zip(parseLine(l)).toMap() }.toList()
    }

    /** Minimal RFC 4180 line parser: quoted fields, doubled quotes inside quotes. */
    fun parseLine(line: String): List<String> {
        val out = ArrayList<String>()
        val sb = StringBuilder()
        var i = 0
        var quoted = false
        while (i < line.length) {
            val c = line[i]
            when {
                quoted && c == '"' && i + 1 < line.length && line[i + 1] == '"' -> { sb.append('"'); i++ }
                c == '"' -> quoted = !quoted
                c == ',' && !quoted -> { out.add(sb.toString()); sb.setLength(0) }
                else -> sb.append(c)
            }
            i++
        }
        out.add(sb.toString())
        return out
    }

    fun quote(s: String) = if (s.any { it == ',' || it == '"' || it == '\n' }) "\"" + s.replace("\"", "\"\"") + "\"" else s
}
