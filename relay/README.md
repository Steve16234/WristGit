# WristGit 私有 GitHub 加速线路 / WristGit private GitHub relay

WristGit 可选的自建 TLS CONNECT 加速线路。它只接受目标端口 443 的 HTTPS CONNECT：api.github.com、github.com、objects.githubusercontent.com、pipelines.actions.githubusercontent.com、results-receiver.actions.githubusercontent.com、avatars.githubusercontent.com、release-assets.githubusercontent.com、raw.githubusercontent.com、codeload.github.com，以及 blob.core.windows.net 下 productionresultssa 后接 1–5 位数字的主机。其中日志与产物存储主机用于下载带签名的 Actions 日志和产物，release-assets 与 codeload 用于 release 附件和源码包，avatars 用于公开头像。客户端只把 GitHub 登录令牌发往 api.github.com，重定向后不再转发。WristGit 用部署专属令牌认证线路，并固定线路证书的 SHA-256 指纹。CONNECT 之后，GitHub 自己的 TLS 连接在隧道内运行；线路不终止该 TLS 会话，也看不到 GitHub 登录令牌或 API 内容。

Optional self-hosted TLS CONNECT relay for WristGit. It accepts HTTPS CONNECT on port 443 for api.github.com, github.com, objects.githubusercontent.com, pipelines.actions.githubusercontent.com, results-receiver.actions.githubusercontent.com, avatars.githubusercontent.com, release-assets.githubusercontent.com, raw.githubusercontent.com, codeload.github.com and productionresultssa followed by 1–5 digits under blob.core.windows.net. The latter hosts serve signed Actions log and artifact downloads; release-assets and codeload serve release assets and source archives; avatars serves public profile images. The client only sends the GitHub login token to api.github.com and never forwards it after a redirect. WristGit authenticates to the relay with a deployment-specific token and pins the relay's certificate SHA-256 fingerprint. After CONNECT, GitHub's own TLS connection runs *inside* the tunnel; the relay does not terminate that TLS session and never sees the GitHub login token or API contents.

本线路不是 VPN、开放正向代理或镜像。需要一台可访问互联网并具备可用 DNS 的主机。它可以作为原生 systemd 服务运行（systemd 245 及以上，无需 Docker），也可以用 Docker 和 Compose 插件运行。线路不保证 GitHub 连接更快，请从手表实测。

This is not a VPN, an open forward proxy, or a mirror. It requires a host with working Internet access and DNS. It can run as a native systemd service (systemd 245+, no Docker) or in Docker with the Compose plugin. The relay does not guarantee faster GitHub connections; measure from the watch.

## 一键部署 / One-command install

全新服务器（root SSH、Linux x86_64/arm64、systemd 245+；无 Docker、无 Go）：下载已测试的 CI 二进制并启用定时自动更新。安装器拒绝覆盖任何现有线路和证书；仅绑定线路端口 TCP 14312，不修改防火墙。运行前请确认共享主机的端口使用许可。 / Fresh host only; uses a CI-built binary, refuses to overwrite an existing installation, and enables the update timer.

```bash
(f=$(mktemp) && trap 'rm -f "$f"' EXIT && curl -fsSL https://raw.githubusercontent.com/Steve16234/WristGit/a6411c94426757961997c1547314bcc8a2504e7f/relay/install-prebuilt.sh -o "$f" && echo "fa2f42b7f529a7204daa1bf9d7fc16962ee205ad693cef98c07bf77f2cdbd2a1  $f" | sha256sum -c - && bash "$f")
```

已有健康运行的标准 `--native` 服务，应仅启用自动更新，不重新初始化。 / For an existing healthy native service, enable automatic updates without regenerating credentials:

```bash
(f=$(mktemp) && trap 'rm -f "$f"' EXIT && curl -fsSL https://raw.githubusercontent.com/Steve16234/WristGit/6972ce84e25d1126ce8bfadf4e581e08a4da7ae0/relay/auto-update.sh -o "$f" && echo "a72daab89d1d026c3f016956ddd748209c9c39cdd0fac3c70b292dae278d900b  $f" | sha256sum -c - && bash "$f" --install)
```

初次启用后约每五分钟检查 GitHub 发布的新服务器二进制，核对 CI 发布者与源码标签、SHA-256 及本机 TLS 健康状态，失败回滚。/ After installation, checks for new CI-built binaries roughly every five minutes and rolls back if local TLS checks fail.

## 更新文件服务 / Update file service

