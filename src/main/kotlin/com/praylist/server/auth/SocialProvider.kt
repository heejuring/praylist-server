/*
 * 파일 목적: 프레이리스트가 지원하는 소셜 로그인 회사 목록과, 각 회사 ID 토큰의 검증 기준(발급자·공개키 주소)을 정의한다.
 *
 * 이 파일이 존재하는 이유:
 *  - URL(`/auth/google`)과 토큰 검증이 같은 목록을 써야 어긋나지 않는다.
 *  - v1은 구글만 지원한다(기획서 02 "로그인"). 카카오 로그인은 v2 후보이며 추가할 때 여기에 한 줄을 넣는다.
 */
package com.praylist.server.auth

/**
 * 소셜 로그인 회사.
 *
 * @property pathValue URL에 쓰는 소문자 이름.
 * @property issuers ID 토큰의 `iss`로 허용하는 값. 구글은 역사적인 이유로 두 형태를 모두 쓴다.
 * @property jwkSetUri ID 토큰 서명을 검증할 공개키 목록(JWKS) 주소. 키는 주기적으로 바뀌므로 Nimbus가 캐시하며 받아 온다.
 */
enum class SocialProvider(
    val pathValue: String,
    val issuers: Set<String>,
    val jwkSetUri: String,
) {
    /** 구글. 안드로이드 Credential Manager로 받은 ID 토큰을 검증한다. */
    GOOGLE(
        pathValue = "google",
        issuers = setOf("https://accounts.google.com", "accounts.google.com"),
        jwkSetUri = "https://www.googleapis.com/oauth2/v3/certs",
    ),
    ;

    /** URL 경로 값으로 회사를 찾는 도우미. */
    companion object {
        /**
         * @param value URL의 `{provider}` 부분. 대소문자를 구분하지 않는다.
         * @return 일치하는 회사. 지원하지 않는 이름이면 null.
         */
        fun fromPath(value: String): SocialProvider? = entries.firstOrNull { it.pathValue.equals(value, ignoreCase = true) }
    }
}
