ALTER TABLE app_cells
    ADD COLUMN memory_mb             INTEGER     NOT NULL DEFAULT 512,
    ADD COLUMN cpu                   NUMERIC(3, 2) NOT NULL DEFAULT 0.5,
    ADD COLUMN always_on             BOOLEAN     NOT NULL DEFAULT FALSE,
    ADD COLUMN run_in_non_production BOOLEAN     NOT NULL DEFAULT FALSE,
    ADD COLUMN database_id           VARCHAR(15);

-- 워커의 production 칸은 항상 상시 실행이다 (app-service.yaml "칸(서비스 × 환경)"). 기존 행을 백필한다
UPDATE app_cells cell
SET always_on = TRUE
FROM app_services svc, app_environments env
WHERE cell.service_id = svc.id
  AND cell.environment_id = env.id
  AND svc.service_type = 'WORKER'
  AND env.name = 'production';

ALTER TABLE app_cells
    ADD CONSTRAINT chk_app_cells_memory_mb CHECK (memory_mb BETWEEN 512 AND 1024),
    ADD CONSTRAINT chk_app_cells_cpu CHECK (cpu >= 0.1 AND cpu <= 1),
    ADD CONSTRAINT fk_app_cells_database FOREIGN KEY (database_id) REFERENCES databases (id);

CREATE INDEX idx_app_cells_database_id ON app_cells (database_id);
