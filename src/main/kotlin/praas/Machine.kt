package praas

import java.io.File

/** One line naming the machine a timing ran on, read from /proc where it exists. */
object Machine {
    fun describe(): String {
        val rt = Runtime.getRuntime()
        val cpu = runCatching {
            File("/proc/cpuinfo").readLines().firstOrNull { it.startsWith("model name") }?.substringAfter(":")?.trim()
        }.getOrNull() ?: System.getProperty("os.arch")
        val memGb = runCatching {
            File("/proc/meminfo").readLines().first { it.startsWith("MemTotal") }
                .filter { it.isDigit() }.toLong() / (1024.0 * 1024.0)
        }.getOrNull()
        val mem = if (memGb == null) "" else ", %.1f GB memory".format(memGb)
        return "${rt.availableProcessors()} cores of $cpu$mem, ${System.getProperty("os.name")} " +
            "${System.getProperty("os.version")}, JVM ${System.getProperty("java.version")}, max heap ${rt.maxMemory() / (1 shl 20)} MB"
    }
}
