/*
 * 파일 목적: 알림 통합 테스트. 친구 신청·수락, 함께 기도 체크(하루 1회 묶기), 원본 응답, 댓글이 알림 행을 만들고,
 * 꺼 둔 종류는 만들지 않으며, 푸시 토큰이 있으면 PushSender 가 호출되는지 확인한다.
 */
package com.praylist.server.notification

import com.jayway.jsonpath.JsonPath
import com.ninjasquad.springmockk.MockkBean
import com.praylist.server.auth.SocialIdTokenVerifier
import com.praylist.server.auth.SocialIdentity
import com.praylist.server.auth.SocialProvider
import io.mockk.every
import io.mockk.verify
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
class NotificationApiTest {
    @Autowired
    private lateinit var mockMvc: MockMvc

    @MockkBean
    private lateinit var verifier: SocialIdTokenVerifier

    /** 실제 FCM 대신 목. 토큰이 등록된 사람에게 알림이 가면 호출돼야 한다. */
    @MockkBean
    private lateinit var pushSender: PushSender

    private lateinit var me: Person
    private lateinit var friend: Person

    @BeforeEach
    fun signUp() {
        every { pushSender.send(any(), any()) } returns emptyList()
        val run = UUID.randomUUID().toString().take(8)
        me = person("me_$run", "나")
        friend = person("friend_$run", "친구")
    }

    @Test
    fun `친구 신청은 받는 사람에게, 수락은 신청한 사람에게 알림이 가고, 읽음 처리하면 unreadCount 가 0 이 된다`() {
        val requestId = request(me, friend.handle)
        mockMvc.get("/api/v1/notifications") { bearer(friend) }.andExpect {
            jsonPath("$.unreadCount") { value(1) }
            jsonPath("$.items[0].kind") { value("friend_request") }
            jsonPath("$.items[0].actor.handle") { value(me.handle) }
            jsonPath("$.items[0].read") { value(false) }
        }
        mockMvc.get("/api/v1/notifications") { bearer(me) }.andExpect { jsonPath("$.unreadCount") { value(0) } }

        mockMvc.post("/api/v1/friends/requests/$requestId/accept") { bearer(friend) }.andExpect { status { isOk() } }
        mockMvc.get("/api/v1/notifications") { bearer(me) }.andExpect {
            jsonPath("$.unreadCount") { value(1) }
            jsonPath("$.items[0].kind") { value("friend_accepted") }
        }

        mockMvc.post("/api/v1/notifications/read-all") { bearer(me) }.andExpect { status { isNoContent() } }
        mockMvc.get("/api/v1/notifications") { bearer(me) }.andExpect {
            jsonPath("$.unreadCount") { value(0) }
            jsonPath("$.items[0].read") { value(true) }
        }
    }

