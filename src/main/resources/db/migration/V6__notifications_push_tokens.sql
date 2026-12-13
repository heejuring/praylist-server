-- ============================================================================
-- V6__notifications_push_tokens.sql
-- 목적: 알림 목록(notifications)과 폰별 푸시 주소(push_tokens). (기획서 05 "알림 3종" + 친구 알림)
--
-- 설계 핵심:
--   - 알림은 먼저 DB 행으로 남기고(앱의 알림 화면이 읽는다), 그다음 푸시(FCM)를 "덤으로" 보낸다.
--     푸시가 실패해도 알림 화면에는 남으므로 사용자는 놓치지 않는다.
--   - kind: prayed(○○님이 기도했어요) · answered(원본이 응답받았어요) · comment(댓글) · friend_request · friend_accepted.
--   - 사용자별 알림 종류 on/off 는 users.notif_prefs(JSONB)에 있고, 끈 종류는 행도 만들지 않는다.
--   - push_tokens 의 PK 는 토큰 문자열. 같은 토큰이 다른 계정으로 로그인하면 user_id 만 바뀐다(한 폰 = 한 계정).
-- ============================================================================

CREATE TABLE notifications (
    id          UUID         PRIMARY KEY DEFAULT gen_random_uuid(),
    user_id     UUID         NOT NULL REFERENCES users (id) ON DELETE CASCADE,
    kind        VARCHAR(20)  NOT NULL,
    actor_id    UUID         REFERENCES users (id) ON DELETE SET NULL,
    prayer_id   UUID         REFERENCES prayers (id) ON DELETE CASCADE,
    body        VARCHAR(200) NOT NULL,
    read_at     TIMESTAMPTZ,
    created_at  TIMESTAMPTZ  NOT NULL DEFAULT now(),

    CONSTRAINT ck_notifications_kind CHECK (kind IN ('prayed', 'answered', 'comment', 'friend_request', 'friend_accepted'))
);

COMMENT ON TABLE  notifications           IS '알림 목록. 받는 사람(user_id)별로 최신순으로 보여 준다.';
COMMENT ON COLUMN notifications.actor_id  IS '알림을 일으킨 사람(기도한 친구·댓글 작성자·신청자). 탈퇴로 지워지면 NULL.';
COMMENT ON COLUMN notifications.prayer_id IS '관련 기도제목. 탭하면 이 상세로 간다. 기도제목이 지워지면 알림도 지운다.';
COMMENT ON COLUMN notifications.body      IS '화면과 푸시에 그대로 쓰는 한 줄 문구.';

-- 내 알림 최신순, 안 읽은 개수.
CREATE INDEX ix_notifications_user ON notifications (user_id, created_at DESC);

CREATE TABLE push_tokens (
    token       VARCHAR(255) PRIMARY KEY,
    user_id     UUID         NOT NULL REFERENCES users (id) ON DELETE CASCADE,
    platform    VARCHAR(10)  NOT NULL DEFAULT 'android',
    updated_at  TIMESTAMPTZ  NOT NULL DEFAULT now(),

    CONSTRAINT ck_push_tokens_platform CHECK (platform IN ('android'))
);

COMMENT ON TABLE push_tokens IS 'FCM 등록 토큰. 폰(앱 설치) 하나에 하나. 로그아웃하면 앱이 지운다.';

CREATE INDEX ix_push_tokens_user ON push_tokens (user_id);
