/*
 * 파일 목적: 기도제목 API 전체(작성·목록·상세·수정·삭제·체크·응답)와 권한 규칙(남의 것은 404)을
 * 실제 PostgreSQL 위에서 확인하는 통합 테스트. (기획서 04 플로우 A, 06 권한 검사)
 */
package com.praylist.server.prayer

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
import org.springframework.test.web.servlet.patch
import org.springframework.test.web.servlet.post
import org.springframework.test.web.servlet.put
import org.testcontainers.containers.PostgreSQLContainer
import org.testcontainers.junit.jupiter.Container
import org.testcontainers.junit.jupiter.Testcontainers

@SpringBootTest
@AutoConfigureMockMvc
@Testcontainers
class PrayerApiTest {
    @Autowired
    private lateinit var mockMvc: MockMvc

    @MockkBean
    private lateinit var verifier: SocialIdTokenVerifier

    private lateinit var me: String
    private lateinit var friend: String

    @BeforeEach
    fun login() {
        every { verifier.verify(SocialProvider.GOOGLE, "me") } returns SocialIdentity(SocialProvider.GOOGLE, "me", "me@x.com", "나", null)
        every { verifier.verify(SocialProvider.GOOGLE, "friend") } returns
            SocialIdentity(SocialProvider.GOOGLE, "friend", "friend@x.com", "친구", null)
        me = accessToken("me")
        friend = accessToken("friend")
    }

    @Test
    fun `작성하면 비공개·기도 중 상태로 만들어지고 홈 목록에 고정 먼저 최신순으로 나온다`() {
        val first = create(me, """{"title":"정처기 최종 합격","category":"personal"}""")
        val second = create(me, """{"title":"엄마 수술 회복","content":" 재활 잘 되도록 ","category":"intercession","visibility":"friends"}""")
        assertThat(JsonPath.read<String>(first, "$.visibility")).isEqualTo("private")
        assertThat(JsonPath.read<String>(first, "$.status")).isEqualTo("praying")
        assertThat(JsonPath.read<String>(second, "$.content")).isEqualTo("재활 잘 되도록")

        // 첫 번째를 고정하면 최신순보다 앞에 온다.
        patchJson(me, "/api/v1/prayers/${id(first)}", """{"isPinned":true}""").andExpect { status { isOk() } }

        val list =
            mockMvc
                .get("/api/v1/prayers") { bearer(me) }
                .andExpect { status { isOk() } }
                .andReturn()
                .response.contentAsString
        // 같은 사용자로 다른 테스트가 만든 기도제목이 뒤에 더 있을 수 있으므로 앞 두 개의 순서만 본다.
        assertThat(JsonPath.read<List<String>>(list, "$[*].title")).startsWith("정처기 최종 합격", "엄마 수술 회복")
        assertThat(JsonPath.read<Boolean>(list, "$[0].isPinned")).isTrue()
    }

    @Test
    fun `체크는 날짜별 1회이고, 오늘·이번 주·전체 집계가 응답에 실린다`() {
        val prayerId = id(create(me, """{"title":"큐티 습관","category":"personal"}"""))

        // 2026-12-14(월)이 "오늘". 같은 날 두 번 체크해도 1건, 지난주 체크는 이번 주 집계에서 빠진다.
        mockMvc.put("/api/v1/prayers/$prayerId/checks/2026-12-14") { bearer(me) }.andExpect { status { isNoContent() } }
        mockMvc.put("/api/v1/prayers/$prayerId/checks/2026-12-14") { bearer(me) }.andExpect { status { isNoContent() } }
        mockMvc.put("/api/v1/prayers/$prayerId/checks/2026-12-10") { bearer(me) }.andExpect { status { isNoContent() } }

        val detail =
            mockMvc
                .get("/api/v1/prayers/$prayerId?date=2026-12-14") { bearer(me) }
                .andExpect { status { isOk() } }
                .andReturn()
                .response.contentAsString
        assertThat(JsonPath.read<Boolean>(detail, "$.checkedToday")).isTrue()
        assertThat(JsonPath.read<Int>(detail, "$.weekCheckCount")).isEqualTo(1)
        assertThat(JsonPath.read<Int>(detail, "$.totalCheckCount")).isEqualTo(2)

        // 체크 취소 후에는 오늘 체크가 사라진다.
        mockMvc.delete("/api/v1/prayers/$prayerId/checks/2026-12-14") { bearer(me) }.andExpect { status { isNoContent() } }
        val after =
            mockMvc
                .get("/api/v1/prayers/$prayerId?date=2026-12-14") { bearer(me) }
                .andReturn()
                .response.contentAsString
        assertThat(JsonPath.read<Boolean>(after, "$.checkedToday")).isFalse()
        assertThat(JsonPath.read<Int>(after, "$.totalCheckCount")).isEqualTo(1)
    }

