-- 백업에서 복원하는 중 상태(RESTORING)와 그동안 쓸 복원 직전 백업 id (Contracts-V2 openapi/database.yaml 7.12)
-- 복원 직전 백업 id는 요청을 받을 때 정해 202 응답에 싣고, 덤프는 작업에서 한다. 복원이 끝나면 비운다
ALTER TABLE databases
    DROP CONSTRAINT databases_status_check,
    ADD CONSTRAINT databases_status_check
        CHECK (status IN ('CREATING', 'ACTIVE', 'SUSPENDED', 'DELETING', 'DELETED', 'FAILED', 'RESTORING')),
    ADD COLUMN restore_pre_backup_id VARCHAR(15),
    ADD CONSTRAINT databases_restore_pre_backup_id_check
        CHECK ((status = 'RESTORING') = (restore_pre_backup_id IS NOT NULL));
