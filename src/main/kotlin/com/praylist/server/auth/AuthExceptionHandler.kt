/*
 * 파일 목적: 인증 실패 예외를 HTTP 401 응답으로 바꾼다.
 *
 * 이 파일이 존재하는 이유:
 *  - 서비스 계층은 HTTP를 모르고 예외만 던진다. 예외 → 상태 코드 변환을 한곳에 모아 컨트롤러를 단순하게 둔다.
 *  - 401의 의미를 앱과 약속한다: 로그인 API의 401은 "소셜 로그인을 다시 시도", 재발급 API의 401은 "로그인 화면으로".
 */
package com.praylist.server.auth

import org.slf4j.LoggerFactory
import org.springframework.http.HttpStatus
import org.springframework.http.ProblemDetail
import org.springframework.web.bind.annotation.ExceptionHandler
import org.springframework.web.bind.annotation.RestControllerAdvice

/** 인증 관련 예외 처리기. 응답 본문은 RFC 9457 ProblemDetail 형식이다. */
@RestControllerAdvice
class AuthExceptionHandler {
    private val log = LoggerFactory.getLogger(javaClass)

    /**
     * 소셜 ID 토큰 검증 실패.
     *
     * @param e 검증 실패 원인. 원인은 로그에만 남기고 응답에는 넣지 않는다(공격자에게 힌트를 주지 않기 위해).
     * @return 401 응답.
     */
    @ExceptionHandler(InvalidSocialTokenException::class)
    fun handleInvalidSocialToken(e: InvalidSocialTokenException): ProblemDetail {
        log.info("소셜 로그인 거절: {} ({})", e.message, e.cause?.message)
        return ProblemDetail.forStatusAndDetail(HttpStatus.UNAUTHORIZED, "소셜 로그인 토큰이 유효하지 않습니다.")
    }

    /**
     * refresh 토큰 재발급 실패.
     *
     * @param e 실패 예외.
     * @return 401 응답.
     */
    @ExceptionHandler(InvalidRefreshTokenException::class)
    fun handleInvalidRefreshToken(e: InvalidRefreshTokenException): ProblemDetail {
        log.debug("재발급 거절: {}", e.message)
        return ProblemDetail.forStatusAndDetail(HttpStatus.UNAUTHORIZED, "다시 로그인해 주세요.")
    }
}
