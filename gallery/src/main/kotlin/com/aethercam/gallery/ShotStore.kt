package com.aethercam.gallery

import java.io.File
import java.io.IOException
import java.nio.file.Files
import java.nio.file.StandardCopyOption

/** One folder per shot: `source.jpg` (never modified) and `recipe.json`. */
class ShotStore(private val root: File) {
    fun source(id: String): File = File(folder(id), "source.jpg")

    fun folder(id: String) = File(root, id)

    /** Creates the folder the camera will write the source into. */
    fun prepare(id: String): File {
        val folder = folder(id)
        if (!folder.isDirectory && !folder.mkdirs()) throw IOException("Cannot create $folder")
        return source(id)
    }

    /** Atomic, so a killed process cannot leave a half-written recipe. */
    fun save(recipe: Recipe) {
        val temp = File(folder(recipe.id), "recipe.json.tmp")
        temp.writeText(recipe.toJson())
        Files.move(
            temp.toPath(),
            File(folder(recipe.id), "recipe.json").toPath(),
            StandardCopyOption.ATOMIC_MOVE,
            StandardCopyOption.REPLACE_EXISTING,
        )
    }

    fun load(id: String): Recipe? {
        val file = File(folder(id), "recipe.json")
        if (!file.isFile) return null
        return runCatching { Recipe.fromJson(file.readText()) }.getOrNull()
    }

    /** Newest first. Unreadable folders are skipped, never deleted. */
    fun all(): List<Recipe> = root.listFiles()
        .orEmpty()
        .mapNotNull { load(it.name) }
        .sortedByDescending { it.createdAtMillis }

    /** Removes a shot whose capture failed. */
    fun discard(id: String) {
        folder(id).deleteRecursively()
    }
}
