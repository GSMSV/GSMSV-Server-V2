-- 환경 상세(8.43)에 필요한 설정값과 시각 칸을 더한다 (Contracts-V2 openapi/app-environment.yaml).
-- 이미 있는 행(기존 production 환경)은 기본값으로 메운다.
ALTER TABLE app_environments
    ADD COLUMN kind         VARCHAR(8)  NOT NULL DEFAULT 'STANDARD' CHECK (kind IN ('STANDARD')),
    ADD COLUMN branch       TEXT,
    ADD COLUMN auto_deploy  BOOLEAN     NOT NULL DEFAULT TRUE,
    ADD COLUMN wait_for_ci  BOOLEAN     NOT NULL DEFAULT FALSE,
    ADD COLUMN created_at   TIMESTAMPTZ NOT NULL DEFAULT now(),
    ADD COLUMN updated_at   TIMESTAMPTZ NOT NULL DEFAULT now();
