/*
 * 파일 목적: 새벽 정리 작업(기획서 06 "서버 이벤트·스케줄러", 11 "데이터·탈퇴"). 매일 04:00(한국)에 한 번 돈다.
 *  1) 탈퇴 유예(30일)가 지난 계정을 완전히 지운다 — 사진·영상 파일까지. DB 행은 ON DELETE CASCADE 로 함께 사라진다.
 *  2) 90일 넘은 알림을 지운다(앱은 최근 50개만 보여 주므로 더 오래 둘 이유가 없다).
 *  3) 만료된 refresh 토큰을 지운다(폐기된 것도 만료가 지나면 함께).
 *
 * 각 단계는 따로 트랜잭션이라, 한 단계가 실패해도 다음 단계는 돈다. 실패는 로그로 남기고 다음 날 다시 시도한다.
 * 주의: 같은 클래스 안에서 purgeX() 를 직접 부르면 Spring 프록시를 거치지 않아 @Transactional 이 안 먹는다(운영에서
 * "No active transaction for update or delete query" 로 매일 실패했던 원인). 그래서 runDaily 는 TransactionTemplate 로 감싼다.
 */
package com.praylist.server.maintenance

import com.praylist.server.auth.RefreshTokenRepository
import com.praylist.server.media.MediaService
import com.praylist.server.notification.NotificationRepository
import com.praylist.server.prayer.PrayerRepository
import com.praylist.server.user.UserRepository
import org.slf4j.LoggerFactory
import org.springframework.scheduling.annotation.Scheduled
import org.springframework.stereotype.Service
import org.springframework.transaction.annotation.Transactional
import org.springframework.transaction.support.TransactionTemplate
import java.time.Clock
import java.time.Duration

/**
 * 정리 작업.
 *
 * @param users 사용자 저장소.
 * @param prayers 기도제목 저장소(탈퇴자의 미디어를 찾기 위해).
 * @param media 미디어 파일 삭제.
 * @param notifications 알림 저장소.
 * @param refreshTokens refresh 토큰 저장소.
 * @param transactions 단계마다 트랜잭션을 여는 데 쓴다(자기 호출은 @Transactional 이 적용되지 않으므로).
 * @param clock 현재 시각(테스트에서 바꿔 끼운다).
 */
@Service
class CleanupService(
    private val users: UserRepository,
    private val prayers: PrayerRepository,
    private val media: MediaService,
    private val notifications: NotificationRepository,
    private val refreshTokens: RefreshTokenRepository,
    private val transactions: TransactionTemplate,
    private val clock: Clock,
) {
    private val log = LoggerFactory.getLogger(javaClass)

    /** 매일 04:00 KST. 사용자가 거의 없는 시간대라 DB 부하가 겹치지 않는다. */
    @Scheduled(cron = "0 0 4 * * *", zone = "Asia/Seoul")
    fun runDaily() {
        runCatching { transactions.execute { purgeWithdrawnUsers() } }.onFailure { log.error("탈퇴 계정 정리 실패", it) }
        runCatching { transactions.execute { purgeOldNotifications() } }.onFailure { log.error("오래된 알림 정리 실패", it) }
        runCatching { transactions.execute { purgeExpiredRefreshTokens() } }.onFailure { log.error("만료 토큰 정리 실패", it) }
    }

    /**
     * 탈퇴 요청 뒤 30일이 지난 계정을 완전히 지운다. 유예 중 다시 로그인하면 deleted_at 이 비워져 여기 걸리지 않는다.
     *
     * @return 지운 계정 수.
     */
    @Transactional
    fun purgeWithdrawnUsers(): Int {
        val cutoff = clock.instant().minus(WITHDRAW_GRACE)
        val expired = users.findAllByDeletedAtBefore(cutoff)
        expired.forEach { user ->
            // 파일(R2·디스크)은 DB 의 CASCADE 가 지워 주지 않으므로 기도제목마다 직접 지운다. 사본(함께 기도)도 주인이 이 사람이면 포함된다.
            prayers.findAllByOwner(user).forEach { prayer -> media.deleteAllForPrayer(requireNotNull(prayer.id)) }
            users.hardDelete(requireNotNull(user.id))
        }
        if (expired.isNotEmpty()) log.info("탈퇴 유예 만료 계정 {}명 삭제", expired.size)
        return expired.size
    }

    /** @return 지운 알림 수(90일 초과). */
    @Transactional
    fun purgeOldNotifications(): Int = notifications.deleteAllCreatedBefore(clock.instant().minus(NOTIFICATION_RETENTION))

    /** @return 지운 refresh 토큰 수(만료 시각이 지난 것). */
    @Transactional
    fun purgeExpiredRefreshTokens(): Int = refreshTokens.deleteAllExpiredBefore(clock.instant())

    private companion object {
        /** 기획서 11: 탈퇴 유예 30일. */
        val WITHDRAW_GRACE: Duration = Duration.ofDays(30)

        /** 알림 보관 기간. */
        val NOTIFICATION_RETENTION: Duration = Duration.ofDays(90)
    }
}
