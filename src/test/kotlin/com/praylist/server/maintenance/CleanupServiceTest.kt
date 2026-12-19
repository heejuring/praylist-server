/*
 * 파일 목적: CleanupService 통합 테스트. 탈퇴 유예가 지난 계정만 완전히 지워지고(기도제목·알림까지),
 * 유예 중인 계정은 남는지 확인한다.
 */
package com.praylist.server.maintenance

import com.jayway.jsonpath.JsonPath
import com.ninjasquad.springmockk.MockkBean
import com.praylist.server.auth.SocialIdTokenVerifier
import com.praylist.server.auth.SocialIdentity
import com.praylist.server.auth.SocialProvider
import com.praylist.server.notification.Notification
import com.praylist.server.notification.NotificationKind
import com.praylist.server.notification.NotificationRepository
import com.praylist.server.prayer.PrayerRepository
import com.praylist.server.user.UserRepository
import io.mockk.every
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.test.context.SpringBootTest
import org.springframework.boot.testcontainers.service.connection.ServiceConnection
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc
import org.springframework.http.MediaType
import org.springframework.test.web.servlet.MockMvc
import org.springframework.test.web.servlet.delete
import org.springframework.test.web.servlet.post
import org.testcontainers.containers.PostgreSQLContainer
import org.testcontainers.junit.jupiter.Container
import org.testcontainers.junit.jupiter.Testcontainers
import java.time.Duration
import java.time.Instant
import java.util.UUID

@SpringBootTest
@AutoConfigureMockMvc
@Testcontainers
class CleanupServiceTest {
    @Autowired
    private lateinit var mockMvc: MockMvc

    @Autowired
    private lateinit var cleanup: CleanupService

    @Autowired
    private lateinit var users: UserRepository

    @Autowired
    private lateinit var prayers: PrayerRepository

    @Autowired
    private lateinit var notifications: NotificationRepository

    @MockkBean
    private lateinit var verifier: SocialIdTokenVerifier

    @Test
    fun `유예 30일이 지난 탈퇴 계정은 기도제목과 함께 완전히 지워지고, 유예 중인 계정은 남는다`() {
        val run = UUID.randomUUID().toString().take(8)
        val expired = signUpWithPrayerAndWithdraw("expired_$run")
        val recent = signUpWithPrayerAndWithdraw("recent_$run")

        // 한 사람은 탈퇴 요청이 31일 전이었던 것으로 돌려 둔다(스케줄러 기준 시각은 실제 시계).
        users
            .findById(expired)
            .get()
            .apply { deletedAt = Instant.now().minus(Duration.ofDays(31)) }
            .also { users.save(it) }

        val purged = cleanup.purgeWithdrawnUsers()

        assertThat(purged).isGreaterThanOrEqualTo(1)
        assertThat(users.findById(expired)).isEmpty()
        assertThat(prayers.findAll().none { it.owner.id == expired }).isTrue()
        assertThat(users.findById(recent)).isPresent()
        assertThat(prayers.findAll().any { it.owner.id == recent }).isTrue()
    }

    @Test
    fun `오래된 알림·만료 토큰 정리는 예외 없이 돈다`() {
        assertThat(cleanup.purgeOldNotifications()).isGreaterThanOrEqualTo(0)
        assertThat(cleanup.purgeExpiredRefreshTokens()).isGreaterThanOrEqualTo(0)
    }

    @Test
    fun `스케줄 진입점 runDaily 로 돌려도 90일 지난 알림이 실제로 지워진다`() {
        // 자기 호출로 @Transactional 이 빠져 "No active transaction" 으로 매일 실패했던 회귀 방지.
        val userId = signUpWithPrayerAndWithdraw("cleanup-runDaily")
        val old =
            notifications.save(
                Notification(userId, NotificationKind.PRAYED, null, null, "옛 알림", null, Instant.now().minus(Duration.ofDays(100))),
            )
        val fresh = notifications.save(Notification(userId, NotificationKind.PRAYED, null, null, "새 알림", null, Instant.now()))

        cleanup.runDaily()

        assertThat(notifications.findById(requireNotNull(old.id))).isEmpty()
        assertThat(notifications.findById(requireNotNull(fresh.id))).isPresent()
    }

    /** 가입 → 기도제목 1개 작성 → 탈퇴 요청까지 하고 사용자 ID 를 돌려준다. */
    private fun signUpWithPrayerAndWithdraw(sub: String): UUID {
        every { verifier.verify(SocialProvider.GOOGLE, sub) } returns SocialIdentity(SocialProvider.GOOGLE, sub, "$sub@x.com", "사람", null)
        val auth =
            mockMvc
                .post("/api/v1/auth/google") {
                    contentType = MediaType.APPLICATION_JSON
                    content = """{"idToken":"$sub"}"""
                }.andExpect { status { isOk() } }
                .andReturn()
                .response.contentAsString
        val token: String = JsonPath.read(auth, "$.accessToken")
        mockMvc
            .post("/api/v1/prayers") {
                header("Authorization", "Bearer $token")
                contentType = MediaType.APPLICATION_JSON
                content = """{"title":"정리 테스트","category":"personal","visibility":"private"}"""
            }.andExpect { status { isCreated() } }
        mockMvc.delete("/api/v1/me") { header("Authorization", "Bearer $token") }.andExpect { status { isNoContent() } }
        return requireNotNull(users.findByGoogleSub(sub)?.id)
    }

    companion object {
        /** 테스트용 PostgreSQL. */
        @Container
        @ServiceConnection
        @JvmStatic
        val postgres = PostgreSQLContainer("postgres:16-alpine")
    }
}
