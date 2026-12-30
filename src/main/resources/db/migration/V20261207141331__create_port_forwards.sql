CREATE TABLE port_forwards
(
    id             VARCHAR(13) PRIMARY KEY,
    vm_id          VARCHAR(15) NOT NULL REFERENCES vms (id),
    kind           VARCHAR(6)  NOT NULL CHECK (kind IN ('SSH', 'HTTP', 'SVC', 'CUSTOM')),
    external_port  INTEGER     NOT NULL CHECK (external_port BETWEEN 1 AND 65535),
    internal_port  INTEGER     NOT NULL CHECK (internal_port BETWEEN 1 AND 65535),
    protocol       VARCHAR(3)  NOT NULL CHECK (protocol IN ('TCP', 'UDP')),
    allowed_source VARCHAR(49),
    description    VARCHAR(200),
    sync_status    VARCHAR(8)  NOT NULL CHECK (sync_status IN ('PENDING', 'SYNCED', 'FAILED')),
    created_at     TIMESTAMPTZ NOT NULL,
    updated_at     TIMESTAMPTZ NOT NULL
);

-- 외부 포트는 전체 서비스에서 하나만 쓸 수 있다. 두 요청이 같은 번호를 동시에 골라도 이 제약이 하나만 통과시킨다
CREATE UNIQUE INDEX uq_port_forwards_external_port ON port_forwards (external_port);

-- 기본 포트는 종류마다 VM당 하나다
CREATE UNIQUE INDEX uq_port_forwards_vm_default_kind ON port_forwards (vm_id, kind) WHERE kind <> 'CUSTOM';

-- VM별 목록과 커스텀 개수 검사용
CREATE INDEX idx_port_forwards_vm ON port_forwards (vm_id, created_at);
