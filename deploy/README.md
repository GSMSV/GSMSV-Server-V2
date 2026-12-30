# 서버 배포

CI가 통과하면 GitHub 호스팅 runner가 이미지를 만들어 GHCR에 올리고 출처 증명(attestation)을 남긴다. 서버는 2분마다 자기 브랜치의 이미지를 확인하고, 바뀌었으면 검증한 뒤 교체한다.

- 운영 서버는 `main`, 개발 서버는 `develop` 이미지만 받는다
- 이 저장소의 `ci.yml`이 그 브랜치에서 만든 이미지가 아니면 받지 않는다
- 마지막으로 배포한 커밋보다 오래된 이미지는 받지 않는다. 일부러 내릴 때는 `pin`을 쓴다
- 상태 확인에 실패하면 이전 이미지로 되돌리고, 같은 이미지는 다시 시도하지 않는다

## 서버의 파일

모두 root만 읽고 쓴다.

| 경로 | 내용 |
|---|---|
| `/etc/gsmsv/app.env` | 앱 환경 변수. 한 줄에 `이름=값` 하나. 여러 줄 PEM은 줄바꿈을 지워 넣는다 |
| `/etc/gsmsv/channel` | `main` 또는 `develop` |
| `/etc/gsmsv/ghcr-token` | `read:packages` 권한만 있는 토큰 |
| `/etc/gsmsv/pin` | (선택) 고정할 이미지 digest |
| `/var/lib/gsmsv-deploy/` | `current`, `previous`, `failed` digest, 브랜치에서 마지막으로 배포한 `commit`, 지금 쓰는 compose 파일 |

## 설치

Docker(compose·buildx 플러그인), `gh`(`attestation verify --source-ref` 지원 버전), `curl`이 필요하다. 개발 서버에서 먼저 확인한 뒤 운영 서버를 옮긴다.

1. 기존 배포를 멈춘다. 두 방식이 함께 돌면 서로 덮어쓴다
2. 지금 쓰는 환경 파일을 옮긴다. **GitHub에 저장한 값은 다시 읽을 수 없으니 이 파일을 확인하기 전에 GitHub 쪽 값을 지우지 않는다**

   ```bash
   sudo install -d -m 700 /etc/gsmsv
   sudo install -m 600 <기존 배포 디렉터리>/.env /etc/gsmsv/app.env
   echo develop | sudo tee /etc/gsmsv/channel     # 운영 서버는 main
   sudo install -m 600 /dev/null /etc/gsmsv/ghcr-token
   sudoedit /etc/gsmsv/ghcr-token
   ```

3. 검토한 커밋의 스크립트와 unit을 설치한다. 스크립트는 자동으로 갱신되지 않으니 바뀌면 다시 설치한다

   ```bash
   sudo install -m 755 deploy/pull-deploy.sh /usr/local/sbin/gsmsv-pull-deploy
   sudo install -m 644 deploy/systemd/gsmsv-deploy.* /etc/systemd/system/
   sudo systemctl daemon-reload
   ```

4. 한 번 직접 실행해 `attestation 검증 통과 → digest pull`과 `배포 성공`이 나오는지 보고 timer를 켠다

   ```bash
   sudo systemctl start gsmsv-deploy.service; sudo journalctl -u gsmsv-deploy.service -n 50
   sudo systemctl enable --now gsmsv-deploy.timer
   ```

5. 기존 배포 디렉터리의 `.env`를 지운다

## 운영

- 로그: `journalctl -u gsmsv-deploy.service`. 실패는 `systemctl status gsmsv-deploy.service`에도 남는다
- 환경 변수를 고친 뒤 적용: `sudo gsmsv-pull-deploy --force`
- 되돌리기: digest를 `pin`에 적는다. 다음 주기에 그 이미지로 바뀌고, 파일을 지울 때까지 새 이미지를 받지 않는다. 출처 증명이 없는 옛 이미지로는 되돌릴 수 없다

  ```bash
  sudo cp /var/lib/gsmsv-deploy/previous /etc/gsmsv/pin
  ```
