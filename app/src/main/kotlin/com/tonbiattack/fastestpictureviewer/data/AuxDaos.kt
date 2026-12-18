package com.tonbiattack.fastestpictureviewer.data

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import kotlinx.coroutines.flow.Flow

/** 同期状態 (前回差分同期時刻) の DAO */
@Dao
interface SyncStateDao {

    @Query("SELECT * FROM sync_state WHERE id = 1")
    suspend fun get(): SyncStateEntity?

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsert(state: SyncStateEntity)

    /**
     * 実体読み取り検証の実施時刻だけを更新する (Issue #77)。
     * 同期時刻 (lastSinceSec / lastFullSyncSec) を巻き戻さないよう、専用の更新にする。
     */
    @Query("UPDATE sync_state SET lastValidationSec = :validationSec WHERE id = 1")
    suspend fun updateLastValidationSec(validationSec: Long)

    @Query("DELETE FROM sync_state")
    suspend fun clear()
}

/** ボリューム単位の同期状態 DAO */
@Dao
interface VolumeSyncStateDao {

    @Query("SELECT * FROM volume_sync_state WHERE volumeName = :volumeName")
    suspend fun get(volumeName: String): VolumeSyncStateEntity?

    @Query("SELECT * FROM volume_sync_state")
    suspend fun getAll(): List<VolumeSyncStateEntity>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsert(state: VolumeSyncStateEntity)

    @Query("DELETE FROM volume_sync_state WHERE volumeName = :volumeName")
    suspend fun remove(volumeName: String)
}

/** 除外フォルダの DAO */
@Dao
interface ExcludedFolderDao {

    @Query("SELECT * FROM excluded_folders ORDER BY excludedAtSec DESC, folderKey ASC")
    fun observeAll(): Flow<List<ExcludedFolderEntity>>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun add(entity: ExcludedFolderEntity)

    @Query("DELETE FROM excluded_folders WHERE folderKey = :folderKey")
    suspend fun remove(folderKey: String)

    @Query("SELECT COUNT(*) FROM excluded_folders WHERE folderKey = :folderKey")
    suspend fun exists(folderKey: String): Long

    /** 全件取得 (バックアップ用) */
    @Query("SELECT * FROM excluded_folders")
    suspend fun getAll(): List<ExcludedFolderEntity>
}

/** フォルダ別スクロール位置の DAO */
@Dao
interface FolderScrollPositionDao {

    @Query("SELECT * FROM folder_scroll_positions WHERE folderKey = :folderKey")
    suspend fun get(folderKey: String): FolderScrollPositionEntity?

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsert(entity: FolderScrollPositionEntity)
}

/** フォルダ一覧の並び順ごとのスクロール位置 DAO */
@Dao
interface FolderListScrollPositionDao {

    @Query("SELECT * FROM folder_list_scroll_positions WHERE sortMode = :sortMode")
    suspend fun get(sortMode: String): FolderListScrollPositionEntity?

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsert(entity: FolderListScrollPositionEntity)
}

/** 最近閲覧フォルダの DAO */
@Dao
interface RecentFolderDao {

    @Query("SELECT * FROM recent_folders ORDER BY openedAtSec DESC, folderKey ASC")
    fun observeAll(): Flow<List<RecentFolderEntity>>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsert(entity: RecentFolderEntity)
}

/** フォルダ単位のお気に入りの DAO */
@Dao
interface FavoriteFolderDao {

    @Query("SELECT * FROM favorite_folders ORDER BY addedAtSec DESC, folderKey ASC")
    fun observeAll(): Flow<List<FavoriteFolderEntity>>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun add(entity: FavoriteFolderEntity)

    @Query("DELETE FROM favorite_folders WHERE folderKey = :folderKey")
    suspend fun remove(folderKey: String)

    @Query("SELECT COUNT(*) FROM favorite_folders WHERE folderKey = :folderKey")
    suspend fun exists(folderKey: String): Long

    /** 全件取得 (バックアップ用) */
    @Query("SELECT * FROM favorite_folders")
    suspend fun getAll(): List<FavoriteFolderEntity>
}

/**
 * アプリから削除・ゴミ箱移動した画像の DAO (Issue #206)。
 * 復元確認のため、ボリューム単位で読み出し、見つかったものから消す。
 */
@Dao
interface RecentlyRemovedImageDao {

    @Query("SELECT * FROM recently_removed_images WHERE volumeName = :volumeName")
    suspend fun getByVolume(volumeName: String): List<RecentlyRemovedImageEntity>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertAll(items: List<RecentlyRemovedImageEntity>)

    @Query("DELETE FROM recently_removed_images WHERE itemId IN (:itemIds)")
    suspend fun removeByIds(itemIds: List<String>)

    /** 保持期間を過ぎた記録を掃除する */
    @Query("DELETE FROM recently_removed_images WHERE removedAtSec < :cutoffSec")
    suspend fun removeOlderThan(cutoffSec: Long): Int

    @Query("SELECT COUNT(*) FROM recently_removed_images")
    suspend fun count(): Long

    @Query("DELETE FROM recently_removed_images")
    suspend fun clear()
}

/** お気に入りの DAO */
@Dao
interface FavoriteImageDao {

    @Query("SELECT * FROM favorite_images")
    fun observeAll(): Flow<List<FavoriteImageEntity>>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun add(item: FavoriteImageEntity)

    @Query("DELETE FROM favorite_images WHERE itemId = :itemId")
    suspend fun remove(itemId: String)

    @Query("SELECT COUNT(*) FROM favorite_images WHERE itemId = :itemId")
    suspend fun exists(itemId: String): Long

    /** 全件取得 (バックアップ用) */
    @Query("SELECT * FROM favorite_images")
    suspend fun getAll(): List<FavoriteImageEntity>
}
