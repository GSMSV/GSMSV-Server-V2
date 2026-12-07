-- 배포 기록의 단계(ci → approval → build → pre_deploy → deploy). 서버가 기록을 만들 때 다섯 단계를 함께 만들고,
-- 빌드 러너가 단계마다 상태를 바꾼다. 소요 시간은 started_at·finished_at으로 계산하므로 따로 두지 않는다.
CREATE TABLE app_deployment_steps
(
    deployment_id VARCHAR(19) NOT NULL REFERENCES app_deployments (id) ON DELETE CASCADE,
    name          VARCHAR(10) NOT NULL CHECK (name IN ('CI', 'APPROVAL', 'BUILD', 'PRE_DEPLOY', 'DEPLOY')),
    status        VARCHAR(12) NOT NULL
        CHECK (status IN ('PENDING', 'RUNNING', 'SUCCEEDED', 'FAILED', 'SKIPPED', 'NOT_REQUIRED')),
    builder       VARCHAR(10) CHECK (builder IN ('DOCKERFILE', 'AUTO')),
    started_at    TIMESTAMPTZ,
    finished_at   TIMESTAMPTZ,
    PRIMARY KEY (deployment_id, name)
);

-- 이미 있는 기록에도 단계를 채운다. 지금까지의 트리거는 압축 파일(ARCHIVE)·콘솔(CONSOLE)뿐이라 CI·승인이 없고,
-- 이미지 배포는 빌드하지 않는다. 빌드 러너가 아직 없어 기존 기록의 상태는 모두 QUEUED이므로 나머지 단계는 PENDING이다
INSERT INTO app_deployment_steps (deployment_id, name, status)
SELECT d.id,
       s.name,
       CASE
           WHEN s.name IN ('CI', 'APPROVAL') THEN 'NOT_REQUIRED'
           WHEN s.name = 'BUILD' AND d.image IS NOT NULL THEN 'NOT_REQUIRED'
           ELSE 'PENDING'
           END
FROM app_deployments d
         CROSS JOIN (VALUES ('CI'), ('APPROVAL'), ('BUILD'), ('PRE_DEPLOY'), ('DEPLOY')) AS s (name);

-- 배포 기록 목록(최신 순)과 칸별 보관 정리에 쓴다
CREATE INDEX idx_app_deployments_app_created ON app_deployments (app_id, created_at DESC, id DESC);
CREATE INDEX idx_app_deployments_cell_created ON app_deployments (service_id, environment_id, created_at DESC, id DESC);
