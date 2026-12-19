package com.vic.inkflow.data

import android.content.Context
import androidx.room.Database
import androidx.room.Room
import androidx.room.RoomDatabase
import androidx.room.migration.Migration
import androidx.sqlite.db.SupportSQLiteDatabase
// [Refactored] Added DocumentEntity; bumped version to 3.
// v4: Added isHighlighter field to StrokeEntity.
// v5: Added lastPageIndex to DocumentEntity.
// v6: Added documentUri to StrokeEntity to scope strokes per document.
// v7: Added shapeType to StrokeEntity; added text_annotations & image_annotations tables.
// v8: Added document_preferences table for per-document editor setting overrides.
// v10: Added highlighterColorArgb column to document_preferences.
// v12: Added pageBackground column to document_preferences.
// v13: Added paperWidthPt / paperHeightPt columns to document_preferences.
// v14: Added per-tool pen/highlighter stroke width columns to document_preferences.
// v15: Added bookmarks table.
// v18: Rebuilt strokes table to remove document foreign key/index.
// v19: Added quickSwipeEraserEnabled to document_preferences.
// v20: Added composite indexes to strokes, text_annotations, and image_annotations.
// v21: Added strokeSpeedSensitivity and fingerTouchThresholdDp to document_preferences.
// v22: Added autoSwitchToPenAfterErase to document_preferences.
// v23: Added rotation column to image_annotations.
// v24: S1 單畫布：strokes/text_annotations/image_annotations 加 docY（文件座標錨點，
//      nullable；舊資料懶回填，不在此搬運）＋ (documentUri, docY) 索引。
// v25: M7 公式源 sidecar：新增 math_sources 表（imageUri 唯一關聯 image_annotations.uri，
//      只加表不動現有表）。
// v26: 補 document_preferences.palmThresholdDp 的 migration（見 MIGRATION_25_26 註解）。
// v27: 併發合併的 per-object 版本欄（strokes/text_annotations 各加
//      version/versionNonce/deletedAt，見 MIGRATION_26_27 註解）。
// v28: strokes 加 toolKind（筆種，見 MIGRATION_27_28 註解）。
// v29: PENCIL 改名 CRAYON 存量回填（見 MIGRATION_28_29 註解；未發布前的改名）。
// v30: text_annotations 加 boxWidth ＋ alignment（文字框化，見 MIGRATION_29_30 註解）。
// v31: 舊文字的 boxWidth 回填成「貼合內容」寬（折行收斂成一個權威，見 MIGRATION_30_31）。
// v32: text_annotations 加 flowId（文字流＝Word 式自動重排的群組，見 MIGRATION_31_32）。
// v33: documents 加 deletedAt（垃圾桶：軟刪除，隱藏於圖書館／同步／備份，見 MIGRATION_32_33）。
// v34: stroke_samples（一筆一 BLOB，見 MIGRATION_33_34）。
// v35: 新增 flow_documents 表（Flow 文件：Markdown+LaTeX 單一真相，見 MIGRATION_34_35；
//      對既有版平板完全不可見——不進 documents、不同步、無 op 洩出）。
// v36: 新增 flow_strokes 表（Flow 手寫筆跡，見 MIGRATION_35_36）。
// v37: 修正 v35/v36 的 Flow 索引，讓 Room 的 schema identity check 過關（見 MIGRATION_36_37）。
// v38: flow_documents 加 folder_id / is_favorite（Flow 文件進書庫資料夾／收藏／垃圾桶）。
// v39: 新增 flow_ai_messages 表（每份 Flow 文件自己的 AI 對話與編輯提案）。
// v40: 新增 flow_ai_summaries 表（對話自動壓縮的前情提要）。
// v41: 新增 project_sources / project_chunks（資料夾 = AI Project 的上傳講義與切塊）。
// v42: 新增 project_overviews（資料夾層級的概覽）。
// v43: AI 對話 session 化（見 MIGRATION_42_43）：新增 flow_ai_conversations；
//      flow_ai_messages 加 conversation_id（既有訊息 backfill 進各文件的「先前的對話」）
//      與 agent_trace；flow_ai_summaries 的 PK 從 doc_id 改成 conversation_id（摘要跟著對話走）。
//
// ⚠️ v28～v32 這幾條 migration **不可以拿掉**。beta 曾在 2026-10-16 reset 回 1.6.1
// （拿掉蠟筆；文字框後來又加回來，但 boxWidth 欄位從 v30 就在），而平板上既有的
// 資料庫已經是 v31。少任何一條：
//   • 舊 APK 升上來（v27 起）→ schema identity check 失敗，App 開不起來；
//   • 直接降到 v27 → 走 fallbackToDestructiveMigrationOnDowngrade，**整個資料庫被清空**。
// 所以欄位留著、值留著（見 StrokeEntity.toolKind 註解）。
@Database(
    entities = [StrokeEntity::class, PointEntity::class, StrokeSamplesEntity::class,
                DocumentEntity::class, FolderEntity::class,
                TextAnnotationEntity::class, ImageAnnotationEntity::class,
                DocumentPreferenceEntity::class, BookmarkEntity::class,
                MathSourceEntity::class, FlowDocumentEntity::class,
                FlowStrokeEntity::class, FlowAiMessageEntity::class,
                FlowAiConversationEntity::class,
                FlowAiSummaryEntity::class, ProjectSourceEntity::class,
                ProjectChunkEntity::class, ProjectOverviewEntity::class],
    version = 44
)
abstract class AppDatabase : RoomDatabase() {
    abstract fun strokeDao(): StrokeDao
    abstract fun documentDao(): DocumentDao
    abstract fun folderDao(): FolderDao
    abstract fun textAnnotationDao(): TextAnnotationDao
    abstract fun imageAnnotationDao(): ImageAnnotationDao
    abstract fun documentPreferenceDao(): DocumentPreferenceDao
    abstract fun bookmarkDao(): BookmarkDao
    abstract fun mathSourceDao(): MathSourceDao
    abstract fun flowDocumentDao(): FlowDocumentDao
    abstract fun flowStrokeDao(): FlowStrokeDao

    abstract fun flowAiMessageDao(): FlowAiMessageDao

    abstract fun flowAiConversationDao(): FlowAiConversationDao

    abstract fun flowAiSummaryDao(): FlowAiSummaryDao

    abstract fun projectSourceDao(): ProjectSourceDao

    abstract fun projectChunkDao(): ProjectChunkDao

    abstract fun projectOverviewDao(): ProjectOverviewDao