`--native` 安装还会在 **14313** 端口启动独立的 HTTPS 更新文件服务，用于分发 WristGit 新版本 APK（内容与 GitHub Releases 附件相同）。它使用独立证书 `update-cert.pem`/`update-key.pem`（`update-native.sh` 在缺失时生成，证书 SAN 为服务器公网 IP；应用与 CI 固定该证书）。`GET /update/WristGit-<版本>.apk` 公开下载；`PUT` 同一路径需要 `Authorization: Bearer <relay token>`（与线路令牌相同），只接受 `WristGit-*.apk` 文件名、10 KB–128 MB 且以 APK/ZIP 文件头开始的内容，保存到 `/var/lib/wristgit-relay/updates`（由 systemd `StateDirectory=wristgit-relay` 提供可写目录）。Docker 与非 `--native` 模式不启动该服务；服务未启动或下载失败时应用回退 GitHub Releases。

A `--native` installation also starts a separate HTTPS update file service on port **14313** for WristGit release APKs (the same content as the GitHub Releases assets). It uses its own certificate `update-cert.pem`/`update-key.pem` (`update-native.sh` generates it when missing; its SAN is the server's public IP; the app and CI pin this certificate). `GET /update/WristGit-<version>.apk` is public; `PUT` to the same path requires `Authorization: Bearer <relay token>` (the same token as the relay) and accepts only `WristGit-*.apk` names, 10 KB–128 MB, starting with an APK/ZIP header, stored under `/var/lib/wristgit-relay/updates` (writable through the systemd `StateDirectory=wristgit-relay`). Docker and non-`--native` modes do not start this service; when it is not running or a download fails, the app falls back to GitHub Releases.

## CI 自动更新服务端 / Automatic server binary updates

服务端源码（`relay/server/**`）或自动更新工作流变更推到 main 时，`Relay binary CI` 先运行 Go 测试，再交叉编译 Linux amd64 / arm64 二进制并发布带 SHA-256 校验清单的独立、不可覆盖的 **relay-build-...** prerelease。它不是 Android Release，不影响应用的最新版检查。手动触发该工作流也可生成当前版本二进制。

On changes to relay server source on main, Relay binary CI tests the code and cross-compiles Linux amd64 and arm64. It publishes an immutable server-build prerelease with SHA-256 checksums, separate from the Android latest release.

已有标准 `--native` systemd 服务（且当前正在正常运行）的服务器，只需一次用 root 执行本目录的 `sudo bash auto-update.sh --install`。脚本安装独立的 `wristgit-relay-auto-update.timer`，约每五分钟检查公开 GitHub 仓库中由 CI 发布的服务器二进制；自动选择当前 CPU 架构，核对 release 标签、SHA-256、现有凭据和 TLS 端口，自检通过才保留新程序，失败则回退 `/opt/wristgit-relay/relay.previous`。只替换并重启 `wristgit-relay.service`；不创建新账号，不需要 Docker、Go、GitHub/SSH 密码，不更改防火墙，也不通过 APK 公开内置令牌授权上传可执行文件。服务器需有 HTTPS 出网和 curl、python3、OpenSSL 等基础命令，信任 GitHub 仓库的发布权限。

For an existing healthy standard native deployment, review and run `sudo bash auto-update.sh --install` once. The dedicated timer pulls CI builds every five minutes, verifies the release tag/checksum and native credentials, replaces only the root-owned relay binary, restarts only the relay service, and rolls back on failed TLS health checks. No Docker, Go compiler, SSH key, new service account or firewall change is required. Trust is placed in this repository's GitHub release permissions; downloaded binaries are not run as root.

```sh
systemctl status wristgit-relay-auto-update.timer --no-pager
journalctl -u wristgit-relay-auto-update.service -n 30 --no-pager
sudo systemctl disable --now wristgit-relay-auto-update.timer
```

关闭定时器不会停止线路服务；更新脚本仅支持既有标准原生安装，不会主动启动当前已停机的线路。

## 更新服务端 / Updating the server

当前服务端支持 Actions 任务与步骤日志经线路传输，以及 14313 更新文件服务。旧服务端会拒绝日志存储域名，也不会提供更新文件服务。客户端不会自动切回直连，也不会向存储地址转发 GitHub 登录令牌。中继只校验目标主机和端口，无法读取加密请求路径。

The current server supports Actions job and step logs through the relay and the 14313 update file service. An older server rejects the log storage domains and does not provide the update file service. The client does not fall back to a direct connection and never forwards the GitHub login token to storage addresses. The relay only checks the target host and port and cannot read encrypted request paths.

- 标准原生安装（systemd 的 WristGit 服务以 --native 启动）：在服务器解压更新包，进入解压目录执行 `sudo bash update-native.sh`。脚本检查现有证书和令牌、备份原程序、重启服务；缺失更新证书时会生成它，并补上 `StateDirectory` 让更新文件服务可写。仅适用已有的标准安装。不要重新运行初始化脚本。
- Standard native installation (the systemd WristGit service started with `--native`): unpack the update package on the server and run `sudo bash update-native.sh` in the unpacked directory. The script checks the existing certificate and token, backs up the old binary and restarts the service; it generates the update certificate when missing and adds `StateDirectory` so the update file service can write. Only applies to an existing standard installation. Do not rerun the initialization script.
- Docker Compose：将更新包的 server 目录覆盖到原部署的 server 目录，保留原 .env 和 secrets。在原部署目录运行 `docker compose up -d --build relay`。
- Docker Compose: overwrite the original deployment's `server` directory with the update package's `server` directory and keep the existing `.env` and `secrets`. Run `docker compose up -d --build relay` in the original deployment directory.
- 更新后在手表打开已完成任务的日志验证。设置中的线路测试只检查 GitHub API。
- After updating, open the log of a completed job on the watch to verify. The relay test in settings only checks the GitHub API.

## 原生 systemd 手动安装（旧版源码编译方式） / Manual systemd install (legacy source build)

项目自用的线路（154.222.27.191）以原生 systemd 服务运行，监听 **14312**；安装的服务单元以 `--native` 启动，因此当前服务端二进制还会启动 14313 更新文件服务（见上文）。

The project's own relay (154.222.27.191) runs as a native systemd service. It listens on **14312**; the installed unit starts the server with `--native`, so a current server binary also runs the 14313 update file service (see above).

1. 在主机上创建专用服务账号：
   ```sh
   sudo useradd --system --user-group --no-create-home --shell /usr/sbin/nologin wristgit-relay
   ```
2. 将本目录复制到主机并运行 `sudo bash deploy-native.sh`。脚本下载并测试固定提交的服务端源码、编译二进制，用 `relay --init-native-credentials` 生成并校验令牌与 TLS 证书，安装 `/opt/wristgit-relay/relay` 与 `/etc/wristgit-relay/{token,cert.pem,key.pem,cert_sha256.txt}`，写入 `/etc/systemd/system/wristgit-relay.service`，启动并校验实际提供的证书。已有的 `/opt/wristgit-relay`、`/etc/wristgit-relay` 或服务单元会先移到 `/root/wristgit-relay-backup.*` 目录。随后按上文用 `sudo bash update-native.sh` 应用最新的线路更新包，安装包含更新文件服务的当前服务端二进制。
3. 在手表上填写主机地址、端口 **14312**、`/etc/wristgit-relay/token` 中的令牌和 `/etc/wristgit-relay/cert_sha256.txt` 中的小写 SHA-256 指纹。请私下传输；手表仍需正常校验 GitHub 内层 HTTPS 证书。

1. Create the dedicated service account on the host:
   ```sh
   sudo useradd --system --user-group --no-create-home --shell /usr/sbin/nologin wristgit-relay
   ```
2. Copy this `relay/` directory to the host and run `sudo bash deploy-native.sh`. The script downloads and tests the pinned server source, builds the binary, generates and validates the token and TLS certificate with `relay --init-native-credentials`, installs `/opt/wristgit-relay/relay` and `/etc/wristgit-relay/{token,cert.pem,key.pem,cert_sha256.txt}`, writes `/etc/systemd/system/wristgit-relay.service`, starts it and checks the certificate actually served. An existing `/opt/wristgit-relay`, `/etc/wristgit-relay` or unit is moved to a `/root/wristgit-relay-backup.*` directory first. Then apply the latest relay update package with `sudo bash update-native.sh` (see above) to install the current server binary, including the update file service.
3. Configure the watch with the host address, port **14312**, the token in `/etc/wristgit-relay/token` and the lowercase SHA-256 from `/etc/wristgit-relay/cert_sha256.txt`. Transfer them privately; the watch must still verify GitHub's inner HTTPS certificate normally.

`install-native.sh` 是早期面向全新主机的隔离式一键安装脚本。它使用 systemd `DynamicUser` 和只读凭据挂载，启动线路时不带 `--native`，因此不会启动 14313 更新文件服务。需要更新文件服务时请使用 `deploy-native.sh`。

`install-native.sh` is the earlier isolated one-command installer for a fresh host. It uses a systemd `DynamicUser` with read-only credential mounts and runs the relay without `--native`, so it does not start the 14313 update file service. Use `deploy-native.sh` when the update file service is needed.

## Docker 安装（Linux 主机） / Install with Docker (Linux host)

1. 只把本 `relay/` 目录的源码复制到一个新的专用位置，不要使用已有服务的 Compose 目录。
2. 在那里运行一次 `./setup.sh`。该脚本需要 OpenSSL，会生成唯一的 256 位线路令牌和自签名 TLS 证书（有效期 825 天），且不会替换已有身份。请妥善保管生成的 `secrets/` 目录；不要提交或分享令牌和证书私钥。
3. 检查目标 TCP 端口空闲（默认 **14312**）：
   ```sh
   ss -ltn 'sport = :14312'
   docker compose -p wristgit-relay ps
   ```
   如果被占用，在本目录的 `.env` 中设置 `WRISTGIT_RELAY_PORT=另一个空闲端口`（下文使用该端口）。不要停止其他进程。Compose 项目名是专用的；请确认同名项目不是他人的安装。
4. 默认容器只绑定回环地址（127.0.0.1）。只有在主机所有者授权开放外部端口后，才在本目录私有的 `.env` 中设置 `WRISTGIT_RELAY_BIND=0.0.0.0`（或绑定到主机获准的 VPN/网卡地址），然后运行：
   ```sh
   docker compose config --quiet
   docker compose up -d --build
   docker compose ps
   docker compose logs --tail=20 relay
   ```
   Docker 会在选定的主机接口上发布该端口；显式绑定非回环地址可能使线路可从外部访问。Docker 可能安装其标准的端口发布/NAT 规则。本项目不会手动修改防火墙、SSH 守护进程、反向代理或其他容器。远程访问请使用已获授权且可达的主机和端口；如需额外网络策略，请咨询主机所有者。
5. 在手表上配置可选线路：主机地址、外部端口、`secrets/token` 的确切内容，以及 `secrets/cert_sha256.txt` 中的确切小写 64 位十六进制 SHA-256。该指纹是完整 DER 编码证书的指纹，不是公钥哈希。请私下传输令牌；不要粘贴到 issue、聊天、截图或命令行参数中。手表仍需正常校验 GitHub 内层 HTTPS 证书。

1. Copy this `relay/` directory (source only) to a new, dedicated location. Do not use an existing service's Compose directory.
2. Run `./setup.sh` there once. This requires OpenSSL and creates a unique 256-bit relay token and self-signed TLS certificate (825-day validity). It refuses to replace an existing identity. Keep the generated `secrets/` directory private; never commit or share the token or certificate private key.
3. Check the intended TCP port is free (default **14312**):
   ```sh
   ss -ltn 'sport = :14312'
   docker compose -p wristgit-relay ps
   ```
   If occupied, set `WRISTGIT_RELAY_PORT=another-free-port` in this directory's `.env` (and use that new port below). Do not stop another process. The Compose project name is dedicated; ensure an existing same-name project is not someone's installation.
4. By default the container binds only to loopback (127.0.0.1). Only after the host owner authorizes the external port, set `WRISTGIT_RELAY_BIND=0.0.0.0` in this directory's private `.env` (or bind to the host's approved VPN/interface address for private access), then run:
   ```sh
   docker compose config --quiet
   docker compose up -d --build
   docker compose ps
   docker compose logs --tail=20 relay
   ```
   Docker publishes this port on the selected host interface; an explicit non-loopback bind may make it reachable externally. Docker may install its standard port-publishing/NAT rules. This project does not manually change firewall settings, the SSH daemon, reverse proxy or other containers. For remote access use an already-authorized reachable host and port; consult the host owner if additional network policy is needed.
