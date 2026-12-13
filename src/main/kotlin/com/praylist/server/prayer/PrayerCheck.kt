/*
 * 파일 목적: prayer_checks 테이블(V2)의 JPA 엔티티와 리포지토리, 그리고 홈 화면용 집계 조회.
 *
 * 이 파일이 존재하는 이유:
 *  - "오늘 기도했어요" 체크는 날짜별 1건이다. 홈 목록은 기도제목마다 "오늘 체크했나 · 이번 주 몇 번 · 총 몇 번"을
 *    보여 주므로(화면 S2·S4), 기도제목 수만큼 쿼리하지 않고 한 번의 GROUP BY 로 집계한다.
 */
package com.praylist.server.prayer

import jakarta.persistence.Column
import jakarta.persistence.Entity
import jakarta.persistence.GeneratedValue
import jakarta.persistence.GenerationType
import jakarta.persistence.Id
import jakarta.persistence.Table
import org.springframework.data.jpa.repository.JpaRepository
import org.springframework.data.jpa.repository.Modifying
import org.springframework.data.jpa.repository.Query
import java.time.Instant
import java.time.LocalDate
import java.util.UUID

/**
 * 체크 한 건.
 *
 * @property prayerId 체크한 기도제목.
 * @property userId 체크한 사람.
 * @property checkedOn 체크한 날짜(기기 로컬 날짜).
 * @property createdAt 체크 시각(UTC).
 */
@Entity
@Table(name = "prayer_checks")
class PrayerCheck(
    @Column(name = "prayer_id", nullable = false)
    val prayerId: UUID,
    @Column(name = "user_id", nullable = false)
    val userId: UUID,
    @Column(name = "checked_on", nullable = false)
    val checkedOn: LocalDate,
    @Column(name = "created_at", nullable = false)
    val createdAt: Instant,
) {
    /** 내부 식별자. */
    @Id
    @GeneratedValue(strategy = GenerationType.UUID)
    var id: UUID? = null
}

/**
 * 기도제목 하나의 체크 집계. 홈·상세 화면 응답에 실린다.
 *
 * @property prayerId 기도제목.
 * @property checkedToday 기준 날짜에 체크했는지.
 * @property weekCount 기준 날짜가 속한 주(월~일)의 체크 횟수.
 * @property totalCount 전체 체크 횟수.
 */
data class CheckStats(
    val prayerId: UUID,
    val checkedToday: Boolean,
    val weekCount: Int,
    val totalCount: Int,
) {
    /** 집계 기본값. */
    companion object {
        /**
         * @param prayerId 기도제목.
         * @return 체크가 하나도 없을 때의 집계.
         */
        fun empty(prayerId: UUID) = CheckStats(prayerId, checkedToday = false, weekCount = 0, totalCount = 0)
    }
}

/** [PrayerCheck] 조회·저장·삭제. */
interface PrayerCheckRepository : JpaRepository<PrayerCheck, UUID> {
    /**
     * 특정 날짜의 체크가 있는지.
     *
     * @param prayerId 기도제목.
     * @param userId 사람.
     * @param checkedOn 날짜.
     * @return 있으면 true.
     */
    fun existsByPrayerIdAndUserIdAndCheckedOn(prayerId: UUID, userId: UUID, checkedOn: LocalDate): Boolean

    /**
     * 특정 날짜의 체크를 지운다(체크 취소).
     *
     * @param prayerId 기도제목.
     * @param userId 사람.
     * @param checkedOn 날짜.
     * @return 지운 행 수(0 또는 1).
     */
    @Modifying
    fun deleteByPrayerIdAndUserIdAndCheckedOn(prayerId: UUID, userId: UUID, checkedOn: LocalDate): Int

    /**
     * 한 사용자의 기도제목별 집계를 한 번에 가져온다.
     *
     * JPQL 결과는 [prayerId, 오늘 체크 수, 이번 주 체크 수, 전체 체크 수] 배열이다.
     * ix_prayer_checks_user_date 인덱스를 탄다.
     *
     * @param userId 사람.
     * @param today 기준 날짜.
     * @param weekStart 기준 날짜가 속한 주의 월요일.
     * @return 기도제목별 집계 행.
     */
    @Query(
        """
        select c.prayerId,
               sum(case when c.checkedOn = :today then 1 else 0 end),
               sum(case when c.checkedOn >= :weekStart and c.checkedOn <= :today then 1 else 0 end),
               count(c)
        from PrayerCheck c
        where c.userId = :userId
        group by c.prayerId
        """,
    )
    fun aggregateByUser(userId: UUID, today: LocalDate, weekStart: LocalDate): List<Array<Any>>
}
