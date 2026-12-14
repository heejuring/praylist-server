/*
 * 파일 목적: users 테이블(V1 마이그레이션)과 1:1로 대응하는 JPA 엔티티와 리포지토리.
 *
 * 이 파일이 존재하는 이유:
 *  - 로그인할 때 "이 구글 계정이 이미 가입했는지"를 찾고, 처음이면 새 사용자를 만든다.
 *  - 기도제목·친구·댓글·알림은 모두 이 엔티티의 id를 주인으로 가진다. (기획서 06 "DB 설계")
 *  - 탈퇴는 즉시 삭제가 아니라 deleted_at 을 채우는 30일 유예 방식이다(기획서 11 "데이터·탈퇴").
 */
package com.praylist.server.user

import jakarta.persistence.Column
import jakarta.persistence.Entity
import jakarta.persistence.GeneratedValue
import jakarta.persistence.GenerationType
import jakarta.persistence.Id
import jakarta.persistence.Table
import org.hibernate.annotations.JdbcTypeCode
import org.hibernate.type.SqlTypes
import org.springframework.data.jpa.repository.JpaRepository
import org.springframework.data.jpa.repository.Modifying
import org.springframework.data.jpa.repository.Query
import java.time.Instant
import java.time.LocalTime
import java.util.UUID

/**
 * 앱 사용자. 구글 로그인으로만 만들어지며 비밀번호는 없다.
 *
 * @property googleSub 구글 ID 토큰의 `sub`. 구글이 보장하는 불변 계정 ID. 이메일은 바뀔 수 있어 이것으로 매칭한다.
 * @property email 구글 계정 이메일. 표시·연락용.
 * @property handle @아이디. 친구 검색에 쓰며 전체에서 유일하다. 소문자 영숫자·밑줄 3~30자(DB CHECK).
 * @property displayName 화면에 보이는 닉네임. 중복 허용.
 * @property avatarUrl 프로필 사진 주소. 첫 로그인 때 구글 프로필 사진으로 채운다.
 * @property reminderEnabled 데일리 기도 리마인더 on/off.
 * @property reminderTime 리마인더 시각(기기 로컬 시각 기준). 서버는 값만 보관하고 알림은 기기가 예약한다.
 * @property notifPrefs 알림 종류별 on/off JSON 문자열. 예: {"prayed":true,"answered":true}. 키가 없으면 켠 것으로 본다.
 * @property createdAt 가입 시각.
 * @property updatedAt 마지막 수정 시각. 애플리케이션이 갱신한다.
 * @property deletedAt 탈퇴 요청 시각. NULL이면 활성. 30일 뒤 스케줄러가 완전 삭제한다.
 */
@Entity
@Table(name = "users")
class User(
    @Column(name = "google_sub", nullable = false)
    val googleSub: String,
    @Column(nullable = false, length = 320)
    var email: String,
    @Column(nullable = false, length = 30)
    var handle: String,
    @Column(name = "display_name", nullable = false, length = 50)
    var displayName: String,
    @Column(name = "avatar_url")
    var avatarUrl: String?,
    @Column(name = "reminder_enabled", nullable = false)
    var reminderEnabled: Boolean,
    @Column(name = "reminder_time", nullable = false)
    var reminderTime: LocalTime,
    @Column(name = "notif_prefs", nullable = false)
    @JdbcTypeCode(SqlTypes.JSON)
    var notifPrefs: String,
    @Column(name = "created_at", nullable = false)
    val createdAt: Instant,
    @Column(name = "updated_at", nullable = false)
    var updatedAt: Instant,
    @Column(name = "deleted_at")
    var deletedAt: Instant?,
) {
    /** 내부 식별자. 저장할 때 Hibernate가 UUID를 만들어 채운다. JWT의 subject로 쓴다. */
    @Id
    @GeneratedValue(strategy = GenerationType.UUID)
    var id: UUID? = null

    /** 값 규칙 상수. */
    companion object {
        /** 리마인더 기본 시각(기획서 05 알림 설계). DB 기본값과 같다. */
        val DEFAULT_REMINDER_TIME: LocalTime = LocalTime.of(21, 0)

        /** @아이디 형식. V1 마이그레이션의 ck_users_handle_format 과 같아야 한다. */
        val HANDLE_PATTERN = Regex("^[a-z0-9_]{3,30}$")
    }
}

/** [User] 조회·저장. 메서드 이름 규칙으로 Spring Data가 쿼리를 만든다. */
interface UserRepository : JpaRepository<User, UUID> {
    /**
     * 구글 계정으로 가입한 사용자를 찾는다(탈퇴 유예 중인 사용자 포함). uq_users_google_sub 유니크 인덱스를 탄다.
     *
     * @param googleSub 구글 ID 토큰의 sub.
     * @return 가입한 사용자. 처음 로그인이면 null.
     */
    fun findByGoogleSub(googleSub: String): User?

    /**
     * @아이디가 이미 쓰이고 있는지 확인한다. 대소문자는 구분하지 않는다(uq_users_handle_lower 인덱스와 같은 기준).
     *
     * @param handle 확인할 아이디.
     * @return 쓰는 사람이 있으면 true.
     */
    fun existsByHandleIgnoreCase(handle: String): Boolean

    /**
     * @param handle @아이디(대소문자 무관).
     * @return 그 아이디의 사용자. 없으면 null.
     */
    fun findByHandleIgnoreCase(handle: String): User?

    /**
     * 탈퇴하지 않은(활성) 사용자가 있는지 확인한다. access 토큰 검증(AuthConfig)이 요청마다 부른다.
     *
     * @param id users.id(토큰의 sub).
     * @return 존재하고 deleted_at 이 비어 있으면 true. 탈퇴 유예 중이거나 완전 삭제됐으면 false.
     */
    fun existsByIdAndDeletedAtIsNull(id: UUID): Boolean

    /**
     * @param cutoff 이 시각 이전에 탈퇴를 요청한 사람(유예 만료).
     * @return 완전 삭제 대상. CleanupService 가 쓴다.
     */
    fun findAllByDeletedAtBefore(cutoff: Instant): List<User>

    /**
     * 계정 행을 바로 지운다(DB 의 ON DELETE CASCADE 가 기도제목·친구·댓글·알림을 함께 지운다).
     * 엔티티 delete 대신 JPQL 을 쓰는 이유: 같은 트랜잭션에서 읽어 둔 기도제목 엔티티가 이 사용자를 참조하고 있어
     * 영속성 컨텍스트 경유로 지우면 "삭제된 엔티티를 참조" 오류가 난다.
     *
     * @param id 지울 사용자.
     * @return 지운 행 수(0 또는 1).
     */
    @Modifying
    @Query("delete from User u where u.id = :id")
    fun hardDelete(id: UUID): Int
}
