/*
 * 파일 목적: 친구 피드(기획서 화면 S6) — 친구들의 기도 중인 '친구 공개' 기도제목을 최신순으로 모아 준다.
 */
package com.praylist.server.friend

import com.praylist.server.media.MediaService
import com.praylist.server.prayer.CheckStats
import com.praylist.server.prayer.CoPrayService
import com.praylist.server.prayer.PrayerRepository
import com.praylist.server.prayer.PrayerResponse
import com.praylist.server.prayer.PrayerStatus
import com.praylist.server.prayer.PrayerVisibility
import org.springframework.data.domain.PageRequest
import org.springframework.stereotype.Service
import org.springframework.transaction.annotation.Transactional
import java.time.LocalDate
import java.util.UUID

/**
 * 피드 서비스.
 *
 * @param friendshipService 친구 ID.
 * @param prayers 기도제목.
 * @param mediaService 사진·영상.
 * @param coPrayService 함께 기도 정보.
 */
@Service
class FeedService(
    private val friendshipService: FriendshipService,
    private val prayers: PrayerRepository,
    private val mediaService: MediaService,
    private val coPrayService: CoPrayService,
) {
    /**
     * @param userId 나.
     * @param today 기기 날짜. 지금은 집계를 비워 두므로 쓰지 않지만, 앱 계약을 홈과 같게 유지한다.
     * @return 최신순 최대 [PAGE_SIZE] 개.
     */
    @Suppress("UnusedParameter")
    @Transactional(readOnly = true)
    fun feed(userId: UUID, today: LocalDate?): List<FeedItemResponse> {
        val friendIds = friendshipService.friendIds(userId)
        if (friendIds.isEmpty()) return emptyList()
        val rows =
            prayers.findFeed(
                friendIds,
                PrayerStatus.PRAYING,
                listOf(PrayerVisibility.FRIENDS, PrayerVisibility.PUBLIC),
                PageRequest.of(0, PAGE_SIZE),
            )
        val ids = rows.map { requireNotNull(it.id) }
        val media = mediaService.readyMediaByPrayer(ids)
        val coPrayerCounts = coPrayService.coPrayerCounts(ids)
        val mine = coPrayService.myCoPrayedSourceIds(userId, ids)
        return rows.map { p ->
            val id = requireNotNull(p.id)
            FeedItemResponse(
                prayer = PrayerResponse.from(p, CheckStats.empty(id), media[id].orEmpty(), coPrayerCount = coPrayerCounts[id] ?: 0),
                owner = UserSummary.from(p.owner),
                coPraying = id in mine,
            )
        }
    }

    private companion object {
        /** 피드 한 번에 주는 최대 개수. 친구 12명 × 몇 개면 충분하고, 그 이상은 Sprint 5 에 페이지네이션. */
        const val PAGE_SIZE = 100
    }
}
