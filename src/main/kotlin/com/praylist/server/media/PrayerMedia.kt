/*
 * 파일 목적: prayer_media 테이블의 JPA 엔티티·enum·리포지토리.
 */
package com.praylist.server.media

import com.fasterxml.jackson.annotation.JsonValue
import jakarta.persistence.AttributeConverter
import jakarta.persistence.Column
import jakarta.persistence.Convert
import jakarta.persistence.Converter
import jakarta.persistence.Entity
import jakarta.persistence.GeneratedValue
import jakarta.persistence.GenerationType
import jakarta.persistence.Id
import jakarta.persistence.Table
import org.springframework.data.jpa.repository.JpaRepository
import java.time.Instant
import java.util.UUID

/** 미디어 종류. DB·JSON 값은 소문자. */
enum class MediaKind(
    /** DB·JSON 에 쓰는 값. */
    @JsonValue val dbValue: String,
) {
    /** 사진. */
    IMAGE("image"),

    /** 영상. */
    VIDEO("video"),
    ;

    /** 변환. */
    companion object {
        /**
         * @param value DB 값.
         * @return 해당 enum.
         */
        fun fromDb(value: String): MediaKind = entries.first { it.dbValue == value }
    }
}

/** 업로드 상태. */
enum class MediaStatus(
    /** DB 값. */
    val dbValue: String,
) {
    /** 업로드 주소만 발급됨. */
    PENDING("pending"),

    /** 파일이 저장소에 있음. 응답에 실린다. */
    READY("ready"),
    ;

    /** 변환. */
    companion object {
        /**
         * @param value DB 값.
         * @return 해당 enum.
         */
        fun fromDb(value: String): MediaStatus = entries.first { it.dbValue == value }
    }
}

/** [MediaKind] ↔ 소문자 문자열. */
@Converter
class MediaKindConverter : AttributeConverter<MediaKind, String> {
    override fun convertToDatabaseColumn(attribute: MediaKind): String = attribute.dbValue

    override fun convertToEntityAttribute(dbData: String): MediaKind = MediaKind.fromDb(dbData)
}

/** [MediaStatus] ↔ 소문자 문자열. */
@Converter
class MediaStatusConverter : AttributeConverter<MediaStatus, String> {
    override fun convertToDatabaseColumn(attribute: MediaStatus): String = attribute.dbValue

    override fun convertToEntityAttribute(dbData: String): MediaStatus = MediaStatus.fromDb(dbData)
}

/**
 * 기도제목에 붙은 사진·영상 한 개.
 *
 * @property prayerId 붙은 기도제목. 연관관계 대신 ID 만 둔다(목록 조회 때 IN 쿼리 한 번으로 묶기 위해).
 * @property kind 종류.
 * @property storageKey 저장소 경로.
 * @property contentType MIME.
 * @property sizeBytes 크기.
 * @property status 상태.
 * @property sortOrder 표시 순서.
 * @property createdAt 행 생성 시각.
 */
@Entity
@Table(name = "prayer_media")
class PrayerMedia(
    @Column(name = "prayer_id", nullable = false)
    val prayerId: UUID,
    @Convert(converter = MediaKindConverter::class)
    @Column(nullable = false, length = 5)
    val kind: MediaKind,
    @Column(name = "storage_key", nullable = false, length = 120)
    val storageKey: String,
    @Column(name = "content_type", nullable = false, length = 100)
    val contentType: String,
    @Column(name = "size_bytes", nullable = false)
    val sizeBytes: Long,
    @Convert(converter = MediaStatusConverter::class)
    @Column(nullable = false, length = 8)
    var status: MediaStatus,
    @Column(name = "sort_order", nullable = false)
    val sortOrder: Int,
    @Column(name = "created_at", nullable = false)
    val createdAt: Instant,
) {
    /** 내부 식별자. */
    @Id
    @GeneratedValue(strategy = GenerationType.UUID)
    var id: UUID? = null
}

/** prayer_media 조회. */
interface PrayerMediaRepository : JpaRepository<PrayerMedia, UUID> {
    /**
     * @param prayerIds 기도제목들.
     * @param status 상태.
     * @return 해당 기도제목들의 미디어(순서는 호출자가 정렬).
     */
    fun findAllByPrayerIdInAndStatus(prayerIds: Collection<UUID>, status: MediaStatus): List<PrayerMedia>

    /**
     * @param prayerId 기도제목.
     * @return 상태 무관 전체(기도제목 삭제 때 정리용).
     */
    fun findAllByPrayerId(prayerId: UUID): List<PrayerMedia>

    /**
     * @param prayerId 기도제목.
     * @return 상태 무관 전체 개수(pending 도 자리를 차지한다).
     */
    fun countByPrayerId(prayerId: UUID): Long
}
