-- 삭제된 DB를 백업에서 되살려 만든 DB면 그 백업의 하위 자원 표기 `{삭제된 DB GRN}/{backup id}`를 남긴다 (11.12)
ALTER TABLE databases ADD COLUMN recovered_from VARCHAR(64);
