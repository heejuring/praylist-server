/*
 * 파일 목적: 기도제목 업무 규칙 — 작성·수정·소프트 삭제·응답 처리·오늘 체크. (기획서 02 기능 정의, 04 플로우 A)
 *
 * 이 파일이 존재하는 이유:
 *  - 컨트롤러는 HTTP 만 알고, 권한은 [PrayerAccessPolicy] 가, 집계는 [PrayerCheckRepository] 가 맡는다.
 *    "응답 처리하면 홈에서 사라진다", "체크는 하루 1회" 같은 규칙은 여기 한곳에 둔다.
 *  - 모든 공개 메서드는 트랜잭션 안에서 돌아 엔티티의 지연 로딩(owner)이 안전하다.
 */
package com.praylist.server.prayer

import com.praylist.server.media.MediaService
import com.praylist.server.notification.NotificationService
import com.praylist.server.user.User
import com.praylist.server.user.UserRepository
import org.springframework.http.HttpStatus
import org.springframework.stereotype.Service
import org.springframework.transaction.annotation.Transactional
import org.springframework.web.server.ResponseStatusException
import java.time.Clock
import java.time.DayOfWeek
import java.time.LocalDate
import java.time.ZoneId
import java.time.temporal.TemporalAdjusters
import java.util.UUID

/**
 * 기도제목 서비스.
 *
 * @param prayerRepository 기도제목 저장소.
 * @param checkRepository 체크 저장소.
 * @param userRepository 사용자 저장소(주인 조회).
 * @param accessPolicy 권한 규칙.
 * @param mediaService 응답에 실을 사진·영상 목록.
 * @param coPrayService 함께 기도 연결 정보(원본·사본 수).
 * @param notificationService 체크·응답·함께 기도 알림.
 * @param clock 작성·수정 시각.
 */
