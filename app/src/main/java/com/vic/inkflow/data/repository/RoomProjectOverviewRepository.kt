package com.vic.inkflow.data.repository

import com.vic.inkflow.data.ProjectOverviewDao
import com.vic.inkflow.data.ProjectOverviewEntity
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/** Project 概覽的存取邊界（每資料夾一列）。 */
class RoomProjectOverviewRepository(
    private val dao: ProjectOverviewDao
) {
    suspend fun get(folderId: String): ProjectOverviewEntity? = withContext(Dispatchers.IO) {
        dao.get(folderId)
    }

    suspend fun upsert(
        folderId: String,
        overviewMd: String,
        sourceCount: Int,
        totalChars: Int,
        sourceHash: String
    ) = withContext(Dispatchers.IO) {
        dao.upsert(
            ProjectOverviewEntity(
                folderId = folderId,
                overviewMd = overviewMd,
                sourceCount = sourceCount,
                totalChars = totalChars,
                sourceHash = sourceHash,
                generatedAt = System.currentTimeMillis()
            )
        )
    }

    suspend fun delete(folderId: String) = withContext(Dispatchers.IO) {
        dao.delete(folderId)
    }
}
