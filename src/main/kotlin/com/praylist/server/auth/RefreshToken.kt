/*
 * 파일 목적: refresh_tokens 테이블(V1 마이그레이션)의 JPA 엔티티와 리포지토리.
 *
 * 이 파일이 존재하는 이유:
 *  - access 토큰(30분)은 서버에 저장하지 않지만, refresh 토큰(30일)은 서버가 "아직 유효한지"를 알아야
 *    로그아웃·재발급 교체·탈퇴 때 무효로 만들 수 있다. 그래서 해시만 DB에 남긴다. (기획서 07)
 */
package com.praylist.server.auth

import com.praylist.server.user.User
import jakarta.persistence.Column
import jakarta.persistence.Entity
import jakarta.persistence.FetchType
import jakarta.persistence.GeneratedValue
import jakarta.persistence.GenerationType
import jakarta.persistence.Id
import jakarta.persistence.JoinColumn
import jakarta.persistence.ManyToOne
import jakarta.persistence.Table
import org.hibernate.annotations.JdbcTypeCode
import org.hibernate.type.SqlTypes
import org.springframework.data.jpa.repository.JpaRepository
import org.springframework.data.jpa.repository.Modifying
import org.springframework.data.jpa.repository.Query
import java.time.Instant
import java.util.UUID

/**
 * 발급한 refresh 토큰 한 건.
 *
 * @property user 토큰 주인.
 * @property tokenHash 토큰 원문의 SHA-256 16진수(64자). 원문은 앱만 갖고 서버는 모른다.
 *  DB 컬럼이 CHAR(64)라 Hibernate 스키마 검증이 VARCHAR로 오해하지 않도록 타입을 명시한다.
 * @property expiresAt 만료 시각.
 * @property revokedAt 폐기 시각. null이면 아직 쓸 수 있다.
 * @property createdAt 발급 시각.
 */
@Entity
@Table(name = "refresh_tokens")
class RefreshToken(
    @ManyToOne(fetch = FetchType.LAZY, optional = false)
    @JoinColumn(name = "user_id", nullable = false)
    val user: User,
    @Column(name = "token_hash", nullable = false, length = 64)
    @JdbcTypeCode(SqlTypes.CHAR)
    val tokenHash: String,
    @Column(name = "expires_at", nullable = false)
    val expiresAt: Instant,
    @Column(name = "revoked_at")
    var revokedAt: Instant?,
    @Column(name = "created_at", nullable = false)
    val createdAt: Instant,
) {
    /** 내부 식별자. 저장할 때 Hibernate가 채운다. */
    @Id
    @GeneratedValue(strategy = GenerationType.UUID)
    var id: UUID? = null
}

/** [RefreshToken] 조회·폐기. */
interface RefreshTokenRepository : JpaRepository<RefreshToken, UUID> {
    /**
     * 해시로 토큰을 찾는다. uq_refresh_tokens_hash 유니크 인덱스를 탄다.
     *
     * @param tokenHash 앱이 보낸 원문의 SHA-256 16진수.
     * @return 발급 기록. 우리가 발급한 적 없는 토큰이면 null.
     */
    fun findByTokenHash(tokenHash: String): RefreshToken?

    /**
     * 아직 폐기되지 않은 토큰만 폐기한다.
     *
     * 같은 refresh 토큰으로 재발급 요청이 동시에 두 번 오면, 이 UPDATE가 행 잠금으로 한 번만 성공한다.
     * 그래서 결과가 0이면 "이미 누가 썼다"는 뜻이고, 그 요청은 거절해야 한다.
     *
     * @param id 폐기할 토큰.
     * @param now 폐기 시각.
     * @return 실제로 폐기된 행 수(0 또는 1).
     */
    @Modifying
    @Query("update RefreshToken t set t.revokedAt = :now where t.id = :id and t.revokedAt is null")
    fun revokeIfActive(id: UUID, now: Instant): Int

    /**
     * 만료 시각이 지난 토큰을 지운다(폐기 여부 무관). 만료된 토큰은 어떤 경로로도 다시 쓰일 수 없다.
     *
     * @param now 지금.
     * @return 지운 행 수.
     */
    @Modifying
    @Query("delete from RefreshToken t where t.expiresAt < :now")
    fun deleteAllExpiredBefore(now: Instant): Int

    /**
     * 한 사용자의 유효한 토큰을 모두 폐기한다. 회원 탈퇴 때 다른 기기의 로그인도 함께 끊기 위해 쓴다.
     *
     * @param user 토큰 주인.
     * @param now 폐기 시각.
     * @return 폐기된 행 수.
     */
    @Modifying
    @Query("update RefreshToken t set t.revokedAt = :now where t.user = :user and t.revokedAt is null")
    fun revokeAllByUser(user: User, now: Instant): Int
}
