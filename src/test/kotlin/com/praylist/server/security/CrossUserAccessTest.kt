/*
 * 파일 목적: 사용자 B 가 사용자 A 의 데이터(기도제목·댓글·미디어·알림·푸시 토큰·친구 신청)에 id 를 알고 접근할 때
 * 서버가 거절하는지(IDOR 방어), 그리고 탈퇴한 사용자의 access 토큰과 오류 응답 형식을 끝까지 확인하는 보안 통합 테스트.
 * 각 단언은 서버가 실제로 돌려주는 상태 코드를 그대로 고정한다. 느슨하게 바꾸지 말고, 실패하면 서버를 고친다.
 */
package com.praylist.server.security

import com.jayway.jsonpath.JsonPath
import com.ninjasquad.springmockk.MockkBean
import com.praylist.server.auth.SocialIdTokenVerifier
import com.praylist.server.auth.SocialIdentity
import com.praylist.server.auth.SocialProvider
import com.praylist.server.media.PrayerMediaRepository
import com.praylist.server.notification.PushTokenRepository
import io.mockk.every
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.test.context.SpringBootTest
import org.springframework.boot.testcontainers.service.connection.ServiceConnection
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc
import org.springframework.http.MediaType
import org.springframework.test.web.servlet.MockHttpServletRequestDsl
import org.springframework.test.web.servlet.MockMvc
import org.springframework.test.web.servlet.ResultActionsDsl
import org.springframework.test.web.servlet.delete
import org.springframework.test.web.servlet.get
import org.springframework.test.web.servlet.patch
import org.springframework.test.web.servlet.post
import org.springframework.test.web.servlet.put
import org.testcontainers.containers.PostgreSQLContainer
import org.testcontainers.junit.jupiter.Container
import org.testcontainers.junit.jupiter.Testcontainers
import java.util.UUID

@SpringBootTest
@AutoConfigureMockMvc
@Testcontainers
class CrossUserAccessTest {
    @Autowired
    private lateinit var mockMvc: MockMvc

    @Autowired
    private lateinit var pushTokens: PushTokenRepository

    @Autowired
    private lateinit var media: PrayerMediaRepository

    @MockkBean
    private lateinit var verifier: SocialIdTokenVerifier

    private lateinit var run: String
    private lateinit var alice: Person
    private lateinit var bob: Person

    @BeforeEach
    fun signUp() {
        run = UUID.randomUUID().toString().take(8)
        alice = person("alice_$run", "앨리스")
        bob = person("bob_$run", "밥")
    }

    @Test
    fun `남의 비공개·친구 공개 기도제목은 상세·수정·삭제·응답·체크·함께 기도가 모두 404 이고 원본은 그대로다`() {
        val privateId = createPrayer(alice, """{"title":"비밀","category":"personal"}""")
        val friendsId = createPrayer(alice, """{"title":"친구만","category":"personal","visibility":"friends"}""")

        for (id in listOf(privateId, friendsId)) {
            mockMvc.get("/api/v1/prayers/$id") { bearer(bob) }.andExpect { status { isNotFound() } }
            mockMvc
                .patch("/api/v1/prayers/$id") {
                    bearer(bob)
                    contentType = MediaType.APPLICATION_JSON
                    content = """{"title":"탈취","visibility":"public"}"""
                }.andExpect { status { isNotFound() } }
            mockMvc.delete("/api/v1/prayers/$id") { bearer(bob) }.andExpect { status { isNotFound() } }
            postJson(bob, "/api/v1/prayers/$id/answer", """{"answerNote":"남이 응답 처리"}""").andExpect { status { isNotFound() } }
            mockMvc.put("/api/v1/prayers/$id/checks/2026-12-14") { bearer(bob) }.andExpect { status { isNotFound() } }
            mockMvc.delete("/api/v1/prayers/$id/checks/2026-12-14") { bearer(bob) }.andExpect { status { isNotFound() } }
            mockMvc.post("/api/v1/prayers/$id/co-pray") { bearer(bob) }.andExpect { status { isNotFound() } }
        }

        // 주인이 보면 아무것도 바뀌지 않았다.
        mockMvc.get("/api/v1/prayers/$privateId") { bearer(alice) }.andExpect {
            status { isOk() }
            jsonPath("$.title") { value("비밀") }
            jsonPath("$.visibility") { value("private") }
            jsonPath("$.status") { value("praying") }
            jsonPath("$.totalCheckCount") { value(0) }
        }
        mockMvc.get("/api/v1/prayers") { bearer(bob) }.andExpect { jsonPath("$.length()") { value(0) } }
    }

