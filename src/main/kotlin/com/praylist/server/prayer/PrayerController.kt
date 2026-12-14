/*
 * 파일 목적: 기도제목 HTTP API. (기획서 02 기능 정의 "기도제목"·"응답", 화면 S2·S3·S4·S5·S8)
 *
 * 경로 설계:
 *  - GET    /api/v1/prayers?status=praying|answered&date=2026-12-14   목록(홈 / 보관함)
 *  - POST   /api/v1/prayers                                            작성
 *  - GET    /api/v1/prayers/{id}?date=                                  상세
 *  - PATCH  /api/v1/prayers/{id}                                        수정(고정 포함)
 *  - DELETE /api/v1/prayers/{id}                                        삭제(소프트)
 *  - POST   /api/v1/prayers/{id}/answer                                 응답 완료
 *  - PUT    /api/v1/prayers/{id}/checks/{date}                          오늘 기도했어요(멱등)
 *  - DELETE /api/v1/prayers/{id}/checks/{date}                          체크 취소
 *
 * `date` 는 앱이 기기 로컬 날짜를 보낸다. 자정 전후에 서버(UTC) 날짜와 어긋나는 혼란을 막기 위함이다.
 */
package com.praylist.server.prayer

import com.praylist.server.auth.userId
import com.praylist.server.friend.UserSummary
import io.swagger.v3.oas.annotations.Operation
import io.swagger.v3.oas.annotations.responses.ApiResponse
import io.swagger.v3.oas.annotations.tags.Tag
import jakarta.validation.Valid
import org.springframework.format.annotation.DateTimeFormat
import org.springframework.http.HttpStatus
import org.springframework.security.core.annotation.AuthenticationPrincipal
import org.springframework.security.oauth2.jwt.Jwt
import org.springframework.web.bind.annotation.DeleteMapping
import org.springframework.web.bind.annotation.GetMapping
import org.springframework.web.bind.annotation.PatchMapping
import org.springframework.web.bind.annotation.PathVariable
import org.springframework.web.bind.annotation.PostMapping
import org.springframework.web.bind.annotation.PutMapping
import org.springframework.web.bind.annotation.RequestBody
import org.springframework.web.bind.annotation.RequestMapping
import org.springframework.web.bind.annotation.RequestParam
import org.springframework.web.bind.annotation.ResponseStatus
import org.springframework.web.bind.annotation.RestController
import org.springframework.web.server.ResponseStatusException
import java.time.LocalDate
import java.util.UUID

/**
 * `/api/v1/prayers` 엔드포인트.
 *
 * @param service 업무 규칙.
 * @param coPrayService 함께 기도하는 사람 목록·취소.
 */
