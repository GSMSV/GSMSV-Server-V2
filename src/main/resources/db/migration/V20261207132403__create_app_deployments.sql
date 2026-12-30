-- 배포 기록(deployment-…). 앱의 하위 자원이고 칸(서비스 × 환경) 하나에 대한 배포 한 번이다.
-- 서비스·칸이 지워지면 기록도 함께 지운다. 서비스와 칸이 같은 앱에 속하는지는 복합 외래 키로 막는다.
CREATE TABLE app_deployments
(
    id             VARCHAR(19) PRIMARY KEY,
    app_id         VARCHAR(16) NOT NULL REFERENCES apps (id) ON DELETE CASCADE,
    service_id     VARCHAR(16) NOT NULL,
    environment_id VARCHAR(12) NOT NULL,
    trigger_type   VARCHAR(8)  NOT NULL CHECK (trigger_type IN ('ARCHIVE')),
    status         VARCHAR(9)  NOT NULL CHECK (status IN ('QUEUED', 'BUILDING', 'DEPLOYING', 'SUCCEEDED', 'FAILED')),
    archive_key    VARCHAR(64),
    created_by     VARCHAR(17) NOT NULL,
    created_at     TIMESTAMPTZ NOT NULL,
    updated_at     TIMESTAMPTZ NOT NULL,
    CONSTRAINT fk_app_deployments_service FOREIGN KEY (app_id, service_id)
        REFERENCES app_services (app_id, id) ON DELETE CASCADE,
    CONSTRAINT fk_app_deployments_cell FOREIGN KEY (service_id, environment_id)
        REFERENCES app_cells (service_id, environment_id) ON DELETE CASCADE,
    CONSTRAINT chk_app_deployments_archive_key CHECK (trigger_type <> 'ARCHIVE' OR archive_key IS NOT NULL)
);

CREATE INDEX idx_app_deployments_app_id ON app_deployments (app_id);
CREATE INDEX idx_app_deployments_cell ON app_deployments (service_id, environment_id);
