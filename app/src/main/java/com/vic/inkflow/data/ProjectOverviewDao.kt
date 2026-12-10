package com.vic.inkflow.data

import androidx.room.Dao
import androidx.room.Query
import androidx.room.Upsert

@Dao
interface ProjectOverviewDao {

    @Query("SELECT * FROM project_overviews WHERE folder_id = :folderId")
    suspend fun get(folderId: String): ProjectOverviewEntity?

    @Upsert
    suspend fun upsert(overview: ProjectOverviewEntity)

    @Query("DELETE FROM project_overviews WHERE folder_id = :folderId")
    suspend fun delete(folderId: String)
}
