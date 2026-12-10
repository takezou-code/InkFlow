package com.vic.inkflow.data

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.Query

@Dao
interface ProjectChunkDao {

    @Insert
    suspend fun insertAll(chunks: List<ProjectChunkEntity>)

    @Query(
        "SELECT * FROM project_chunks WHERE folder_id IN (:folderIds) " +
            "ORDER BY source_id ASC, chunk_index ASC"
    )
    suspend fun listForFolders(folderIds: List<String>): List<ProjectChunkEntity>

    @Query(
        "SELECT * FROM project_chunks WHERE source_id = :sourceId ORDER BY chunk_index ASC"
    )
    suspend fun listForSource(sourceId: Long): List<ProjectChunkEntity>

    @Query("DELETE FROM project_chunks WHERE source_id = :sourceId")
    suspend fun deleteForSource(sourceId: Long)

    @Query("DELETE FROM project_chunks WHERE folder_id IN (:folderIds)")
    suspend fun deleteForFolders(folderIds: List<String>)

    @Query("SELECT COUNT(*) FROM project_chunks WHERE source_id = :sourceId")
    suspend fun countForSource(sourceId: Long): Int
}
