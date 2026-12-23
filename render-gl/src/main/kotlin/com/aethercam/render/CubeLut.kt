package com.aethercam.render

/** A parsed `.cube` 3D LUT: `size^3` RGB triples, red changing fastest. */
class CubeLut(val size: Int, val table: FloatArray) {
    companion object {
        const val MAX_SIZE = 65

        fun parse(text: String): CubeLut {
            var size = 0
            var table = FloatArray(0)
            var filled = 0
            for (raw in text.lineSequence()) {
                val line = raw.trim()
                if (line.isEmpty() || line.startsWith("#") || line.startsWith("TITLE")) continue
                val parts = line.split(' ', '\t').filter { it.isNotEmpty() }
                when (parts[0]) {
                    "LUT_3D_SIZE" -> {
                        require(size == 0) { "LUT_3D_SIZE given twice" }
                        size = requireNotNull(parts.getOrNull(1)?.toIntOrNull()) { "bad size" }
                        require(size in 2..MAX_SIZE) { "unsupported size $size" }
                        table = FloatArray(size * size * size * 3)
                    }
                    "LUT_1D_SIZE" -> throw IllegalArgumentException("1D LUTs are not supported")
                    "DOMAIN_MIN", "DOMAIN_MAX" -> {
                        val expected = if (parts[0] == "DOMAIN_MIN") 0f else 1f
                        require(parts.drop(1).map { it.toFloat() } == List(3) { expected }) {
                            "only the 0..1 domain is supported"
                        }
                    }
                    else -> {
                        require(size > 0) { "data before LUT_3D_SIZE" }
                        require(parts.size == 3) { "expected three values: $line" }
                        require(filled + 3 <= table.size) { "too many entries" }
                        for (part in parts) {
                            val value = part.toFloat()
                            require(value.isFinite()) { "non-finite value" }
                            table[filled++] = value
                        }
                    }
                }
            }
            require(size > 0 && filled == table.size) { "incomplete LUT" }
            return CubeLut(size, table)
        }
    }
}
