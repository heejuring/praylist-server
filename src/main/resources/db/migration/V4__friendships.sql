-- ============================================================================
-- V4__friendships.sql
-- 목적: 친구 관계(friendships)를 만든다. (기획서 06 "DB 설계", 04 플로우 B "친구와 함께 기도하기")
--
-- 설계 핵심:
--   - 친구는 1:1 상호 수락이다. 한 행이 "신청(pending) → 수락(accepted)" 로 바뀐다. 거절·취소·친구 끊기는 행 삭제.
--   - 방향이 있다(requester → addressee). "둘이 친구인가" 는 두 방향 중 하나라도 accepted 면 참이다(FriendshipService).
--   - 같은 두 사람 사이에 같은 방향의 행은 하나만. 반대 방향 신청이 이미 있으면 서비스가 그 행을 수락으로 바꾼다.
-- ============================================================================

CREATE TABLE friendships (
    id            UUID         PRIMARY KEY DEFAULT gen_random_uuid(),
    requester_id  UUID         NOT NULL REFERENCES users (id) ON DELETE CASCADE,
    addressee_id  UUID         NOT NULL REFERENCES users (id) ON DELETE CASCADE,
    status        VARCHAR(10)  NOT NULL DEFAULT 'pending',
    created_at    TIMESTAMPTZ  NOT NULL DEFAULT now(),
    responded_at  TIMESTAMPTZ,

    CONSTRAINT uq_friendships_pair      UNIQUE (requester_id, addressee_id),
    CONSTRAINT ck_friendships_not_self  CHECK (requester_id <> addressee_id),
    CONSTRAINT ck_friendships_status    CHECK (status IN ('pending', 'accepted')),
    CONSTRAINT ck_friendships_responded CHECK ((status = 'accepted') = (responded_at IS NOT NULL))
);

COMMENT ON TABLE  friendships              IS '친구 신청과 수락. pending=신청 대기, accepted=친구. 거절·끊기는 행 삭제.';
COMMENT ON COLUMN friendships.requester_id IS '신청한 사람.';
COMMENT ON COLUMN friendships.addressee_id IS '신청받은 사람. 이 사람이 수락한다.';
COMMENT ON COLUMN friendships.responded_at IS '수락 시각. accepted 일 때만 값이 있다.';

-- "나에게 온 신청", "내가 보낸 신청", "내 친구 목록" 조회.
CREATE INDEX ix_friendships_addressee ON friendships (addressee_id, status);
CREATE INDEX ix_friendships_requester ON friendships (requester_id, status);
