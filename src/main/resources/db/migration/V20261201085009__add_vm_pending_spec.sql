-- 접수했지만 끝나지 않은 사양 변경의 목표 값 (Contracts-V2 openapi/vm.yaml 4.12)
-- 끝나지 않은 동안 한도는 지금 값과 이 값 중 큰 쪽으로 센다. 작업이 끝나면 비운다
ALTER TABLE vms
    ADD COLUMN pending_vcpu   INTEGER CHECK (pending_vcpu > 0),
    ADD COLUMN pending_ram_gb INTEGER CHECK (pending_ram_gb > 0),
    ADD COLUMN pending_ssd_gb INTEGER CHECK (pending_ssd_gb > 0);
