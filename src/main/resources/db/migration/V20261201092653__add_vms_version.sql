-- 로더가 돌려준 분리된 VM을 저장할 때 폴러·완료 처리·다른 요청의 변경을 덮어쓰지 않도록 낙관적 잠금 칸을 둔다
ALTER TABLE vms
    ADD COLUMN version BIGINT NOT NULL DEFAULT 0;