    @Test
    fun `응답 처리하면 홈에서 사라지고 보관함(answered)에 응답 기록과 함께 나온다`() {
        val prayerId = id(create(me, """{"title":"새 직장","category":"personal"}"""))

        val answered =
            mockMvc
                .post("/api/v1/prayers/$prayerId/answer") {
                    bearer(me)
                    contentType = MediaType.APPLICATION_JSON
                    content = """{"answerNote":"첫 출근날 팀장님이 먼저 챙겨주셨어요"}"""
                }.andExpect { status { isOk() } }
                .andReturn()
                .response.contentAsString
        assertThat(JsonPath.read<String>(answered, "$.status")).isEqualTo("answered")
        assertThat(JsonPath.read<String>(answered, "$.answeredAt")).isNotBlank()

        val home =
            mockMvc
                .get("/api/v1/prayers") { bearer(me) }
                .andReturn()
                .response.contentAsString
        val archive =
            mockMvc
                .get("/api/v1/prayers?status=answered") { bearer(me) }
                .andReturn()
                .response.contentAsString
        assertThat(JsonPath.read<List<String>>(home, "$[*].id")).doesNotContain(prayerId)
        assertThat(JsonPath.read<List<String>>(archive, "$[*].id")).containsExactly(prayerId)
        assertThat(JsonPath.read<String>(archive, "$[0].answerNote")).contains("팀장님")
    }

    @Test
    fun `친구가 아닌 남의 기도제목은 비공개든 친구 공개든 404 이고, 수정·체크·삭제도 404 다`() {
        val privateId = id(create(friend, """{"title":"비밀","category":"personal"}"""))
        val friendsId = id(create(friend, """{"title":"친구 공개","category":"personal","visibility":"friends"}"""))

        for (target in listOf(privateId, friendsId)) {
            mockMvc.get("/api/v1/prayers/$target") { bearer(me) }.andExpect { status { isNotFound() } }
            patchJson(me, "/api/v1/prayers/$target", """{"title":"해킹"}""").andExpect { status { isNotFound() } }
            mockMvc.put("/api/v1/prayers/$target/checks/2026-12-14") { bearer(me) }.andExpect { status { isNotFound() } }
            mockMvc.delete("/api/v1/prayers/$target") { bearer(me) }.andExpect { status { isNotFound() } }
        }
        // 남의 목록에도 당연히 섞이지 않는다.
        val myList =
            mockMvc
                .get("/api/v1/prayers") { bearer(me) }
                .andReturn()
                .response.contentAsString
        assertThat(JsonPath.read<List<String>>(myList, "$[*].id")).doesNotContain(privateId, friendsId)
    }

    @Test
    fun `삭제하면 목록·상세에서 사라지고, 다시 삭제해도 204 다`() {
        val prayerId = id(create(me, """{"title":"지울 것","category":"personal"}"""))

        mockMvc.delete("/api/v1/prayers/$prayerId") { bearer(me) }.andExpect { status { isNoContent() } }
        mockMvc.get("/api/v1/prayers/$prayerId") { bearer(me) }.andExpect { status { isNotFound() } }
        mockMvc.delete("/api/v1/prayers/$prayerId") { bearer(me) }.andExpect { status { isNoContent() } }
    }

    @Test
    fun `제목이 비었거나 분류가 틀리면 400, 토큰이 없으면 401 이다`() {
        postJson(me, "/api/v1/prayers", """{"title":"  ","category":"personal"}""").andExpect { status { isBadRequest() } }
        postJson(me, "/api/v1/prayers", """{"title":"x","category":"wrong"}""").andExpect { status { isBadRequest() } }
        mockMvc.get("/api/v1/prayers").andExpect { status { isUnauthorized() } }
        // 모르는 status 값은 500 이 아니라 400 이어야 한다(보안 감사에서 발견).
        mockMvc.get("/api/v1/prayers?status=foo") { bearer(me) }.andExpect { status { isBadRequest() } }
    }

    private fun create(token: String, body: String): String =
        postJson(token, "/api/v1/prayers", body)
            .andExpect { status { isCreated() } }
            .andReturn()
            .response.contentAsString

    private fun id(json: String): String = JsonPath.read(json, "$.id")

    private fun postJson(token: String, path: String, body: String): ResultActionsDsl =
        mockMvc.post(path) {
            bearer(token)
            contentType = MediaType.APPLICATION_JSON
            content = body
        }

    private fun patchJson(token: String, path: String, body: String): ResultActionsDsl =
        mockMvc.patch(path) {
            bearer(token)
            contentType = MediaType.APPLICATION_JSON
            content = body
        }

    private fun MockHttpServletRequestDsl.bearer(token: String) = header("Authorization", "Bearer $token")

    private fun accessToken(idToken: String): String {
        val body =
            mockMvc
                .post("/api/v1/auth/google") {
                    contentType = MediaType.APPLICATION_JSON
                    content = """{"idToken":"$idToken"}"""
                }.andExpect { status { isOk() } }
                .andReturn()
                .response.contentAsString
        return JsonPath.read(body, "$.accessToken")
    }

    companion object {
        /** 테스트용 PostgreSQL. */
        @Container
        @ServiceConnection
        @JvmStatic
        val postgres = PostgreSQLContainer("postgres:16-alpine")
    }
}
