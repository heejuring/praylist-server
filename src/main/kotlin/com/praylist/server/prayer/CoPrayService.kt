/*
 * 파일 목적: "함께 기도하기" — 친구의 공개 기도제목을 내 리스트로 가져오는 규칙과, 응답에 실을 연결 정보.
 *
 * 설계(기획서 06 "핵심 관계 규칙"): 복사가 아니라 연결. 내 prayers 행이 새로 생기고 source_prayer_id 가 원본을 가리킨다.
 * 내 사본에 체크하면 원본 주인에게 "○○님이 기도했어요" 알림이 간다(Sprint 4). 원본이 응답되면 사본 주인들에게 소식(Sprint 4).
 */
package com.praylist.server.prayer

import com.praylist.server.friend.UserSummary
import com.praylist.server.media.MediaService
import com.praylist.server.user.UserRepository
import org.springframework.http.HttpStatus
import org.springframework.stereotype.Service
import org.springframework.transaction.annotation.Transactional
import org.springframework.web.server.ResponseStatusException
import java.time.Clock
import java.util.UUID

/**
 * 함께 기도 서비스.
 *
 * @param prayers 기도제목.
 * @param users 사용자.
 * @param accessPolicy 볼 권한.
 * @param blockChecker 차단 관계(함께 기도하는 사람 목록에서 숨긴다).
 * @param mediaService 취소로 사본이 지워질 때 딸린 파일을 지운다.
 * @param clock 시각.
 */
