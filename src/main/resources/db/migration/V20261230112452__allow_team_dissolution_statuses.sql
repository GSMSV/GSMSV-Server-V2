-- V3의 CHECK는 PENDING·APPROVED·REJECTED만 받아, 해체 요청·해체 중·해체됨 상태를 저장할 수 없었다
ALTER TABLE teams
    DROP CONSTRAINT teams_status_check,
    ADD CONSTRAINT teams_status_check CHECK (
        status IN ('PENDING', 'APPROVED', 'REJECTED', 'DISSOLUTION_REQUESTED', 'DISSOLVING', 'DISSOLVED')
    );
