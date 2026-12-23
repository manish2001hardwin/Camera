package com.aethercam.gallery

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class ShotStoreTest {
    @get:Rule val folder = TemporaryFolder()

    private fun recipe(id: String, at: Long) = Recipe(id, at, "natural_daylight", "abc", 0.5f, "0.1.0")

    @Test fun roundTripsNewestFirst() {
        val store = ShotStore(folder.root)
        for (r in listOf(recipe("a", 1), recipe("b", 2))) {
            store.prepare(r.id)
            store.save(r)
        }
        assertEquals(listOf("b", "a"), store.all().map { it.id })
        assertEquals(recipe("a", 1), store.load("a"))
    }

    @Test fun skipsCorruptRecipes() {
        val store = ShotStore(folder.root)
        store.prepare("bad")
        folder.root.resolve("bad/recipe.json").writeText("{")
        assertNull(store.load("bad"))
    }

    @Test(expected = IllegalArgumentException::class)
    fun rejectsPathLikeIds() {
        Recipe.fromJson(recipe("../x", 1).toJson())
    }

    @Test fun toleratesMissingOptionalFields() {
        val old = """{"schema":1,"id":"x","createdAtMillis":5,"lookId":"golden"}"""
        assertEquals(1f, Recipe.fromJson(old).intensity, 0f)
    }
}
