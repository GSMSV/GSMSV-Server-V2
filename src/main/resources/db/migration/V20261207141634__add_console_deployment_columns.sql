-- 콘솔 배포(trigger CONSOLE). GitHub 소스는 배포할 커밋을, 이미지 소스는 배포할 이미지를 남긴다.
-- 서비스 소스는 나중에 바뀔 수 있어서 배포 시점의 값을 기록에 복사해 둔다.
ALTER TABLE app_deployments
    ADD COLUMN commit_sha VARCHAR(40),
    ADD COLUMN image      TEXT;

ALTER TABLE app_deployments
    DROP CONSTRAINT app_deployments_trigger_type_check;

ALTER TABLE app_deployments
    ADD CONSTRAINT app_deployments_trigger_type_check CHECK (trigger_type IN ('ARCHIVE', 'CONSOLE')),
    ADD CONSTRAINT chk_app_deployments_console_target
        CHECK (trigger_type <> 'CONSOLE' OR ((commit_sha IS NULL) <> (image IS NULL)));
