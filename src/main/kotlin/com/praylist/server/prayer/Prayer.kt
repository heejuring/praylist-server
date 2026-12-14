/*
 * 파일 목적: prayers 테이블(V2 마이그레이션)의 JPA 엔티티, 상태 enum, 리포지토리.
 *
 * 이 파일이 존재하는 이유:
 *  - 기도제목은 이 앱의 중심 데이터다(기획서 06). 원본과 "함께 기도하기" 사본이 같은 엔티티이며 sourcePrayerId 로 연결된다.
 *  - enum 은 DB 에 소문자 문자열로 저장한다(CHECK 제약과 같은 철자). JPA 기본(EnumType.STRING)은 대문자 이름을 쓰므로
 *    [AttributeConverter] 로 변환한다. JSON 도 같은 소문자 값을 쓰도록 @JsonValue 를 붙인다(앱의 enum 값과 일치).
 */
package com.praylist.server.prayer

import com.fasterxml.jackson.annotation.JsonValue
import com.praylist.server.user.User
import jakarta.persistence.AttributeConverter
import jakarta.persistence.Column
import jakarta.persistence.Convert
import jakarta.persistence.Converter
import jakarta.persistence.Entity
import jakarta.persistence.FetchType
import jakarta.persistence.GeneratedValue
import jakarta.persistence.GenerationType
import jakarta.persistence.Id
import jakarta.persistence.JoinColumn
import jakarta.persistence.ManyToOne
import jakarta.persistence.Table
import org.springframework.data.domain.Pageable
import org.springframework.data.jpa.repository.JpaRepository
import org.springframework.data.jpa.repository.Modifying
import org.springframework.data.jpa.repository.Query
import java.time.Instant
import java.util.UUID

/** 기도제목 분류. [dbValue] 는 DB·API 에 쓰는 소문자 값이다. */
enum class PrayerCategory(
    /** DB 컬럼·JSON 값. */
    @JsonValue val dbValue: String,
) {
    /** 나의 기도. 홈에서 그린 태그. */
    PERSONAL("personal"),

    /** 누군가를 위한 기도. 홈에서 피치 태그. */
    INTERCESSION("intercession"),
    ;

    /** 문자열 → enum 도우미. */
    companion object {
        /**
         * @param value DB 또는 JSON 의 소문자 값.
         * @return 일치하는 분류.
         * @throws IllegalArgumentException 모르는 값.
         */
        fun fromDb(value: String): PrayerCategory = entries.first { it.dbValue == value }
    }
}

/** 공개 범위. v1 앱은 PRIVATE·FRIENDS 만 쓰고 PUBLIC 은 v2 를 위해 예약(기획서 02 "공개 범위 정의"). */
enum class PrayerVisibility(
    /** DB 컬럼·JSON 값. */
    @JsonValue val dbValue: String,
) {
    /** 나만. 기본값. */
    PRIVATE("private"),

    /** 서로 수락한 친구. */
    FRIENDS("friends"),

    /** 전체 공개(v2). */
    PUBLIC("public"),
    ;

    /** 문자열 → enum 도우미. */
    companion object {
        /**
         * @param value DB 또는 JSON 의 소문자 값.
         * @return 일치하는 범위.
         */
        fun fromDb(value: String): PrayerVisibility = entries.first { it.dbValue == value }
    }
}

/** 기도 상태. */
enum class PrayerStatus(
    /** DB 컬럼·JSON 값. */
    @JsonValue val dbValue: String,
) {
    /** 기도 중. 홈에 매일 표시. */
    PRAYING("praying"),

    /** 응답받음. 보관함(S8)으로 이동. */
    ANSWERED("answered"),
    ;

    /** 문자열 → enum 도우미. */
    companion object {
        /**
         * @param value DB 또는 JSON 의 소문자 값.
         * @return 일치하는 상태.
         */
        fun fromDb(value: String): PrayerStatus = entries.first { it.dbValue == value }
    }
}

