/*
 * 파일 목적: 친구·피드·함께 기도하기 API 통합 테스트. 실제 PostgreSQL(Testcontainers) 위에서
 * 신청 → 수락 → 친구 공개 기도제목이 보임 → 함께 기도하기 → 친구 끊기의 전체 흐름을 검증한다.
 */
package com.praylist.server.friend

import com.jayway.jsonpath.JsonPath
import com.ninjasquad.springmockk.MockkBean
import com.praylist.server.auth.SocialIdTokenVerifier
import com.praylist.server.auth.SocialIdentity
import com.praylist.server.auth.SocialProvider
import io.mockk.every
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Assertions.assertEquals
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
import org.springframework.test.web.servlet.put
import org.testcontainers.containers.PostgreSQLContainer
import org.testcontainers.junit.jupiter.Container
import org.testcontainers.junit.jupiter.Testcontainers
import java.util.UUID

@SpringBootTest
@AutoConfigureMockMvc
@Testcontainers
class FriendApiTest {
    @Autowired
    private lateinit var mockMvc: MockMvc

    @MockkBean
    private lateinit var verifier: SocialIdTokenVerifier

    /** 테스트마다 새 사람 셋(me, friend, stranger). Google sub 를 매번 바꿔 다른 테스트와 섞이지 않게 한다. */
    private lateinit var me: Person
    private lateinit var friend: Person
    private lateinit var stranger: Person

    @BeforeEach
    fun signUp() {
        val run = UUID.randomUUID().toString().take(8)
        me = person("me_$run", "나")
        friend = person("friend_$run", "친구")
        stranger = person("stranger_$run", "모르는사람")
    }

    @Test
    fun `아이디 검색은 관계를 알려 주고, 신청하면 상대에게 incoming 으로 보이며, 수락하면 둘 다 친구 목록에 나온다`() {
        // 아무 관계 없음. @ 를 붙여도, 대문자로 써도 찾는다.
        search(me, "@${friend.handle.uppercase()}").andExpect {
            status { isOk() }
            jsonPath("$.user.handle") { value(friend.handle) }
            jsonPath("$.relation") { value("NONE") }
        }
        search(me, me.handle).andExpect { jsonPath("$.relation") { value("SELF") } }
        search(me, "no_such_person_zzz").andExpect { status { isNotFound() } }

        val requestId = request(me, friend.handle)
        search(me, friend.handle).andExpect { jsonPath("$.relation") { value("OUTGOING") } }
        search(friend, me.handle).andExpect {
            jsonPath("$.relation") { value("INCOMING") }
            jsonPath("$.requestId") { value(requestId) }
        }
        // 중복 신청은 409, 나 자신은 400.
        postJson(me, "/api/v1/friends/requests", """{"handle":"${friend.handle}"}""").andExpect { status { isConflict() } }
        postJson(me, "/api/v1/friends/requests", """{"handle":"${me.handle}"}""").andExpect { status { isBadRequest() } }

        // 대기 목록: 받은 쪽은 incoming=true, 보낸 쪽은 false.
        mockMvc.get("/api/v1/friends/requests") { bearer(friend) }.andExpect {
            jsonPath("$[0].id") { value(requestId) }
            jsonPath("$[0].incoming") { value(true) }
            jsonPath("$[0].user.handle") { value(me.handle) }
        }
        mockMvc.get("/api/v1/friends/requests") { bearer(me) }.andExpect { jsonPath("$[0].incoming") { value(false) } }

        // 신청한 쪽이 수락할 수는 없다. 모르는 사람도 못 한다.
        mockMvc.post("/api/v1/friends/requests/$requestId/accept") { bearer(me) }.andExpect { status { isNotFound() } }
        mockMvc.post("/api/v1/friends/requests/$requestId/accept") { bearer(stranger) }.andExpect { status { isNotFound() } }
        mockMvc.post("/api/v1/friends/requests/$requestId/accept") { bearer(friend) }.andExpect {
            status { isOk() }
            jsonPath("$.user.handle") { value(me.handle) }
        }

        for (p in listOf(me, friend)) {
            mockMvc.get("/api/v1/friends") { bearer(p) }.andExpect {
                jsonPath("$.length()") { value(1) }
                jsonPath("$[0].user.handle") { value(if (p === me) friend.handle else me.handle) }
            }
            mockMvc.get("/api/v1/friends/requests") { bearer(p) }.andExpect { jsonPath("$.length()") { value(0) } }
        }
        search(me, friend.handle).andExpect { jsonPath("$.relation") { value("FRIENDS") } }
        postJson(me, "/api/v1/friends/requests", """{"handle":"${friend.handle}"}""").andExpect { status { isConflict() } }
    }

