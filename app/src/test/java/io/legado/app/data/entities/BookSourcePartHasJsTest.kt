package io.legado.app.data.entities

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

class BookSourcePartHasJsTest {

    private val partSource = projectFile(
        "src/main/java/io/legado/app/data/entities/BookSourcePart.kt"
    ).readText()
    private val normalizedPartSource = partSource.replace(Regex("\\s+"), " ")
    private val adapterSource = projectFile(
        "src/main/java/io/legado/app/ui/book/source/manage/BookSourceAdapter.kt"
    ).readText()
    private val databaseSource = projectFile(
        "src/main/java/io/legado/app/data/AppDatabase.kt"
    ).readText()
    private val itemLayout = projectFile("src/main/res/layout/item_book_source.xml").readText()
    private val schemaSource = projectFile(
        "schemas/io.legado.app.data.AppDatabase/93.json"
    ).readText()

    @Test
    fun `database view exposes js source state`() {
        assertTrue(
            partSource.contains("(mainJs is not null and trim(mainJs) <> '') hasJs")
        )
        assertTrue(
            normalizedPartSource.contains(
                "eventListener, bookSourceType, " +
                    "(mainJs is not null and trim(mainJs) <> '') hasJs"
            )
        )
        assertFalse(BookSourcePart().hasJs)
        assertTrue(BookSourcePart(hasJs = true).hasJs)
    }

    @Test
    fun `schema history preserves js source projection`() {
        val databaseVersion = Regex("""version = (\d+)""")
            .find(databaseSource)
            ?.groupValues
            ?.get(1)
            ?.toInt()
        assertTrue(requireNotNull(databaseVersion) >= 93)
        assertTrue(databaseSource.contains("AutoMigration(from = 92, to = 93)"))
        assertTrue(schemaSource.contains("\"version\": 93"))
        assertTrue(
            schemaSource.contains("(mainJs is not null and trim(mainJs) <> '') hasJs")
        )
    }

    private fun projectFile(pathInApp: String): File {
        return sequenceOf(File(pathInApp), File("app/$pathInApp"))
            .first { it.isFile }
    }
}
