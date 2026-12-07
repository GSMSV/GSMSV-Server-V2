-- 자원 수명 처리 기록 (Contracts-V2 기능별 정책 8번 "자원 수명 공통 처리")
-- 단계 알림을 만료 시각 하나에 한 번만 보내고, Infra 정지가 실패하면 다음 회차에 다시 보내려고 둔다
-- 자원 종류가 여럿이라 자원 표에 외래 키를 걸지 않는다
CREATE TABLE resource_lifecycle_states
(
    resource_grn   VARCHAR(80) PRIMARY KEY,
    expires_at     TIMESTAMPTZ NOT NULL,
    notified_stage VARCHAR(16) CHECK (notified_stage IN ('DAYS_7', 'DAYS_3', 'DAYS_1', 'SUSPENDED')),
    stop_pending   BOOLEAN     NOT NULL DEFAULT FALSE,
    stop_attempts  INTEGER     NOT NULL DEFAULT 0 CHECK (stop_attempts >= 0),
    updated_at     TIMESTAMPTZ NOT NULL
);
