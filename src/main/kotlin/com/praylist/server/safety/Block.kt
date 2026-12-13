/*
 * 파일 목적: blocks 테이블의 JPA 엔티티와 리포지토리.
 */
package com.praylist.server.safety

import jakarta.persistence.Column
import jakarta.persistence.Entity
import jakarta.persistence.GeneratedValue
import jakarta.persistence.GenerationType
import jakarta.persistence.Id
import jakarta.persistence.Table
import org.springframework.data.jpa.repository.JpaRepository
import org.springframework.data.jpa.repository.Query
import java.time.Instant
import java.util.UUID

/**
 * 차단 한 건(blocker → blocked).
 *
 * @property blockerId 차단한 사람.
 * @property blockedId 차단된 사람.
 * @property createdAt 시각.
 */
@Entity
@Table(name = "blocks")
class Block(
    @Column(name = "blocker_id", nullable = false)
    val blockerId: UUID,
    @Column(name = "blocked_id", nullable = false)
    val blockedId: UUID,
    @Column(name = "created_at", nullable = false)
    val createdAt: Instant,
) {
    /** 내부 식별자. */
    @Id
    @GeneratedValue(strategy = GenerationType.UUID)
    var id: UUID? = null
}

/** blocks 조회. */
interface BlockRepository : JpaRepository<Block, UUID> {
    /**
     * @param blockerId 차단한 사람.
     * @param blockedId 차단된 사람.
     * @return 그 방향의 차단 행.
     */
    fun findByBlockerIdAndBlockedId(blockerId: UUID, blockedId: UUID): Block?

    /**
     * @param a 한 사람.
     * @param b 다른 사람.
     * @return 어느 방향으로든 차단이 있는지.
     */
    @Query(
        "select count(b) > 0 from Block b where (b.blockerId = :a and b.blockedId = :b) or (b.blockerId = :b and b.blockedId = :a)",
    )
    fun existsBetween(a: UUID, b: UUID): Boolean

    /**
     * @param userId 나.
     * @return 내가 차단한 사람 목록(최근 순).
     */
    fun findAllByBlockerIdOrderByCreatedAtDesc(userId: UUID): List<Block>

    /**
     * @param userId 나.
     * @return 내가 차단했거나 나를 차단한 모든 사람의 ID(목록 필터용).
     */
    @Query(
        "select case when b.blockerId = :userId then b.blockedId else b.blockerId end from Block b " +
            "where b.blockerId = :userId or b.blockedId = :userId",
    )
    fun findAllRelatedUserIds(userId: UUID): List<UUID>
}