    @Test
    fun `남의 비공개 기도제목에는 댓글을 쓸 수 없고, 친구가 아니면 친구 공개 기도제목의 댓글 목록도 볼 수 없다`() {
        val privateId = createPrayer(alice, """{"title":"비밀","category":"personal"}""")
        val friendsId = createPrayer(alice, """{"title":"친구만","category":"personal","visibility":"friends"}""")

        postJson(bob, "/api/v1/prayers/$privateId/comments", """{"body":"몰래"}""").andExpect { status { isNotFound() } }
        postJson(bob, "/api/v1/prayers/$friendsId/comments", """{"body":"몰래"}""").andExpect { status { isNotFound() } }
        mockMvc.get("/api/v1/prayers/$privateId/comments") { bearer(bob) }.andExpect { status { isNotFound() } }
        mockMvc.get("/api/v1/prayers/$friendsId/comments") { bearer(bob) }.andExpect { status { isNotFound() } }

        // 주인에게는 아무 댓글도 쌓이지 않았다. 주인이 직접 쓴 댓글을 남이 지우려 하면 403.
        mockMvc.get("/api/v1/prayers/$privateId/comments") { bearer(alice) }.andExpect { jsonPath("$.length()") { value(0) } }
        val own: String =
            JsonPath.read(
                postJson(alice, "/api/v1/prayers/$privateId/comments", """{"body":"내 메모"}""")
                    .andExpect { status { isCreated() } }
                    .andReturn()
                    .response.contentAsString,
                "$.id",
            )
        mockMvc.delete("/api/v1/comments/$own") { bearer(bob) }.andExpect { status { isForbidden() } }
        mockMvc.get("/api/v1/prayers/$privateId/comments") { bearer(alice) }.andExpect { jsonPath("$.length()") { value(1) } }
    }

    @Test
    fun `남의 미디어는 티켓·완료·삭제가 404 이고, 내 기도제목 경로에 남의 mediaId 를 끼워 넣어도 지워지지 않는다`() {
        val aliceId = createPrayer(alice, """{"title":"사진","category":"personal"}""")
        val ticket = """{"kind":"image","contentType":"image/jpeg","sizeBytes":3}"""
        val mediaId: String =
            JsonPath.read(
                postJson(alice, "/api/v1/prayers/$aliceId/media", ticket)
                    .andExpect { status { isCreated() } }
                    .andReturn()
                    .response.contentAsString,
                "$.mediaId",
            )

        postJson(bob, "/api/v1/prayers/$aliceId/media", ticket).andExpect { status { isNotFound() } }
        mockMvc.post("/api/v1/prayers/$aliceId/media/$mediaId/complete") { bearer(bob) }.andExpect { status { isNotFound() } }
        mockMvc.delete("/api/v1/prayers/$aliceId/media/$mediaId") { bearer(bob) }.andExpect { status { isNotFound() } }

        // 내 기도제목 경로 + 남의 mediaId: 완료는 404, 삭제는 (멱등이라) 204 지만 남의 행은 남아 있어야 한다.
        val bobId = createPrayer(bob, """{"title":"내 것","category":"personal"}""")
        mockMvc.post("/api/v1/prayers/$bobId/media/$mediaId/complete") { bearer(bob) }.andExpect { status { isNotFound() } }
        mockMvc.delete("/api/v1/prayers/$bobId/media/$mediaId") { bearer(bob) }.andExpect { status { isNoContent() } }
        assertThat(media.findById(UUID.fromString(mediaId))).isPresent()
    }

    @Test
    fun `남의 알림은 읽음 처리되지 않고, 남의 푸시 토큰은 지워지지 않으며, 남에게 온 친구 신청은 수락·취소할 수 없다`() {
        val token = "fcm_$run"
        mockMvc
            .put("/api/v1/push-tokens") {
                bearer(alice)
                contentType = MediaType.APPLICATION_JSON
                content = """{"token":"$token"}"""
            }.andExpect { status { isNoContent() } }
        mockMvc.delete("/api/v1/push-tokens/$token") { bearer(bob) }.andExpect { status { isNoContent() } }
        assertThat(pushTokens.findById(token).get().userId).isEqualTo(UUID.fromString(alice.id))

        // 밥이 앨리스에게 친구 신청 → 앨리스에게 안 읽은 알림 1개. 밥이 read-all 을 눌러도 앨리스 것은 그대로다.
        val requestId: String =
            JsonPath.read(
                postJson(bob, "/api/v1/friends/requests", """{"handle":"${alice.handle}"}""")
                    .andExpect { status { isCreated() } }
                    .andReturn()
                    .response.contentAsString,
                "$.id",
            )
        mockMvc.get("/api/v1/notifications") { bearer(alice) }.andExpect { jsonPath("$.unreadCount") { value(1) } }
        mockMvc.post("/api/v1/notifications/read-all") { bearer(bob) }.andExpect { status { isNoContent() } }
        mockMvc.get("/api/v1/notifications") { bearer(alice) }.andExpect { jsonPath("$.unreadCount") { value(1) } }

        // 제3자 캐럴은 밥→앨리스 신청을 수락할 수도(404), 취소할 수도(204 지만 행 유지) 없다.
        val carol = person("carol_$run", "캐럴")
        mockMvc.post("/api/v1/friends/requests/$requestId/accept") { bearer(carol) }.andExpect { status { isNotFound() } }
        mockMvc.delete("/api/v1/friends/requests/$requestId") { bearer(carol) }.andExpect { status { isNoContent() } }
        mockMvc.get("/api/v1/friends/requests") { bearer(alice) }.andExpect {
            jsonPath("$.length()") { value(1) }
            jsonPath("$[0].id") { value(requestId) }
            jsonPath("$[0].incoming") { value(true) }
        }
        mockMvc.get("/api/v1/friends") { bearer(alice) }.andExpect { jsonPath("$.length()") { value(0) } }
    }