    @Test
    fun `서로 동시에 신청하면 두 번째 신청이 곧바로 수락이 되고, 거절·취소는 행을 지운다`() {
        request(me, stranger.handle)
        // 반대 방향 신청 → 바로 친구.
        postJson(stranger, "/api/v1/friends/requests", """{"handle":"${me.handle}"}""").andExpect { status { isCreated() } }
        search(me, stranger.handle).andExpect { jsonPath("$.relation") { value("FRIENDS") } }

        // 거절: friend 가 me 에게 신청 → me 가 거절 → 관계 없음.
        val id = request(friend, me.handle)
        mockMvc.delete("/api/v1/friends/requests/$id") { bearer(me) }.andExpect { status { isNoContent() } }
        search(me, friend.handle).andExpect { jsonPath("$.relation") { value("NONE") } }
        // 취소: me 가 신청 → me 가 취소. 없는 ID 로 다시 지워도 204.
        val id2 = request(me, friend.handle)
        mockMvc.delete("/api/v1/friends/requests/$id2") { bearer(me) }.andExpect { status { isNoContent() } }
        mockMvc.delete("/api/v1/friends/requests/$id2") { bearer(me) }.andExpect { status { isNoContent() } }
        search(friend, me.handle).andExpect { jsonPath("$.relation") { value("NONE") } }
    }

    @Test
    fun `친구가 되면 친구 공개 기도제목이 상세·피드에 보이고, 비공개는 여전히 안 보이며, 모르는 사람 피드는 비어 있다`() {
        val friendsOnly = createPrayer(friend, """{"title":"친구 공개","category":"personal","visibility":"friends"}""")
        val secret = createPrayer(friend, """{"title":"비밀","category":"personal"}""")
        val public = createPrayer(friend, """{"title":"전체 공개","category":"intercession","visibility":"public"}""")

        mockMvc.get("/api/v1/prayers/$friendsOnly") { bearer(me) }.andExpect { status { isNotFound() } }
        mockMvc.get("/api/v1/feed") { bearer(me) }.andExpect { jsonPath("$.length()") { value(0) } }

        befriend(me, friend)

        mockMvc.get("/api/v1/prayers/$friendsOnly") { bearer(me) }.andExpect {
            status { isOk() }
            jsonPath("$.title") { value("친구 공개") }
        }
        mockMvc.get("/api/v1/prayers/$secret") { bearer(me) }.andExpect { status { isNotFound() } }
        // 피드: 최신순(전체 공개가 나중에 만들어졌으니 먼저), 비밀은 빠진다. 주인 정보가 붙는다.
        val feed =
            mockMvc
                .get("/api/v1/feed") { bearer(me) }
                .andReturn()
                .response.contentAsString
        assertThat(JsonPath.read<List<String>>(feed, "$[*].prayer.id")).containsExactly(public, friendsOnly)
        assertThat(JsonPath.read<List<String>>(feed, "$[*].owner.handle")).containsOnly(friend.handle)
        assertThat(JsonPath.read<List<Boolean>>(feed, "$[*].coPraying")).containsOnly(false)
        // 친구 체크 집계는 내 것이 아니라 비어 있다. 친구가 봐도 내 피드엔 내 글이 없다.
        assertThat(JsonPath.read<List<Int>>(feed, "$[*].prayer.totalCheckCount")).containsOnly(0)
        mockMvc.get("/api/v1/feed") { bearer(stranger) }.andExpect { jsonPath("$.length()") { value(0) } }
        // 친구라도 남의 것을 수정·체크·삭제는 못 한다.
        mockMvc.put("/api/v1/prayers/$friendsOnly/checks/2026-12-14") { bearer(me) }.andExpect { status { isNotFound() } }
        mockMvc.delete("/api/v1/prayers/$friendsOnly") { bearer(me) }.andExpect { status { isNotFound() } }
    }

