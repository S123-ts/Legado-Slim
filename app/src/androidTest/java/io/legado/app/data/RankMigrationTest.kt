package io.legado.app.data

import androidx.room.Room
import androidx.room.testing.MigrationTestHelper
import androidx.sqlite.db.framework.FrameworkSQLiteOpenHelperFactory
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import io.legado.app.data.entities.RankBook
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import java.util.UUID

/**
 * 榜单 DB 114→115（sourceId）迁移与按来源过滤的 Room 测试（需真机/模拟器执行）。
 */
@RunWith(AndroidJUnit4::class)
class RankMigrationTest {
    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private val name = "rank-migration-${UUID.randomUUID()}"
    private var database: AppDatabase? = null

    @get:Rule
    val helper = MigrationTestHelper(
        InstrumentationRegistry.getInstrumentation(),
        AppDatabase::class.java.canonicalName,
        FrameworkSQLiteOpenHelperFactory(),
    )

    private fun open(): AppDatabase = Room.databaseBuilder(context, AppDatabase::class.java, name)
        .addMigrations(*DatabaseMigrations.migrations)
        .allowMainThreadQueries()
        .build()
        .also { database = it }

    @After
    fun cleanUp() {
        database?.close()
        context.deleteDatabase(name)
    }

    @Test
    fun migrate114To115BackfillsFanqieAndKeepsRows() {
        helper.createDatabase(name, 114).use { db ->
            db.execSQL(
                "INSERT INTO rank_books (bookId,title,author,status,readCount,readCountRaw,lastChapter,updateTime,thumbUri,categoryCode,categoryName,gender,rankType,rank,wordCount,wordCountWan,createTime,fetchedAt) " +
                    "VALUES ('b1','书一','作者一','ongoing','1.2万',12000,'第一章','2026-01-01 00:00:00','','M_WESTERN_FANTASY','西方奇幻',1,'read',1,'10万',10.0,1000,2000)"
            )
            db.execSQL(
                "INSERT INTO rank_author_meta (bookId,authorGender,rating,genderCheckedTime,ratingCheckedTime) " +
                    "VALUES ('b1',1,9.5,3000,4000)"
            )
        }
        helper.runMigrationsAndValidate(name, 115, true, *DatabaseMigrations.migrations)
        val db = open()
        val books = runBlocking { db.rankBookDao.flowAllReadWithMeta("fanqie").first() }
        assertEquals(1, books.size)
        assertEquals("b1", books[0].book.bookId)
        assertEquals("fanqie", books[0].book.sourceId)
        assertEquals(9.5, books[0].metaRating!!, 0.0001)
        assertEquals(1, books[0].metaGender)
        val meta = runBlocking { db.rankAuthorMetaDao.get("fanqie", "b1") }
        assertNotNull(meta)
        assertEquals(9.5, meta!!.rating!!, 0.0001)
    }

    @Test
    fun queryFiltersBySourceId() {
        helper.createDatabase(name, 115).close()
        val db = open()
        runBlocking {
            db.rankBookDao.upsert(
                listOf(
                    RankBook(
                        sourceId = "fanqie", bookId = "same", title = "番茄书",
                        categoryCode = "M_WESTERN_FANTASY", rankType = "read", readCountRaw = 100
                    ),
                    RankBook(
                        sourceId = "mock", bookId = "same", title = "模拟书",
                        categoryCode = "MOCK_CAT", rankType = "read", readCountRaw = 200
                    ),
                    RankBook(
                        sourceId = "mock", bookId = "mock-only", title = "模拟独有",
                        categoryCode = "MOCK_CAT", rankType = "read", readCountRaw = 300
                    )
                )
            )
            val fanqie = db.rankBookDao.flowAllReadWithMeta("fanqie").first()
            assertEquals(listOf("same"), fanqie.map { it.book.bookId })
            assertEquals("番茄书", fanqie[0].book.title)
            val mock = db.rankBookDao.flowAllReadWithMeta("mock").first()
            assertEquals(listOf("mock-only", "same"), mock.map { it.book.bookId })
        }
    }
}
