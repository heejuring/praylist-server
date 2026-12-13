/*
 * 파일 목적: application.yml 의 `praylist.auth` 설정을 타입이 있는 객체로 읽는다.
 *
 * 이 파일이 존재하는 이유:
 *  - 토큰 수명·서명 키·구글 클라이언트 ID를 코드 곳곳에서 문자열 키로 읽으면 오타가 실행 중에야 드러난다.
 *    한 객체로 묶어 두면 기동 시점에 바인딩이 검증되고, 테스트에서도 값을 쉽게 바꿔 끼울 수 있다.
 *  - 기획서 07 "인증"(access 30분, refresh 30일, 서버가 Google ID 토큰을 직접 검증).
 *  - 진도카드 서버의 같은 파일에서 가져왔다(카카오 제거). 검증된 구조를 재사용한다.
 */
package com.praylist.server.auth

import org.springframework.boot.context.properties.ConfigurationProperties
import java.time.Duration

/**
 * 인증 관련 설정 묶음.
 *
 * @property jwtSecret 우리 access 토큰(HS256)의 서명 키. 32바이트 이상이어야 한다. 운영에서는 환경 변수로만 주입한다.
 * @property accessTokenTtl access 토큰 수명. 짧을수록 탈취 피해가 줄지만 재발급 요청이 늘어난다.
 * @property refreshTokenTtl refresh 토큰 수명. 이 기간 동안 앱을 열지 않으면 다시 로그인해야 한다.
 * @property google 구글 ID 토큰 검증 설정.
 */
@ConfigurationProperties("praylist.auth")
data class AuthProperties(
    val jwtSecret: String,
    val accessTokenTtl: Duration,
    val refreshTokenTtl: Duration,
    val google: Google,
) {
    init {
        // 운영에서 JWT_SECRET을 빠뜨리면 "${JWT_SECRET}" 자리표시자 글자 그대로가 키가 되어 누구나 토큰을 위조할 수 있다.
        // HS256은 32바이트 이상 키가 필요하므로 그보다 짧으면 서버를 아예 켜지 않는다(진도카드에서 실제로 확인된 위험).
        require(jwtSecret.toByteArray().size >= MIN_SECRET_BYTES) {
            "praylist.auth.jwt-secret(JWT_SECRET)이 비었거나 ${MIN_SECRET_BYTES}바이트보다 짧다"
        }
    }

    /** 검증 기준. */
    companion object {
        /** HS256 서명 키 최소 길이(256비트). */
        const val MIN_SECRET_BYTES = 32
    }

    /**
     * 구글 설정.
     *
     * @property clientId 구글 클라우드의 "웹 애플리케이션" OAuth 클라이언트 ID.
     *  앱이 로그인할 때 이 ID를 serverClientId로 보내므로, 구글 ID 토큰의 `aud`가 이 값이 된다.
     */
    data class Google(
        val clientId: String,
    )
}