    companion object {
        @Volatile
        private var INSTANCE: AppDatabase? = null

        private val MIGRATION_3_4 = object : Migration(3, 4) {
            override fun migrate(db: SupportSQLiteDatabase) {
                // v4: Added isHighlighter field to StrokeEntity.
                db.execSQL("ALTER TABLE strokes ADD COLUMN isHighlighter INTEGER NOT NULL DEFAULT 0")
            }
        }

        private val MIGRATION_4_5 = object : Migration(4, 5) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE documents ADD COLUMN lastPageIndex INTEGER NOT NULL DEFAULT 0")
            }
        }

        private val MIGRATION_5_6 = object : Migration(5, 6) {
            override fun migrate(db: SupportSQLiteDatabase) {
                // Add documentUri column; existing rows get empty string (legacy data, no owner).
                db.execSQL("ALTER TABLE strokes ADD COLUMN documentUri TEXT NOT NULL DEFAULT ''")
            }
        }

        private val MIGRATION_6_7 = object : Migration(6, 7) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE strokes ADD COLUMN shapeType TEXT")
                db.execSQL("""
                    CREATE TABLE IF NOT EXISTS text_annotations (
                        id TEXT NOT NULL PRIMARY KEY,
                        documentUri TEXT NOT NULL,
                        pageIndex INTEGER NOT NULL,
                        text TEXT NOT NULL,
                        modelX REAL NOT NULL,
                        modelY REAL NOT NULL,
                        fontSize REAL NOT NULL DEFAULT 16.0,
                        colorArgb INTEGER NOT NULL,
                        isStamp INTEGER NOT NULL DEFAULT 0
                    )
                """.trimIndent())
                db.execSQL("""
                    CREATE TABLE IF NOT EXISTS image_annotations (
                        id TEXT NOT NULL PRIMARY KEY,
                        documentUri TEXT NOT NULL,
                        pageIndex INTEGER NOT NULL,
                        uri TEXT NOT NULL,
                        modelX REAL NOT NULL,
                        modelY REAL NOT NULL,
                        modelWidth REAL NOT NULL,
                        modelHeight REAL NOT NULL
                    )
                """.trimIndent())
            }
        }

        private val MIGRATION_7_8 = object : Migration(7, 8) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL(
                    """
                    CREATE TABLE IF NOT EXISTS document_preferences (
                        documentUri TEXT NOT NULL PRIMARY KEY,
                        tool TEXT,
                        colorArgb INTEGER,
                        strokeWidth REAL,
                        shapeSubType TEXT,
                        stylusOnlyMode INTEGER,
                        recentColorsCsv TEXT
                    )
                    """.trimIndent()
                )
            }
        }

        private val MIGRATION_8_9 = object : Migration(8, 9) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE document_preferences ADD COLUMN inputMode TEXT")
            }
        }

        private val MIGRATION_9_10 = object : Migration(9, 10) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE document_preferences ADD COLUMN highlighterColorArgb INTEGER")
            }
        }

        private val MIGRATION_10_11 = object : Migration(10, 11) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE points ADD COLUMN width REAL NOT NULL DEFAULT 0.0")
            }
        }

        private val MIGRATION_11_12 = object : Migration(11, 12) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE document_preferences ADD COLUMN pageBackground TEXT")
            }
        }

        private val MIGRATION_12_13 = object : Migration(12, 13) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE document_preferences ADD COLUMN paperWidthPt REAL")
                db.execSQL("ALTER TABLE document_preferences ADD COLUMN paperHeightPt REAL")
            }
        }

        private val MIGRATION_13_14 = object : Migration(13, 14) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE document_preferences ADD COLUMN penStrokeWidth REAL")
                db.execSQL("ALTER TABLE document_preferences ADD COLUMN highlighterStrokeWidth REAL")
                db.execSQL(
                    "UPDATE document_preferences SET penStrokeWidth = COALESCE(strokeWidth, 4.0) WHERE penStrokeWidth IS NULL"
                )
                db.execSQL(
                    "UPDATE document_preferences SET highlighterStrokeWidth = CASE WHEN strokeWidth IS NULL OR strokeWidth < 8.0 THEN 8.0 ELSE strokeWidth END WHERE highlighterStrokeWidth IS NULL"
                )
            }
        }

        private val MIGRATION_14_15 = object : Migration(14, 15) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL(
                    """
                    CREATE TABLE IF NOT EXISTS bookmarks (
                        documentUri TEXT NOT NULL,
                        pageIndex INTEGER NOT NULL,
                        PRIMARY KEY(documentUri, pageIndex)
                    )
                    """.trimIndent()
                )
            }
        }

        private val MIGRATION_15_16 = object : Migration(15, 16) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE documents ADD COLUMN isFavorite INTEGER NOT NULL DEFAULT 0")
                db.execSQL("ALTER TABLE documents ADD COLUMN folderName TEXT DEFAULT NULL")
            }
        }

        val MIGRATION_16_17 = object : Migration(16, 17) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL(
                    """
                    CREATE TABLE IF NOT EXISTS folders (
                        id TEXT NOT NULL PRIMARY KEY,
                        name TEXT NOT NULL,
                        parentFolderId TEXT DEFAULT NULL,
                        sortOrder INTEGER NOT NULL DEFAULT 0,
                        createdAt INTEGER NOT NULL,
                        updatedAt INTEGER NOT NULL,
                        FOREIGN KEY(parentFolderId) REFERENCES folders(id) ON DELETE SET NULL
                    )
                    """.trimIndent()
                )
                db.execSQL("CREATE INDEX IF NOT EXISTS index_folders_parentFolderId ON folders(parentFolderId)")
                db.execSQL(
                    "CREATE UNIQUE INDEX IF NOT EXISTS index_folders_name_parentFolderId ON folders(name, parentFolderId)"
                )

                db.execSQL(
                    """
                    INSERT INTO folders(id, name, parentFolderId, sortOrder, createdAt, updatedAt)
                    SELECT lower(hex(randomblob(16))), trim(folderName), NULL, 0,
                           CAST(strftime('%s','now') AS INTEGER) * 1000,
                           CAST(strftime('%s','now') AS INTEGER) * 1000
                    FROM documents
                    WHERE folderName IS NOT NULL AND trim(folderName) != ''
                    GROUP BY trim(folderName)
                    """.trimIndent()
                )

                db.execSQL(
                    """
                    CREATE TABLE IF NOT EXISTS documents_new (
                        uri TEXT NOT NULL PRIMARY KEY,
                        displayName TEXT NOT NULL,
                        lastOpenedAt INTEGER NOT NULL,
                        lastPageIndex INTEGER NOT NULL DEFAULT 0,
                        isFavorite INTEGER NOT NULL DEFAULT 0,
                        folderId TEXT DEFAULT NULL,
                        FOREIGN KEY(folderId) REFERENCES folders(id) ON DELETE SET NULL
                    )
                    """.trimIndent()
                )

                db.execSQL(
                    """
                    INSERT INTO documents_new(uri, displayName, lastOpenedAt, lastPageIndex, isFavorite, folderId)
                    SELECT d.uri, d.displayName, d.lastOpenedAt, d.lastPageIndex, d.isFavorite, f.id
                    FROM documents d
                    LEFT JOIN folders f
                      ON f.name = trim(d.folderName)
                     AND f.parentFolderId IS NULL
                    """.trimIndent()
                )

                db.execSQL("DROP TABLE documents")
                db.execSQL("ALTER TABLE documents_new RENAME TO documents")
                db.execSQL("CREATE INDEX IF NOT EXISTS index_documents_folderId ON documents(folderId)")
            }
        }

        private val MIGRATION_17_18 = object : Migration(17, 18) {
            override fun migrate(db: SupportSQLiteDatabase) {
                // Rebuild tables to align with current entity schema (no legacy FK/index constraints).
                db.execSQL("PRAGMA foreign_keys=OFF")
                db.beginTransaction()
                try {
                    db.execSQL(
                        """
                        CREATE TABLE IF NOT EXISTS strokes_new (
                            id TEXT NOT NULL PRIMARY KEY,
                            documentUri TEXT NOT NULL,
                            pageIndex INTEGER NOT NULL,
                            color INTEGER NOT NULL,
                            strokeWidth REAL NOT NULL,
                            boundsLeft REAL NOT NULL,
                            boundsTop REAL NOT NULL,
                            boundsRight REAL NOT NULL,
                            boundsBottom REAL NOT NULL,
                            isHighlighter INTEGER NOT NULL,
                            shapeType TEXT
                        )
                        """.trimIndent()
                    )

                    db.execSQL(
                        """
                        INSERT INTO strokes_new(
                            id,
                            documentUri,
                            pageIndex,
                            color,
                            strokeWidth,
                            boundsLeft,
                            boundsTop,
                            boundsRight,
                            boundsBottom,
                            isHighlighter,
                            shapeType
                        )
                        SELECT
                            id,
                            documentUri,
                            pageIndex,
                            color,
                            strokeWidth,
                            boundsLeft,
                            boundsTop,
                            boundsRight,
                            boundsBottom,
                            isHighlighter,
                            shapeType
                        FROM strokes
                        """.trimIndent()
                    )

                    db.execSQL("DROP TABLE strokes")
                    db.execSQL("ALTER TABLE strokes_new RENAME TO strokes")

                    db.execSQL(
                        """
                        CREATE TABLE IF NOT EXISTS text_annotations_new (
                            id TEXT NOT NULL PRIMARY KEY,
                            documentUri TEXT NOT NULL,
                            pageIndex INTEGER NOT NULL,
                            text TEXT NOT NULL,
                            modelX REAL NOT NULL,
                            modelY REAL NOT NULL,
                            fontSize REAL NOT NULL,
                            colorArgb INTEGER NOT NULL,
                            isStamp INTEGER NOT NULL
                        )
                        """.trimIndent()
                    )

                    db.execSQL(
                        """
                        INSERT INTO text_annotations_new(
                            id,
                            documentUri,
                            pageIndex,
                            text,
                            modelX,
                            modelY,
                            fontSize,
                            colorArgb,
                            isStamp
                        )
                        SELECT
                            id,
                            documentUri,
                            pageIndex,
                            text,
                            modelX,
                            modelY,
                            fontSize,
                            colorArgb,
                            isStamp
                        FROM text_annotations
                        """.trimIndent()
                    )

                    db.execSQL("DROP TABLE text_annotations")
                    db.execSQL("ALTER TABLE text_annotations_new RENAME TO text_annotations")

                    db.execSQL(
                        """
                        CREATE TABLE IF NOT EXISTS image_annotations_new (
                            id TEXT NOT NULL PRIMARY KEY,
                            documentUri TEXT NOT NULL,
                            pageIndex INTEGER NOT NULL,
                            uri TEXT NOT NULL,
                            modelX REAL NOT NULL,
                            modelY REAL NOT NULL,
                            modelWidth REAL NOT NULL,
                            modelHeight REAL NOT NULL
                        )
                        """.trimIndent()
                    )

                    db.execSQL(
                        """
                        INSERT INTO image_annotations_new(
                            id,
                            documentUri,
                            pageIndex,
                            uri,
                            modelX,
                            modelY,
                            modelWidth,
                            modelHeight
                        )
                        SELECT
                            id,
                            documentUri,
                            pageIndex,
                            uri,
                            modelX,
                            modelY,
                            modelWidth,
                            modelHeight
                        FROM image_annotations
                        """.trimIndent()
                    )

                    db.execSQL("DROP TABLE image_annotations")
                    db.execSQL("ALTER TABLE image_annotations_new RENAME TO image_annotations")

                    db.execSQL(
                        """
                        CREATE TABLE IF NOT EXISTS document_preferences_new (
                            documentUri TEXT NOT NULL PRIMARY KEY,
                            tool TEXT,
                            colorArgb INTEGER,
                            strokeWidth REAL,
                            penStrokeWidth REAL,
                            highlighterStrokeWidth REAL,
                            shapeSubType TEXT,
                            stylusOnlyMode INTEGER,
                            inputMode TEXT,
                            recentColorsCsv TEXT,
                            highlighterColorArgb INTEGER,
                            pageBackground TEXT,
                            paperWidthPt REAL,
                            paperHeightPt REAL
                        )
                        """.trimIndent()
                    )

                    db.execSQL(
                        """
                        INSERT INTO document_preferences_new(
                            documentUri,
                            tool,
                            colorArgb,
                            strokeWidth,
                            penStrokeWidth,
                            highlighterStrokeWidth,
                            shapeSubType,
                            stylusOnlyMode,
                            inputMode,
                            recentColorsCsv,
                            highlighterColorArgb,
                            pageBackground,
                            paperWidthPt,
                            paperHeightPt
                        )
                        SELECT
                            documentUri,
                            tool,
                            colorArgb,
                            strokeWidth,
                            penStrokeWidth,
                            highlighterStrokeWidth,
                            shapeSubType,
                            stylusOnlyMode,
                            inputMode,
                            recentColorsCsv,
                            highlighterColorArgb,
                            pageBackground,
                            paperWidthPt,
                            paperHeightPt
                        FROM document_preferences
                        """.trimIndent()
                    )

                    db.execSQL("DROP TABLE document_preferences")
                    db.execSQL("ALTER TABLE document_preferences_new RENAME TO document_preferences")

                    db.execSQL(
                        """
                        CREATE TABLE IF NOT EXISTS bookmarks_new (
                            documentUri TEXT NOT NULL,
                            pageIndex INTEGER NOT NULL,
                            PRIMARY KEY(documentUri, pageIndex)
                        )
                        """.trimIndent()
                    )

                    db.execSQL(
                        """
                        INSERT INTO bookmarks_new(documentUri, pageIndex)
                        SELECT documentUri, pageIndex
                        FROM bookmarks
                        """.trimIndent()
                    )

                    db.execSQL("DROP TABLE bookmarks")
                    db.execSQL("ALTER TABLE bookmarks_new RENAME TO bookmarks")

                    db.setTransactionSuccessful()
                } finally {
                    db.endTransaction()
                    db.execSQL("PRAGMA foreign_keys=ON")
                }
            }
        }

        private val MIGRATION_18_19 = object : Migration(18, 19) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE document_preferences ADD COLUMN quickSwipeEraserEnabled INTEGER")
                db.execSQL(
                    "UPDATE document_preferences SET quickSwipeEraserEnabled = 0 WHERE quickSwipeEraserEnabled IS NULL"
                )
            }
        }

        private val MIGRATION_19_20 = object : Migration(19, 20) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("CREATE INDEX IF NOT EXISTS `index_strokes_documentUri_pageIndex` ON `strokes` (`documentUri`, `pageIndex`)")
                db.execSQL("CREATE INDEX IF NOT EXISTS `index_text_annotations_documentUri_pageIndex` ON `text_annotations` (`documentUri`, `pageIndex`)")
                db.execSQL("CREATE INDEX IF NOT EXISTS `index_image_annotations_documentUri_pageIndex` ON `image_annotations` (`documentUri`, `pageIndex`)")
            }
        }

        private val MIGRATION_20_21 = object : Migration(20, 21) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE document_preferences ADD COLUMN strokeSpeedSensitivity REAL")
                db.execSQL("ALTER TABLE document_preferences ADD COLUMN fingerTouchThresholdDp REAL")
            }
        }

        private val MIGRATION_21_22 = object : Migration(21, 22) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE document_preferences ADD COLUMN autoSwitchToPenAfterErase INTEGER")
                db.execSQL(
                    "UPDATE document_preferences SET autoSwitchToPenAfterErase = 0 WHERE autoSwitchToPenAfterErase IS NULL"
                )
            }
        }

        private val MIGRATION_22_23 = object : Migration(22, 23) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE image_annotations ADD COLUMN rotation REAL NOT NULL DEFAULT 0.0")
            }
        }

        private val MIGRATION_23_24 = object : Migration(23, 24) {            override fun migrate(db: SupportSQLiteDatabase) {
                // 只加欄＋索引；資料回填由 EditorViewModel.ensureDocSpaceMigrated 懶做
                //（回填 stride 必須用開文件時的 live modelH，遷移期拿不到，硬搬會錯）。
                db.execSQL("ALTER TABLE strokes ADD COLUMN docY REAL DEFAULT NULL")
                db.execSQL("ALTER TABLE text_annotations ADD COLUMN docY REAL DEFAULT NULL")
                db.execSQL("ALTER TABLE image_annotations ADD COLUMN docY REAL DEFAULT NULL")
                db.execSQL("CREATE INDEX IF NOT EXISTS `index_strokes_documentUri_docY` ON `strokes` (`documentUri`, `docY`)")
                db.execSQL("CREATE INDEX IF NOT EXISTS `index_text_annotations_documentUri_docY` ON `text_annotations` (`documentUri`, `docY`)")
                db.execSQL("CREATE INDEX IF NOT EXISTS `index_image_annotations_documentUri_docY` ON `image_annotations` (`documentUri`, `docY`)")
            }
        }

        private val MIGRATION_24_25 = object : Migration(24, 25) {
            override fun migrate(db: SupportSQLiteDatabase) {
                // M7 公式源 sidecar：只建新表，不碰現有表；舊圖無源（查不到即純圖）。
                db.execSQL(
                    """
                    CREATE TABLE IF NOT EXISTS math_sources (
                        id TEXT NOT NULL PRIMARY KEY,
                        documentUri TEXT NOT NULL,
                        pageIndex INTEGER NOT NULL,
                        imageUri TEXT NOT NULL,
                        tex TEXT NOT NULL,
                        display INTEGER NOT NULL DEFAULT 1,
                        createdAt INTEGER NOT NULL
                    )
                    """.trimIndent()
                )
                db.execSQL("CREATE UNIQUE INDEX IF NOT EXISTS `index_math_sources_imageUri` ON `math_sources` (`imageUri`)")
                db.execSQL("CREATE INDEX IF NOT EXISTS `index_math_sources_documentUri_pageIndex` ON `math_sources` (`documentUri`, `pageIndex`)")
            }
        }

        /**
         * v26：補 `document_preferences.palmThresholdDp` 這一個欄位的 migration。
         *
         * 這個欄位在 DocumentPreferenceEntity:26 有宣告，但**從來沒有任何 migration 建立過它**：
         * v7_8 建立 7 欄、v17_18 重建 14 欄、v18_19 加 quickSwipeEraserEnabled、
         * v20_21 加 strokeSpeedSensitivity/fingerTouchThresholdDp、v21_22 加 autoSwitchToPenAfterErase
         * ——都沒有它。而且全專案零使用（死欄位，只出現在 entity 宣告那一行）。
         *
         * 後果：任何從 v17～v25 **原地升級**上來的舊 DB 都缺這一欄，Room 開啟時
         * schema identity check 直接丟 IllegalStateException("Migration didn't properly
         * handle: document_preferences")，而 getDatabase() 只設了
         * fallbackToDestructiveMigrationOnDowngrade（只管降版）→ App 開不起來。
         * 全新安裝不會中（Room 照 entity 直接 CREATE TABLE，欄位本來就在）。
         *
         * **必須冪等**：已經有該欄的 DB（平板上 debug 裝置就是 user_version=25 且欄位已存在）
         * 跑裸 ALTER TABLE 會炸 "duplicate column name"。所以先讀 PRAGMA table_info 判斷，
         * 只補缺的那一欄。冪等後新舊兩種 DB 都能安全升到 v26。
         */
        private val MIGRATION_25_26 = object : Migration(25, 26) {
            override fun migrate(db: SupportSQLiteDatabase) {
                val existing = mutableSetOf<String>()
                db.query("PRAGMA table_info(document_preferences)").use { c ->
                    val nameIdx = c.getColumnIndexOrThrow("name")
                    while (c.moveToNext()) existing.add(c.getString(nameIdx))
                }
                if ("palmThresholdDp" !in existing) {
                    db.execSQL("ALTER TABLE document_preferences ADD COLUMN palmThresholdDp REAL")
                }
            }
        }

        /**
         * v27：v6 併發合併的 per-object 版本欄（§15.1／§15.4）。
         *
         * `strokes` 與 `text_annotations` 各加三欄：`version`、`versionNonce`、`deletedAt`。
         * **只加欄、不改舊語意、不回填**：舊列的 `version` 用 DEFAULT 1 起步就夠——
         * 沒有任何一份舊資料需要跟別人比較版本（v6 之前沒有版本可比），第一次改寫就會
         * 長到 2。回填一個「假造但更高」的版本反而會蓋掉對端的新內容。
         *
         * **必須冪等**：已经有這三欄的 DB 重跑就炸 duplicate column（同 v26 那次的
         * 教訓）。所以先讀 PRAGMA table_info，只補缺的那幾欄；已存在的欄保持原值，
         * 不覆蓋——覆蓋等於把別的裝置的版本序號清零，會讓併發合併整個失準。
         */
        private val MIGRATION_26_27 = object : Migration(26, 27) {
            override fun migrate(db: SupportSQLiteDatabase) {
                for (table in listOf("strokes", "text_annotations")) {
                    val existing = mutableSetOf<String>()
                    db.query("PRAGMA table_info($table)").use { c ->
                        val nameIdx = c.getColumnIndexOrThrow("name")
                        while (c.moveToNext()) existing.add(c.getString(nameIdx))
                    }
                    // 欄位宣告必須與 entity 逐字一致（含 NOT NULL 與 DEFAULT），否則
                    // Room 的 schema identity check 會在開啟時丟 IllegalStateException。
                    if ("version" !in existing) {
                        db.execSQL("ALTER TABLE $table ADD COLUMN version INTEGER NOT NULL DEFAULT 1")
                    }
                    if ("versionNonce" !in existing) {
                        db.execSQL("ALTER TABLE $table ADD COLUMN versionNonce INTEGER NOT NULL DEFAULT 0")
                    }
                    if ("deletedAt" !in existing) {
                        db.execSQL("ALTER TABLE $table ADD COLUMN deletedAt INTEGER DEFAULT NULL")
                    }
                }
            }
        }

        /**
         * v28：筆種欄 `strokes.toolKind`。**本版 App 已無蠟筆**，這條 migration 與
         * MIGRATION_28_29／29_30 都只為 schema 相容保留（見檔頭 ⚠️ 說明），SQL 與
         * beta 當初寫入平板 v30 的那份逐字相同——不一致就會在 identity check 爆掉。
         *
         * 只加欄＋回填舊筆：isHighlighter=1 → HIGHLIGHTER，其餘 → PEN（DEFAULT）。
         * 讀取端不讀這個欄位；未知值（beta 留下的 CRAYON/PENCIL）按一般筆跡畫，不炸。
         *
         * **必須冪等**（同 v26/v27 教訓）：先讀 PRAGMA table_info，只補缺的；
         * 回填 UPDATE 可重跑（值已對的列重寫同一值，無損）。
         */
        private val MIGRATION_27_28 = object : Migration(27, 28) {
            override fun migrate(db: SupportSQLiteDatabase) {
                val existing = mutableSetOf<String>()
                db.query("PRAGMA table_info(strokes)").use { c ->
                    val nameIdx = c.getColumnIndexOrThrow("name")
                    while (c.moveToNext()) existing.add(c.getString(nameIdx))
                }
                if ("toolKind" !in existing) {
                    db.execSQL("ALTER TABLE strokes ADD COLUMN toolKind TEXT NOT NULL DEFAULT 'PEN'")
                }
                db.execSQL("UPDATE strokes SET toolKind = 'HIGHLIGHTER' WHERE isHighlighter = 1 AND (toolKind IS NULL OR toolKind = 'PEN')")
            }
        }

        /**
         * v29：PENCIL 改名 CRAYON 存量回填（改名發生在發布前，線上無此欄舊資料；
         * beta 手上的平板可能已有 PENCIL 列，一次 UPDATE 收斂。可重跑，冪等）。
         */
        private val MIGRATION_28_29 = object : Migration(28, 29) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("UPDATE strokes SET toolKind = 'CRAYON' WHERE toolKind = 'PENCIL'")
            }
        }

        /**
         * v30：文字框化（只加欄、不回填具體寬；回填由 v31 做）。
         * boxWidth NULL = 舊資料；alignment 預設 0（左）。冪等：先讀 PRAGMA table_info。
         */
        private val MIGRATION_29_30 = object : Migration(29, 30) {
            override fun migrate(db: SupportSQLiteDatabase) {
                val existing = mutableSetOf<String>()
                db.query("PRAGMA table_info(text_annotations)").use { c ->
                    val nameIdx = c.getColumnIndexOrThrow("name")
                    while (c.moveToNext()) existing.add(c.getString(nameIdx))
                }
                if ("boxWidth" !in existing) {
                    db.execSQL("ALTER TABLE text_annotations ADD COLUMN boxWidth REAL DEFAULT NULL")
                }
                if ("alignment" !in existing) {
                    db.execSQL("ALTER TABLE text_annotations ADD COLUMN alignment INTEGER NOT NULL DEFAULT 0")
                }
            }
        }

        /**
         * v31：舊文字回填框寬，一次收斂成「文字框」——折行從此只有一個權威。
         *
         * 框寬刻意取「貼合內容」（[com.vic.inkflow.ui.hugBoxWidthForLines]：現有每個 `\\n`
         * 行，用渲染器同一支量寬量出來的最大值）。因為渲染器折行用的就是同一支量寬，每行的
         * 寬度都 ≤ 這個值 → **回填後不會重折**，畫面與回填前一模一樣，只是文字從此可以改寬／
         * 對齊。若改成給「內容寬」（例如 499），StaticLayout 當年折好的行會被估算式再折一次
         * → 出現折了又折的短行。
         *
         * - 圖章（isStamp=1）不給框：折行會把大 emoji 拆成好幾行。
         * - 不碰 version／versionNonce：那是同步層的欄位，資料搬遷不該動它（同步是整頁
         *   全量拉 `getForPageSync`，值會自然帶到桌面端）。
         * - 冪等：只碰框寬為 NULL 或 <= 0 的列，跑第二次沒有列可碰。
         */
        private val MIGRATION_30_31 = object : Migration(30, 31) {
            override fun migrate(db: SupportSQLiteDatabase) {
                val pending = ArrayList<Triple<String, String, Float>>()
                db.query(
                    "SELECT id, text, fontSize FROM text_annotations " +
                        "WHERE isStamp = 0 AND (boxWidth IS NULL OR boxWidth <= 0)"
                ).use { c ->
                    val idIdx = c.getColumnIndexOrThrow("id")
                    val textIdx = c.getColumnIndexOrThrow("text")
                    val fsIdx = c.getColumnIndexOrThrow("fontSize")
                    while (c.moveToNext()) {
                        val id = c.getString(idIdx) ?: continue
                        pending.add(Triple(id, c.getString(textIdx) ?: "", c.getFloat(fsIdx)))
                    }
                }
                for ((id, text, fontSize) in pending) {
                    // 唯一真相：寬度規則住在 ui（com.vic.inkflow.ui），與渲染器同一支。
                    val w = com.vic.inkflow.ui.hugBoxWidthForLines(text, fontSize)
                    db.execSQL(
                        "UPDATE text_annotations SET boxWidth = ? WHERE id = ?",
                        arrayOf<Any>(w, id)
                    )
                }
            }
        }

        /**
         * v32：文字流（Word 式自動排版）的群組 id。
         *
         * 只加欄、不回填：舊資料全是獨立文字框（`flowId IS NULL`），行為與 v31 完全相同；
         * 新的 AI 匯入才把同一批文字的格子串成一條流。冪等：先讀 PRAGMA table_info。
         *
         * 沒有索引：流是以「同一頁、同一個 groupId」在記憶體裡過濾（一頁的註解數量是
         * 個位數），加索引只是多一份要維護的 schema。
         */
        private val MIGRATION_31_32 = object : Migration(31, 32) {
            override fun migrate(db: SupportSQLiteDatabase) {
                val existing = mutableSetOf<String>()
                db.query("PRAGMA table_info(text_annotations)").use { c ->
                    val nameIdx = c.getColumnIndexOrThrow("name")
                    while (c.moveToNext()) existing.add(c.getString(nameIdx))
                }
                if ("flowId" !in existing) {
                    db.execSQL("ALTER TABLE text_annotations ADD COLUMN flowId TEXT DEFAULT NULL")
                }
            }
        }

        /**
         * v33 — 文件層垃圾桶。
         *
         * `documents.deletedAt` 是**本機**狀態：非 NULL 表示在垃圾桶裡。所有
         * 圖書館 / 同步 manifest / 備份查詢都加 `deletedAt IS NULL`，所以垃圾桶
         * 文件不會被上傳、不會被同步刪除、也不會進 .inkbak。刪除的檔案與筆跡
         * 要等保留期滿或使用者按「永久刪除」才真正清掉。
         *
         * 冪等：先讀 PRAGMA table_info，重跑不會炸。
         * 沒有索引：文件數量是幾百個等級，全表掃描足夠；加索引只是多一份 schema。
         */
        private val MIGRATION_32_33 = object : Migration(32, 33) {
            override fun migrate(db: SupportSQLiteDatabase) {
                val existing = mutableSetOf<String>()
                db.query("PRAGMA table_info(documents)").use { c ->
                    val nameIdx = c.getColumnIndexOrThrow("name")
                    while (c.moveToNext()) existing.add(c.getString(nameIdx))
                }
                if ("deletedAt" !in existing) {
                    db.execSQL("ALTER TABLE documents ADD COLUMN deletedAt INTEGER DEFAULT NULL")
                }
            }
        }

        /**
         * v34 — 點位從「一點一 row」改為「一筆一 BLOB」（`stroke_samples`）。
         *
         * 為什麼（2026-11-15 M1）：Room 的 `@Relation` 讀一頁要拉 27k 個 PointEntity，
         * 每一列在 `CursorWindow.nativeGetString` 配置一個 strokeId String。140 萬點的
         * 文件在捲動時並發重讀幾十次 → `OutOfMemoryError`（15+ 次閃退同一行）。
         * 打包後一頁只讀幾百列、每點 12 bytes，`__fetchRelationshippoints…` 這段
         * 程式碼不再被 Room 生成。
         *
         * **migration 刻意只建表、不搬資料**：
         * 這份 DB 有 154 萬個點／55,413 筆，實測「一次搬完」要 18～39 秒（兩種寫法都試過：
         * 逐筆查詢 18.5s、單次掃描 39s——Android 的 CursorWindow 分頁與 4.4 萬次 insert
         * 是主因）。放在 migration 裡＝開檔凍結 18 秒，正是使用者最痛的那件事。
         * 所以改由 [com.vic.inkflow.util.StrokeSamplesBackfill] 在背景分批搬；
         * 搬完之前，讀取走舊 `points` 表 fallback（見 RoomStrokeRepository）。
         *
         * **`points` 表刻意不刪**：搬完後舊列留作安全網（同步／備份／降版都還看得到
         * 原始資料），新寫入只走 BLOB。之後若要回收空間再開一個版本刪它。
         */
        /**
         * v35 — Flow 文件（Markdown+LaTeX 單一真相）新表 `flow_documents`。
         *
         * 只加表、不動現有任何表；對既有版平板完全不可見（不同步、無 op 洩出，spec §7）。
         * 與桌面端 ~/.inkflow/inkflow.db 的 DDL 逐欄一致（schema 重複定義為既有慣例）。
         *
         * 冪等：先讀 PRAGMA table_info，缺表即建、重跑安全。CHECK 只寫在 DDL
         * （Room 無法表達 length CHECK；Room 不驗 CHECK，兩者相容）。
         * partial index（`WHERE deleted_at IS NULL`）Room 無法表達，同樣走原生 SQL。
         */
        /**
         * v36：Flow 手寫筆跡（D11）。只加不改、冪等（CREATE IF NOT EXISTS）。
         * 點位 BLOB 格式見 [StrokeSamplesCodec]；不碰既有 strokes/stroke_samples。
         */
        private val MIGRATION_35_36 = object : Migration(35, 36) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL(
                    "CREATE TABLE IF NOT EXISTS `flow_strokes` (" +
                        "`id` TEXT NOT NULL PRIMARY KEY, " +
                        "`doc_id` TEXT NOT NULL, " +
                        "`anchor_key` TEXT NOT NULL, " +
                        "`anchor_hint` TEXT NOT NULL DEFAULT '', " +
                        "`anchor_left` REAL NOT NULL DEFAULT 0, " +
                        "`anchor_top` REAL NOT NULL DEFAULT 0, " +
                        "`color` TEXT NOT NULL, " +
                        "`stroke_width` REAL NOT NULL, " +
                        "`count` INTEGER NOT NULL, " +
                        "`data` BLOB NOT NULL, " +
                        "`created_at` INTEGER NOT NULL )"
                )
                db.execSQL(
                    "CREATE INDEX IF NOT EXISTS idx_flow_strokes_doc " +
                        "ON flow_strokes(`doc_id`, `anchor_key`)"
                )
            }
        }

        /**
         * v37 — 修正 v35/v36 的 Flow 索引，讓 Room 的 schema identity check 過關。
         *
         * Room 2.8 的 TableInfo 會逐字比對索引（名稱／欄位／唯一性）：
         *  - v35 建了 partial index `idx_flow_documents_alive`（`WHERE deleted_at IS NULL`），
         *    但 @Entity 無法宣告 partial index → 預期索引集合是空的；對不上就讓整個
         *    升級交易 rollback，App 每次啟動都炸「Migration didn't properly handle:
         *    flow_documents」。
         *  - v36 建的 `idx_flow_strokes_doc` 也不是 Room 由 @Index 自動產生的名字
         *    （`index_flow_strokes_doc_id_anchor_key`）。
         *
         * 只加不改舊：v34～v36 的 migration 原封不動，這裡把兩個索引收斂成 Room
         * 預期的形狀；partial index 直接移除（只有書庫列表查詢，資料量小，
         * 少了它不影響正確性）。冪等：DROP/CREATE IF (NOT) EXISTS 可重跑。
         */
        private val MIGRATION_36_37 = object : Migration(36, 37) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("DROP INDEX IF EXISTS idx_flow_documents_alive")
                db.execSQL("DROP INDEX IF EXISTS idx_flow_strokes_doc")
                db.execSQL(
                    "CREATE INDEX IF NOT EXISTS index_flow_strokes_doc_id_anchor_key " +
                        "ON flow_strokes(doc_id, anchor_key)"
                )
            }
        }

        /**
         * v38 — Flow 文件進書庫（資料夾／收藏／垃圾桶）。
         *
         * 只加欄、不回填：舊 Flow 文件 `folder_id` 為 NULL（未分類）、`is_favorite = 0`，
         * 行為與 v37 完全相同。欄名刻意用 snake_case，與桌面端 `flow_documents`
         * （`FlowDb.kt` 的 `folder_id` / `is_favorite`）逐欄一致；[FlowDocumentEntity]
         * 以 `@ColumnInfo(name=...)` 對應。
         *
         * 冪等：先讀 PRAGMA table_info，重跑不會炸。預設值字串必須與
         * `@ColumnInfo(defaultValue=...)` 逐字相同，否則 Room identity check 會失敗。
         * 沒有索引：Flow 文件數量小，全表掃描足夠（v37 的 partial index 教訓：
         * Room 無法表達 partial index，加了反而讓升級 rollback）。
         */
        private val MIGRATION_37_38 = object : Migration(37, 38) {
            override fun migrate(db: SupportSQLiteDatabase) {
                val existing = mutableSetOf<String>()
                db.query("PRAGMA table_info(flow_documents)").use { c ->
                    val nameIdx = c.getColumnIndexOrThrow("name")
                    while (c.moveToNext()) existing.add(c.getString(nameIdx))
                }
                if ("folder_id" !in existing) {
                    db.execSQL("ALTER TABLE flow_documents ADD COLUMN folder_id TEXT DEFAULT NULL")
                }
                if ("is_favorite" !in existing) {
                    db.execSQL(
                        "ALTER TABLE flow_documents ADD COLUMN is_favorite INTEGER NOT NULL DEFAULT 0"
                    )
                }
            }
        }

        private val MIGRATION_38_39 = object : Migration(38, 39) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL(
                    "CREATE TABLE IF NOT EXISTS `flow_ai_messages` (" +
                        "`id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL, " +
                        "`doc_id` TEXT NOT NULL, " +
                        "`role` TEXT NOT NULL, " +
                        "`content` TEXT NOT NULL, " +
                        "`reasoning` TEXT NOT NULL, " +
                        "`error` TEXT, " +
                        "`kind` TEXT NOT NULL, " +
                        "`edits_json` TEXT, " +
                        "`applied` INTEGER NOT NULL, " +
                        "`doc_snapshot_hash` TEXT, " +
                        "`created_at` INTEGER NOT NULL)"
                )
                db.execSQL(
                    "CREATE INDEX IF NOT EXISTS `index_flow_ai_messages_doc_id_created_at` " +
                        "ON `flow_ai_messages` (`doc_id`, `created_at`)"
                )
            }
        }

        /**
         * v40 — 對話自動壓縮的前情提要（每份 Flow 文件一列）。
         * 只加表不改舊、冪等可重跑；欄名 snake_case 與其他 Flow 表一致。
         */
        private val MIGRATION_39_40 = object : Migration(39, 40) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL(
                    "CREATE TABLE IF NOT EXISTS `flow_ai_summaries` (" +
                        "`doc_id` TEXT NOT NULL PRIMARY KEY, " +
                        "`summary` TEXT NOT NULL, " +
                        "`covered_upto_id` INTEGER NOT NULL, " +
                        "`updated_at` INTEGER NOT NULL)"
                )
            }
        }

        /**
         * v41 — Project（資料夾）上傳講義：來源列＋切塊原文。
         * 只加表、冪等；搜尋走 Kotlin bigram 評分，不建 FTS 虛擬表
         * （FTS5 中文分詞不可靠，見 plan-agentic-projects M1 風險）。
         */
        private val MIGRATION_40_41 = object : Migration(40, 41) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL(
                    "CREATE TABLE IF NOT EXISTS `project_sources` (" +
                        "`id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL, " +
                        "`folder_id` TEXT NOT NULL, " +
                        "`title` TEXT NOT NULL, " +
                        "`kind` TEXT NOT NULL, " +
                        "`ext` TEXT NOT NULL, " +
                        "`size_bytes` INTEGER NOT NULL, " +
                        "`internal_path` TEXT NOT NULL, " +
                        "`page_count` INTEGER NOT NULL, " +
                        "`char_count` INTEGER NOT NULL, " +
                        "`needs_ocr_pages` INTEGER NOT NULL, " +
                        "`status` TEXT NOT NULL, " +
                        "`error` TEXT, " +
                        "`summary_md` TEXT, " +
                        "`content_hash` TEXT NOT NULL, " +
                        "`created_at` INTEGER NOT NULL, " +
                        "`updated_at` INTEGER NOT NULL)"
                )
                db.execSQL(
                    "CREATE INDEX IF NOT EXISTS `index_project_sources_folder_id` " +
                        "ON `project_sources` (`folder_id`)"
                )
                db.execSQL(
                    "CREATE TABLE IF NOT EXISTS `project_chunks` (" +
                        "`id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL, " +
                        "`source_id` INTEGER NOT NULL, " +
                        "`folder_id` TEXT NOT NULL, " +
                        "`chunk_index` INTEGER NOT NULL, " +
                        "`page_start` INTEGER NOT NULL, " +
                        "`page_end` INTEGER NOT NULL, " +
                        "`heading` TEXT, " +
                        "`text` TEXT NOT NULL, " +
                        "`char_count` INTEGER NOT NULL)"
                )
                db.execSQL(
                    "CREATE INDEX IF NOT EXISTS `index_project_chunks_source_id` " +
                        "ON `project_chunks` (`source_id`)"
                )
                db.execSQL(
                    "CREATE INDEX IF NOT EXISTS `index_project_chunks_folder_id` " +
                        "ON `project_chunks` (`folder_id`)"
                )
            }
        }

        /** v42 — Project 概覽表（每資料夾一列）。 */
        private val MIGRATION_41_42 = object : Migration(41, 42) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL(
                    "CREATE TABLE IF NOT EXISTS `project_overviews` (" +
                        "`folder_id` TEXT NOT NULL PRIMARY KEY, " +
                        "`overview_md` TEXT NOT NULL, " +
                        "`source_count` INTEGER NOT NULL, " +
                        "`total_chars` INTEGER NOT NULL, " +
                        "`source_hash` TEXT NOT NULL, " +
                        "`generated_at` INTEGER NOT NULL)"
                )
            }
        }

        /**
         * v43 — AI 對話 session 化。**必須冪等**（同 v26/v27 教訓）：ALTER 先讀
         * PRAGMA table_info 只補缺欄；backfill 只碰尚未歸屬（`conversation_id = 0`）的舊訊息，
         * 且已有對話的文件跳過——重跑不重複建對話、也不改已歸屬訊息；摘要重建只在舊 schema
         * （還有 `doc_id`）時執行，`INSERT OR IGNORE` 容忍 partial rerun。
         */
        private val MIGRATION_42_43 = object : Migration(42, 43) {
            override fun migrate(db: SupportSQLiteDatabase) {
                // 1) 對話表：一段對話一列；既有訊息歸進各文件的「先前的對話」。
                db.execSQL(
                    "CREATE TABLE IF NOT EXISTS `flow_ai_conversations` (" +
                        "`id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL, " +
                        "`doc_id` TEXT NOT NULL, " +
                        "`title` TEXT NOT NULL, " +
                        "`created_at` INTEGER NOT NULL, " +
                        "`updated_at` INTEGER NOT NULL)"
                )
                db.execSQL(
                    "CREATE INDEX IF NOT EXISTS `index_flow_ai_conversations_doc_id` " +
                        "ON `flow_ai_conversations` (`doc_id`)"
                )
                // 2) 訊息掛到對話＋agent 過程欄。0 只出現在 backfill 之前的舊列。
                val messageColumns = mutableSetOf<String>()
                db.query("PRAGMA table_info(`flow_ai_messages`)").use { c ->
                    val nameIdx = c.getColumnIndexOrThrow("name")
                    while (c.moveToNext()) messageColumns.add(c.getString(nameIdx))
                }
                if ("conversation_id" !in messageColumns) {
                    db.execSQL(
                        "ALTER TABLE `flow_ai_messages` ADD COLUMN `conversation_id` " +
                            "INTEGER NOT NULL DEFAULT 0"
                    )
                }
                if ("agent_trace" !in messageColumns) {
                    db.execSQL("ALTER TABLE `flow_ai_messages` ADD COLUMN `agent_trace` TEXT")
                }
                // 3) Backfill：每個出現過訊息的文件建一列對話（時間範圍照抄逐字稿）。
                db.execSQL(
                    "INSERT INTO `flow_ai_conversations` " +
                        "(`doc_id`, `title`, `created_at`, `updated_at`) " +
                        "SELECT `doc_id`, '先前的對話', MIN(`created_at`), MAX(`created_at`) " +
                        "FROM `flow_ai_messages` " +
                        "WHERE `conversation_id` = 0 " +
                        "AND NOT EXISTS (SELECT 1 FROM `flow_ai_conversations` c " +
                        "WHERE c.`doc_id` = `flow_ai_messages`.`doc_id`) " +
                        "GROUP BY `doc_id`"
                )
                db.execSQL(
                    "UPDATE `flow_ai_messages` SET `conversation_id` = " +
                        "(SELECT `id` FROM `flow_ai_conversations` " +
                        "WHERE `flow_ai_conversations`.`doc_id` = `flow_ai_messages`.`doc_id` " +
                        "ORDER BY `id` LIMIT 1) " +
                        "WHERE `conversation_id` = 0"
                )
                // 4) 摘要改 per-conversation（SQLite 不能改 PK，重建表搬資料；不丟任何列）。
                // 舊 schema 才有 `doc_id`；重跑時表已是新 schema，跳過（否則 SQL 會炸 no such column）。
                val summaryColumns = mutableSetOf<String>()
                db.query("PRAGMA table_info(`flow_ai_summaries`)").use { c ->
                    val nameIdx = c.getColumnIndexOrThrow("name")
                    while (c.moveToNext()) summaryColumns.add(c.getString(nameIdx))
                }
                if ("doc_id" in summaryColumns) {
                    db.execSQL(
                        "CREATE TABLE IF NOT EXISTS `flow_ai_summaries_new` (" +
                            "`conversation_id` INTEGER NOT NULL PRIMARY KEY, " +
                            "`summary` TEXT NOT NULL, " +
                            "`covered_upto_id` INTEGER NOT NULL, " +
                            "`updated_at` INTEGER NOT NULL)"
                    )
                    db.execSQL(
                        "INSERT OR IGNORE INTO `flow_ai_summaries_new` " +
                            "(`conversation_id`, `summary`, `covered_upto_id`, `updated_at`) " +
                            "SELECT " +
                            "(SELECT `id` FROM `flow_ai_conversations` " +
                            "WHERE `flow_ai_conversations`.`doc_id` = `flow_ai_summaries`.`doc_id` " +
                            "ORDER BY `id` LIMIT 1), " +
                            "`summary`, `covered_upto_id`, `updated_at` FROM `flow_ai_summaries`"
                    )
                    db.execSQL("DROP TABLE `flow_ai_summaries`")
                    db.execSQL("ALTER TABLE `flow_ai_summaries_new` RENAME TO `flow_ai_summaries`")
                }
            }
        }

        /**
         * v44 — AI 對話改掛在「專案」scope：最上層資料夾（含所有子孫）共用一份對話清單；
         * 未分類文件退回各自 doc scope。**必須冪等**：ALTER 先讀 PRAGMA table_info；
         * backfill 只碰 `scope_key = ''` 的列，已歸屬的不動；用 Kotlin 沿 parentFolderId
         * 往上找最上層（與執行期 [resolveProjectRootFolderId] 同一套語意），
         * 找不到文件或資料夾的孤兒列落到 `doc:<docId>`，不炸、不刪資料。
         * 索引名必須與 Room 由 `@Entity(indices = [Index("scope_key")])` 產生的完全一致。
         */
        private val MIGRATION_43_44 = object : Migration(43, 44) {
            override fun migrate(db: SupportSQLiteDatabase) {
                var hasScopeKey = false
                db.query("PRAGMA table_info(`flow_ai_conversations`)").use { c ->
                    val nameIdx = c.getColumnIndexOrThrow("name")
                    while (c.moveToNext()) {
                        if (c.getString(nameIdx) == "scope_key") hasScopeKey = true
                    }
                }
                if (!hasScopeKey) {
                    db.execSQL(
                        "ALTER TABLE `flow_ai_conversations` ADD COLUMN `scope_key` " +
                            "TEXT NOT NULL DEFAULT ''"
                    )
                }
                val pending = ArrayList<Pair<Long, String>>()
                db.query(
                    "SELECT `id`, `doc_id` FROM `flow_ai_conversations` WHERE `scope_key` = ''"
                ).use { c ->
                    val idIdx = c.getColumnIndexOrThrow("id")
                    val docIdx = c.getColumnIndexOrThrow("doc_id")
                    while (c.moveToNext()) {
                        pending.add(c.getLong(idIdx) to c.getString(docIdx))
                    }
                }
                if (pending.isNotEmpty()) {
                    val parentById = HashMap<String, String?>()
                    db.query("SELECT `id`, `parentFolderId` FROM `folders`").use { c ->
                        val idIdx = c.getColumnIndexOrThrow("id")
                        val parentIdx = c.getColumnIndexOrThrow("parentFolderId")
                        while (c.moveToNext()) {
                            parentById[c.getString(idIdx)] =
                                if (c.isNull(parentIdx)) null else c.getString(parentIdx)
                        }
                    }
                    val folderByDoc = HashMap<String, String?>()
                    db.query("SELECT `id`, `folder_id` FROM `flow_documents`").use { c ->
                        val idIdx = c.getColumnIndexOrThrow("id")
                        val folderIdx = c.getColumnIndexOrThrow("folder_id")
                        while (c.moveToNext()) {
                            folderByDoc[c.getString(idIdx)] =
                                if (c.isNull(folderIdx)) null else c.getString(folderIdx)
                        }
                    }
                    for ((id, docId) in pending) {
                        val folderId = folderByDoc[docId]
                        val root = resolveProjectRootFolderId(folderId, parentById)
                        val scopeKey = if (root != null) flowAiFolderScope(root) else flowAiDocScope(docId)
                        db.execSQL(
                            "UPDATE `flow_ai_conversations` SET `scope_key` = ? " +
                                "WHERE `id` = ? AND `scope_key` = ''",
                            arrayOf<Any>(scopeKey, id)
                        )
                    }
                }
                // 文件列已不在（purge／壞資料）的孤兒對話列：退回 doc scope。
                db.execSQL(
                    "UPDATE `flow_ai_conversations` SET `scope_key` = 'doc:' || `doc_id` " +
                        "WHERE `scope_key` = ''"
                )
                db.execSQL(
                    "CREATE INDEX IF NOT EXISTS `index_flow_ai_conversations_scope_key` " +
                        "ON `flow_ai_conversations` (`scope_key`)"
                )
            }
        }

        private val MIGRATION_34_35 = object : Migration(34, 35) {            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL(
                    "CREATE TABLE IF NOT EXISTS `flow_documents` (" +
                        "`id` TEXT NOT NULL PRIMARY KEY, " +
                        "`title` TEXT NOT NULL, " +
                        "`markdown` TEXT NOT NULL, " +
                        "`created_at` INTEGER NOT NULL, " +
                        "`updated_at` INTEGER NOT NULL, " +
                        "`version` INTEGER NOT NULL DEFAULT 1, " +
                        "`versionNonce` INTEGER NOT NULL DEFAULT 0, " +
                        "`pinned` INTEGER NOT NULL DEFAULT 0, " +
                        "`deleted_at` INTEGER, " +
                        "`docY` REAL, " +
                        "CHECK(length(`markdown`) <= 8388608) )"
                )
                db.execSQL(
                    "CREATE INDEX IF NOT EXISTS idx_flow_documents_alive " +
                        "ON flow_documents(`updated_at`) WHERE `deleted_at` IS NULL"
                )
            }
        }

        private val MIGRATION_33_34 = object : Migration(33, 34) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL(
                    "CREATE TABLE IF NOT EXISTS `stroke_samples` (" +
                        "`strokeId` TEXT NOT NULL, " +
                        "`count` INTEGER NOT NULL, " +
                        "`data` BLOB NOT NULL, " +
                        "PRIMARY KEY(`strokeId`), " +
                        "FOREIGN KEY(`strokeId`) REFERENCES `strokes`(`id`) " +
                        "ON UPDATE NO ACTION ON DELETE CASCADE )"
                )
            }
        }

        fun getDatabase(context: Context): AppDatabase {
            return INSTANCE ?: synchronized(this) {
                val appContext = context.applicationContext
                // Restore-swap and crash-journal replay must run before Room opens the DB.
                runCatching { com.vic.inkflow.util.BackupManager.applyPendingRestoreIfNeeded(appContext) }
                    .onFailure { android.util.Log.e("AppDatabase", "pending restore failed", it) }
                val instance = Room.databaseBuilder(
                    appContext,
                    AppDatabase::class.java,
                    "ink_layer_database"
                )
                .addMigrations(
                    MIGRATION_3_4,
                    MIGRATION_4_5,
                    MIGRATION_5_6,
                    MIGRATION_6_7,
                    MIGRATION_7_8,
                    MIGRATION_8_9,
                    MIGRATION_9_10,
                    MIGRATION_10_11,
                    MIGRATION_11_12,
                    MIGRATION_12_13,
                    MIGRATION_13_14,
                    MIGRATION_14_15,
                    MIGRATION_15_16,
                    MIGRATION_16_17,
                    MIGRATION_17_18,
                    MIGRATION_18_19,
                    MIGRATION_19_20,
                    MIGRATION_20_21,
                    MIGRATION_21_22,
                    MIGRATION_22_23,
                    MIGRATION_23_24,
                    MIGRATION_24_25,
                    MIGRATION_25_26,
                    MIGRATION_26_27,
                    // v28～v30 只為與平板既有資料庫相容而保留。
                    MIGRATION_27_28,
                    MIGRATION_28_29,
                    MIGRATION_29_30,
                    MIGRATION_30_31,
                    MIGRATION_31_32,
                    MIGRATION_32_33,
                    MIGRATION_33_34,
                    MIGRATION_34_35,
                    MIGRATION_35_36,
                    MIGRATION_36_37,
                    MIGRATION_37_38,
                    MIGRATION_38_39,
                    MIGRATION_39_40,
                    MIGRATION_40_41,
                    MIGRATION_41_42,
                    MIGRATION_42_43,
                    MIGRATION_43_44
                )
                // Only allow destructive migration on downgrade (e.g. user reverts to an
                // older APK). Unknown *upgrade* paths surface as a hard crash rather than
                // silently wiping all user data.
                .fallbackToDestructiveMigrationOnDowngrade(dropAllTables = true)
                .build()
                INSTANCE = instance
                // P0：crash-journal 重放丟到 app scope 跑，不再在 Application 初始化
                // 裡 runBlocking 等它完成（大 PDF 是同步磁碟 I/O，ANR 風險）。
                com.vic.inkflow.util.PageOpJournal.scheduleReconcile(appContext, instance)
                instance
            }
        }
    }
}