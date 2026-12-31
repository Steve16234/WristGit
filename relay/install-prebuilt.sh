#!/usr/bin/env bash
# Fresh native installation from a known CI-built relay binary. Never overwrites an installation.
set -Eeuo pipefail
umask 077
export LC_ALL=C
program=/opt/wristgit-relay
config=/etc/wristgit-relay
unit=wristgit-relay.service
unitfile=/etc/systemd/system/$unit
name=wristgit-relay
fail() { printf 'WristGit: %s\n' "$*" >&2; exit 1; }
[[ $EUID == 0 ]] || fail '请以 root 或 sudo 运行'
for c in curl openssl ss systemctl sha256sum install runuser timeout python3 flock; do
    command -v "$c" >/dev/null || fail "缺少依赖: $c"
done
[[ -d /run/systemd/system ]] || fail '需要 systemd'
[[ $(systemctl --version | awk 'NR==1{print $2}') -ge 245 ]] || fail '需要 systemd 245+'
for p in "$program" "$config" "$unitfile"; do
    [[ ! -e "$p" && ! -L "$p" ]] || fail "已有安装或文件 $p；请使用 auto-update.sh，而非重新初始化"
done
[[ $(systemctl show -p LoadState --value "$unit" 2>/dev/null || true) == not-found ]] || fail '同名服务已存在'
[[ -z "$(ss -H -ltn 'sport = :14312')" ]] || fail '端口 14312 已占用'
case "$(uname -m)" in
    x86_64) arch=amd64; digest=c725aabc389644a5df8bfd8bfeed407ec503817aa2fd114f9d2241f1998aab72 ;;
    aarch64|arm64) arch=arm64; digest=36995d41069be42047f3e6561aea6c8813c835bb8ff5a5318a99168572739add ;;
    *) fail '仅支持 Linux x86_64/arm64' ;;
esac
work=$(mktemp -d)
created=0
healthy=0
cleanup() {
    rc=$?
    trap - EXIT
    if (( created && ! healthy )); then
        systemctl disable --now "$unit" || true
        echo '新服务未通过检查，已停止。保留新安装文件供检查，未影响其他服务。' >&2
    fi
    rm -rf -- "$work"
    exit "$rc"
}
trap cleanup EXIT
trap 'exit 1' HUP INT TERM
chmod 711 "$work"
fetch() { curl --fail --silent --show-error --location --proto '=https' --proto-redir '=https' --connect-timeout 15 --max-time 120 -o "$2" "$1"; }
fetch "https://github.com/Steve16234/WristGit/releases/download/relay-build-1-6972ce84e25d1126ce8bfadf4e581e08a4da7ae0/relay-linux-$arch" "$work/relay"
printf '%s  %s\n' "$digest" "$work/relay" | sha256sum -c -
chmod 755 "$work/relay"
fetch 'https://raw.githubusercontent.com/Steve16234/WristGit/6972ce84e25d1126ce8bfadf4e581e08a4da7ae0/relay/auto-update.sh' "$work/auto-update.sh"
printf '%s  %s\n' a72daab89d1d026c3f016956ddd748209c9c39cdd0fac3c70b292dae278d900b "$work/auto-update.sh" | sha256sum -c -
# This dedicated account is created only if absent. Do not repurpose another account.
if ! id "$name" >/dev/null 2>&1; then
    useradd --system --user-group --no-create-home --shell /usr/sbin/nologin "$name"
fi
[[ $(id -u "$name") != 0 && $(id -gn "$name") == "$name" ]] || fail '服务账号不符合隔离要求'
[[ $(id -G "$name") == "$(id -g "$name")" ]] || fail '已有服务账号具有额外组权限，未安装'
install -d -o "$name" -g "$name" -m 700 "$work/identity"
# Run the downloaded binary only with the service identity, never as root.
runuser -u "$name" -- "$work/relay" --init-native-credentials "$work/identity/secrets"
# Move generated files behind a root-only directory before inspecting/copying.
chmod 700 "$work"
mv -T -- "$work/identity/secrets" "$work/sealed"
[[ -d "$work/sealed" && ! -L "$work/sealed" ]] || fail '凭据目录异常'
chown root:root "$work/sealed"
chmod 700 "$work/sealed"
for f in token cert.pem key.pem cert_sha256.txt; do
    [[ -f "$work/sealed/$f" && ! -L "$work/sealed/$f" && $(stat -c %u "$work/sealed/$f") == "$(id -u "$name")" && $(stat -c %h "$work/sealed/$f") == 1 ]] || fail "凭据文件异常：$f"
done
[[ -z "$(ss -H -ltn 'sport = :14312')" ]] || fail '端口已被占用'
mkdir -m 755 "$program"
mkdir -m 750 "$config"
chown root:"$name" "$config"
install -o root -g root -m 755 "$work/relay" "$program/relay"
for f in token cert.pem key.pem; do
    install -o root -g "$name" -m 640 "$work/sealed/$f" "$config/$f"
done
install -o root -g root -m 600 "$work/sealed/cert_sha256.txt" "$config/cert_sha256.txt"
printf '1\n' > "$program/.auto-update-build"
runuser -u "$name" -- "$program/relay" --check-native
(set -o noclobber; cat > "$unitfile" <<'UNIT'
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
StateDirectory=wristgit-relay
CapabilityBoundingSet=
CPUQuota=50%
MemoryMax=64M
TasksMax=64
Restart=on-failure
RestartSec=5s
[Install]
WantedBy=multi-user.target
UNIT
)
created=1
chmod 644 "$unitfile"
systemctl daemon-reload
systemctl enable --now "$unit"
expected=$(cat "$config/cert_sha256.txt")
actual=
for i in 1 2 3 4 5; do
    timeout 4 openssl s_client -connect 127.0.0.1:14312 -showcerts </dev/null >"$work/peer.pem" 2>/dev/null || true
    actual=$(openssl x509 -in "$work/peer.pem" -outform DER 2>/dev/null | sha256sum | cut -d ' ' -f 1) || actual=
    if [[ "$actual" == "$expected" ]] && systemctl is-active --quiet "$unit"; then healthy=1; break; fi
    sleep 1
done
(( healthy )) || fail '线路自检失败'
printf '\n线路部署成功（TCP 14312）。\n证书指纹：%s\n访问令牌：请私下执行 cat %s/token\n' "$expected" "$config"
if ! bash "$work/auto-update.sh" --install; then
    echo '线路已成功启动，但自动更新启用失败：请查看日志后重新执行 auto-update.sh --install。' >&2
    exit 1
fi
echo '无需在服务器安装 Go 或 Docker。未修改防火墙及其他服务。'
