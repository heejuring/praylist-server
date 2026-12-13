/*
 * 파일 목적: 인증된 요청에서 "지금 누구인가"를 꺼내는 작은 도우미.
 *
 * 이 파일이 존재하는 이유:
 *  - Spring Security가 검증한 JWT의 subject 가 곧 users.id(UUID)다. 컨트롤러마다 UUID.fromString(jwt.subject)를
 *    반복하지 않도록 확장 함수로 둔다. 토큰 형식이 바뀌면 이 파일만 고치면 된다.
 */
package com.praylist.server.auth

import org.springframework.security.oauth2.jwt.Jwt
import java.util.UUID

/**
 * @receiver Spring Security가 `Authorization: Bearer` 헤더에서 검증해 넣어 준 access 토큰.
 * @return 토큰 주인의 users.id.
 */
fun Jwt.userId(): UUID = UUID.fromString(subject)
