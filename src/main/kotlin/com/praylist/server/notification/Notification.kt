/*
 * 파일 목적: notifications · push_tokens 테이블의 JPA 엔티티·enum·리포지토리.
 */
package com.praylist.server.notification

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
import org.springframework.data.jpa.repository.Modifying
import org.springframework.data.jpa.repository.Query
import java.time.Instant
import java.util.UUID

/** 알림 종류. JSON·DB 모두 소문자. */
enum class NotificationKind(
    /** DB·JSON 값. */
    @JsonValue val dbValue: String,
    /** users.notif_prefs 의 on/off 키. 친구 알림 두 종류는 한 키("friend")를 함께 쓴다. */
    val prefKey: String,
) {
    /** 내 기도제목을 함께 기도하는 친구가 오늘 체크했다. */
    PRAYED("prayed", "prayed"),

    /** 친구가 내 기도제목을 함께 기도하기 시작했다(사본을 가져감). 설정 키는 prayed 와 같이 쓴다. */
    CO_PRAY("co_pray", "prayed"),

    /** 내가 함께 기도하던 원본이 응답받았다. */
    ANSWERED("answered", "answered"),

    /** 내 기도제목에 댓글이 달렸다. */
    COMMENT("comment", "comment"),

    /** 친구 신청을 받았다. */
    FRIEND_REQUEST("friend_request", "friend"),

    /** 내 친구 신청이 수락됐다. */
    FRIEND_ACCEPTED("friend_accepted", "friend"),
    ;

    /** 변환. */
    companion object {
        /**
         * @param value DB 값.
         * @return 해당 enum.
         */
        fun fromDb(value: String): NotificationKind = entries.first { it.dbValue == value }
    }
}

/** [NotificationKind] ↔ 소문자 문자열. */
@Converter
class NotificationKindConverter : AttributeConverter<NotificationKind, String> {
    override fun convertToDatabaseColumn(attribute: NotificationKind): String = attribute.dbValue

    override fun convertToEntityAttribute(dbData: String): NotificationKind = NotificationKind.fromDb(dbData)
}

/**
 * 알림 한 건.
 *
 * @property userId 받는 사람.
 * @property kind 종류.
 * @property actorId 일으킨 사람.
 * @property prayerId 관련 기도제목.
 * @property body 한 줄 문구.
 * @property readAt 읽은 시각.
 * @property createdAt 만든 시각.
 */
@Entity
@Table(name = "notifications")
class Notification(
    @Column(name = "user_id", nullable = false)
    val userId: UUID,
    @Convert(converter = NotificationKindConverter::class)
    @Column(nullable = false, length = 20)
    val kind: NotificationKind,
    @Column(name = "actor_id")
    val actorId: UUID?,
    @Column(name = "prayer_id")
    val prayerId: UUID?,
    @Column(nullable = false, length = 200)
    val body: String,
    @Column(name = "read_at")
    var readAt: Instant?,
    @Column(name = "created_at", nullable = false)
    val createdAt: Instant,
) {
    /** 내부 식별자. */
    @Id
    @GeneratedValue(strategy = GenerationType.UUID)
    var id: UUID? = null
}

/** notifications 조회. */
interface NotificationRepository : JpaRepository<Notification, UUID> {
    /**
     * @param userId 받는 사람.
     * @return 최신 50개.
     */
    fun findTop50ByUserIdOrderByCreatedAtDesc(userId: UUID): List<Notification>

    /**
     * @param userId 받는 사람.
     * @return 안 읽은 개수.
     */
    fun countByUserIdAndReadAtIsNull(userId: UUID): Long

    /**
     * 같은 사람이 같은 기도제목으로 오늘 이미 보낸 알림이 있는지(prayed 하루 1회 묶기).
     *
     * @param userId 받는 사람.
     * @param kind 종류.
     * @param actorId 일으킨 사람.
     * @param prayerId 기도제목.
     * @param since 이 시각 이후.
     * @return 있으면 true.
     */
    fun existsByUserIdAndKindAndActorIdAndPrayerIdAndCreatedAtAfter(
        userId: UUID,
        kind: NotificationKind,
        actorId: UUID,
        prayerId: UUID,
        since: Instant,
    ): Boolean

    /**
     * @param userId 받는 사람.
     * @param now 읽은 시각.
     * @return 바뀐 행 수.
     */
    @Modifying
    @Query("update Notification n set n.readAt = :now where n.userId = :userId and n.readAt is null")
    fun markAllRead(userId: UUID, now: Instant): Int

    /**
     * @param cutoff 이 시각 이전에 만들어진 알림을 지운다(보관 기간 만료).
     * @return 지운 행 수.
     */
    @Modifying
    @Query("delete from Notification n where n.createdAt < :cutoff")
    fun deleteAllCreatedBefore(cutoff: Instant): Int
}

/**
 * 폰 하나의 FCM 토큰.
 *
 * @property token FCM 등록 토큰(PK).
 * @property userId 이 폰에 로그인한 사람.
 * @property platform 플랫폼("android").
 * @property updatedAt 마지막 등록 시각.
 */
@Entity
@Table(name = "push_tokens")
class PushToken(
    @Id
    @Column(nullable = false, length = 255)
    val token: String,
    @Column(name = "user_id", nullable = false)
    var userId: UUID,
    @Column(nullable = false, length = 10)
    val platform: String,
    @Column(name = "updated_at", nullable = false)
    var updatedAt: Instant,
)

/** push_tokens 조회. */
interface PushTokenRepository : JpaRepository<PushToken, String> {
    /**
     * @param userId 사람.
     * @return 그 사람의 폰 토큰들.
     */
    fun findAllByUserId(userId: UUID): List<PushToken>
}
