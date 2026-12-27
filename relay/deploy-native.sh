#!/bin/bash
# Native deployment for this host: use its existing dedicated service account.
set -Eeuo pipefail
umask 077
export LC_ALL=C
die() { printf 'WristGit: %s\n' "$*" >&2; exit 1; }
[[ $(id -u) == 0 ]] || die '请使用 root 执行'
for c in curl openssl ss systemctl awk grep sha256sum tar mkdir install mktemp nice timeout runuser; do
    command -v "$c" >/dev/null || die "缺少依赖：$c"
done
[[ -d /run/systemd/system ]] || die '需要运行中的 systemd'
[[ $(systemctl --version | awk 'NR==1 {print $2}') -ge 245 ]] || die '需要 systemd 245 或更新版本'
service=wristgit-relay.service
program=/opt/wristgit-relay
config=/etc/wristgit-relay
unit=/etc/systemd/system/$service
port=14312
[[ $(id -gn wristgit-relay 2>/dev/null) == wristgit-relay ]] || die '需要此服务器已有的 wristgit-relay 服务账号；不会创建新账号'
for d in "$program" "$config"; do
    if [[ -e "$d" || -L "$d" ]]; then
        [[ -d "$d" && ! -L "$d" ]] || die "路径异常：$d"
    fi
done
if [[ -e "$unit" || -L "$unit" ]]; then
    [[ -f "$unit" && ! -L "$unit" ]] || die "路径异常：$unit"
fi
fragment=$(systemctl show -p FragmentPath --value "$service" 2>/dev/null || true)
[[ -z "$fragment" || "$fragment" == "$unit" ]] || die '同名服务不属于此安装路径'
[[ -z "$(systemctl show -p DropInPaths --value "$service" 2>/dev/null || true)" ]] || die '存在额外的服务覆盖配置；不自动修改'
if [[ "$fragment" == "$unit" ]]; then
    systemctl stop "$service"
fi
[[ -z "$(ss -H -ltn "sport = :$port")" ]] || die '14312 端口已有其他监听者，不停止其他服务'
work=$(mktemp -d)
trap 'rm -rf -- "$work"' EXIT
trap 'printf "安装中断，请查看上方报错。若已写入服务，使用 systemctl status wristgit-relay 检查。\n" >&2' ERR
fetch() { curl --fail --silent --show-error --location --proto '=https' --proto-redir '=https' --connect-timeout 15 --retry 2 -o "$2" "$1"; }
# Prefer the host's existing Go 1.23+; otherwise use a temporary verified toolchain.
export GOENV=off GOTOOLCHAIN=local GOWORK=off GOFLAGS= CGO_ENABLED=0 GOMAXPROCS=2
export GOCACHE="$work/cache" GOPATH="$work/gopath"
unset GOROOT GOOS GOARCH
if command -v go >/dev/null && go version 2>/dev/null | grep -Eq 'go1\.(2[3-9]|[3-9][0-9])([. ]|$)'; then
    compiler=$(command -v go)
else
    case "$(uname -m)" in
        x86_64) arch=amd64; hash=625e6b3f7170876645a980a9c5813c1bba8b3182ba2d06f002b8dcbb599b9f1f ;;
        aarch64|arm64) arch=arm64; hash=f9d17b1a3568a74cf5ff519f43de64dd6b90460fb0fc875324b3df8aba991428 ;;
        *) die '当前架构需预先安装 Go 1.23+' ;;
    esac
    echo '正在下载临时 Go 编译器，不安装系统软件……'
    fetch "https://go.dev/dl/go1.26.12.linux-$arch.tar.gz" "$work/go.tar.gz"
    printf '%s  %s\n' "$hash" "$work/go.tar.gz" | sha256sum -c -
    tar -xzf "$work/go.tar.gz" -C "$work"
    compiler="$work/go/bin/go"
fi
echo '正在下载并编译 WristGit 服务端（限制编译并行度）……'
base=https://raw.githubusercontent.com/Steve16234/WristGit/14a75e385dc829c4f8cc1521369412c96ba56012/relay
mkdir "$work/server"
for f in go.mod main.go main_test.go native.go native_test.go; do
    fetch "$base/server/$f" "$work/server/$f"
done
cd "$work/server"
nice -n 15 "$compiler" test -p 1 ./...
nice -n 15 "$compiler" build -p 1 -trimpath -ldflags='-s -w' -o "$work/relay" .
# Generate and validate with the exact binary that will serve TLS.
"$work/relay" --init-native-credentials "$work/secrets"
[[ -z "$(ss -H -ltn "sport = :$port")" ]] || die '14312 端口已被占用'
backup=$(mktemp -d /root/wristgit-relay-backup.XXXXXX)
printf '旧部署备份：%s\n' "$backup"
if [[ "$fragment" == "$unit" ]]; then
    systemctl disable --now "$service"
fi
[[ ! -e "$program" ]] || mv "$program" "$backup/program"
[[ ! -e "$config" ]] || mv "$config" "$backup/config"
[[ ! -e "$unit" ]] || mv "$unit" "$backup/$service"
mkdir -m 755 "$program"
mkdir -m 750 "$config"
chown root:wristgit-relay "$config"
install -m 755 "$work/relay" "$program/relay"
for f in token cert.pem key.pem; do
    install -o root -g wristgit-relay -m 640 "$work/secrets/$f" "$config/$f"
done
install -m 600 "$work/secrets/cert_sha256.txt" "$config/cert_sha256.txt"
runuser -u wristgit-relay -- "$program/relay" --check-native || die 'TLS 检查未通过，服务没有启动'
cat > "$unit" <<'UNIT'
[Unit]
Description=WristGit private GitHub relay
After=network-online.target
StartLimitIntervalSec=60s
StartLimitBurst=3

[Service]
Type=simple
User=wristgit-relay
Group=wristgit-relay
ExecStart=/opt/wristgit-relay/relay --native
NoNewPrivileges=yes
ProtectSystem=strict
ProtectHome=yes
PrivateTmp=yes
CapabilityBoundingSet=
CPUQuota=50%
MemoryMax=64M
TasksMax=64
Restart=on-failure
RestartSec=5s

[Install]
WantedBy=multi-user.target
UNIT
chmod 644 "$unit"
systemctl daemon-reload
systemctl reset-failed "$service" || true
systemctl enable "$service"
if ! systemctl start "$service"; then
    systemctl stop "$service"
    journalctl -u "$service" -n 12 --no-pager
    die "启动失败，已停止服务"
fi
# Verify the actual certificate served by the new listener.
expected=$(cat "$config/cert_sha256.txt")
actual=
for i in 1 2 3 4 5; do
    timeout 4 openssl s_client -connect "127.0.0.1:$port" -showcerts </dev/null >"$work/peer.pem" 2>/dev/null || true
    actual=$(openssl x509 -in "$work/peer.pem" -outform DER 2>/dev/null | openssl dgst -sha256 -r | awk '{print $1}') || actual=
    [[ "$actual" == "$expected" ]] && break
    sleep 1
done
systemctl is-active --quiet "$service" && [[ "$actual" == "$expected" ]] || { systemctl stop "$service"; journalctl -u "$service" -n 12 --no-pager; die '服务自检失败，已停止，避免重复启动'; }
printf '\n部署成功！端口：%s\n证书指纹：%s\n访问令牌请私下查看：cat %s/token\n' "$port" "$expected" "$config"
printf '不修改防火墙。旧部署保留在 %s。\n' "$backup"
