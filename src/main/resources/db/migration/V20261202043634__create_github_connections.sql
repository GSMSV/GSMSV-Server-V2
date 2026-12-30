-- GitHub 앱 설치 연결. GRN이 없고 소유자(개인 또는 팀) id와 함께 쓴다 (Contracts-V2 openapi/github.yaml).
CREATE TABLE github_connections
(
    id                  VARCHAR(16) PRIMARY KEY,
    owner_type          VARCHAR(4)  NOT NULL CHECK (owner_type IN ('USER', 'TEAM')),
    owner_id            VARCHAR(17) NOT NULL,
    connected_by        VARCHAR(17) NOT NULL,
    status              VARCHAR(12) NOT NULL CHECK (status IN ('CONNECTING', 'CONNECTED', 'FAILED', 'SUSPENDED', 'DISCONNECTED')),
    installation_id     VARCHAR(32),
    github_login        TEXT,
    github_account_type VARCHAR(12) CHECK (github_account_type IN ('USER', 'ORGANIZATION')),
    created_at          TIMESTAMPTZ NOT NULL,
    updated_at          TIMESTAMPTZ NOT NULL,
    CONSTRAINT chk_github_connections_account_pair CHECK ((github_login IS NULL) = (github_account_type IS NULL))
);

CREATE INDEX idx_github_connections_owner ON github_connections (owner_type, owner_id);

-- 같은 소유자에게 같은 설치의 연결은 하나뿐이다(유니크). installation_id가 없는 connecting 자리표시는 여러 개 있을 수 있다
CREATE UNIQUE INDEX uq_github_connections_owner_installation
    ON github_connections (owner_type, owner_id, installation_id)
    WHERE installation_id IS NOT NULL;

-- 연결 시작(8.35)이 만든 1회용 state (5분). 콜백(8.37)에서 소모한다
CREATE TABLE github_connection_states
(
    state_hash    VARCHAR(64) PRIMARY KEY,
    connection_id VARCHAR(16) NOT NULL REFERENCES github_connections (id) ON DELETE CASCADE,
    redirect      TEXT        NOT NULL,
    expires_at    TIMESTAMPTZ NOT NULL,
    created_at    TIMESTAMPTZ NOT NULL
);

CREATE INDEX idx_github_connection_states_expires_at ON github_connection_states (expires_at);
