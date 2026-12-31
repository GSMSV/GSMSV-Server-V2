-- databases에 두면 측정할 때마다 낙관적 잠금 버전이 올라 사용자의 수정이 실패할 수 있어 따로 둔다
CREATE TABLE database_storage_usages
(
    database_id VARCHAR(15) PRIMARY KEY REFERENCES databases (id),
    used_bytes  BIGINT      NOT NULL CHECK (used_bytes >= 0),
    measured_at TIMESTAMPTZ NOT NULL
);

-- 소유자별로 마지막에 알린 용량 단계. 같은 단계의 알림을 측정할 때마다 다시 보내지 않으려고 남긴다
CREATE TABLE database_storage_levels
(
    owner_type VARCHAR(8)  NOT NULL CHECK (owner_type IN ('USER', 'TEAM')),
    owner_id   VARCHAR(17) NOT NULL,
    level      VARCHAR(16) NOT NULL CHECK (level IN ('NORMAL', 'WARNING', 'FULL')),
    PRIMARY KEY (owner_type, owner_id)
);