    @Test
    fun `사본에 체크하면 원본 주인에게 하루 한 번 prayed 알림, 원본 응답 시 사본 주인에게 answered 알림, 댓글은 주인에게`() {
        befriend(me, friend)
        val source = createPrayer(friend, """{"title":"수술","category":"personal","visibility":"friends"}""")
        val copyId: String =
            JsonPath.read(
                mockMvc
                    .post("/api/v1/prayers/$source/co-pray") { bearer(me) }
                    .andReturn()
                    .response.contentAsString,
                "$.id",
            )

        // 같은 날 두 번 체크(날짜 다름) → 두 번째 알림은 묶여서 1개만. 내 사본 체크는 내게 알림을 만들지 않는다.
        mockMvc.put("/api/v1/prayers/$copyId/checks/2026-12-14") { bearer(me) }.andExpect { status { isNoContent() } }
        mockMvc.put("/api/v1/prayers/$copyId/checks/2026-12-13") { bearer(me) }.andExpect { status { isNoContent() } }
        val friendNotifs =
            mockMvc
                .get("/api/v1/notifications") { bearer(friend) }
                .andReturn()
                .response.contentAsString
        assertThat(
            JsonPath.read<List<String>>(friendNotifs, "$.items[?(@.kind=='prayed')].body"),
        ).hasSize(1).first().asString().contains("나님이")
        assertThat(JsonPath.read<List<String>>(friendNotifs, "$.items[?(@.kind=='prayed')].prayerId")).containsExactly(source)

        // 원본 응답 → 사본 주인(me)에게.
        postJson(friend, "/api/v1/prayers/$source/answer", """{"answerNote":"감사"}""").andExpect { status { isOk() } }
        val myNotifs =
            mockMvc
                .get("/api/v1/notifications") { bearer(me) }
                .andReturn()
                .response.contentAsString
        assertThat(
            JsonPath.read<List<String>>(myNotifs, "$.items[?(@.kind=='answered')].body"),
        ).hasSize(1).first().asString().contains("응답")

        // 댓글 → 주인에게. 주인이 직접 쓴 댓글은 알림 없음.
        postJson(me, "/api/v1/prayers/$source/comments", """{"body":"축하해요"}""").andExpect { status { isCreated() } }
        postJson(friend, "/api/v1/prayers/$source/comments", """{"body":"고마워요"}""").andExpect { status { isCreated() } }
        val after =
            mockMvc
                .get("/api/v1/notifications") { bearer(friend) }
                .andReturn()
                .response.contentAsString
        assertThat(JsonPath.read<List<String>>(after, "$.items[?(@.kind=='comment')].body")).hasSize(1)
    }

    @Test
    fun `알림 설정을 끄면 그 종류는 만들어지지 않고, 푸시 토큰이 등록된 사람에게는 PushSender 가 호출된다`() {
        // friend: 친구 알림 끔. me: 토큰 등록.
        mockMvc
            .patch("/api/v1/me") {
                bearer(friend)
                contentType = MediaType.APPLICATION_JSON
                content = """{"notifPrefs":{"friend":false}}"""
            }.andExpect {
                status { isOk() }
                jsonPath("$.notifPrefs.friend") { value(false) }
            }
        mockMvc
            .put("/api/v1/push-tokens") {
                bearer(me)
                contentType = MediaType.APPLICATION_JSON
                content = """{"token":"fcm-token-me"}"""
            }.andExpect { status { isNoContent() } }

        val requestId = request(me, friend.handle)
        mockMvc.get("/api/v1/notifications") { bearer(friend) }.andExpect { jsonPath("$.unreadCount") { value(0) } }

        mockMvc.post("/api/v1/friends/requests/$requestId/accept") { bearer(friend) }.andExpect { status { isOk() } }
        mockMvc.get("/api/v1/notifications") { bearer(me) }.andExpect { jsonPath("$.unreadCount") { value(1) } }
        verify(
            exactly = 1,
        ) { pushSender.send(listOf("fcm-token-me"), match { it.body.contains("수락") && it.data["kind"] == "friend_accepted" }) }

        // 토큰 삭제 후에는 푸시가 가지 않는다(다른 사람 토큰은 못 지운다).
        mockMvc.delete("/api/v1/push-tokens/fcm-token-me") { bearer(friend) }.andExpect { status { isNoContent() } }
        mockMvc.delete("/api/v1/push-tokens/fcm-token-me") { bearer(me) }.andExpect { status { isNoContent() } }
        postJson(
            friend,
            "/api/v1/prayers",
            """{"title":"x","category":"personal","visibility":"friends"}""",
        ).andExpect { status { isCreated() } }
        verify(exactly = 1) { pushSender.send(any(), any()) }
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

    private fun request(from: Person, handle: String): String =
        JsonPath.read(
            postJson(from, "/api/v1/friends/requests", """{"handle":"$handle"}""")
                .andExpect { status { isCreated() } }
                .andReturn()
                .response.contentAsString,
            "$.id",
        )

    private fun befriend(a: Person, b: Person) {
        val id = request(a, b.handle)
        mockMvc.post("/api/v1/friends/requests/$id/accept") { bearer(b) }.andExpect { status { isOk() } }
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
