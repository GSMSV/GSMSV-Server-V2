-- 만들지 못한 VM 표시. 실패한 VM은 한도에 세지 않는데, 삭제를 시작해 deleting이 되어도 다시 세지 않으려고 둔다
ALTER TABLE vms
    ADD COLUMN creation_failed BOOLEAN NOT NULL DEFAULT FALSE;

UPDATE vms SET creation_failed = TRUE WHERE status = 'FAILED';
