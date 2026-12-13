/*
 * 파일 목적: comments 테이블의 JPA 엔티티·공개 범위 enum·리포지토리.
 */
package com.praylist.server.comment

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

/** 댓글 공개 범위. JSON·DB 모두 소문자. */
enum class CommentVisibility(
    /** DB·JSON 값. */
    @JsonValue val dbValue: String,
) {
    /** 그 기도제목을 볼 수 있는 사람 모두. */
    EVERYONE("everyone"),

    /** 기도제목 주인과 댓글 작성자만("주인에게만"). */
    OWNER_ONLY("owner_only"),
    ;

    /** 변환. */
    companion object {
        /**
         * @param value DB 값.
         * @return 해당 enum.
         */
        fun fromDb(value: String): CommentVisibility = entries.first { it.dbValue == value }
    }
}

/** [CommentVisibility] ↔ 소문자 문자열. */
@Converter
class CommentVisibilityConverter : AttributeConverter<CommentVisibility, String> {
    override fun convertToDatabaseColumn(attribute: CommentVisibility): String = attribute.dbValue

    override fun convertToEntityAttribute(dbData: String): CommentVisibility = CommentVisibility.fromDb(dbData)
}

/**
 * 댓글 한 개.
 *
 * @property prayerId 기도제목.
 * @property authorId 작성자.
 * @property body 내용(500자 이하).
 * @property visibility 공개 범위.
 * @property createdAt 작성 시각.
 * @property deletedAt 소프트 삭제 시각.
 */
@Entity
@Table(name = "comments")
class Comment(
    @Column(name = "prayer_id", nullable = false)
    val prayerId: UUID,
    @Column(name = "author_id", nullable = false)
    val authorId: UUID,
    @Column(nullable = false, length = 500)
    val body: String,
    @Convert(converter = CommentVisibilityConverter::class)
    @Column(nullable = false, length = 10)
    val visibility: CommentVisibility,
    @Column(name = "created_at", nullable = false)
    val createdAt: Instant,
    @Column(name = "deleted_at")
    var deletedAt: Instant?,
) {
    /** 내부 식별자. */
    @Id
    @GeneratedValue(strategy = GenerationType.UUID)
    var id: UUID? = null
}

/** comments 조회. */
interface CommentRepository : JpaRepository<Comment, UUID> {
    /**
     * @param prayerId 기도제목.
     * @return 살아 있는 댓글, 오래된 순.
     */
    fun findAllByPrayerIdAndDeletedAtIsNullOrderByCreatedAtAsc(prayerId: UUID): List<Comment>

    /**
     * @param prayerIds 기도제목들.
     * @return [기도제목 ID, 살아 있는 댓글 수] 행들. 목록 카드에 댓글 수를 보여 줄 때.
     */
    @org.springframework.data.jpa.repository.Query(
        "select c.prayerId, count(c) from Comment c where c.prayerId in :prayerIds and c.deletedAt is null group by c.prayerId",
    )
    fun countByPrayer(prayerIds: Collection<UUID>): List<Array<Any>>
}
