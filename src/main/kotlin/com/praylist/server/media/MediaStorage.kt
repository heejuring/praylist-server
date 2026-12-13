/*
 * 파일 목적: "파일을 어디에 두는가"를 서비스 코드에서 떼어 낸 인터페이스와 두 구현(로컬 디스크, Cloudflare R2).
 *
 * 이 파일이 존재하는 이유:
 *  - 개발 PC 에는 R2 계정이 없어도 사진 첨부가 끝까지 동작해야 한다(local). 운영은 R2 다. 서비스(MediaService)는
 *    둘의 차이를 모른다. 어느 쪽인지는 application.yml 의 praylist.media.storage 가 정한다(MediaConfig).
 *  - 업로드는 서버를 거치지 않고 앱이 저장소에 직접 PUT 한다(presigned URL). 서버 대역폭과 메모리를 쓰지 않기 위해서다.
 *    local 모드에서는 "저장소" 가 곧 이 서버이므로, 서명된 URL 로 서버의 업로드 엔드포인트(MediaUploadController)를 가리킨다.
 */
package com.praylist.server.media

import software.amazon.awssdk.auth.credentials.AwsBasicCredentials
import software.amazon.awssdk.auth.credentials.StaticCredentialsProvider
import software.amazon.awssdk.core.exception.SdkException
import software.amazon.awssdk.regions.Region
import software.amazon.awssdk.services.s3.S3Client
import software.amazon.awssdk.services.s3.model.DeleteObjectRequest
import software.amazon.awssdk.services.s3.model.HeadObjectRequest
import software.amazon.awssdk.services.s3.model.NoSuchKeyException
import software.amazon.awssdk.services.s3.model.PutObjectRequest
import software.amazon.awssdk.services.s3.presigner.S3Presigner
import software.amazon.awssdk.services.s3.presigner.model.PutObjectPresignRequest
import java.net.URI
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.StandardCopyOption
import java.time.Clock
import java.time.Duration
import javax.crypto.Mac
import javax.crypto.spec.SecretKeySpec

/** 미디어 파일 저장소. 구현은 [LocalMediaStorage], [R2MediaStorage]. */
interface MediaStorage {
    /**
     * 앱이 파일을 PUT 할 주소를 만든다. 일정 시간 뒤 만료된다.
     *
     * @param mediaId 업로드 행 ID. 어느 행의 파일인지 저장소가 알아야 ready 처리를 할 수 있다(local).
     * @param storageKey 저장소 안의 경로.
     * @param contentType 앱이 보낼 Content-Type. 서명에 포함돼 다른 타입은 거절된다.
     * @param sizeBytes 앱이 보낼 크기.
     * @return 앱이 그대로 PUT 할 절대 URL.
     */
    fun uploadUrl(mediaId: String, storageKey: String, contentType: String, sizeBytes: Long): URI

    /**
     * "다 올렸어요" 요청을 믿지 않고 저장소를 직접 확인한다.
     *
     * @param storageKey 저장소 안의 경로.
     * @param expectedSize 티켓에 선언한 크기.
     * @return 파일이 실제로 있고 크기가 같으면 true.
     */
    fun exists(storageKey: String, expectedSize: Long): Boolean

    /**
     * @param storageKey 저장소 안의 경로.
     * @return 앱이 보여 줄 때 쓰는 다운로드 URL.
     */
    fun publicUrl(storageKey: String): URI

    /**
     * 파일을 지운다. 없어도 조용히 끝낸다.
     *
     * @param storageKey 저장소 안의 경로.
     */
    fun delete(storageKey: String)
}

/**
 * 서버 PC 디스크 저장소(개발·테스트).
 *
 * 업로드 URL 은 `{publicBaseUrl}/api/v1/media/upload/{mediaId}?exp=...&sig=...` 다. sig 는 (mediaId, contentType, size, exp) 의
 * HMAC 이라 로그인 없이도 "서버가 발급한 주소" 임을 확인할 수 있다. 다운로드는 `/media/{key}` 정적 파일(MediaConfig).
 *
 * @param rootDir 파일을 둘 폴더.
 * @param publicBaseUrl 앱이 접근 가능한 서버 주소.
 * @param secret 서명 키(JWT 비밀키를 함께 쓴다).
 * @param clock 만료 시각 계산.
 */
