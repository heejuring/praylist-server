/*
 * 파일 목적: 사진·영상 첨부의 두 단계 업로드(티켓 → PUT → complete)와 검사 규칙(타입·크기·개수·권한)을
 * local 저장소 모드로 끝까지 확인하는 통합 테스트. 파일은 임시 폴더에 쓰고 테스트가 끝나면 지워진다.
 */
package com.praylist.server.media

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
import org.springframework.test.context.DynamicPropertyRegistry
import org.springframework.test.context.DynamicPropertySource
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
import java.net.URI
import java.nio.file.Files
import java.nio.file.Path

@SpringBootTest
@AutoConfigureMockMvc
@Testcontainers
class MediaApiTest {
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
    fun `티켓을 받아 파일을 올리고 완료하면 기도제목 응답에 미디어가 실리고, 다운로드 URL 로 받을 수 있다`() {
        val prayerId = id(create(me, """{"title":"사진 있는 기도","category":"personal"}"""))
        val bytes = "fake-jpeg-bytes".toByteArray()
        val ticket = ticket(me, prayerId, """{"kind":"image","contentType":"image/jpeg","sizeBytes":${bytes.size}}""")
        val mediaId = JsonPath.read<String>(ticket, "$.mediaId")
        val uploadUrl = URI.create(JsonPath.read<String>(ticket, "$.uploadUrl"))
        assertThat(uploadUrl.path).isEqualTo("/api/v1/media/upload/$mediaId")

        // 완료를 먼저 부르면 파일이 없어 409.
        mockMvc.post("/api/v1/prayers/$prayerId/media/$mediaId/complete") { bearer(me) }.andExpect { status { isConflict() } }

        upload(uploadUrl, "image/jpeg", bytes).andExpect { status { isNoContent() } }
        val completed =
            mockMvc
                .post("/api/v1/prayers/$prayerId/media/$mediaId/complete") { bearer(me) }
                .andExpect { status { isOk() } }
                .andReturn()
                .response.contentAsString
        val url = URI.create(JsonPath.read<String>(completed, "$.url"))
        assertThat(url.path).startsWith("/media/")

        val detail =
            mockMvc
                .get("/api/v1/prayers/$prayerId") { bearer(me) }
                .andReturn()
                .response.contentAsString
        assertThat(JsonPath.read<List<String>>(detail, "$.media[*].kind")).containsExactly("image")
        assertThat(JsonPath.read<Int>(detail, "$.media[0].sizeBytes")).isEqualTo(bytes.size)

        // 파일이 디스크에 그대로 있고, 공개 경로로 내려받을 수 있다(정적 리소스 핸들러).
        assertThat(Files.readAllBytes(mediaDir.resolve(url.path.removePrefix("/media/")))).isEqualTo(bytes)
        mockMvc.get(url.path).andExpect {
            status { isOk() }
            content { bytes(bytes) }
        }

        // 삭제하면 응답에서 빠지고 파일도 사라진다.
        mockMvc.delete("/api/v1/prayers/$prayerId/media/$mediaId") { bearer(me) }.andExpect { status { isNoContent() } }
        val after =
            mockMvc
                .get("/api/v1/prayers/$prayerId") { bearer(me) }
                .andReturn()
                .response.contentAsString
        assertThat(JsonPath.read<List<Any>>(after, "$.media")).isEmpty()
        assertThat(Files.exists(mediaDir.resolve(url.path.removePrefix("/media/")))).isFalse()
    }

    @Test
    fun `업로드 주소의 서명이 다르거나 본문이 티켓과 다르면 거절한다`() {
        val prayerId = id(create(me, """{"title":"검사","category":"personal"}"""))
        val ticket = ticket(me, prayerId, """{"kind":"image","contentType":"image/png","sizeBytes":5}""")
        val uploadUrl = URI.create(JsonPath.read<String>(ticket, "$.uploadUrl"))

        // 서명 변조 → 403
        val tampered = URI.create(uploadUrl.toString().replace(Regex("sig=[0-9a-f]+"), "sig=deadbeef"))
        upload(tampered, "image/png", "12345".toByteArray()).andExpect { status { isForbidden() } }
        // 크기가 다른 본문 → 서명 불일치(403). 크기는 서명에 포함돼 있다.
        upload(uploadUrl, "image/png", "1234567".toByteArray()).andExpect { status { isForbidden() } }
        // 올바른 업로드 뒤에는 pending 이 아니라 같은 주소를 다시 써도 404
        upload(uploadUrl, "image/png", "12345".toByteArray()).andExpect { status { isNoContent() } }
        upload(uploadUrl, "image/png", "12345".toByteArray()).andExpect { status { isNotFound() } }
    }

