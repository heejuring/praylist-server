/*
 * 파일 목적: 댓글·차단·신고 API 통합 테스트. 친구 관계 위에서 댓글 공개 범위, 삭제 권한, 차단 뒤의 가시성, 신고 접수를 검증한다.
 */
package com.praylist.server.comment

import com.jayway.jsonpath.JsonPath
import com.ninjasquad.springmockk.MockkBean
import com.praylist.server.auth.SocialIdTokenVerifier
import com.praylist.server.auth.SocialIdentity
import com.praylist.server.auth.SocialProvider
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
import org.springframework.test.web.servlet.post
import org.testcontainers.containers.PostgreSQLContainer
import org.testcontainers.junit.jupiter.Container
import org.testcontainers.junit.jupiter.Testcontainers
import java.util.UUID

@SpringBootTest
@AutoConfigureMockMvc
@Testcontainers
class CommentAndSafetyApiTest {
    @Autowired
    private lateinit var mockMvc: MockMvc

    @MockkBean
    private lateinit var verifier: SocialIdTokenVerifier

    private lateinit var owner: Person
    private lateinit var friend: Person
    private lateinit var other: Person

    @BeforeEach
    fun signUp() {
        val run = UUID.randomUUID().toString().take(8)
        owner = person("owner_$run", "주인")
        friend = person("friend_$run", "친구")
        other = person("other_$run", "다른친구")
        befriend(owner, friend)
        befriend(owner, other)
    }

    @Test
    fun `댓글은 기도제목을 볼 수 있는 사람만 쓰고, 주인에게만 댓글은 주인과 작성자만 본다`() {
        val prayerId = createPrayer(owner, """{"title":"수술","category":"personal","visibility":"friends"}""")
        val stranger = person("stranger_${UUID.randomUUID().toString().take(6)}", "남")
        postJson(stranger, "/api/v1/prayers/$prayerId/comments", """{"body":"몰래"}""").andExpect { status { isNotFound() } }
        mockMvc.get("/api/v1/prayers/$prayerId/comments") { bearer(stranger) }.andExpect { status { isNotFound() } }

        postJson(friend, "/api/v1/prayers/$prayerId/comments", """{"body":"함께 기도해요"}""").andExpect {
            status { isCreated() }
            jsonPath("$.visibility") { value("everyone") }
            jsonPath("$.author.handle") { value(friend.handle) }
            jsonPath("$.mine") { value(true) }
        }
        postJson(friend, "/api/v1/prayers/$prayerId/comments", """{"body":"주인만 보세요","visibility":"owner_only"}""")
            .andExpect { status { isCreated() } }
        postJson(friend, "/api/v1/prayers/$prayerId/comments", """{"body":"   "}""").andExpect { status { isBadRequest() } }

        // 주인: 둘 다 보임(둘 다 지울 수 있음). 작성자: 둘 다 보임. 다른 친구: everyone 만.
        assertThat(bodies(owner, prayerId)).containsExactly("함께 기도해요", "주인만 보세요")
        assertThat(bodies(friend, prayerId)).containsExactly("함께 기도해요", "주인만 보세요")
        assertThat(bodies(other, prayerId)).containsExactly("함께 기도해요")
        val asOwner =
            mockMvc
                .get("/api/v1/prayers/$prayerId/comments") { bearer(owner) }
                .andReturn()
                .response.contentAsString
        assertThat(JsonPath.read<List<Boolean>>(asOwner, "$[*].deletable")).containsOnly(true)
        assertThat(JsonPath.read<List<Boolean>>(asOwner, "$[*].mine")).containsOnly(false)
    }

    @Test
    fun `댓글은 작성자나 기도제목 주인만 지울 수 있고, 지우면 목록에서 사라진다`() {
        val prayerId = createPrayer(owner, """{"title":"취업","category":"personal","visibility":"friends"}""")
        val c1 = comment(friend, prayerId, "응원")
        val c2 = comment(friend, prayerId, "기도")

        mockMvc.delete("/api/v1/comments/$c1") { bearer(other) }.andExpect { status { isForbidden() } }
        mockMvc.delete("/api/v1/comments/$c1") { bearer(owner) }.andExpect { status { isNoContent() } }
        mockMvc.delete("/api/v1/comments/$c2") { bearer(friend) }.andExpect { status { isNoContent() } }
        mockMvc.delete("/api/v1/comments/$c2") { bearer(friend) }.andExpect { status { isNoContent() } }
        assertThat(bodies(owner, prayerId)).isEmpty()
    }

