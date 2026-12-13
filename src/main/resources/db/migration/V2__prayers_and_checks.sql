-- ============================================================================
-- V2__prayers_and_checks.sql
-- 목적: 기도제목(prayers)과 "오늘 기도했어요" 기록(prayer_checks)을 만든다. (기획서 06 "DB 설계")
--
-- 이 마이그레이션이 두 번째인 이유:
--   사용자(V1)가 먼저 있어야 기도제목의 주인(owner_id)을 가리킬 수 있다.
--   친구·댓글·알림 테이블은 Sprint 3~4에서 V3, V4 로 추가한다.
--
-- 설계 핵심(기획서 06 "핵심 관계 규칙"):
--   - "함께 기도하기"로 가져온 기도제목도 같은 prayers 행이며, source_prayer_id 로 원본을 가리킨다(복사가 아니라 연결).
--   - 삭제는 소프트 삭제(deleted_at). 원본이 삭제되면 사본의 연결만 끊긴다(ON DELETE SET NULL 은 하드 삭제 때 보험).
--   - 상태 값은 소문자 문자열 + CHECK 제약. 앱·서버 코드의 enum 과 같은 철자를 써야 한다.
-- ============================================================================

CREATE TABLE prayers (
    id                UUID         PRIMARY KEY DEFAULT gen_random_uuid(),
    owner_id          UUID         NOT NULL REFERENCES users (id) ON DELETE CASCADE,
    title             VARCHAR(100) NOT NULL,
    content           TEXT,
    category          VARCHAR(12)  NOT NULL,
    visibility        VARCHAR(10)  NOT NULL DEFAULT 'private',
    is_pinned         BOOLEAN      NOT NULL DEFAULT FALSE,
    status            VARCHAR(10)  NOT NULL DEFAULT 'praying',
    answered_at       TIMESTAMPTZ,
    answer_note       TEXT,
    source_prayer_id  UUID         REFERENCES prayers (id) ON DELETE SET NULL,
    created_at        TIMESTAMPTZ  NOT NULL DEFAULT now(),
    updated_at        TIMESTAMPTZ  NOT NULL DEFAULT now(),
    deleted_at        TIMESTAMPTZ,

    CONSTRAINT ck_prayers_category   CHECK (category IN ('personal', 'intercession')),
    CONSTRAINT ck_prayers_visibility CHECK (visibility IN ('private', 'friends', 'public')),
    CONSTRAINT ck_prayers_status     CHECK (status IN ('praying', 'answered')),
    -- 응답 완료면 응답 시각이 있어야 하고, 기도 중이면 없어야 한다. 앱 버그로 어긋난 상태가 저장되는 것을 막는다.
    CONSTRAINT ck_prayers_answered   CHECK ((status = 'answered') = (answered_at IS NOT NULL)),
    CONSTRAINT ck_prayers_title_len  CHECK (char_length(title) BETWEEN 1 AND 100)
);

COMMENT ON TABLE  prayers                  IS '기도제목. 내가 쓴 원본과 친구에게서 담아온 사본이 모두 여기 있다.';
COMMENT ON COLUMN prayers.id               IS '내부 식별자(UUID).';
COMMENT ON COLUMN prayers.owner_id         IS '이 행의 주인. 사본이면 담아간 사람. 사용자 완전 삭제 시 함께 삭제.';
COMMENT ON COLUMN prayers.title            IS '제목(필수, 1~100자).';
COMMENT ON COLUMN prayers.content          IS '내용(선택).';
COMMENT ON COLUMN prayers.category         IS '개인(personal) / 중보(intercession). 사본은 담는 사람이 고른다.';
COMMENT ON COLUMN prayers.visibility       IS '공개 범위. private=나만, friends=수락한 친구, public=전체(v2 예약).';
COMMENT ON COLUMN prayers.is_pinned        IS '홈 상단 고정(📌).';
COMMENT ON COLUMN prayers.status           IS 'praying=기도 중(홈에 표시), answered=응답받음(보관함으로 이동).';
COMMENT ON COLUMN prayers.answered_at      IS '응답 완료 처리 시각. status=answered 일 때만 값이 있다.';
COMMENT ON COLUMN prayers.answer_note      IS '응답 기록. 사용자가 응답받았어요를 누르며 적은 내용.';
COMMENT ON COLUMN prayers.source_prayer_id IS '함께 기도하기로 가져온 사본이면 원본 기도제목. 원본이 삭제·비공개되면 NULL(연결만 끊김).';
COMMENT ON COLUMN prayers.created_at       IS '작성(기도 시작) 시각. 홈의 D+n 계산 기준.';
COMMENT ON COLUMN prayers.updated_at       IS '마지막 수정 시각.';
COMMENT ON COLUMN prayers.deleted_at       IS '소프트 삭제 시각. NULL 이면 살아 있음.';

-- 홈: 내 기도 중 목록. 보관함: 내 응답 목록. 살아 있는 행만 자주 조회하므로 부분 인덱스.
CREATE INDEX ix_prayers_owner_status ON prayers (owner_id, status) WHERE deleted_at IS NULL;
-- 원본이 응답되면 "이 원본을 담아간 사본 전부"를 찾아 알림을 보낸다(Sprint 3~4).
CREATE INDEX ix_prayers_source ON prayers (source_prayer_id) WHERE source_prayer_id IS NOT NULL;


CREATE TABLE prayer_checks (
    id          UUID        PRIMARY KEY DEFAULT gen_random_uuid(),
    prayer_id   UUID        NOT NULL REFERENCES prayers (id) ON DELETE CASCADE,
    user_id     UUID        NOT NULL REFERENCES users (id) ON DELETE CASCADE,
    checked_on  DATE        NOT NULL,
    created_at  TIMESTAMPTZ NOT NULL DEFAULT now(),

    -- 같은 사람이 같은 기도제목을 같은 날 두 번 체크할 수 없다(하루 1회, 기획서 02 "오늘 기도 체크").
    CONSTRAINT uq_prayer_checks_daily UNIQUE (prayer_id, user_id, checked_on)
);

COMMENT ON TABLE  prayer_checks            IS '"오늘 기도했어요" 체크 기록. 날짜별 1건. 연속 기도일·통계·"○○님이 기도했어요" 알림의 근거.';
COMMENT ON COLUMN prayer_checks.prayer_id  IS '체크한 기도제목(원본 또는 사본).';
COMMENT ON COLUMN prayer_checks.user_id    IS '체크한 사람. prayers.owner_id 와 같다(사본은 담아간 사람이 체크).';
COMMENT ON COLUMN prayer_checks.checked_on IS '체크한 날짜. 앱이 기기 로컬 날짜(KST)를 보낸다. 서버 시각이 아니라 사용자의 하루 기준.';
COMMENT ON COLUMN prayer_checks.created_at IS '체크 시각(UTC).';

-- 홈 화면의 "오늘 체크했는지 · 이번 주 몇 번" 집계는 사용자 단위로 날짜 범위를 조회한다.
CREATE INDEX ix_prayer_checks_user_date ON prayer_checks (user_id, checked_on);
