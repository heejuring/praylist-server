/*
 * 파일 목적: reports 테이블의 JPA 엔티티·사유 enum·리포지토리.
 */
package com.praylist.server.safety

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

/** 신고 사유. JSON·DB 모두 소문자. */
enum class ReportReason(
    /** DB·JSON 값. */
    @JsonValue val dbValue: String,
) {
    /** 광고·스팸. */
    SPAM("spam"),

    /** 욕설·괴롭힘. */
    ABUSE("abuse"),

    /** 부적절한 내용(성적·폭력 등). */
    INAPPROPRIATE("inappropriate"),

    /** 기타. */
    OTHER("other"),
    ;

    /** 변환. */
    companion object {
        /**
         * @param value DB 값.
         * @return 해당 enum.
         */
        fun fromDb(value: String): ReportReason = entries.first { it.dbValue == value }
    }
}

/** [ReportReason] ↔ 소문자 문자열. */
@Converter
class ReportReasonConverter : AttributeConverter<ReportReason, String> {
    override fun convertToDatabaseColumn(attribute: ReportReason): String = attribute.dbValue

    override fun convertToEntityAttribute(dbData: String): ReportReason = ReportReason.fromDb(dbData)
}

/**
 * 신고 한 건.
 *
 * @property reporterId 신고한 사람.
 * @property targetUserId 신고 대상 사람.
 * @property prayerId 기도제목 신고면 그 기도제목.
 * @property commentId 댓글 신고면 그 댓글.
 * @property reason 사유.
 * @property detail 자세한 설명(선택).
 * @property createdAt 시각.
 */
@Entity
@Table(name = "reports")
class Report(
    @Column(name = "reporter_id", nullable = false)
    val reporterId: UUID,
    @Column(name = "target_user_id", nullable = false)
    val targetUserId: UUID,
    @Column(name = "prayer_id")
    val prayerId: UUID?,
    @Column(name = "comment_id")
    val commentId: UUID?,
    @Convert(converter = ReportReasonConverter::class)
    @Column(nullable = false, length = 20)
    val reason: ReportReason,
    @Column(length = 500)
    val detail: String?,
    @Column(name = "created_at", nullable = false)
    val createdAt: Instant,
) {
    /** 내부 식별자. */
    @Id
    @GeneratedValue(strategy = GenerationType.UUID)
    var id: UUID? = null
}

/** reports 저장(앱에는 읽기 API 가 없다). */
interface ReportRepository : JpaRepository<Report, UUID>