/** [PrayerCategory] ↔ 소문자 문자열 변환기(JPA). */
@Converter
class PrayerCategoryConverter : AttributeConverter<PrayerCategory, String> {
    override fun convertToDatabaseColumn(attribute: PrayerCategory): String = attribute.dbValue

    override fun convertToEntityAttribute(dbData: String): PrayerCategory = PrayerCategory.fromDb(dbData)
}

/** [PrayerVisibility] ↔ 소문자 문자열 변환기(JPA). */
@Converter
class PrayerVisibilityConverter : AttributeConverter<PrayerVisibility, String> {
    override fun convertToDatabaseColumn(attribute: PrayerVisibility): String = attribute.dbValue

    override fun convertToEntityAttribute(dbData: String): PrayerVisibility = PrayerVisibility.fromDb(dbData)
}

/** [PrayerStatus] ↔ 소문자 문자열 변환기(JPA). */
@Converter
class PrayerStatusConverter : AttributeConverter<PrayerStatus, String> {
    override fun convertToDatabaseColumn(attribute: PrayerStatus): String = attribute.dbValue

    override fun convertToEntityAttribute(dbData: String): PrayerStatus = PrayerStatus.fromDb(dbData)
}

/**
 * 기도제목 한 건.
 *
 * @property owner 이 행의 주인(사본이면 담아간 사람).
 * @property title 제목.
 * @property content 내용. 없을 수 있다.
 * @property category 개인/중보.
 * @property visibility 공개 범위.
 * @property isPinned 홈 상단 고정.
 * @property status 기도 중 / 응답받음.
 * @property answeredAt 응답 처리 시각. 응답받음일 때만.
 * @property answerNote 응답 기록.
 * @property sourcePrayerId 함께 기도하기로 가져온 원본 id. 원본이 아니면 null.
 *  엔티티 관계 대신 UUID 만 둔다. 원본을 매번 함께 불러올 필요가 없고, 원본 삭제로 NULL 이 되는 것도 단순해진다.
 * @property createdAt 작성(기도 시작) 시각.
 * @property updatedAt 마지막 수정 시각.
 * @property deletedAt 소프트 삭제 시각.
 */
@Entity
@Table(name = "prayers")
class Prayer(
    @ManyToOne(fetch = FetchType.LAZY, optional = false)
    @JoinColumn(name = "owner_id", nullable = false)
    val owner: User,
    @Column(nullable = false, length = 100)
    var title: String,
    @Column(columnDefinition = "text")
    var content: String?,
    @Convert(converter = PrayerCategoryConverter::class)
    @Column(nullable = false, length = 12)
    var category: PrayerCategory,
    @Convert(converter = PrayerVisibilityConverter::class)
    @Column(nullable = false, length = 10)
    var visibility: PrayerVisibility,
    @Column(name = "is_pinned", nullable = false)
    var isPinned: Boolean,
    @Convert(converter = PrayerStatusConverter::class)
    @Column(nullable = false, length = 10)
    var status: PrayerStatus,
    @Column(name = "answered_at")
    var answeredAt: Instant?,
    @Column(name = "answer_note", columnDefinition = "text")
    var answerNote: String?,
    @Column(name = "source_prayer_id")
    var sourcePrayerId: UUID?,
    @Column(name = "created_at", nullable = false)
    val createdAt: Instant,
    @Column(name = "updated_at", nullable = false)
    var updatedAt: Instant,
    @Column(name = "deleted_at")
    var deletedAt: Instant?,
) {
    /** 내부 식별자. 저장할 때 Hibernate가 채운다. */
    @Id
    @GeneratedValue(strategy = GenerationType.UUID)
    var id: UUID? = null

    /** @return 소프트 삭제되지 않았으면 true. */
    val isAlive: Boolean get() = deletedAt == null
}

