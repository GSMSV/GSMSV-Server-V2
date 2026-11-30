-- VM을 만든 노드와 Proxmox VM 번호. 둘 다 Server가 고른다 (Contracts-V2 policies/kotlin-go-boundary.md 4장)
-- v1에서 옮겨 온 VM처럼 값을 모르는 행이 있을 수 있어 NULL을 받는다
ALTER TABLE vms
    ADD COLUMN node VARCHAR(63),
    ADD COLUMN vmid INTEGER CHECK (vmid >= 100);

-- VM 번호와 내부 IP는 지워지지 않은 VM끼리 겹치면 안 된다. 실패한 VM도 Proxmox에 흔적이 남을 수 있어 지울 때까지 잡아 둔다
CREATE UNIQUE INDEX uq_vms_vmid ON vms (vmid) WHERE deleted_at IS NULL AND vmid IS NOT NULL;
CREATE UNIQUE INDEX uq_vms_internal_ip ON vms (internal_ip) WHERE deleted_at IS NULL AND internal_ip IS NOT NULL;
