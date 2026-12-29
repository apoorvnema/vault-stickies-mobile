package app.vaultstickies.note

import java.net.URLDecoder
import java.time.LocalDateTime
import java.time.format.DateTimeFormatter
import kotlin.random.Random

/**
 * Photos and drawings in notes, as the desktop app keeps them (`images.rs`):
 * files in the notes folder's `attachments` folder, each named by a line in
 * the note such as `![[Photo 2026-12-29 121530 a1b2.jpg]]`, which Obsidian
 * shows too. A file never changes once written: an edited drawing gets a new name.
 */
object Images {
    const val DIR = "attachments"
    /** Larger files don't sync. */
    const val MAX_BYTES = 25 shl 20

    private val EMBED = Regex("""!\[\[([^\]|#]+)[^\]]*]]|!\[[^\]]*]\((?:<([^>]+)>|([^)\s]+))[^)]*\)""")
    private val FILE = Regex("""(?i).+\.(jpe?g|png|webp|gif|svg|avif|bmp|heic)""")
    /** The names the apps give. Only these files are ever cleaned up: others may be used elsewhere in the vault. */
    private val OURS = Regex("""(Photo|Drawing) \d{4}-\d\d-\d\d \d{6} [0-9a-f]{4}\.\w+""")
    private val STAMP = DateTimeFormatter.ofPattern("yyyy-MM-dd HHmmss")

    fun isImage(file: String) = FILE.matches(file)
    fun isOurs(file: String) = OURS.matches(file)
    fun isDrawing(file: String) = file.endsWith(".svg", ignoreCase = true)

    private fun fileOf(m: MatchResult): String? {
        val g = m.groupValues
        val path = g[1].ifEmpty {
            val url = g[2].ifEmpty { g[3] }
            if ("://" in url) return null
            runCatching { URLDecoder.decode(url.replace("+", "%2B"), "UTF-8") }.getOrDefault(url)
        }
        return path.trim().substringAfterLast('/').takeIf(::isImage)
    }

    /** The file names of the images a note shows. */
    fun embeds(body: String): Set<String> = EMBED.findAll(body).mapNotNull(::fileOf).toSet()

    /** The image a line consists of, or null. */
    fun only(line: String): String? = EMBED.matchEntire(line.trim())?.let(::fileOf)

    fun without(line: String) = EMBED.replace(line, "")

    fun line(file: String) = "![[$file]]"

    /** `Photo 2026-12-29 121530 a1b2.jpg`: unique across devices, so Obsidian finds it by name alone. */
    fun newName(kind: String, ext: String) = "%s %s %04x.%s".format(kind, LocalDateTime.now().format(STAMP), Random.nextInt(0x10000), ext)
}