class LocalMediaStorage(
    private val rootDir: Path,
    private val publicBaseUrl: String,
    secret: String,
    private val clock: Clock,
) : MediaStorage {
    private val key = SecretKeySpec(secret.toByteArray(), HMAC_ALGORITHM)

    init {
        Files.createDirectories(rootDir)
    }

    override fun uploadUrl(mediaId: String, storageKey: String, contentType: String, sizeBytes: Long): URI {
        val exp = clock.instant().plus(UPLOAD_URL_TTL).epochSecond
        val sig = sign(mediaId, contentType, sizeBytes, exp)
        return URI.create("$publicBaseUrl/api/v1/media/upload/$mediaId?exp=$exp&sig=$sig")
    }

    /**
     * 업로드 요청의 서명이 맞고 만료 전인지.
     *
     * @param mediaId 경로의 행 ID.
     * @param contentType 요청 Content-Type.
     * @param sizeBytes 요청 본문 크기.
     * @param exp 쿼리의 만료 시각(epoch 초).
     * @param sig 쿼리의 서명.
     * @return 유효하면 true.
     */
    fun verifyUpload(mediaId: String, contentType: String, sizeBytes: Long, exp: Long, sig: String): Boolean =
        clock.instant().epochSecond <= exp && sign(mediaId, contentType, sizeBytes, exp) == sig

    /**
     * 업로드 본문을 파일로 저장한다. 임시 파일에 쓰고 마지막에 바꿔 끼워 반쯤 쓰인 파일이 보이지 않게 한다.
     *
     * @param storageKey 저장소 안의 경로.
     * @param body 요청 본문.
     */
    fun store(storageKey: String, body: java.io.InputStream) {
        val target = path(storageKey)
        Files.createDirectories(target.parent)
        val tmp = Files.createTempFile(target.parent, "upload-", ".part")
        try {
            Files.copy(body, tmp, StandardCopyOption.REPLACE_EXISTING)
            Files.move(tmp, target, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE)
        } finally {
            Files.deleteIfExists(tmp)
        }
    }

    override fun exists(storageKey: String, expectedSize: Long): Boolean {
        val p = path(storageKey)
        return Files.isRegularFile(p) && Files.size(p) == expectedSize
    }

    override fun publicUrl(storageKey: String): URI = URI.create("$publicBaseUrl/media/$storageKey")

    override fun delete(storageKey: String) {
        Files.deleteIfExists(path(storageKey))
    }

    /** 경로 조작 방지: 키는 서버가 만든 난수지만, 혹시라도 ".." 가 들어오면 거절한다. */
    private fun path(storageKey: String): Path {
        val p = rootDir.resolve(storageKey).normalize()
        require(p.startsWith(rootDir)) { "잘못된 저장 키" }
        return p
    }

    private fun sign(mediaId: String, contentType: String, sizeBytes: Long, exp: Long): String {
        val mac = Mac.getInstance(HMAC_ALGORITHM).apply { init(key) }
        val bytes = mac.doFinal("$mediaId|$contentType|$sizeBytes|$exp".toByteArray())
        return java.util.HexFormat
            .of()
            .formatHex(bytes)
    }

    /** 상수. */
    companion object {
        /** 업로드 주소 유효 시간. 영상 100MB 를 느린 망에서 올리는 시간을 넉넉히 잡는다. */
        val UPLOAD_URL_TTL: Duration = Duration.ofMinutes(30)
        private const val HMAC_ALGORITHM = "HmacSHA256"
    }
}

/**
 * Cloudflare R2 저장소(운영). S3 호환 API 를 쓴다.
 *
 * @param props 계정·버킷 설정.
 */
class R2MediaStorage(
    private val props: MediaProperties.R2,
) : MediaStorage {
    private val endpoint = URI.create("https://${props.accountId}.r2.cloudflarestorage.com")
    private val credentials = StaticCredentialsProvider.create(AwsBasicCredentials.create(props.accessKeyId, props.secretAccessKey))

    // R2 는 리전 개념이 없어 "auto" 를 쓴다(Cloudflare 문서).
    private val region = Region.of("auto")
    private val presigner =
        S3Presigner
            .builder()
            .endpointOverride(endpoint)
            .region(region)
            .credentialsProvider(credentials)
            .build()
    private val client =
        S3Client
            .builder()
            .endpointOverride(endpoint)
            .region(region)
            .credentialsProvider(credentials)
            .build()

    override fun uploadUrl(mediaId: String, storageKey: String, contentType: String, sizeBytes: Long): URI {
        val put =
            PutObjectRequest
                .builder()
                .bucket(props.bucket)
                .key(storageKey)
                .contentType(contentType)
                .contentLength(sizeBytes)
                .build()
        val presign =
            PutObjectPresignRequest
                .builder()
                .signatureDuration(LocalMediaStorage.UPLOAD_URL_TTL)
                .putObjectRequest(put)
                .build()
        return presigner.presignPutObject(presign).url().toURI()
    }

    override fun exists(storageKey: String, expectedSize: Long): Boolean =
        try {
            client
                .headObject(
                    HeadObjectRequest
                        .builder()
                        .bucket(props.bucket)
                        .key(storageKey)
                        .build(),
                ).contentLength() == expectedSize
        } catch (_: NoSuchKeyException) {
            false
        }

    override fun publicUrl(storageKey: String): URI = URI.create("${props.publicBaseUrl.trimEnd('/')}/$storageKey")

    override fun delete(storageKey: String) {
        try {
            client.deleteObject(
                DeleteObjectRequest
                    .builder()
                    .bucket(props.bucket)
                    .key(storageKey)
                    .build(),
            )
        } catch (_: SdkException) {
            // 지우기 실패는 치명적이지 않다(고아 파일). 운영에서 주기적으로 정리한다(Sprint 6).
        }
    }
}