@RestController
@RequestMapping("/api/v1/prayers")
@Tag(name = "Prayers", description = "기도제목 작성·조회·체크·응답")
class PrayerController(
    private val service: PrayerService,
    private val coPrayService: CoPrayService,
) {
    /**
     * 내 기도제목 목록.
     *
     * @param jwt 인증된 사용자.
     * @param status praying(기본, 홈) 또는 answered(보관함).
     * @param date 기기 로컬 날짜. 집계 기준.
     * @return 고정 먼저, 최신순 목록.
     */
    @Operation(summary = "내 기도제목 목록", description = "status=praying 이면 홈(오늘의 기도), answered 면 응답 보관함.")
    @ApiResponse(responseCode = "200", description = "목록")
    @GetMapping
    fun list(
        @AuthenticationPrincipal jwt: Jwt,
        @RequestParam(defaultValue = "praying") status: String,
        @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) date: LocalDate?,
    ): List<PrayerResponse> = service.list(jwt.userId(), parseStatus(status), date)

    /**
     * 기도제목 작성.
     *
     * @param jwt 인증된 사용자.
     * @param request 제목·내용·분류·공개 범위.
     * @return 만들어진 기도제목(201).
     */
    @Operation(summary = "기도제목 작성", description = "공개 범위를 생략하면 비공개로 만든다.")
    @ApiResponse(responseCode = "201", description = "작성됨")
    @ApiResponse(responseCode = "400", description = "제목이 비었거나 길이 초과")
    @PostMapping
    @ResponseStatus(HttpStatus.CREATED)
    fun create(
        @AuthenticationPrincipal jwt: Jwt,
        @Valid @RequestBody request: CreatePrayerRequest,
    ): PrayerResponse = service.create(jwt.userId(), request)

    /**
     * 기도제목 상세.
     *
     * @param jwt 인증된 사용자.
     * @param id 기도제목.
     * @param date 기기 로컬 날짜.
     * @return 상세. 볼 권한이 없으면 404.
     */
    @Operation(summary = "기도제목 상세", description = "내 것이거나 친구 공개된 친구 것만. 그 외는 404.")
    @ApiResponse(responseCode = "200", description = "상세")
    @ApiResponse(responseCode = "404", description = "없거나 볼 권한 없음")
    @GetMapping("/{id}")
    fun get(
        @AuthenticationPrincipal jwt: Jwt,
        @PathVariable id: UUID,
        @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) date: LocalDate?,
    ): PrayerResponse = service.get(jwt.userId(), id, date)

    /**
     * 기도제목 수정.
     *
     * @param jwt 인증된 사용자.
     * @param id 기도제목.
     * @param request 바꿀 값.
     * @param date 기기 로컬 날짜.
     * @return 수정된 기도제목.
     */
    @Operation(summary = "기도제목 수정", description = "보낸 필드만 바뀐다. 주인만 가능, 아니면 404.")
    @ApiResponse(responseCode = "200", description = "수정됨")
    @PatchMapping("/{id}")
    fun update(
        @AuthenticationPrincipal jwt: Jwt,
        @PathVariable id: UUID,
        @Valid @RequestBody request: UpdatePrayerRequest,
        @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) date: LocalDate?,
    ): PrayerResponse = service.update(jwt.userId(), id, request, date)

    /**
     * 기도제목 삭제(소프트).
     *
     * @param jwt 인증된 사용자.
     * @param id 기도제목.
     */
    @Operation(summary = "기도제목 삭제", description = "목록·상세에서 사라진다. 체크 기록은 통계용으로 남는다.")
    @ApiResponse(responseCode = "204", description = "삭제됨")
    @DeleteMapping("/{id}")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    fun delete(
        @AuthenticationPrincipal jwt: Jwt,
        @PathVariable id: UUID,
    ) = service.delete(jwt.userId(), id)

    /**
     * 응답 완료 처리.
     *
     * @param jwt 인증된 사용자.
     * @param id 기도제목.
     * @param request 응답 기록.
     * @param date 기기 로컬 날짜.
     * @return 응답받음 상태의 기도제목.
     */
    @Operation(summary = "응답받았어요", description = "상태를 answered 로 바꾸고 응답 기록을 저장한다. 홈에서 사라지고 보관함에 들어간다.")
    @ApiResponse(responseCode = "200", description = "처리됨")
    @PostMapping("/{id}/answer")
    fun answer(
        @AuthenticationPrincipal jwt: Jwt,
        @PathVariable id: UUID,
        @Valid @RequestBody(required = false) request: AnswerPrayerRequest?,
        @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) date: LocalDate?,
    ): PrayerResponse = service.answer(jwt.userId(), id, request ?: AnswerPrayerRequest(), date)

    /**
     * 친구의 기도제목을 내 리스트로 가져온다.
     *
     * @param jwt 인증된 사용자.
     * @param id 원본 기도제목.
     * @param date 기기 로컬 날짜(집계 기준).
     * @return 만들어진 내 사본.
     */
    @Operation(
        summary = "함께 기도하기",
        description = "친구의 공개 기도제목을 내 리스트로 가져온다(중보·비공개로 시작). 원본과 연결돼 내 체크가 원본 주인에게 알려진다.",
    )
    @ApiResponse(responseCode = "201", description = "내 사본이 만들어짐")
    @ApiResponse(responseCode = "400", description = "내 것이거나 이미 응답받은 기도제목")
    @ApiResponse(responseCode = "409", description = "이미 함께 기도 중")
    @PostMapping("/{id}/co-pray")
    @ResponseStatus(HttpStatus.CREATED)
    fun coPray(
        @AuthenticationPrincipal jwt: Jwt,
        @PathVariable id: UUID,
        @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) date: LocalDate?,
    ): PrayerResponse = service.coPray(jwt.userId(), id, date)

    /**
     * 함께 기도하는 사람 목록.
     *
     * @param jwt 인증된 사용자.
     * @param id 원본 기도제목(내 것 또는 볼 수 있는 친구 것).
     * @return 살아 있는 사본 주인들(최근 순).
     */
    @Operation(summary = "함께 기도하는 사람", description = "이 기도제목을 함께 기도하는 사람들. 볼 권한이 없으면 404.")
    @ApiResponse(responseCode = "200", description = "목록")
    @ApiResponse(responseCode = "404", description = "없거나 볼 권한 없음")
    @GetMapping("/{id}/co-prayers")
    fun coPrayers(
        @AuthenticationPrincipal jwt: Jwt,
        @PathVariable id: UUID,
    ): List<UserSummary> = coPrayService.coPrayers(jwt.userId(), id)

    /**
     * 함께 기도 취소.
     *
     * @param jwt 인증된 사용자.
     * @param id 원본 기도제목(친구 것).
     */
    @Operation(summary = "함께 기도 취소", description = "원본에 연결된 내 사본을 지운다. 사본을 직접 삭제하는 것과 같다.")
    @ApiResponse(responseCode = "204", description = "취소됨")
    @ApiResponse(responseCode = "404", description = "함께 기도 중이 아님")
    @DeleteMapping("/{id}/co-pray")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    fun cancelCoPray(
        @AuthenticationPrincipal jwt: Jwt,
        @PathVariable id: UUID,
    ) = coPrayService.cancel(jwt.userId(), id)

    /**
     * "오늘 기도했어요" 체크.
     *
     * @param jwt 인증된 사용자.
     * @param id 기도제목.
     * @param date 체크할 날짜(기기 로컬).
     */
    @Operation(summary = "기도 체크", description = "그 날짜에 체크한다. 이미 체크돼 있으면 아무 일도 하지 않는다(멱등).")
    @ApiResponse(responseCode = "204", description = "체크됨")
    @PutMapping("/{id}/checks/{date}")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    fun check(
        @AuthenticationPrincipal jwt: Jwt,
        @PathVariable id: UUID,
        @PathVariable @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) date: LocalDate,
    ) {
        service.check(jwt.userId(), id, date)
    }

    /**
     * 체크 취소.
     *
     * @param jwt 인증된 사용자.
     * @param id 기도제목.
     * @param date 취소할 날짜.
     */
    @Operation(summary = "기도 체크 취소", description = "그 날짜의 체크를 지운다. 없어도 204.")
    @ApiResponse(responseCode = "204", description = "취소됨")
    @DeleteMapping("/{id}/checks/{date}")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    fun uncheck(
        @AuthenticationPrincipal jwt: Jwt,
        @PathVariable id: UUID,
        @PathVariable @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) date: LocalDate,
    ) = service.uncheck(jwt.userId(), id, date)

    /**
     * 쿼리 파라미터 status 를 enum 으로 바꾼다. `PrayerStatus.fromDb` 는 DB 값 전용이라 모르는 값에 예외(→ 500)를 던지므로,
     * 사용자 입력은 여기서 걸러 400 으로 답한다(보안 감사에서 발견).
     *
     * @param value praying 또는 answered.
     * @return 해당 상태.
     */
    private fun parseStatus(value: String): PrayerStatus =
        PrayerStatus.entries.firstOrNull { it.dbValue == value }
            ?: throw ResponseStatusException(HttpStatus.BAD_REQUEST, "status 는 praying 또는 answered 여야 합니다")
}