    @Test
    fun `함께 기도하기는 내 리스트에 중보·비공개 사본을 만들고 원본과 연결되며, 친구를 끊으면 연결만 끊긴다`() {
        val source = createPrayer(friend, """{"title":"수술 잘 되게","content":"내용","category":"personal","visibility":"friends"}""")
        // 친구가 아니면 못 본다 → 404.
        mockMvc.post("/api/v1/prayers/$source/co-pray") { bearer(me) }.andExpect { status { isNotFound() } }
        befriend(me, friend)

        val copyJson =
            mockMvc
                .post("/api/v1/prayers/$source/co-pray") { bearer(me) }
                .andExpect {
                    status { isCreated() }
                    jsonPath("$.title") { value("수술 잘 되게") }
                    jsonPath("$.content") { value("내용") }
                    jsonPath("$.category") { value("intercession") }
                    jsonPath("$.visibility") { value("private") }
                    jsonPath("$.source.prayerId") { value(source) }
                    jsonPath("$.source.ownerHandle") { value(friend.handle) }
                    jsonPath("$.source.status") { value("praying") }
                }.andReturn()
                .response.contentAsString
        val copyId: String = JsonPath.read(copyJson, "$.id")

        // 두 번은 409, 내 것은 400.
        mockMvc.post("/api/v1/prayers/$source/co-pray") { bearer(me) }.andExpect { status { isConflict() } }
        mockMvc.post("/api/v1/prayers/$copyId/co-pray") { bearer(me) }.andExpect { status { isBadRequest() } }

        // 내 홈 목록에 사본이 source 와 함께 나온다. 피드에는 coPraying=true. 원본 주인에게는 coPrayerCount=1.
        mockMvc.get("/api/v1/prayers") { bearer(me) }.andExpect {
            jsonPath("$[0].id") { value(copyId) }
            jsonPath("$[0].source.prayerId") { value(source) }
        }
        mockMvc.get("/api/v1/feed") { bearer(me) }.andExpect {
            jsonPath("$[0].coPraying") { value(true) }
            jsonPath("$[0].prayer.coPrayerCount") { value(1) }
        }
        mockMvc.get("/api/v1/prayers/$source") { bearer(friend) }.andExpect { jsonPath("$.coPrayerCount") { value(1) } }

        // 친구 프로필: 그 친구의 공개 기도제목만. 친구가 아닌 제3자에게는 404.
        mockMvc.get("/api/v1/users/${friend.id}/prayers") { bearer(me) }.andExpect {
            status { isOk() }
            jsonPath("$.length()") { value(1) }
            jsonPath("$[0].prayer.id") { value(source) }
            jsonPath("$[0].coPraying") { value(true) }
        }
        mockMvc.get("/api/v1/users/${me.id}/prayers") { bearer(friend) }.andExpect { status { isOk() } }
        mockMvc.get("/api/v1/users/${friend.id}/prayers") { bearer(stranger) }.andExpect { status { isNotFound() } }
        mockMvc.get("/api/v1/prayers/$copyId") { bearer(me) }.andExpect { jsonPath("$.source.ownerId") { value(friend.id) } }

        // 함께 기도하는 사람 목록: 원본 주인(친구)이 보면 [나]. 가져간 순간 원본 주인에게 co_pray 알림.
        mockMvc.get("/api/v1/prayers/$source/co-prayers") { bearer(friend) }.andExpect {
            status { isOk() }
            jsonPath("$.length()") { value(1) }
            jsonPath("$[0].handle") { value(me.handle) }
        }
        // 차단 관계인 사람은 목록에서 숨는다: stranger(friend 의 또 다른 친구)가 함께 기도한 뒤 나를 차단하면 내 목록에서 빠진다.
        befriend(stranger, friend)
        mockMvc.post("/api/v1/prayers/$source/co-pray") { bearer(stranger) }.andExpect { status { isCreated() } }
        mockMvc.get("/api/v1/prayers/$source/co-prayers") { bearer(me) }.andExpect { jsonPath("$.length()") { value(2) } }
        postJson(stranger, "/api/v1/blocks", """{"userId":"${me.id}"}""").andExpect { status { is2xxSuccessful() } }
        mockMvc.get("/api/v1/prayers/$source/co-prayers") { bearer(me) }.andExpect {
            jsonPath("$.length()") { value(1) }
            jsonPath("$[0].handle") { value(me.handle) }
        }
        mockMvc.get("/api/v1/prayers/$source/co-prayers") { bearer(friend) }.andExpect { jsonPath("$.length()") { value(2) } }
        mockMvc.delete("/api/v1/blocks/${me.id}") { bearer(stranger) }.andExpect { status { is2xxSuccessful() } }
        mockMvc.delete("/api/v1/prayers/$source/co-pray") { bearer(stranger) }.andExpect { status { isNoContent() } }
        mockMvc.delete("/api/v1/friends/${friend.id}") { bearer(stranger) }.andExpect { status { isNoContent() } }

        mockMvc.get("/api/v1/notifications") { bearer(friend) }.andExpect {
            jsonPath("$.items[0].kind") { value("co_pray") }
            jsonPath("$.items[0].prayerId") { value(source) }
            jsonPath("$.items[0].body") { value(org.hamcrest.Matchers.containsString("함께 기도하기 시작했어요")) }
        }

        // 사본은 내 것이라 체크·수정이 자유롭다. 원본은 그대로.
        mockMvc.put("/api/v1/prayers/$copyId/checks/2026-12-14") { bearer(me) }.andExpect { status { isNoContent() } }

        // 함께 기도 취소 → 사본이 지워지고(404), 피드 coPraying=false·count 0, 다시 함께 기도 가능. 한 번 더 취소는 404.
        mockMvc.delete("/api/v1/prayers/$source/co-pray") { bearer(me) }.andExpect { status { isNoContent() } }
        mockMvc.get("/api/v1/prayers/$copyId") { bearer(me) }.andExpect { status { isNotFound() } }
        mockMvc.get("/api/v1/feed") { bearer(me) }.andExpect {
            jsonPath("$[0].coPraying") { value(false) }
            jsonPath("$[0].prayer.coPrayerCount") { value(0) }
        }
        mockMvc.delete("/api/v1/prayers/$source/co-pray") { bearer(me) }.andExpect { status { isNotFound() } }
        // 취소했다 다시 눌러도 co_pray 알림은 하루 1개.
        val copyJson2 =
            mockMvc
                .post("/api/v1/prayers/$source/co-pray") { bearer(me) }
                .andExpect { status { isCreated() } }
                .andReturn()
                .response.contentAsString
        val copyId2: String = JsonPath.read(copyJson2, "$.id")
        val coPrayNotifs: List<String> =
            JsonPath.read(
                mockMvc
                    .get("/api/v1/notifications") { bearer(friend) }
                    .andReturn()
                    .response.contentAsString,
                "$.items[?(@.kind == 'co_pray' && @.actor.handle == '${me.handle}')].id",
            )
        assertEquals(1, coPrayNotifs.size)
        // 남의 원본에 내 사본이 없으면(원본 주인 본인도) 404.
        mockMvc.delete("/api/v1/prayers/$source/co-pray") { bearer(friend) }.andExpect { status { isNotFound() } }

        // 응답받은 기도제목은 함께 기도할 수 없다(400).
        val answered = createPrayer(friend, """{"title":"끝난 기도","category":"personal","visibility":"friends"}""")
        postJson(friend, "/api/v1/prayers/$answered/answer", """{"answerNote":"감사"}""").andExpect { status { isOk() } }
        mockMvc.post("/api/v1/prayers/$answered/co-pray") { bearer(me) }.andExpect { status { isBadRequest() } }

        // 친구 끊기 → 양쪽 친구 목록이 비고, 사본은 남지만 source 가 사라지고, 원본의 coPrayerCount 는 0.
        mockMvc.delete("/api/v1/friends/${friend.id}") { bearer(me) }.andExpect { status { isNoContent() } }
        mockMvc.get("/api/v1/friends") { bearer(friend) }.andExpect { jsonPath("$.length()") { value(0) } }
        mockMvc.get("/api/v1/prayers/$copyId2") { bearer(me) }.andExpect {
            status { isOk() }
            jsonPath("$.source") { doesNotExist() }
        }
        mockMvc.get("/api/v1/prayers/$source") { bearer(friend) }.andExpect { jsonPath("$.coPrayerCount") { value(0) } }
        mockMvc.get("/api/v1/prayers/$source") { bearer(me) }.andExpect { status { isNotFound() } }
    }

    // ----- 도우미 -----

    /** 로그인한 사람 한 명. */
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

    private fun search(who: Person, handle: String): ResultActionsDsl =
        mockMvc.get("/api/v1/users/search") {
            bearer(who)
            param("handle", handle)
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
