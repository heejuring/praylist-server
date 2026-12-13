/*
 * 파일 목적: 로그인 → 보호 API 호출 → 토큰 재발급 → 탈퇴의 전체 흐름을 실제 PostgreSQL 위에서 확인하는 통합 테스트.
 *
 * 구글 ID 토큰 검증기만 목(MockK)으로 바꾼다. 검증 규칙 자체는 SocialIdTokenVerifierTest가 따로 확인하고,
 * 여기서는 "검증이 통과했을 때/실패했을 때 서버가 올바르게 가입·발급·거절하는지"에 집중한다.
 */
package com.praylist.server.auth

import com.jayway.jsonpath.JsonPath
import com.ninjasquad.springmockk.MockkBean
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
import org.springframework.test.web.servlet.get
import org.springframework.test.web.servlet.patch
import org.springframework.test.web.servlet.post
import org.testcontainers.containers.PostgreSQLContainer
import org.testcontainers.junit.jupiter.Container
import org.testcontainers.junit.jupiter.Testcontainers

@SpringBootTest
@AutoConfigureMockMvc
@Testcontainers
class AuthFlowTest {
    @Autowired
    private lateinit var mockMvc: MockMvc

    @Autowired
    private lateinit var userRepository: UserRepository

    @MockkBean
    private lateinit var verifier: SocialIdTokenVerifier

    @Test
    fun `처음 로그인하면 이메일 앞부분으로 아이디가 만들어지고, 다시 로그인하면 같은 사용자다`() {
        stub("first", sub = "google-1", email = "Jin.Sung@gmail.com", name = "진성")
        stub("second", sub = "google-1", email = "Jin.Sung@gmail.com", name = "진성2")

        val first = login("first")
        val second = login("second")

        assertThat(JsonPath.read<String>(first, "$.user.handle")).isEqualTo("jinsung")
        assertThat(JsonPath.read<String>(second, "$.user.id")).isEqualTo(JsonPath.read<String>(first, "$.user.id"))
        // 닉네임은 사용자가 앱에서 고칠 수 있으므로 재로그인 때 구글 이름으로 덮어쓰지 않는다.
        assertThat(JsonPath.read<String>(second, "$.user.displayName")).isEqualTo("진성")
    }

    @Test
    fun `같은 이메일 앞부분의 다른 계정은 숫자 꼬리가 붙은 아이디를 받는다`() {
        stub("a", sub = "dup-1", email = "same@a.com")
        stub("b", sub = "dup-2", email = "same@b.com")

        login("a")
        val second = login("b")

        assertThat(JsonPath.read<String>(second, "$.user.handle")).isEqualTo("same1")
    }

    @Test
    fun `이메일이 없거나 너무 짧으면 user_ 로 시작하는 아이디를 만든다`() {
        stub("noemail", sub = "noemail-1", email = null)
        stub("short", sub = "short-1", email = "ab@x.com")

        assertThat(JsonPath.read<String>(login("noemail"), "$.user.handle")).startsWith("user_")
        assertThat(JsonPath.read<String>(login("short"), "$.user.handle")).startsWith("user_")
    }

    @Test
    fun `발급받은 access 토큰으로 보호 경로의 인증을 통과하고, 틀린 토큰은 401이다`() {
        stub("ok", sub = "google-ok")
        val accessToken = JsonPath.read<String>(login("ok"), "$.accessToken")

        mockMvc.get("/api/v1/me") { header("Authorization", "Bearer $accessToken") }.andExpect { status { isOk() } }
        mockMvc.get("/api/v1/me") { header("Authorization", "Bearer not-a-real-token") }.andExpect { status { isUnauthorized() } }
    }

    @Test
    fun `refresh 토큰은 한 번 쓰면 교체되고, 이전 토큰을 다시 쓰면 401이다`() {
        stub("r", sub = "google-r")
        val oldRefresh = JsonPath.read<String>(login("r"), "$.refreshToken")

        val refreshed =
            refresh(oldRefresh)
                .andExpect { status { isOk() } }
                .andReturn()
                .response.contentAsString
        val newRefresh = JsonPath.read<String>(refreshed, "$.refreshToken")

        assertThat(newRefresh).isNotEqualTo(oldRefresh)
        refresh(oldRefresh).andExpect { status { isUnauthorized() } }
        refresh(newRefresh).andExpect { status { isOk() } }
    }