5. Configure the watch's optional relay using the host address, external port, the exact contents of `secrets/token` and the exact lowercase 64-hex SHA-256 from `secrets/cert_sha256.txt`. The pin is the complete DER-encoded certificate fingerprint, not the public-key hash. Transfer the token privately; do not paste it into issues, chats, screenshots or command arguments. The watch must still verify GitHub's inner HTTPS certificate normally.

在主机上执行部署检查（不会暴露令牌）：

Example deployment check on the host (does not expose the token):
```sh
openssl s_client -connect 127.0.0.1:14312 </dev/null 2>/dev/null |
    openssl x509 -outform DER | openssl dgst -sha256 -r
```

将结果与 `secrets/cert_sha256.txt` 比较。用应用验证经线路访问 GitHub API 的实际连通性。如果绑定到特定接口而非回环地址，请用该接口地址检查。

Compare the result with `secrets/cert_sha256.txt`. Use the app to verify actual GitHub API access via the relay. If bound to a specific interface rather than loopback, use that interface address for the check.

## 限制与隔离 / Limits and isolation

- 支持 TLS 1.2 及以上；目标主机白名单受限；仅允许 443 端口。
- 单个 IP 最多同时 6 条隧道；没有全局并发上限，也没有连接速率限制。CONNECT 请求头最大 8 KiB，初始与上游超时 10 秒，单向空闲超时 60 秒，隧道最长寿命 30 分钟（大文件下载可能用满）。
- DNS 解析结果必须全部是公网全局地址；服务端直接拨号解析出的地址，连接时不再重新解析。
- 使用专用的 Docker Compose 项目、非 root scratch 镜像、无 capabilities、no-new-privileges、只读根文件系统和只读凭据，并限制 CPU、内存和 PID。凭据、目标内容和请求头永不写入日志。除自身三个凭据文件外不需要主机挂载。
- 保持 `secrets` 目录权限为 0700。其中各个只读文件只能通过该目录由所有者读取（并以只读方式挂载到专用容器供非 root 用户使用）。其他 root/守护进程管理员仍可访问；这不是针对主机管理员的安全边界。

