# WristGit private GitHub relay

Optional self-hosted TLS CONNECT relay for WristGit. It accepts HTTPS CONNECT on port 443 for api.github.com, github.com, objects.githubusercontent.com, pipelines.actions.githubusercontent.com, results-receiver.actions.githubusercontent.com, avatars.githubusercontent.com, release-assets.githubusercontent.com, raw.githubusercontent.com, codeload.github.com and productionresultssa followed by 1–5 digits under blob.core.windows.net. The latter hosts serve signed Actions log and artifact downloads; release-assets and codeload serve release assets and source archives; avatars serves public profile images. The client only sends the GitHub login token to api.github.com and never forwards it after a redirect. WristGit authenticates to the relay with a deployment-specific token and pins the relay's certificate SHA-256 fingerprint. After CONNECT, GitHub's own TLS connection runs *inside* the tunnel; the relay does not terminate that TLS session and never sees the GitHub login token or API contents.

This is not a VPN, an open forward proxy, or a mirror. It requires a host with working Internet access, DNS, Docker Engine and the Compose plugin. The relay does not guarantee faster GitHub connections; measure from the watch.

## 更新文件服务

`--native` 安装还会在 **14313** 端口启动独立的 HTTPS 更新文件服务，用于分发 WristGit 新版本 APK（内容与 GitHub Releases 附件相同）。它使用独立证书 `update-cert.pem`/`update-key.pem`（`update-native.sh` 在缺失时生成，证书 SAN 为服务器公网 IP；应用与 CI 固定该证书）。`GET /update/WristGit-<版本>.apk` 公开下载；`PUT` 同一路径需要 `Authorization: Bearer <relay token>`（与线路令牌相同），只接受 `WristGit-*.apk` 文件名、10 KB–128 MB 且以 APK/ZIP 文件头开始的内容，保存到 `/var/lib/wristgit-relay/updates`（由 systemd `StateDirectory=wristgit-relay` 提供可写目录）。Docker 与非 `--native` 模式不启动该服务；服务未启动或下载失败时应用回退 GitHub Releases。

## 更新以支持 Actions 日志

更新 APK 和服务端后，任务与步骤日志均经加速线路传输。旧服务端会拒绝日志存储域名。客户端不会自动切回直连，也不会向存储地址转发 GitHub 登录令牌。中继只校验目标主机和端口，无法读取加密请求路径。

- 标准原生安装（systemd 的 WristGit 服务以 --native 启动）：在服务器解压更新包，进入解压目录执行 `sudo bash update-native.sh`。脚本检查现有证书和令牌、备份原程序、重启服务；缺失更新证书时会生成它，并补上 `StateDirectory` 让更新文件服务可写。仅适用已有的标准安装。不要重新运行初始化脚本。
- Docker Compose：将更新包的 server 目录覆盖到原部署的 server 目录，保留原 .env 和 secrets。在原部署目录运行 `docker compose up -d --build relay`。
- 更新后在手表打开已完成任务的日志验证。设置中的线路测试只检查 GitHub API。

## Install (Linux host)

1. Copy this `relay/` directory (source only) to a new, dedicated location. Do not use an existing service's Compose directory.
2. Run `./setup.sh` there once. This requires OpenSSL and creates a unique 256-bit relay token and self-signed TLS certificate (825-day validity). It refuses to replace an existing identity. Keep the generated `secrets/` directory private; never commit or share the token or certificate private key.
3. Check the intended TCP port is free (default **14312**):
   ```sh
   ss -ltn 'sport = :14312'
   docker compose -p wristgit-relay ps
   ```
   If occupied, set `WRISTGIT_RELAY_PORT=another-free-port` in this directory's `.env` (and use that new port below). Do not stop another process. The Compose project name is dedicated; ensure an existing same-name project is not someone's installation.
4. By default the container binds only to loopback (127.0.0.1). Only after the host owner authorizes the external port, set `WRISTGIT_RELAY_BIND=0.0.0.0` in this directory’s private `.env` (or bind to the host’s approved VPN/interface address for private access), then run:
   ```sh
   docker compose config --quiet
   docker compose up -d --build
   docker compose ps
   docker compose logs --tail=20 relay
   ```
   Docker publishes this port on the selected host interface; an explicit non-loopback bind may make it reachable externally. Docker may install its standard port-publishing/NAT rules. This project does not manually change firewall settings, the SSH daemon, reverse proxy or other containers. For remote access use an already-authorized reachable host and port; consult the host owner if additional network policy is needed.
5. Configure the watch's optional relay using the host address, external port, the exact contents of `secrets/token` and the exact lowercase 64-hex SHA-256 from `secrets/cert_sha256.txt`. The pin is the complete DER-encoded certificate fingerprint, not the public-key hash. Transfer the token privately; do not paste it into issues, chats, screenshots or command arguments. The watch must still verify GitHub's inner HTTPS certificate normally.

Example deployment check on the host (does not expose the token):
```sh
openssl s_client -connect 127.0.0.1:14312 </dev/null 2>/dev/null |
    openssl x509 -outform DER | openssl dgst -sha256 -r
```
Compare the result with `secrets/cert_sha256.txt`. Use the app to verify actual GitHub API access via the relay. If bound to a specific interface rather than loopback, use that interface address for the check.

## Limits and isolation

- TLS 1.2+, restricted destination allowlist, port 443 only.
- Per-IP concurrency is limited to 6 simultaneous tunnels; there is no global concurrent-connection cap or connection-rate limit. Bounded 8 KiB CONNECT headers, 10-second initial and upstream timeouts, 60-second directional idle timeout and 30-minute maximum tunnel lifetime (long downloads may use it).
- DNS results must all be public global addresses; the server dials the resolved address directly and does not re-resolve when connecting.
- Dedicated Docker Compose project, nonroot scratch image, no capabilities, no-new-privileges, read-only root files and secrets, CPU/memory/PID limits. Credentials, destination content and headers are never logged. It does not need a host mount beyond its own three secret files.
- Keep the secrets directory mode 0700. Its individual read-only files are readable only through that directory by the owner (and mounted in the dedicated container for nonroot use). Other root/daemon administrators can still access them; this is not a security boundary against the host administrator.

## Stop, update or rotate

From **this relay directory only**, stop and remove only this dedicated project:
```sh
docker compose down
```
This preserves the deployment credentials. Do not remove shared volumes, prune Docker globally or change unrelated services. For a routine source update, retain these secrets and rebuild with `docker compose up -d --build`; the client's pin is unchanged.

For a compromised token or certificate expiry, stop the relay, move its private secrets directory to a secure location outside the source tree, run `./setup.sh`, restart, and reconfigure all authorized watches with the new token and pin. Disable relay mode on the watch to go back to direct GitHub API access.

## Local tests

Run `cd server && go test ./...` with Go 1.23 or later. The Docker build also runs these tests; they do not require GitHub connectivity or deployment.
