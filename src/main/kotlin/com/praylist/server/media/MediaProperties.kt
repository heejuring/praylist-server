/*
 * 파일 목적: 사진·영상 저장소 설정(application.yml 의 praylist.media.*).
 *
 * 두 가지 저장소를 지원한다:
 *  - local: 서버 PC 디스크. 개발·테스트용. 업로드도 서버가 직접 받는다.
 *  - r2: Cloudflare R2(S3 호환, 무료 10GB). 운영용. 앱이 미리 서명된 URL 로 R2 에 직접 올린다(기획서 07).
 */
package com.praylist.server.media

import org.springframework.boot.context.properties.ConfigurationProperties
import org.springframework.util.unit.DataSize

/**
 * 미디어 저장소 설정.
 *
 * @property storage `local` 또는 `r2`.
 * @property publicBaseUrl 앱이 접근할 수 있는 이 서버의 주소(local 모드의 업로드·다운로드 URL 앞부분). 예: http://192.168.0.10:8080
 * @property maxImageSize 사진 한 장의 최대 크기.
 * @property maxVideoSize 영상 하나의 최대 크기.
 * @property maxPerPrayer 기도제목 하나에 붙일 수 있는 최대 개수.
 * @property local local 모드 설정.
 * @property r2 r2 모드 설정. storage=r2 일 때만 쓴다.
 */
@ConfigurationProperties("praylist.media")
data class MediaProperties(
    val storage: String = "local",
    val publicBaseUrl: String = "http://localhost:8080",
    val maxImageSize: DataSize = DataSize.ofMegabytes(DEFAULT_MAX_IMAGE_MB),
    val maxVideoSize: DataSize = DataSize.ofMegabytes(DEFAULT_MAX_VIDEO_MB),
    val maxPerPrayer: Int = DEFAULT_MAX_PER_PRAYER,
    val local: Local = Local(),
    val r2: R2 = R2(),
) {
    /**
     * local 모드.
     *
     * @property dir 파일을 둘 폴더. 상대 경로면 서버 실행 위치 기준.
     */
    data class Local(
        val dir: String = "./data/media",
    )

    /**
     * r2 모드. 값은 Cloudflare 대시보드 → R2 → API 토큰에서 받는다. 비밀값이므로 환경 변수로만 넣는다.
     *
     * @property accountId Cloudflare 계정 ID(엔드포인트 주소에 들어간다).
     * @property accessKeyId R2 API 토큰의 Access Key ID.
     * @property secretAccessKey R2 API 토큰의 Secret Access Key.
     * @property bucket 버킷 이름.
     * @property publicBaseUrl 버킷에 연결한 공개 주소(r2.dev 또는 커스텀 도메인). 다운로드 URL 앞부분.
     */
    data class R2(
        val accountId: String = "",
        val accessKeyId: String = "",
        val secretAccessKey: String = "",
        val bucket: String = "",
        val publicBaseUrl: String = "",
    )

    /** 기본값. */
    companion object {
        /** 사진 기본 상한(MB). 요즘 폰 사진 원본이 3~8MB 라 10MB 면 충분하다. */
        const val DEFAULT_MAX_IMAGE_MB = 10L

        /** 영상 기본 상한(MB). 1분 안쪽 1080p 영상이 대략 이 범위다. */
        const val DEFAULT_MAX_VIDEO_MB = 100L

        /** 기도제목당 기본 최대 개수. 기획서 S3 의 "최대 4개" 와 맞춘다. */
        const val DEFAULT_MAX_PER_PRAYER = 4
    }
}
