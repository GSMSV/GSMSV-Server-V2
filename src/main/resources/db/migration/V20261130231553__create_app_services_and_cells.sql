CREATE TABLE app_services
(
    id                      VARCHAR(16) PRIMARY KEY,
    app_id                  VARCHAR(16) NOT NULL REFERENCES apps (id) ON DELETE CASCADE,
    name                    VARCHAR(30) NOT NULL,
    service_type            VARCHAR(8)  NOT NULL CHECK (service_type IN ('WEB', 'WORKER')),
    status                  VARCHAR(8)  NOT NULL CHECK (status IN ('ACTIVE', 'DELETING')),
    source_type             VARCHAR(8)  NOT NULL CHECK (source_type IN ('GITHUB', 'IMAGE', 'ARCHIVE')),
    connection_id           VARCHAR(16),
    repo                    TEXT,
    root_dir                TEXT,
    image                   TEXT,
    registry_address        TEXT,
    registry_auth_encrypted TEXT,
    start_command           TEXT,
    is_public               BOOLEAN     NOT NULL,
    healthcheck_path        TEXT,
    pre_deploy_command      TEXT,
    pre_deploy_timeout_sec  INTEGER     NOT NULL CHECK (pre_deploy_timeout_sec BETWEEN 1 AND 1800),
    created_at              TIMESTAMPTZ NOT NULL,
    updated_at              TIMESTAMPTZ NOT NULL,
    CONSTRAINT uq_app_services_app_name UNIQUE (app_id, name),
    CONSTRAINT uq_app_services_app_id_id UNIQUE (app_id, id),
    CONSTRAINT chk_app_services_worker_private CHECK (service_type <> 'WORKER' OR is_public = FALSE),
    CONSTRAINT chk_app_services_registry_auth_pair CHECK ((registry_address IS NULL) = (registry_auth_encrypted IS NULL)),
    CONSTRAINT chk_app_services_source_fields CHECK (
        (source_type = 'GITHUB' AND connection_id IS NOT NULL AND repo IS NOT NULL
            AND image IS NULL AND registry_address IS NULL AND registry_auth_encrypted IS NULL)
        OR (source_type = 'IMAGE' AND image IS NOT NULL AND connection_id IS NULL AND repo IS NULL
            AND root_dir IS NULL)
        OR (source_type = 'ARCHIVE' AND connection_id IS NULL AND repo IS NULL AND root_dir IS NULL
            AND image IS NULL AND registry_address IS NULL AND registry_auth_encrypted IS NULL)
    )
);

CREATE INDEX idx_app_services_app_id ON app_services (app_id);

CREATE TABLE app_service_watch_paths
(
    service_id VARCHAR(16) NOT NULL REFERENCES app_services (id) ON DELETE CASCADE,
    path_order INTEGER     NOT NULL,
    path       TEXT        NOT NULL,
    CONSTRAINT pk_app_service_watch_paths PRIMARY KEY (service_id, path_order)
);

-- 두 부모가 같은 앱에 속하는 칸만 저장할 수 있도록 복합 외래 키를 둔다.
ALTER TABLE app_environments
    ADD CONSTRAINT uq_app_environments_app_id_id UNIQUE (app_id, id);

CREATE TABLE app_cells
(
    app_id               VARCHAR(16) NOT NULL,
    service_id           VARCHAR(16) NOT NULL,
    environment_id       VARCHAR(12) NOT NULL,
    production_subdomain VARCHAR(63),
    CONSTRAINT pk_app_cells PRIMARY KEY (service_id, environment_id),
    CONSTRAINT fk_app_cells_service FOREIGN KEY (app_id, service_id)
        REFERENCES app_services (app_id, id) ON DELETE CASCADE,
    CONSTRAINT fk_app_cells_environment FOREIGN KEY (app_id, environment_id)
        REFERENCES app_environments (app_id, id) ON DELETE CASCADE,
    CONSTRAINT uq_app_cells_production_subdomain UNIQUE (production_subdomain),
    CONSTRAINT chk_app_cells_subdomain_format CHECK (
        production_subdomain IS NULL OR (
            length(production_subdomain) BETWEEN 3 AND 63
            AND production_subdomain ~ '^[a-z][a-z0-9-]*[a-z0-9]$'
            AND position('--' in production_subdomain) = 0
        )
    )
);

CREATE INDEX idx_app_cells_environment_id ON app_cells (environment_id);
