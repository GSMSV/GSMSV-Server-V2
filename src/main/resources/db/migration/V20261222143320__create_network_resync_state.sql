-- 네트워크 원하는 상태를 Infra에 전체 재전송한 기록 (내부 API 공통 규약 7장). 서버가 여러 대여도 한 번만 보내려고 DB에 둔다. 행은 하나뿐이다
CREATE TABLE network_resync_state
(
    id                SMALLINT PRIMARY KEY CHECK (id = 1),
    -- 모든 대상을 빠짐없이 다시 보낸 Infra boot_id. 실패한 대상이 남아 있으면 적지 않는다
    handled_boot_id   TEXT,
    -- 마지막으로 전체를 끝까지 한 바퀴 보내기 시작한 시각
    last_full_sent_at TIMESTAMPTZ
);
