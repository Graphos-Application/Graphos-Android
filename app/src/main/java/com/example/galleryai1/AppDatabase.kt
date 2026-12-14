package com.example.galleryai1

import android.content.Context
import androidx.room.Database
import androidx.room.Room
import androidx.room.RoomDatabase
import androidx.room.migration.Migration
import androidx.sqlite.db.SupportSQLiteDatabase

/**
 * setting.md 기획서의 Room 3테이블 구조(`PhotoAlbum`/`TagMaster`/`PhotoTagMap`). 기존 `LabelStore`의
 * SharedPreferences JSON blob 저장 방식을 대체한다.
 *
 * `version = 2`: `PhotoAlbum.analyzed`(Boolean) → `taggingVersion`(Int)로 컬럼을 바꿨다(태깅 임계값
 * 튜닝 시 재분석을 자동으로 유도하기 위함, [TagRepository.TAGGING_VERSION] 참고). 아직 출시 전이라
 * 실기기에 남아있는 구버전 로컬 데이터를 보존할 필요가 없어서 정식 Migration 대신
 * `fallbackToDestructiveMigration()`을 씀 — 스키마가 바뀌면 그냥 새로 만든다(사진 자체가 아니라
 * 태깅 캐시일 뿐이라 다시 분석하면 그만).
 */
@Database(
    entities = [PhotoAlbumEntity::class, TagMasterEntity::class, PhotoTagMapEntity::class, SearchLogEntity::class],
    version = 3,
    exportSchema = false
)
abstract class AppDatabase : RoomDatabase() {
    abstract fun photoAlbumDao(): PhotoAlbumDao
    abstract fun tagMasterDao(): TagMasterDao
    abstract fun photoTagMapDao(): PhotoTagMapDao
    abstract fun searchLogDao(): SearchLogDao

    companion object {
        @Volatile private var instance: AppDatabase? = null

        /**
         * `version = 3`: 검색 기록 테이블(`search_log`, iOS 버전의 SearchLog와 동일) 추가.
         * 여기선 `fallbackToDestructiveMigration`에 맡기면 이미 분석해둔 태깅 캐시(임베딩/태그)까지
         * 통째로 날아가 전체 사진을 다시 분석해야 하므로, 테이블만 추가하는 정식 Migration을 둔다.
         * (SQL은 Room이 SearchLogEntity로부터 기대하는 스키마와 정확히 같아야 검증을 통과한다.)
         */
        private val MIGRATION_2_3 = object : Migration(2, 3) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL(
                    "CREATE TABLE IF NOT EXISTS `search_log` (" +
                        "`id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL, " +
                        "`searchDate` INTEGER NOT NULL, " +
                        "`searchPrompt` TEXT NOT NULL)"
                )
            }
        }

        fun getInstance(context: Context): AppDatabase {
            instance?.let { return it }
            synchronized(this) {
                instance?.let { return it }
                val db = Room.databaseBuilder(
                    context.applicationContext,
                    AppDatabase::class.java,
                    "gallery_ai.db"
                ).addMigrations(MIGRATION_2_3)
                    .fallbackToDestructiveMigration(true)
                    .build()
                instance = db
                return db
            }
        }
    }
}
