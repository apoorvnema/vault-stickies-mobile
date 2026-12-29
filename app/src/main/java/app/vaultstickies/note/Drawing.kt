package app.vaultstickies.note

import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/** A line drawn in one go. [points] holds x and y in turn. */
class Stroke(val color: Int, val width: Float, val opacity: Float, val points: FloatArray) {
    val size get() = points.size / 2

    /** How far a point is from the line. */
    fun distance(x: Float, y: Float): Float {
        var best = Float.MAX_VALUE
        for (i in 0 until size) {
            val j = max(0, i - 1)
            val ax = points[2 * j]; val ay = points[2 * j + 1]
            val dx = points[2 * i] - ax; val dy = points[2 * i + 1] - ay
            val len = dx * dx + dy * dy
            val t = if (len > 0) (((x - ax) * dx + (y - ay) * dy) / len).coerceIn(0f, 1f) else 0f
            best = min(best, hypot(x - ax - t * dx, y - ay - t * dy))
        }
        return best
    }
}

/**
 * A drawing: an SVG file with one `<path>` per stroke on a white sheet, the
 * same as the desktop app's (`draw.js`), so any app can show it and ours can
 * change it again.
 */
class Drawing(val strokes: List<Stroke>, val x: Float, val y: Float, val width: Float, val height: Float) {
    companion object {
        private const val MARK = "data-app=\"vault-stickies\""
        private val BOX = Regex("""viewBox="([^"]+)"""")
        private val PATH = Regex("""<path\s([^>]*)>""")
        private val ATTR = Regex("""([\w-]+)="([^"]*)"""")
        private val NUMBER = Regex("""-?\d+(?:\.\d+)?""")

        /** Null for an SVG the apps didn't draw. */
        fun parse(svg: String): Drawing? {
            if (MARK !in svg) return null
            val box = NUMBER.findAll(BOX.find(svg)?.groupValues?.get(1) ?: return null).map { it.value.toFloat() }.toList()
            if (box.size != 4 || box[2] <= 0 || box[3] <= 0) return null
            val strokes = PATH.findAll(svg).mapNotNull { m ->
                val a = ATTR.findAll(m.groupValues[1]).associate { it.groupValues[1] to it.groupValues[2] }
                val n = NUMBER.findAll(a["d"].orEmpty()).map { it.value.toFloat() }.toList()
                if (n.size < 2) return@mapNotNull null
                Stroke(
                    colorOf(a["stroke"]),
                    a["stroke-width"]?.toFloatOrNull() ?: 4f,
                    a["stroke-opacity"]?.toFloatOrNull() ?: 1f,
                    n.take(n.size / 2 * 2).toFloatArray(),
                )
            }.toList()
            return Drawing(strokes, box[0], box[1], box[2], box[3])
        }

        private fun colorOf(s: String?): Int {
            val rgb = s?.takeIf { it.length == 7 && it[0] == '#' }?.substring(1)?.toIntOrNull(16) ?: 0x202124
            return rgb or (0xFF shl 24)
        }

        private fun num(f: Float): String {
            val t = (f * 10).roundToInt()
            return if (t % 10 == 0) "${t / 10}" else "${if (t < 0) "-" else ""}${kotlin.math.abs(t) / 10}.${kotlin.math.abs(t) % 10}"
        }

        /** The file for some strokes, cut to what is drawn; empty for none. */
        fun svg(strokes: List<Stroke>): String {
            if (strokes.isEmpty()) return ""
            var x0 = Float.MAX_VALUE; var y0 = Float.MAX_VALUE
            var x1 = -Float.MAX_VALUE; var y1 = -Float.MAX_VALUE
            for (s in strokes) {
                val r = s.width / 2 + 16
                for (i in 0 until s.size) {
                    x0 = min(x0, s.points[2 * i] - r); x1 = max(x1, s.points[2 * i] + r)
                    y0 = min(y0, s.points[2 * i + 1] - r); y1 = max(y1, s.points[2 * i + 1] + r)
                }
            }
            // A dot shouldn't fill the note.
            val padX = max(0f, 200 - (x1 - x0)) / 2
            val padY = max(0f, 120 - (y1 - y0)) / 2
            val x = num(x0 - padX); val y = num(y0 - padY)
            val w = num(x1 - x0 + 2 * padX); val h = num(y1 - y0 + 2 * padY)
            val out = StringBuilder()
            out.append("<svg xmlns=\"http://www.w3.org/2000/svg\" $MARK viewBox=\"$x $y $w $h\" width=\"$w\" height=\"$h\">\n")
            out.append("<rect x=\"$x\" y=\"$y\" width=\"$w\" height=\"$h\" fill=\"#ffffff\"/>\n")
            for (s in strokes) {
                out.append("<path d=\"")
                // A dot is a line to the same point.
                for (i in 0 until max(2, s.size)) {
                    val j = min(i, s.size - 1)
                    out.append(if (i == 0) 'M' else 'L').append(num(s.points[2 * j])).append(' ').append(num(s.points[2 * j + 1]))
                }
                out.append("\" fill=\"none\" stroke=\"#%06x\" stroke-width=\"%s\"".format(s.color and 0xFFFFFF, num(s.width)))
                if (s.opacity < 1) out.append(" stroke-opacity=\"${s.opacity}\"")
                out.append(" stroke-linecap=\"round\" stroke-linejoin=\"round\"/>\n")
            }
            return out.append("</svg>\n").toString()
        }
    }
}