    @Test
    fun `차단하면 친구가 끊기고 서로의 기도제목·댓글·검색에서 사라지며, 해제해도 친구는 돌아오지 않는다`() {
        val prayerId = createPrayer(owner, """{"title":"공개 기도","category":"personal","visibility":"public"}""")
        comment(friend, prayerId, "나쁜 말")
        comment(other, prayerId, "좋은 말")

        // 주인이 friend 를 차단.
        postJson(owner, "/api/v1/blocks", """{"userId":"${friend.id}"}""").andExpect { status { isNoContent() } }
        postJson(owner, "/api/v1/blocks", """{"userId":"${friend.id}"}""").andExpect { status { isNoContent() } }
        postJson(owner, "/api/v1/blocks", """{"userId":"${owner.id}"}""").andExpect { status { isBadRequest() } }

        // 친구 목록에서 빠지고, 전체 공개여도 차단된 사람에게는 404, 댓글도 주인에게 안 보임.
        val friendsJson =
            mockMvc
                .get("/api/v1/friends") { bearer(owner) }
                .andReturn()
                .response.contentAsString
        assertThat(JsonPath.read<List<String>>(friendsJson, "$[*].user.handle")).containsExactly(other.handle)
        mockMvc.get("/api/v1/prayers/$prayerId") { bearer(friend) }.andExpect { status { isNotFound() } }
        assertThat(bodies(owner, prayerId)).containsExactly("좋은 말")
        // 검색: 내가 차단한 사람은 BLOCKED, 나를 차단한 사람은 404. 신청도 막힌다.
        search(owner, friend.handle).andExpect { jsonPath("$.relation") { value("BLOCKED") } }
        search(friend, owner.handle).andExpect { status { isNotFound() } }
        postJson(owner, "/api/v1/friends/requests", """{"handle":"${friend.handle}"}""").andExpect { status { isForbidden() } }
        postJson(friend, "/api/v1/friends/requests", """{"handle":"${owner.handle}"}""").andExpect { status { isNotFound() } }
        mockMvc.get("/api/v1/blocks") { bearer(owner) }.andExpect {
            jsonPath("$.length()") { value(1) }
            jsonPath("$[0].user.handle") { value(friend.handle) }
        }

        // 해제: 다시 보이지만 친구는 아니다.
        mockMvc.delete("/api/v1/blocks/${friend.id}") { bearer(owner) }.andExpect { status { isNoContent() } }
        mockMvc.get("/api/v1/prayers/$prayerId") { bearer(friend) }.andExpect { status { isOk() } }
        search(owner, friend.handle).andExpect { jsonPath("$.relation") { value("NONE") } }
        mockMvc.get("/api/v1/blocks") { bearer(owner) }.andExpect { jsonPath("$.length()") { value(0) } }
    }

    @Test
    fun `신고는 사유와 대상을 받아 접수(201)하고, 나 자신은 신고할 수 없다`() {
        val prayerId = createPrayer(owner, """{"title":"신고 대상","category":"personal","visibility":"friends"}""")
        val commentId = comment(friend, prayerId, "스팸")
        postJson(owner, "/api/v1/reports", """{"targetUserId":"${friend.id}","commentId":"$commentId","reason":"spam","detail":"광고예요"}""")
            .andExpect { status { isCreated() } }
        postJson(friend, "/api/v1/reports", """{"targetUserId":"${owner.id}","prayerId":"$prayerId","reason":"other"}""")
            .andExpect { status { isCreated() } }
        postJson(owner, "/api/v1/reports", """{"targetUserId":"${owner.id}","reason":"abuse"}""").andExpect { status { isBadRequest() } }
        postJson(
            owner,
            "/api/v1/reports",
            """{"targetUserId":"${friend.id}","reason":"nonsense"}""",
        ).andExpect { status { isBadRequest() } }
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

    private fun befriend(a: Person, b: Person) {
        val id: String =
            JsonPath.read(
                postJson(a, "/api/v1/friends/requests", """{"handle":"${b.handle}"}""")
                    .andExpect { status { isCreated() } }
                    .andReturn()
                    .response.contentAsString,
                "$.id",
            )
        mockMvc.post("/api/v1/friends/requests/$id/accept") { bearer(b) }.andExpect { status { isOk() } }
    }

    private fun search(who: Person, handle: String): ResultActionsDsl =
        mockMvc.get("/api/v1/users/search") {
            bearer(who)
            param("handle", handle)
        }

    private fun createPrayer(who: Person, body: String): String =
        JsonPath.read(
            postJson(who, "/api/v1/prayers", body)
                .andExpect { status { isCreated() } }
                .andReturn()
                .response.contentAsString,
            "$.id",
        )

    private fun comment(who: Person, prayerId: String, body: String): String =
        JsonPath.read(
            postJson(who, "/api/v1/prayers/$prayerId/comments", """{"body":"$body"}""")
                .andExpect { status { isCreated() } }
                .andReturn()
                .response.contentAsString,
            "$.id",
        )

    private fun bodies(who: Person, prayerId: String): List<String> =
        JsonPath.read(
            mockMvc
                .get("/api/v1/prayers/$prayerId/comments") { bearer(who) }
                .andReturn()
                .response.contentAsString,
            "$[*].body",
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
