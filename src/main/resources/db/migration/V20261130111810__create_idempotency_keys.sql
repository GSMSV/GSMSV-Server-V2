-- 사용자가 보낸 Idempotency-Key와 처음 응답. 키는 사용자마다 따로 센다.
-- status_code가 NULL이면 처리 중이다. 이때 expires_at은 짧은 점유 시간이라, 서버가 처리 중에 죽어도 키가 영영 막히지 않는다.
-- 처리가 2xx로 끝나면 응답을 채우고 expires_at을 24시간 뒤로 미룬다. 실패하면 행을 지워 같은 키로 다시 시도할 수 있게 한다.
CREATE TABLE idempotency_keys
(
    user_id         VARCHAR(17) NOT NULL REFERENCES users (id) ON DELETE CASCADE,
    idempotency_key VARCHAR(64) NOT NULL,
    -- 메서드·경로·쿼리·본문의 SHA-256 (hex). 같은 키에 이 값이 다르면 422다
    request_hash    VARCHAR(64) NOT NULL,
    -- 이 행을 점유한 요청의 값. 점유 시간이 지나 다른 요청이 가져간 행을 앞 요청이 덮어쓰지 않게 한다
    claim_token     VARCHAR(36) NOT NULL,
    status_code     INTEGER,
    content_type    VARCHAR(255),
    location        TEXT,
    body            BYTEA,
    expires_at      TIMESTAMPTZ NOT NULL,
    created_at      TIMESTAMPTZ NOT NULL,
    PRIMARY KEY (user_id, idempotency_key)
);

CREATE INDEX idx_idempotency_keys_expires_at ON idempotency_keys (expires_at);