@Service
class CoPrayService(
    private val prayers: PrayerRepository,
    private val users: UserRepository,
    private val accessPolicy: PrayerAccessPolicy,
    private val blockChecker: BlockChecker,
    private val mediaService: MediaService,
    private val clock: Clock,
) {
    /**
     * 친구의 기도제목을 내 리스트로 가져온다. 분류는 중보, 공개 범위는 비공개로 시작한다.
     *
     * @param userId 나.
     * @param sourceId 원본.
     * @return 만들어진 내 사본(응답 DTO 는 PrayerService 가 만든다).
     * @throws ResponseStatusException 404(볼 수 없음), 400(내 것·응답받음), 409(이미 함께 기도 중).
     */
    @Transactional
    fun coPray(userId: UUID, sourceId: UUID): Prayer {
        val source = prayers.findById(sourceId).orElse(null)
        if (source == null || !accessPolicy.canView(userId, source)) throw ResponseStatusException(HttpStatus.NOT_FOUND)
        val problem =
            when {
                source.owner.id == userId -> HttpStatus.BAD_REQUEST to "내 기도제목은 함께 기도할 수 없다"
                source.status != PrayerStatus.PRAYING -> HttpStatus.BAD_REQUEST to "이미 응답받은 기도제목이다"
                prayers.existsByOwnerIdAndSourcePrayerIdAndDeletedAtIsNull(userId, sourceId) -> HttpStatus.CONFLICT to "이미 함께 기도 중"
                else -> null
            }
        if (problem != null) throw ResponseStatusException(problem.first, problem.second)
        val now = clock.instant()
        val me = users.findById(userId).orElseThrow { ResponseStatusException(HttpStatus.UNAUTHORIZED) }
        return prayers.save(
            Prayer(
                owner = me,
                title = source.title,
                content = source.content,
                category = PrayerCategory.INTERCESSION,
                visibility = PrayerVisibility.PRIVATE,
                isPinned = false,
                status = PrayerStatus.PRAYING,
                answeredAt = null,
                answerNote = null,
                sourcePrayerId = sourceId,
                createdAt = now,
                updatedAt = now,
                deletedAt = null,
            ),
        )
    }

    /**
     * 함께 기도 취소. 원본에 연결된 내 사본을 소프트 삭제한다(사본을 직접 지우는 것과 같은 결과: PrayerService.delete 와
     * 같은 규칙으로 체크 기록은 남기고 사진·영상은 지운다). 그러면 원본의 함께 기도 수가 줄고, 같은 원본에 다시 함께 기도할 수 있다.
     *
     * @param userId 나.
     * @param sourceId 원본.
     * @throws ResponseStatusException 404(함께 기도 중이 아님).
     */
    @Transactional
    fun cancel(userId: UUID, sourceId: UUID) {
        val copy =
            prayers.findByOwnerIdAndSourcePrayerIdAndDeletedAtIsNull(userId, sourceId)
                ?: throw ResponseStatusException(HttpStatus.NOT_FOUND)
        val now = clock.instant()
        copy.deletedAt = now
        copy.updatedAt = now
        mediaService.deleteAllForPrayer(requireNotNull(copy.id))
    }

    /**
     * 함께 기도하는 사람 목록("n명이 함께 기도하고 있어요"를 눌렀을 때).
     *
     * @param userId 보는 사람.
     * @param prayerId 원본.
     * @return 살아 있는 사본 주인들(최근에 가져간 순). 탈퇴 중인 사람과, 보는 사람과 차단 관계(어느 쪽이든)인 사람은 뺀다.
     * @throws ResponseStatusException 404(볼 수 없음).
     */
    @Transactional(readOnly = true)
    fun coPrayers(userId: UUID, prayerId: UUID): List<UserSummary> {
        val source = prayers.findById(prayerId).orElse(null)?.takeIf { it.isAlive }
        if (source == null || !accessPolicy.canView(userId, source)) throw ResponseStatusException(HttpStatus.NOT_FOUND)
        return prayers
            .findAllBySourcePrayerIdAndDeletedAtIsNull(prayerId)
            .sortedByDescending { it.createdAt }
            .map { it.owner }
            .filter { it.deletedAt == null && !blockChecker.isBlocked(userId, requireNotNull(it.id)) }
            .map { UserSummary.from(it) }
    }

    /**
     * @param prayerIds 원본 후보들.
     * @return 원본 ID → 살아 있는 사본 개수(함께 기도하는 사람 수).
     */
    @Transactional(readOnly = true)
    fun coPrayerCounts(prayerIds: Collection<UUID>): Map<UUID, Int> {
        if (prayerIds.isEmpty()) return emptyMap()
        return prayers.countCoPrayers(prayerIds).associate { (it[0] as UUID) to (it[1] as Number).toInt() }
    }

    /**
     * @param userId 나.
     * @param sourceIds 원본 후보들.
     * @return 그중 내가 이미 사본을 가진 원본 ID 들.
     */
    @Transactional(readOnly = true)
    fun myCoPrayedSourceIds(userId: UUID, sourceIds: Collection<UUID>): Set<UUID> =
        if (sourceIds.isEmpty()) emptySet() else prayers.findMySourceIds(userId, sourceIds).toSet()

    /**
     * 사본들의 원본 정보. 원본이 지워졌거나 더 볼 수 없으면(친구 끊김 등) 빠진다.
     *
     * @param userId 나.
     * @param copies 내 기도제목들(사본이 아닌 것은 무시).
     * @return 사본 ID → 원본 정보.
     */
    @Transactional(readOnly = true)
    fun sourcesFor(userId: UUID, copies: Collection<Prayer>): Map<UUID, SourceInfo> {
        val sourceIds = copies.mapNotNull { it.sourcePrayerId }.distinct()
        if (sourceIds.isEmpty()) return emptyMap()
        val sources = prayers.findAllById(sourceIds).filter { accessPolicy.canView(userId, it) }.associateBy { requireNotNull(it.id) }
        return copies
            .filter { it.sourcePrayerId != null && sources.containsKey(it.sourcePrayerId) }
            .associate { copy ->
                val src = sources.getValue(requireNotNull(copy.sourcePrayerId))
                requireNotNull(copy.id) to
                    SourceInfo(
                        prayerId = requireNotNull(src.id),
                        ownerId = requireNotNull(src.owner.id),
                        ownerHandle = src.owner.handle,
                        ownerDisplayName = src.owner.displayName,
                        status = src.status,
                    )
            }
    }
}
