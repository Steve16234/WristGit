#!/usr/bin/env bash
# Dedicated native relay updater. It never uses an APK upload token or remote root login.
set -Eeuo pipefail
umask 077
export LC_ALL=C
repo=Steve16234/WristGit
unit=wristgit-relay.service
program=/opt/wristgit-relay
config=/etc/wristgit-relay
bin="$program/relay"
state="$program/.auto-update-build"
installer="$program/auto-update.sh"
servicefile=/etc/systemd/system/wristgit-relay-auto-update.service
timerfile=/etc/systemd/system/wristgit-relay-auto-update.timer
fail() { printf 'WristGit updater: %s\n' "$*" >&2; exit 1; }
fetch() {
    curl --fail --silent --show-error --location --proto '=https' --proto-redir '=https' \
        --connect-timeout 15 --max-time 120 --max-filesize "$1" -o "$3" "$2"
}
# A GitHub Actions bot-created, immutable server prerelease only. APK tags are excluded.
select_release() {
    python3 - "$1" <<'PY'
import json, re, sys
with open(sys.argv[1], encoding="utf-8") as f:
    releases = json.load(f)
if not isinstance(releases, list):
    raise SystemExit("unexpected GitHub release response")
candidates = []
for r in releases:
    tag = r.get("tag_name", "")
    m = re.fullmatch(r"relay-build-([1-9][0-9]{0,9})-([0-9a-f]{40})", tag)
    if not m or r.get("draft") or r.get("prerelease") is not True:
        continue
    if (r.get("author") or {}).get("login") != "github-actions[bot]":
        continue
    names = {a.get("name") for a in r.get("assets", []) if a.get("state") == "uploaded"}
    if not {"relay-linux-amd64", "relay-linux-arm64", "SHA256SUMS"} <= names:
        continue
    candidates.append((int(m.group(1)), tag))
if candidates:
    print(max(candidates)[1])
PY
}
if [[ "${1:-}" == --test-selection ]]; then
    work=$(mktemp -d)
    trap 'rm -rf -- "$work"' EXIT
    python3 - "$work/releases.json" <<'PY'
import json, sys
def release(n, author="github-actions[bot]", draft=False, prerelease=True):
    return {"tag_name": "relay-build-"+str(n)+"-"+"a"*40, "author": {"login":author},
            "draft":draft, "prerelease":prerelease, "assets":[{"name":x,"state":"uploaded"} for x in
            ("relay-linux-amd64","relay-linux-arm64","SHA256SUMS")]}
rows=[release(2),release(11),release(99,author="other"),release(100,draft=True),release(101,prerelease=False)]
rows.append({"tag_name":"v0.7.1","draft":False,"prerelease":False})
with open(sys.argv[1],"w") as f: json.dump(rows,f)
PY
    [[ $(select_release "$work/releases.json") == relay-build-11-aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa ]]
    echo "release selection passed"
    exit 0
fi
[[ $EUID == 0 ]] || fail '请使用 root 或 sudo'
for c in curl python3 openssl sha256sum stat flock systemctl runuser timeout install mktemp cmp; do
    command -v "$c" >/dev/null || fail "缺少依赖: $c"
