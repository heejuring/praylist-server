/*
 * 파일 목적: friendships 테이블의 JPA 엔티티·상태 enum·리포지토리.
 */
package com.praylist.server.friend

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
import org.springframework.data.jpa.repository.Query
import java.time.Instant
import java.util.UUID

/** 친구 관계 상태. */
enum class FriendshipStatus(
    /** DB 값. */
    val dbValue: String,
) {
    /** 신청 대기. */
    PENDING("pending"),

    /** 친구. */
    ACCEPTED("accepted"),
    ;

    /** 변환. */
    companion object {
        /**
         * @param value DB 값.
         * @return 해당 enum.
         */
        fun fromDb(value: String): FriendshipStatus = entries.first { it.dbValue == value }
    }
}

/** [FriendshipStatus] ↔ 소문자 문자열. */
@Converter
class FriendshipStatusConverter : AttributeConverter<FriendshipStatus, String> {
    override fun convertToDatabaseColumn(attribute: FriendshipStatus): String = attribute.dbValue

    override fun convertToEntityAttribute(dbData: String): FriendshipStatus = FriendshipStatus.fromDb(dbData)
}

/**
 * 친구 관계 한 행(방향 있음: requester → addressee).
 *
 * @property requesterId 신청한 사람.
 * @property addresseeId 신청받은 사람.
 * @property status 상태.
 * @property createdAt 신청 시각.
 * @property respondedAt 수락 시각.
 */
@Entity
@Table(name = "friendships")
class Friendship(
    @Column(name = "requester_id", nullable = false)
    val requesterId: UUID,
    @Column(name = "addressee_id", nullable = false)
    val addresseeId: UUID,
    @Convert(converter = FriendshipStatusConverter::class)
    @Column(nullable = false, length = 10)
    var status: FriendshipStatus,
    @Column(name = "created_at", nullable = false)
    val createdAt: Instant,
    @Column(name = "responded_at")
    var respondedAt: Instant?,
) {
    /** 내부 식별자. */
    @Id
    @GeneratedValue(strategy = GenerationType.UUID)
    var id: UUID? = null

    /**
     * @param me 나.
     * @return 이 관계의 상대편.
     */
    fun otherOf(me: UUID): UUID = if (requesterId == me) addresseeId else requesterId
}

/** friendships 조회. */
interface FriendshipRepository : JpaRepository<Friendship, UUID> {
    /**
     * 두 사람 사이의 행(방향 무관). 최대 2개(서로 동시에 신청한 경우).
     *
     * @param a 한 사람.
     * @param b 다른 사람.
     * @return 관계 행들.
     */
    @Query(
        "select f from Friendship f where (f.requesterId = :a and f.addresseeId = :b) or (f.requesterId = :b and f.addresseeId = :a)",
    )
    fun findBetween(a: UUID, b: UUID): List<Friendship>

    /**
     * @param userId 나.
     * @param status 상태.
     * @return 내가 어느 쪽이든 끼어 있는 그 상태의 행들(친구 목록·대기 목록).
     */
    @Query("select f from Friendship f where (f.requesterId = :userId or f.addresseeId = :userId) and f.status = :status")
    fun findAllInvolving(userId: UUID, status: FriendshipStatus): List<Friendship>
}