    @Test
    fun `기도제목을 삭제하면 사진 파일도 함께 지워진다`() {
        val prayerId = id(create(me, """{"title":"지울 기도","category":"personal"}"""))
        val bytes = "png".toByteArray()
        val ticket = ticket(me, prayerId, """{"kind":"image","contentType":"image/png","sizeBytes":${bytes.size}}""")
        val mediaId = JsonPath.read<String>(ticket, "$.mediaId")
        upload(URI.create(JsonPath.read<String>(ticket, "$.uploadUrl")), "image/png", bytes).andExpect { status { isNoContent() } }
        val url = URI.create(JsonPath.read<String>(completeOf(prayerId, mediaId), "$.url"))
        val file = mediaDir.resolve(url.path.removePrefix("/media/"))
        assertThat(Files.exists(file)).isTrue()

        mockMvc.delete("/api/v1/prayers/$prayerId") { bearer(me) }.andExpect { status { isNoContent() } }

        assertThat(Files.exists(file)).isFalse()
    }

    @Test
    fun `타입 불일치·크기 초과·개수 초과는 400, 남의 기도제목은 404`() {
        val prayerId = id(create(me, """{"title":"규칙","category":"personal"}"""))
        postJson(me, "/api/v1/prayers/$prayerId/media", """{"kind":"image","contentType":"video/mp4","sizeBytes":10}""")
            .andExpect { status { isBadRequest() } }
        // 접두어는 image/ 지만 브라우저가 스크립트를 실행할 수 있는 SVG 는 허용 목록에 없다.
        postJson(me, "/api/v1/prayers/$prayerId/media", """{"kind":"image","contentType":"image/svg+xml","sizeBytes":10}""")
            .andExpect { status { isBadRequest() } }
        postJson(me, "/api/v1/prayers/$prayerId/media", """{"kind":"image","contentType":"image/jpeg","sizeBytes":${11L * 1024 * 1024}}""")
            .andExpect { status { isBadRequest() } }
        postJson(me, "/api/v1/prayers/$prayerId/media", """{"kind":"video","contentType":"video/mp4","sizeBytes":${11L * 1024 * 1024}}""")
            .andExpect { status { isCreated() } } // 영상은 100MB 까지
        repeat(3) { ticket(me, prayerId, """{"kind":"image","contentType":"image/jpeg","sizeBytes":1}""") }
        postJson(me, "/api/v1/prayers/$prayerId/media", """{"kind":"image","contentType":"image/jpeg","sizeBytes":1}""")
            .andExpect { status { isBadRequest() } } // 5번째
        postJson(friend, "/api/v1/prayers/$prayerId/media", """{"kind":"image","contentType":"image/jpeg","sizeBytes":1}""")
            .andExpect { status { isNotFound() } }
    }

    private fun completeOf(prayerId: String, mediaId: String): String =
        mockMvc
            .post("/api/v1/prayers/$prayerId/media/$mediaId/complete") { bearer(me) }
            .andExpect { status { isOk() } }
            .andReturn()
            .response.contentAsString

    private fun ticket(token: String, prayerId: String, body: String): String =
        postJson(token, "/api/v1/prayers/$prayerId/media", body)
            .andExpect { status { isCreated() } }
            .andReturn()
            .response.contentAsString

    private fun upload(url: URI, type: String, bytes: ByteArray): ResultActionsDsl =
        mockMvc.put(url.path + "?" + url.query) {
            contentType = MediaType.parseMediaType(type)
            content = bytes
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

        /** 업로드 파일을 둘 임시 폴더. */
        private val mediaDir: Path = Files.createTempDirectory("praylist-media-test")

        /** 저장소를 임시 폴더로 돌린다. */
        @JvmStatic
        @DynamicPropertySource
        fun mediaProps(registry: DynamicPropertyRegistry) {
            registry.add("praylist.media.local.dir") { mediaDir.toString() }
        }
    }
}