- TLS 1.2+, restricted destination allowlist, port 443 only.
- Per-IP concurrency is limited to 6 simultaneous tunnels; there is no global concurrent-connection cap or connection-rate limit. Bounded 8 KiB CONNECT headers, 10-second initial and upstream timeouts, 60-second directional idle timeout and 30-minute maximum tunnel lifetime (long downloads may use it).
- DNS results must all be public global addresses; the server dials the resolved address directly and does not re-resolve when connecting.
- Dedicated Docker Compose project, nonroot scratch image, no capabilities, no-new-privileges, read-only root files and secrets, CPU/memory/PID limits. Credentials, destination content and headers are never logged. It does not need a host mount beyond its own three secret files.
- Keep the secrets directory mode 0700. Its individual read-only files are readable only through that directory by the owner (and mounted in the dedicated container for nonroot use). Other root/daemon administrators can still access them; this is not a security boundary against the host administrator.

## 停止、更新与轮换 / Stop, update or rotate

Docker：只在**本线路目录**中停止并移除这个专用项目：

Docker: from **this relay directory only**, stop and remove only this dedicated project:
```sh
docker compose down
```

这会保留部署凭据。不要移除共享卷、全局清理 Docker 或更改无关服务。日常源码更新时保留这些凭据，重新运行 `docker compose up -d --build`；客户端固定的指纹不变。

