/*
 * 파일 목적: JWT 서명 키가 비었거나 짧으면(운영에서 JWT_SECRET을 빠뜨린 경우) 서버 설정이 거부되는지 확인한다.
 */
package com.praylist.server.auth

import org.assertj.core.api.Assertions.assertThatThrownBy
import org.junit.jupiter.api.Test
import java.time.Duration

class AuthPropertiesTest {
    @Test
    fun `채워지지 않은 자리표시자나 32바이트보다 짧은 키는 거부한다`() {
        assertThatThrownBy { properties("\${JWT_SECRET}") }.isInstanceOf(IllegalArgumentException::class.java)
        assertThatThrownBy { properties("a".repeat(31)) }.isInstanceOf(IllegalArgumentException::class.java)
        properties("a".repeat(32))
    }

    private fun properties(secret: String) =
        AuthProperties(
            jwtSecret = secret,
            accessTokenTtl = Duration.ofMinutes(30),
            refreshTokenTtl = Duration.ofDays(30),
            google = AuthProperties.Google("g"),
        )
}
