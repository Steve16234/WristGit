#!/bin/bash
set -Eeuo pipefail
umask 077
export LC_ALL=C
die() { printf 'WristGit: %s\n' "$*" >&2; exit 1; }
[[ $(id -u) == 0 ]] || die '请使用 root 执行'
for c in curl openssl ss systemctl awk grep sed sha256sum tar mkdir install mktemp nice timeout runuser; do
    command -v "$c" >/dev/null || die "缺少依赖：$c"
done
service=wristgit-relay.service
program=/opt/wristgit-relay
config=/etc/wristgit-relay
unit=/etc/systemd/system/$service
port=14312
[[ $(systemctl show -p FragmentPath --value "$service") == "$unit" ]] || die '未找到预期的 WristGit 服务'
[[ $(id -gn wristgit-relay) == wristgit-relay ]] || die '未找到已有的专用账号'
for d in "$program" "$config"; do
    [[ -d "$d" && ! -L "$d" ]] || die "目录异常：$d"
done
for f in "$program/relay" "$unit" "$config/token" "$config/cert.pem" "$config/key.pem" "$config/cert_sha256.txt"; do
    [[ -f "$f" && ! -L "$f" ]] || die "文件异常：$f"
done
systemctl stop "$service"
[[ -z "$(ss -H -ltn "sport = :$port")" ]] || die '14312 端口已有其他监听者'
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
base=https://raw.githubusercontent.com/Steve16234/WristGit/94cbc4c8abe94bfebbe480e08932daee8f92727e/relay
mkdir "$work/server"
for f in go.mod main.go main_test.go; do
    fetch "$base/server/$f" "$work/server/$f"
done
fetch "$base/setup.sh" "$work/setup.sh"
cd "$work/server"
# Use existing service user with direct, group-restricted files (no bind mounts).
sed -i 's|"/run/wristgit-relay/|"/etc/wristgit-relay/|g; s|":8443"|":14312"|; s|log.Fatal("invalid relay TLS files")|log.Fatalf("invalid relay TLS files: %v", err)|' main.go
sed -i '/config := &tls.Config/i\    if len(os.Args) == 2 && os.Args[1] == "--check-tls" { log.Print("WristGit TLS and token OK"); return }' main.go
grep -q -- '--check-tls' main.go || die '验证入口未生成'
nice -n 15 "$compiler" test -p 1 ./...
nice -n 15 "$compiler" build -p 1 -trimpath -ldflags='-s -w' -o "$work/relay" .
# Deliberately do not regenerate the token or key.
chown root:wristgit-relay "$config"
chmod 750 "$config"
for f in token cert.pem key.pem; do
    chown root:wristgit-relay "$config/$f"
    chmod 640 "$config/$f"
done
backup=$(mktemp -d /root/wristgit-relay-repair.XXXXXX)
cp -p "$program/relay" "$backup/relay"
cp -p "$unit" "$backup/$service"
printf '备份：%s\n' "$backup"
install -m 755 "$work/relay" "$program/relay"
# Test token and certificate parsing as the service account, before startup.
runuser -u wristgit-relay -- "$program/relay" --check-tls || die 'TLS 检查未通过；请反馈上方的具体错误（不要分享密钥或令牌）'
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
ExecStart=/opt/wristgit-relay/relay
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
systemctl enable --now "$service"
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
printf '\n修复成功！端口：%s\n证书指纹：%s\n访问令牌请私下查看：cat %s/token\n' "$port" "$expected" "$config"