done
[[ -d /run/systemd/system ]] || fail '需要 systemd'
[[ -d "$program" && ! -L "$program" && $(stat -c %u "$program") == 0 ]] || fail '非标准程序目录'
pmode=$(stat -c %a "$program")
(( (8#$pmode & 8#022) == 0 )) || fail '程序目录不能由其他用户写入'
[[ -f "$bin" && ! -L "$bin" && $(stat -c %u "$bin") == 0 ]] || fail '未找到标准 root 所有的服务端二进制'
bmode=$(stat -c %a "$bin")
(( (8#$bmode & 8#022) == 0 )) || fail '二进制不能由其他用户写入'
[[ $(systemctl show -p User --value "$unit") == wristgit-relay ]] || fail '不是标准隔离服务'
[[ $(systemctl show -p ExecStart --value "$unit") == *"/opt/wristgit-relay/relay --native "* ]] || fail '不是标准 --native 服务'
[[ -f "$config/cert.pem" && -f "$config/key.pem" ]] || fail '未找到现有线路凭据'
for p in "$state" "$installer" "$program/.auto-update.lock" "$program/relay.previous"; do
    [[ ! -L "$p" ]] || fail "拒绝符号链接: $p"
    if [[ -e "$p" ]]; then
        [[ -f "$p" && $(stat -c %u "$p") == 0 ]] || fail "非标准文件: $p"
        mode=$(stat -c %a "$p")
        (( (8#$mode & 8#022) == 0 )) || fail "文件不能由其他用户写入: $p"
    fi
done
if [[ "${1:-}" == --install ]]; then
    systemctl is-active --quiet "$unit" || fail '现有线路未运行，未安装自动更新'
    work=$(mktemp -d)
    trap 'rm -rf -- "$work"' EXIT
    cat > "$work/updater.service" <<'UNIT'
[Unit]
Description=WristGit relay binary update
After=network-online.target
[Service]
Type=oneshot
ExecStart=/opt/wristgit-relay/auto-update.sh --run
User=root
NoNewPrivileges=yes
ProtectSystem=strict
ProtectHome=yes
PrivateTmp=yes
ReadWritePaths=/opt/wristgit-relay
CPUQuota=25%
MemoryMax=128M
TasksMax=32
TimeoutStartSec=600
UNIT
    cat > "$work/updater.timer" <<'UNIT'
[Unit]
Description=Check WristGit relay binary updates
[Timer]
OnBootSec=2min
OnUnitActiveSec=5min
RandomizedDelaySec=30s
Unit=wristgit-relay-auto-update.service
[Install]
WantedBy=timers.target
UNIT
    for pair in "updater.service:$servicefile" "updater.timer:$timerfile"; do
        source="$work/${pair%%:*}"; dest="${pair#*:}"
        [[ ! -L "$dest" ]] || fail "拒绝符号链接 $dest"
        if [[ -e "$dest" ]]; then
            [[ -f "$dest" ]] && cmp -s "$source" "$dest" || fail "已有不同单元，未覆盖 $dest"
        fi
    done
    if [[ $(readlink -f -- "$0") != "$installer" ]]; then
        install -o root -g root -m 755 "$0" "$installer"
    fi
    install -o root -g root -m 644 "$work/updater.service" "$servicefile"
    install -o root -g root -m 644 "$work/updater.timer" "$timerfile"
    systemctl daemon-reload
    systemctl enable --now wristgit-relay-auto-update.timer
    echo '自动更新已启用；正在检查最新 CI 二进制。'
    systemctl start wristgit-relay-auto-update.service
    systemctl is-active --quiet wristgit-relay-auto-update.timer
    echo 'WristGit 自动更新已安装；之后约每五分钟检查一次。'
    exit 0
fi
[[ "${1:-}" == --run && $# == 1 ]] || fail 'usage: auto-update.sh --install|--run'
systemctl is-active --quiet "$unit" || fail '线路未运行，不改变原服务状态'
exec 9>"$program/.auto-update.lock"
flock -n 9 || exit 0
case "$(uname -m)" in
    x86_64) arch=amd64 ;;
    aarch64|arm64) arch=arm64 ;;
    *) fail '不支持该处理器架构' ;;
esac
work=$(mktemp -d)
staged=
swapped=0
committed=0
cleanup() {
    rc=$?
    trap - EXIT
    if (( swapped && ! committed )); then
        echo '新程序自检失败，正在回滚原二进制。' >&2
        if cp -p -- "$program/relay.previous" "$program/.relay.rollback.$$" &&
           mv -fT -- "$program/.relay.rollback.$$" "$bin"; then
            systemctl reset-failed "$unit" || true
            systemctl restart "$unit" || echo '原服务恢复失败，请手动检查。' >&2
        else
            echo '自动回滚失败，原程序保存在 relay.previous。' >&2
        fi
    fi
    [[ -z "$staged" ]] || rm -f -- "$staged"
    rm -rf -- "$work"
    exit "$rc"
}
trap cleanup EXIT
trap 'exit 1' HUP INT TERM
old=0
if [[ -f "$state" ]]; then
    read -r old < "$state" || fail '更新记录损坏'
    [[ "$old" =~ ^(0|[1-9][0-9]{0,9})$ ]] || fail '更新记录格式错误'
fi
tag=
# App releases may be interleaved; scan recent release pages until a server build is found.
for page in 1 2 3 4 5 6 7 8 9 10; do
    fetch 16777216 "https://api.github.com/repos/$repo/releases?per_page=100&page=$page" "$work/releases.json"
    tag=$(select_release "$work/releases.json")
    [[ -n "$tag" ]] && break
    [[ $(python3 -c 'import json,sys; print(len(json.load(open(sys.argv[1]))))' "$work/releases.json") == 100 ]] || break
done
[[ -n "$tag" ]] || { echo 'No CI relay release found; keeping current service.'; exit 0; }
[[ "$tag" =~ ^relay-build-([1-9][0-9]{0,9})-([0-9a-f]{40})$ ]] || fail 'invalid release tag'
build="${BASH_REMATCH[1]}"
commit="${BASH_REMATCH[2]}"
(( build > old )) || { echo "No newer relay build (installed $old)"; exit 0; }
# Verify the tag points to the exact CI source commit before obtaining its binary.
fetch 1048576 "https://api.github.com/repos/$repo/git/ref/tags/$tag" "$work/tag.json"
actual_commit=$(python3 -c 'import json,sys; o=json.load(open(sys.argv[1]))["object"]; print(o["sha"] if o["type"] == "commit" else "")' "$work/tag.json")
[[ "$actual_commit" == "$commit" ]] || fail 'release tag does not identify the published source commit'
url="https://github.com/$repo/releases/download/$tag"
asset="relay-linux-$arch"
fetch 65536 "$url/SHA256SUMS" "$work/SHA256SUMS"
digest=$(awk -v name="$asset" '$2==name { print $1 }' "$work/SHA256SUMS")
[[ "$digest" =~ ^[0-9a-f]{64}$ ]] || fail 'missing or invalid checksum'
fetch 33554432 "$url/$asset" "$work/$asset"
printf '%s  %s\n' "$digest" "$work/$asset" | sha256sum -c -
record_build() {
    local tmp
    tmp=$(mktemp "$program/.auto-update-build.XXXXXX")
    printf '%s\n' "$build" > "$tmp"
    mv -fT -- "$tmp" "$state"
}
if [[ $(sha256sum "$bin" | cut -d ' ' -f 1) == "$digest" ]]; then
    record_build
    echo "Relay build $build already installed."
    exit 0
fi
staged=$(mktemp "$program/.relay.new.XXXXXX")
install -o root -g root -m 755 "$work/$asset" "$staged"
# Never execute the downloaded relay as root.
runuser -u wristgit-relay -- "$staged" --check-native || fail '新二进制无法加载现有线路凭据'
cert_pin() { openssl x509 -in "$1" -outform DER | sha256sum | cut -d ' ' -f 1; }
peer_pin() {
    timeout 4 openssl s_client -connect "127.0.0.1:$1" -showcerts </dev/null >"$work/peer.pem" 2>/dev/null || true
    openssl x509 -in "$work/peer.pem" -outform DER 2>/dev/null | sha256sum | cut -d ' ' -f 1
}
expected=$(cert_pin "$config/cert.pem")
[[ $(peer_pin 14312) == "$expected" ]] || fail '现有线路 TLS 检查未通过，未更新'
update_pin=
if [[ -f "$config/update-cert.pem" ]]; then
    candidate=$(cert_pin "$config/update-cert.pem")
    observed=$(peer_pin 14313) || observed=
    if [[ "$observed" == "$candidate" ]]; then update_pin="$candidate"; fi
fi
backup=$(mktemp "$program/.relay.backup.XXXXXX")
cp -p -- "$bin" "$backup"
mv -fT -- "$backup" "$program/relay.previous"
swapped=1
mv -fT -- "$staged" "$bin"
staged=
systemctl restart "$unit" || fail '新服务启动失败'
for i in 1 2 3 4 5 6; do
    if systemctl is-active --quiet "$unit" && [[ $(peer_pin 14312) == "$expected" ]] &&
        { [[ -z "$update_pin" ]] || [[ $(peer_pin 14313) == "$update_pin" ]]; }; then
        record_build
        committed=1
        echo "Updated WristGit relay to CI build $build ($commit); original credentials preserved."
        exit 0
    fi
    sleep 2
done
fail '服务启动或 TLS 验证未通过'
