package com.aethercam.gallery

import android.content.res.AssetManager
import com.aethercam.render.CubeLut
import java.util.concurrent.ConcurrentHashMap
import org.json.JSONObject

data class Look(val id: String, val name: String, val file: String, val sha256: String)

/** Looks listed in `assets/luts/index.json`. Call [lut] off the main thread. */
class LookCatalog(private val assets: AssetManager) {
    val looks: List<Look> by lazy {
        val array = JSONObject(read("luts/index.json")).getJSONArray("looks")
        List(array.length()) { i ->
            val item = array.getJSONObject(i)
            Look(
                item.getString("id"),
                item.getString("name"),
                item.getString("file"),
                item.getString("sha256"),
            )
        }
    }

    private val cache = ConcurrentHashMap<String, CubeLut>()

    fun find(id: String): Look = looks.firstOrNull { it.id == id } ?: looks.first()

    fun lut(id: String): CubeLut {
        val look = find(id)
        return cache.getOrPut(look.id) { CubeLut.parse(read("luts/${look.file}")) }
    }

    private fun read(path: String): String =
        assets.open(path).bufferedReader().use { it.readText() }
}