This preserves the deployment credentials. Do not remove shared volumes, prune Docker globally or change unrelated services. For a routine source update, retain these secrets and rebuild with `docker compose up -d --build`; the client's pin is unchanged.

原生 systemd：用 `sudo systemctl stop wristgit-relay` 停止。日常更新时按上文在更新包目录运行 `sudo bash update-native.sh`，线路证书和令牌保持不变。要轮换原生身份，先停止服务，把 `/etc/wristgit-relay` 移到源码树之外的安全位置，再次运行 `sudo bash deploy-native.sh` 生成新凭据，然后重新配置所有获授权的手表。14313 更新证书是独立的，并由应用固定：如果更换，需要同步更新仓库中的 `relay/update-cert.pem` 并重新构建应用。

Native systemd: stop with `sudo systemctl stop wristgit-relay`. For a routine update, run `sudo bash update-native.sh` from the release package as described above; the relay certificate and token are kept. To rotate the native identity, stop the service, move `/etc/wristgit-relay` to a secure location outside the source tree, run `sudo bash deploy-native.sh` again to generate new credentials, then reconfigure all authorized watches. The 14313 update certificate is separate and is pinned by the app: if it is replaced, update `relay/update-cert.pem` in the repository and rebuild the app.

令牌泄露或证书过期（Docker）：停止线路，把私有的 `secrets` 目录移到源码树之外的安全位置，运行 `./setup.sh`，重启，然后用新令牌和指纹重新配置所有获授权的手表。关闭手表上的线路模式即可恢复直连 GitHub API。

For a compromised token or certificate expiry (Docker), stop the relay, move its private secrets directory to a secure location outside the source tree, run `./setup.sh`, restart, and reconfigure all authorized watches with the new token and pin. Disable relay mode on the watch to go back to direct GitHub API access.

## 本地测试 / Local tests

在 `server` 目录运行 `go test ./...`，需要 Go 1.23 或更高版本。Docker 构建也会运行这些测试；测试不需要连接 GitHub，也不需要实际部署。原生安装脚本（`deploy-native.sh` 和 `install-native.sh`）会从固定提交编译服务端，并在安装前运行同样的 Go 测试。

Run `cd server && go test ./...` with Go 1.23 or later. The Docker build also runs these tests; they do not require GitHub connectivity or deployment. The native installers (`deploy-native.sh` and `install-native.sh`) compile the server from pinned source and run the same Go tests before installing.