@Service
@Suppress("LongParameterList") // 기도제목은 앱의 중심이라 미디어·함께 기도·알림 모듈과 모두 맞닿는다. 묶음 객체를 만들면 오히려 읽기 어렵다.
class PrayerService(
    private val prayerRepository: PrayerRepository,
    private val checkRepository: PrayerCheckRepository,
    private val userRepository: UserRepository,
    private val accessPolicy: PrayerAccessPolicy,
    private val mediaService: MediaService,
    private val coPrayService: CoPrayService,
    private val notificationService: NotificationService,
    private val clock: Clock,
) {
    /**
     * 내 기도제목 목록. 고정(📌) 먼저, 최신순. 각 항목에 체크 집계를 붙인다.
     *
     * @param userId 요청한 사람.
     * @param status 기도 중(홈) / 응답받음(보관함).
     * @param today 앱이 보낸 기기 로컬 날짜. 없으면 한국 날짜.
     * @return 응답 목록.
     */
    @Transactional(readOnly = true)
    fun list(userId: UUID, status: PrayerStatus, today: LocalDate?): List<PrayerResponse> {
        val owner = userOrUnauthorized(userId)
        val prayers = prayerRepository.findAllByOwnerAndStatusAndDeletedAtIsNullOrderByIsPinnedDescCreatedAtDesc(owner, status)
        val stats = statsFor(userId, today)
        val ids = prayers.map { requireNotNull(it.id) }
        val media = mediaService.readyMediaByPrayer(ids)
        val sources = coPrayService.sourcesFor(userId, prayers)
        val counts = coPrayService.coPrayerCounts(ids)
        return prayers.map {
            val id = requireNotNull(it.id)
            PrayerResponse.from(it, stats[id] ?: CheckStats.empty(id), media[id].orEmpty(), sources[id], counts[id] ?: 0)
        }
    }

    /**
     * 기도제목 하나. 볼 권한이 없거나 삭제됐으면 404.
     *
     * @param userId 요청한 사람.
     * @param prayerId 대상.
     * @param today 기준 날짜.
     * @return 응답.
     */
    @Transactional(readOnly = true)
    fun get(userId: UUID, prayerId: UUID, today: LocalDate?): PrayerResponse {
        val prayer = prayerOr404(userId, prayerId, modify = false)
        return response(prayer, userId, today)
    }

    /**
     * 새 기도제목을 만든다. 기본 공개 범위는 비공개.
     *
     * @param userId 작성자.
     * @param request 입력값.
     * @return 만들어진 기도제목.
     */
    @Transactional
    fun create(userId: UUID, request: CreatePrayerRequest): PrayerResponse {
        val now = clock.instant()
        val prayer =
            Prayer(
                owner = userOrUnauthorized(userId),
                title = request.title.trim(),
                content = request.content?.trim()?.ifEmpty { null },
                category = request.category,
                visibility = request.visibility,
                isPinned = false,
                status = PrayerStatus.PRAYING,
                answeredAt = null,
                answerNote = null,
                sourcePrayerId = null,
                createdAt = now,
                updatedAt = now,
                deletedAt = null,
            )
        val saved = prayerRepository.save(prayer)
        return PrayerResponse.from(saved, CheckStats.empty(requireNotNull(saved.id)))
    }

    /**
     * 기도제목을 수정한다. 주인만 가능. 보낸 필드만 바뀐다.
     *
     * @param userId 요청한 사람.
     * @param prayerId 대상.
     * @param request 바꿀 값.
     * @param today 기준 날짜(응답의 집계용).
     * @return 수정된 기도제목.
     */
    @Transactional
    fun update(userId: UUID, prayerId: UUID, request: UpdatePrayerRequest, today: LocalDate?): PrayerResponse {
        val prayer = prayerOr404(userId, prayerId, modify = true)
        request.title?.let { prayer.title = it.trim() }
        request.content?.let { prayer.content = it.trim().ifEmpty { null } }
        request.category?.let { prayer.category = it }
        request.visibility?.let { prayer.visibility = it }
        request.isPinned?.let { prayer.isPinned = it }
        prayer.updatedAt = clock.instant()
        return response(prayer, userId, today)
    }

    /**
     * 소프트 삭제. 체크 기록은 남기고(통계), 목록·상세에서만 사라진다. 이미 지워졌어도 404 가 아니라 조용히 끝낸다.
     *
     * @param userId 요청한 사람.
     * @param prayerId 대상.
     */
    @Transactional
    fun delete(userId: UUID, prayerId: UUID) {
        val prayer = prayerRepository.findById(prayerId).orElse(null) ?: return
        if (!prayer.isAlive) return
        if (!accessPolicy.canModify(userId, prayer)) throw notFound()
        val now = clock.instant()
        prayer.deletedAt = now
        prayer.updatedAt = now
        // 소프트 삭제된 기도제목은 아무도 더 건드릴 수 없으므로 사진·영상은 지금 지운다(저장소에 고아 파일이 남지 않게).
        mediaService.deleteAllForPrayer(prayerId)
    }

    /**
     * 응답 완료 처리. 상태가 answered 로 바뀌어 홈에서 사라지고 보관함(S8)에 들어간다(기획서 04 플로우 A).
     * 이미 응답 처리된 기도제목이면 기록만 덮어쓴다.
     *
     * @param userId 요청한 사람.
     * @param prayerId 대상.
     * @param request 응답 기록.
     * @param today 기준 날짜.
     * @return 수정된 기도제목.
     */
    @Transactional
    fun answer(userId: UUID, prayerId: UUID, request: AnswerPrayerRequest, today: LocalDate?): PrayerResponse {
        val prayer = prayerOr404(userId, prayerId, modify = true)
        val now = clock.instant()
        if (prayer.status != PrayerStatus.ANSWERED) {
            prayer.status = PrayerStatus.ANSWERED
            prayer.answeredAt = now
            // 이 기도제목을 함께 기도하던 사람들에게 소식을 보낸다.
            notificationService.answered(prayer)
        }
        request.answerNote?.let { prayer.answerNote = it.trim().ifEmpty { null } }
        prayer.updatedAt = now
        return response(prayer, userId, today)
    }

    /**
     * 특정 날짜에 "기도했어요" 체크. 이미 있으면 그대로 둔다(멱등). 주인만 가능.
     *
     * @param userId 요청한 사람.
     * @param prayerId 대상.
     * @param date 체크 날짜(기기 로컬).
     * @return 새로 만들어졌으면 true, 이미 있었으면 false. 알림은 새로 만들어졌을 때만 보낸다.
     */
    @Transactional
    fun check(userId: UUID, prayerId: UUID, date: LocalDate): Boolean {
        val prayer = prayerOr404(userId, prayerId, modify = true)
        if (checkRepository.existsByPrayerIdAndUserIdAndCheckedOn(requireNotNull(prayer.id), userId, date)) return false
        checkRepository.save(PrayerCheck(prayerId = prayerId, userId = userId, checkedOn = date, createdAt = clock.instant()))
        // 함께 기도하기 사본이면 원본 주인에게 "○○님이 기도했어요".
        if (prayer.sourcePrayerId != null) notificationService.prayed(prayer, userId)
        return true
    }

    /**
     * 특정 날짜의 체크를 취소한다. 없어도 조용히 끝낸다(멱등).
     *
     * @param userId 요청한 사람.
     * @param prayerId 대상.
     * @param date 날짜.
     */
    @Transactional
    fun uncheck(userId: UUID, prayerId: UUID, date: LocalDate) {
        prayerOr404(userId, prayerId, modify = true)
        checkRepository.deleteByPrayerIdAndUserIdAndCheckedOn(prayerId, userId, date)
    }

    /** 사용자별 체크 집계를 기도제목 id 로 묶는다. */
    private fun statsFor(userId: UUID, requestedToday: LocalDate?): Map<UUID, CheckStats> {
        // 앱이 날짜를 안 보내면 한국 시간 기준 오늘로 집계한다.
        val today = requestedToday ?: LocalDate.now(clock.withZone(KOREA))
        val weekStart = today.with(TemporalAdjusters.previousOrSame(DayOfWeek.MONDAY))
        return checkRepository.aggregateByUser(userId, today, weekStart).associate { row ->
            val prayerId = row[0] as UUID
            prayerId to
                CheckStats(
                    prayerId = prayerId,
                    checkedToday = (row[1] as Number).toLong() > 0,
                    weekCount = (row[2] as Number).toInt(),
                    totalCount = (row[THIRD] as Number).toInt(),
                )
        }
    }

    /**
     * 친구의 기도제목을 내 리스트로 가져온다("함께 기도하기").
     *
     * @param userId 나.
     * @param sourceId 원본.
     * @param today 기준 날짜.
     * @return 만들어진 내 사본.
     */
    @Transactional
    fun coPray(userId: UUID, sourceId: UUID, today: LocalDate?): PrayerResponse {
        val copy = coPrayService.coPray(userId, sourceId)
        notificationService.coPrayed(copy, userId)
        return response(copy, userId, today)
    }

    /** 상세·수정·응답 처리의 공통 응답 만들기: 집계 + 미디어 + 함께 기도 정보. */
    private fun response(prayer: Prayer, userId: UUID, today: LocalDate?): PrayerResponse {
        val prayerId = requireNotNull(prayer.id)
        val stats = statsFor(userId, today)[prayerId] ?: CheckStats.empty(prayerId)
        return PrayerResponse.from(
            prayer,
            stats,
            mediaService.readyMediaByPrayer(listOf(prayerId))[prayerId].orEmpty(),
            coPrayService.sourcesFor(userId, listOf(prayer))[prayerId],
            coPrayService.coPrayerCounts(listOf(prayerId))[prayerId] ?: 0,
        )
    }

    /** 기도제목을 읽되, 없거나 권한이 없으면 404. [modify] 가 true 면 주인 권한(수정·삭제), 아니면 볼 권한만 본다. */
    private fun prayerOr404(userId: UUID, prayerId: UUID, modify: Boolean): Prayer {
        val prayer = prayerRepository.findById(prayerId).orElse(null) ?: throw notFound()
        val allowed = if (modify) accessPolicy.canModify(userId, prayer) else accessPolicy.canView(userId, prayer)
        if (!allowed) throw notFound()
        return prayer
    }

    private fun userOrUnauthorized(userId: UUID): User =
        userRepository.findById(userId).orElseThrow { ResponseStatusException(HttpStatus.UNAUTHORIZED) }

    private fun notFound() = ResponseStatusException(HttpStatus.NOT_FOUND)

    /** 상수. */
    companion object {
        /** 앱이 날짜를 안 보냈을 때의 기준 시간대. 사용자 대부분이 한국이다(기획서 01 타겟). */
        val KOREA: ZoneId = ZoneId.of("Asia/Seoul")
        private const val THIRD = 3
    }
}
