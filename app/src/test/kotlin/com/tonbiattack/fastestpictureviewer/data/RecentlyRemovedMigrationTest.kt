package com.tonbiattack.fastestpictureviewer.data

import android.content.Context
import androidx.sqlite.db.SupportSQLiteDatabase
import androidx.sqlite.db.SupportSQLiteOpenHelper
import androidx.sqlite.db.framework.FrameworkSQLiteOpenHelperFactory
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config

/**
 * v11 → v12 のマイグレーション SQL の検証 (Issue #206)。
 * 削除・ゴミ箱移動した画像の記録テーブルが追加され、主キーで重複を防ぐことを確認する。
 */
@RunWith(AndroidJUnit4::class)
@Config(sdk = [34])
class RecentlyRemovedMigrationTest {

    private lateinit var helper: SupportSQLiteOpenHelper
    private lateinit var db: SupportSQLiteDatabase

    @Before
    fun setup() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val config = SupportSQLiteOpenHelper.Configuration.builder(context)
            .name(null)
            .callback(object : SupportSQLiteOpenHelper.Callback(11) {
                override fun onCreate(db: SupportSQLiteDatabase) = Unit
                override fun onUpgrade(
                    db: SupportSQLiteDatabase,
                    oldVersion: Int,
                    newVersion: Int
                ) = Unit
            })
            .build()
        helper = FrameworkSQLiteOpenHelperFactory().create(config)
        db = helper.writableDatabase
    }

    @After
    fun teardown() {
        helper.close()
    }

    private fun tableNames(): Set<String> =
        db.query("SELECT name FROM sqlite_master WHERE type = 'table'").use { cursor ->
            buildSet {
                while (cursor.moveToNext()) add(cursor.getString(0))
            }
        }

    private fun indexNames(): Set<String> =
        db.query("SELECT name FROM sqlite_master WHERE type = 'index'").use { cursor ->
            buildSet {
                while (cursor.moveToNext()) add(cursor.getString(0))
            }
        }

    @Test
    fun `v11からv12で削除記録のテーブルとインデックスが追加される`() {
        AppDatabase.MIGRATION_11_12.migrate(db)

        assertTrue(
            "recently_removed_images テーブルが無い",
            "recently_removed_images" in tableNames()
        )
        assertTrue(
            "volumeName のインデックスが無い",
            "index_recently_removed_images_volumeName" in indexNames()
        )
    }

    @Test
    fun `同じ画像の記録は主キー制約で1行に保たれる`() {
        AppDatabase.MIGRATION_11_12.migrate(db)

        db.execSQL(
            "INSERT OR REPLACE INTO recently_removed_images " +
                "(itemId, mediaId, volumeName, removedAtSec) " +
                "VALUES ('content://media/external_primary/images/media/1', 1, 'external_primary', 10)"
        )
        db.execSQL(
            "INSERT OR REPLACE INTO recently_removed_images " +
                "(itemId, mediaId, volumeName, removedAtSec) " +
                "VALUES ('content://media/external_primary/images/media/1', 1, 'external_primary', 20)"
        )

        db.query(
            "SELECT COUNT(*), MAX(removedAtSec) FROM recently_removed_images"
        ).use { cursor ->
            cursor.moveToFirst()
            assertEquals(1, cursor.getInt(0))
            assertEquals(20L, cursor.getLong(1))
        }
    }
}
