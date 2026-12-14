package com.example.galleryai1

import androidx.room.ColumnInfo
import androidx.room.Dao
import androidx.room.Entity
import androidx.room.Insert
import androidx.room.PrimaryKey
import androidx.room.Query

/**
 * 사용자가 실제로 시도한 검색어 기록 — iOS 버전(Graphos-IOS)의 `SearchLog` SwiftData 엔티티와
 * 같은 역할(검색어 + 검색 시각). 검색 결과가 있었는지와 상관없이 "무엇을 찾으려 했는지"를 남겨서,
 * 태깅 사전/모델 개선 방향을 정할 근거로 쓴다(CSV로 내보내서 iOS 기록과 같은 형식으로 합쳐 분석 가능).
 */
@Entity(tableName = "search_log")
data class SearchLogEntity(
    @PrimaryKey(autoGenerate = true)
    @ColumnInfo(name = "id")
    val id: Long = 0,

    /** 검색 시각(epoch millis). */
    @ColumnInfo(name = "searchDate")
    val searchDate: Long,

    /** 앞뒤 공백을 자른 검색어 원문. */
    @ColumnInfo(name = "searchPrompt")
    val searchPrompt: String
)

@Dao
interface SearchLogDao {
    @Insert
    fun insert(log: SearchLogEntity): Long

    /** 오래된 기록부터 시간순(iOS `loadAllSearchLogs()`와 동일한 정렬). */
    @Query("SELECT * FROM search_log ORDER BY searchDate ASC, id ASC")
    fun getAll(): List<SearchLogEntity>

    @Query("SELECT COUNT(*) FROM search_log")
    fun count(): Int
}