/** [Prayer] 조회·저장. */
interface PrayerRepository : JpaRepository<Prayer, UUID> {
    /**
     * 한 사용자의 살아 있는 기도제목을 상태별로 가져온다. 고정(📌)이 먼저, 그다음 최신순.
     * ix_prayers_owner_status 부분 인덱스를 탄다.
     *
     * @param owner 주인.
     * @param status 기도 중 / 응답받음.
     * @return 정렬된 목록.
     */
    fun findAllByOwnerAndStatusAndDeletedAtIsNullOrderByIsPinnedDescCreatedAtDesc(owner: User, status: PrayerStatus): List<Prayer>

    /**
     * @param ownerId 나.
     * @param sourcePrayerId 원본.
     * @return 내가 그 원본의 살아 있는 사본을 이미 갖고 있는지.
     */
    fun existsByOwnerIdAndSourcePrayerIdAndDeletedAtIsNull(ownerId: UUID, sourcePrayerId: UUID): Boolean

    /**
     * @param ownerId 나.
     * @param sourcePrayerId 원본.
     * @return 내가 가진 그 원본의 살아 있는 사본. 없으면 null(함께 기도 취소에 쓴다).
     */
    fun findByOwnerIdAndSourcePrayerIdAndDeletedAtIsNull(ownerId: UUID, sourcePrayerId: UUID): Prayer?

    /**
     * @param sourcePrayerId 원본.
     * @return 그 원본의 살아 있는 사본들(응답 알림 대상).
     */
    fun findAllBySourcePrayerIdAndDeletedAtIsNull(sourcePrayerId: UUID): List<Prayer>

    /**
     * 친구 피드: 주인이 친구들 중 하나이고, 기도 중이며, 공개 범위가 허용된 기도제목. 최신순.
     *
     * @param ownerIds 친구 ID 들.
     * @param status 기도 중.
     * @param visibilities 친구 공개·전체 공개.
     * @param page 개수 제한.
     * @return 기도제목.
     */
    @Query(
        "select p from Prayer p join fetch p.owner where p.owner.id in :ownerIds and p.status = :status " +
            "and p.visibility in :visibilities and p.deletedAt is null order by p.createdAt desc",
    )
    fun findFeed(ownerIds: Collection<UUID>, status: PrayerStatus, visibilities: Collection<PrayerVisibility>, page: Pageable): List<Prayer>

    /**
     * @param sourceIds 원본들.
     * @return [원본 ID, 살아 있는 사본 개수] 행들.
     */
    @Query(
        "select p.sourcePrayerId, count(p) from Prayer p where p.sourcePrayerId in :sourceIds and p.deletedAt is null " +
            "group by p.sourcePrayerId",
    )
    fun countCoPrayers(sourceIds: Collection<UUID>): List<Array<Any>>

    /**
     * @param ownerId 나.
     * @param sourceIds 원본 후보들.
     * @return 그중 내가 살아 있는 사본을 가진 원본 ID.
     */
    @Query("select p.sourcePrayerId from Prayer p where p.owner.id = :ownerId and p.sourcePrayerId in :sourceIds and p.deletedAt is null")
    fun findMySourceIds(ownerId: UUID, sourceIds: Collection<UUID>): List<UUID>

    /**
     * @param owner 주인.
     * @return 소프트 삭제된 것까지 포함한 그 사람의 모든 행. 계정 완전 삭제 때 파일을 지우기 위해 쓴다.
     */
    fun findAllByOwner(owner: User): List<Prayer>

    /**
     * 두 사람 사이의 함께 기도 연결을 끊는다(친구 끊기). 한쪽이 가진 사본의 원본이 다른 쪽 것이면 source_prayer_id 를 비운다.
     *
     * @param a 한 사람.
     * @param b 다른 사람.
     * @return 바뀐 행 수.
     */
    @Modifying
    @Query(
        "update Prayer p set p.sourcePrayerId = null where p.sourcePrayerId in " +
            "(select s.id from Prayer s where (s.owner.id = :a and p.owner.id = :b) or (s.owner.id = :b and p.owner.id = :a))",
    )
    fun unlinkCoPrayersBetween(a: UUID, b: UUID): Int
}