    @Test
    fun `발급한 적 없는 refresh 토큰은 401, 위조된 ID 토큰은 401, 모르는 회사는 404, 빈 토큰은 400이다`() {
        every { verifier.verify(SocialProvider.GOOGLE, "forged") } throws InvalidSocialTokenException("forged")

        refresh("made-up-token").andExpect { status { isUnauthorized() } }
        postJson("/api/v1/auth/google", """{"idToken":"forged"}""").andExpect { status { isUnauthorized() } }
        postJson("/api/v1/auth/kakao", """{"idToken":"x"}""").andExpect { status { isNotFound() } }
        postJson("/api/v1/auth/google", """{"idToken":""}""").andExpect { status { isBadRequest() } }
    }

    @Test
    fun `프로필을 수정할 수 있고, 남이 쓰는 아이디로 바꾸면 409, 형식이 틀리면 400이다`() {
        stub("p1", sub = "profile-1", email = "profile1@x.com")
        stub("p2", sub = "profile-2", email = "profile2@x.com")
        val token1 = JsonPath.read<String>(login("p1"), "$.accessToken")
        login("p2")

        val updated =
            mockMvc
                .patch("/api/v1/me") {
                    header("Authorization", "Bearer $token1")
                    contentType = MediaType.APPLICATION_JSON
                    content = """{"handle":"pray_jin","displayName":"진성 ","reminderTime":"07:30"}"""
                }.andExpect { status { isOk() } }
                .andReturn()
                .response.contentAsString
        assertThat(JsonPath.read<String>(updated, "$.handle")).isEqualTo("pray_jin")
        assertThat(JsonPath.read<String>(updated, "$.displayName")).isEqualTo("진성")
        assertThat(JsonPath.read<String>(updated, "$.reminderTime")).isEqualTo("07:30:00")

        mockMvc
            .patch("/api/v1/me") {
                header("Authorization", "Bearer $token1")
                contentType = MediaType.APPLICATION_JSON
                content = """{"handle":"profile2"}"""
            }.andExpect { status { isConflict() } }
        mockMvc
            .patch("/api/v1/me") {
                header("Authorization", "Bearer $token1")
                contentType = MediaType.APPLICATION_JSON
                content = """{"handle":"Bad Handle!"}"""
            }.andExpect { status { isBadRequest() } }
    }

    @Test
    fun `탈퇴하면 deleted_at 이 채워지고 refresh 토큰을 더는 쓸 수 없으며, 다시 로그인하면 되살아난다`() {
        stub("bye", sub = "google-bye", email = "bye@x.com")
        val tokens = login("bye")
        val access = JsonPath.read<String>(tokens, "$.accessToken")

        mockMvc.delete("/api/v1/me") { header("Authorization", "Bearer $access") }.andExpect { status { isNoContent() } }

        assertThat(userRepository.findByGoogleSub("google-bye")?.deletedAt).isNotNull()
        refresh(JsonPath.read(tokens, "$.refreshToken")).andExpect { status { isUnauthorized() } }

        login("bye")
        assertThat(userRepository.findByGoogleSub("google-bye")?.deletedAt).isNull()
    }

    private fun stub(idToken: String, sub: String, email: String? = "$sub@example.com", name: String? = "이름") {
        every { verifier.verify(SocialProvider.GOOGLE, idToken) } returns
            SocialIdentity(SocialProvider.GOOGLE, sub, email, name, null)
    }

    private fun login(idToken: String): String =
        postJson("/api/v1/auth/google", """{"idToken":"$idToken"}""")
            .andExpect { status { isOk() } }
            .andReturn()
            .response
            .contentAsString

    private fun refresh(refreshToken: String) = postJson("/api/v1/auth/refresh", """{"refreshToken":"$refreshToken"}""")

    private fun postJson(path: String, body: String) =
        mockMvc.post(path) {
            contentType = MediaType.APPLICATION_JSON
            content = body
        }

    companion object {
        /** 테스트용 PostgreSQL. PraylistServerApplicationTests와 같은 이미지를 쓴다. */
        @Container
        @ServiceConnection
        @JvmStatic
        val postgres = PostgreSQLContainer("postgres:16-alpine")
    }
}