    @Test
    fun `탈퇴한 사용자의 access 토큰은 만료 전이라도 401 이고, 다시 로그인하면 새 토큰으로 쓸 수 있다`() {
        val sub = "bye_$run"
        val leaver = person(sub, "떠나는 사람")
        createPrayer(leaver, """{"title":"마지막","category":"personal"}""")

        mockMvc.delete("/api/v1/me") { bearer(leaver) }.andExpect { status { isNoContent() } }

        mockMvc.get("/api/v1/me") { bearer(leaver) }.andExpect { status { isUnauthorized() } }
        mockMvc.get("/api/v1/prayers") { bearer(leaver) }.andExpect { status { isUnauthorized() } }
        postJson(leaver, "/api/v1/prayers", """{"title":"유령","category":"personal"}""").andExpect { status { isUnauthorized() } }
        mockMvc.get("/api/v1/notifications") { bearer(leaver) }.andExpect { status { isUnauthorized() } }

        // 유예 중 재로그인 = 탈퇴 취소. 새 토큰은 통과하고 기도제목도 남아 있다.
        val back = person(sub, "떠나는 사람")
        mockMvc.get("/api/v1/prayers") { bearer(back) }.andExpect {
            status { isOk() }
            jsonPath("$.length()") { value(1) }
        }
    }

    @Test
    fun `오류 응답에는 스택 트레이스나 예외 클래스 이름이 실리지 않는다`() {
        val badPath =
            mockMvc
                .get("/api/v1/prayers/not-a-uuid") { bearer(alice) }
                .andExpect { status { isBadRequest() } }
                .andReturn()
                .response.contentAsString
        val badBody =
            postJson(alice, "/api/v1/prayers", """{"title":"","category":"personal"}""")
                .andExpect { status { isBadRequest() } }
                .andReturn()
                .response.contentAsString
        for (body in listOf(badPath, badBody)) {
            assertThat(body).doesNotContain("\"trace\"", "Exception", "com.praylist", "\tat ")
        }
    }

    // ----- 도우미 -----

    private class Person(
        val token: String,
        val id: String,
        val handle: String,
    )

    private fun person(sub: String, name: String): Person {
        every { verifier.verify(SocialProvider.GOOGLE, sub) } returns SocialIdentity(SocialProvider.GOOGLE, sub, "$sub@x.com", name, null)
        val auth =
            mockMvc
                .post("/api/v1/auth/google") {
                    contentType = MediaType.APPLICATION_JSON
                    content = """{"idToken":"$sub"}"""
                }.andExpect { status { isOk() } }
                .andReturn()
                .response.contentAsString
        val token: String = JsonPath.read(auth, "$.accessToken")
        val meJson =
            mockMvc
                .get("/api/v1/me") { header("Authorization", "Bearer $token") }
                .andReturn()
                .response.contentAsString
        return Person(token, JsonPath.read(meJson, "$.id"), JsonPath.read(meJson, "$.handle"))
    }

    private fun createPrayer(who: Person, body: String): String =
        JsonPath.read(
            postJson(who, "/api/v1/prayers", body)
                .andExpect { status { isCreated() } }
                .andReturn()
                .response.contentAsString,
            "$.id",
        )

    private fun postJson(who: Person, path: String, body: String): ResultActionsDsl =
        mockMvc.post(path) {
            bearer(who)
            contentType = MediaType.APPLICATION_JSON
            content = body
        }

    private fun MockHttpServletRequestDsl.bearer(who: Person) = header("Authorization", "Bearer ${who.token}")

    companion object {
        /** 테스트용 PostgreSQL. */
        @Container
        @ServiceConnection
        @JvmStatic
        val postgres = PostgreSQLContainer("postgres:16-alpine")
    }
}
