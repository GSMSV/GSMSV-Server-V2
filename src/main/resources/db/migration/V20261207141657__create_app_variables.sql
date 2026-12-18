-- 칸(서비스 × 환경) 변수 (Contracts-V2 openapi/app-variable.yaml 8.17·8.18).
-- 비밀 변수는 평문 칸(value)을 비우고 암호문(encrypted_value)만 둔다. size_bytes는 이름+평문 값의 UTF-8 바이트 수로,
-- 칸 합계 32 KB 검사를 비밀 값을 풀지 않고 하려고 저장한다
CREATE TABLE app_variables
(
    service_id      VARCHAR(16)  NOT NULL,
    environment_id  VARCHAR(12)  NOT NULL,
    name            VARCHAR(255) NOT NULL,
    secret          BOOLEAN      NOT NULL,
    value           TEXT,
    encrypted_value TEXT,
    size_bytes      INTEGER      NOT NULL,
    CONSTRAINT pk_app_variables PRIMARY KEY (service_id, environment_id, name),
    CONSTRAINT fk_app_variables_cell FOREIGN KEY (service_id, environment_id)
        REFERENCES app_cells (service_id, environment_id) ON DELETE CASCADE,
    CONSTRAINT chk_app_variables_name CHECK (name ~ '^[A-Z_][A-Z0-9_]*$'),
    CONSTRAINT chk_app_variables_value CHECK (
        (secret AND value IS NULL AND encrypted_value IS NOT NULL)
            OR (NOT secret AND value IS NOT NULL AND encrypted_value IS NULL)
    ),
    CONSTRAINT chk_app_variables_size_bytes CHECK (size_bytes > 0)
);

-- 배포 러너가 없는 1차는 변수 저장·삭제 뒤의 재시작 요청 시각만 남긴다. 러너가 생기면 이 값을 보고 빌드 없이 재시작한다
ALTER TABLE app_cells
    ADD COLUMN restart_requested_at TIMESTAMPTZ;
