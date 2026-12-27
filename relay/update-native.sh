#!/usr/bin/env bash
# Update the native systemd installation only. Do not create or rotate credentials.
set -euo pipefail
cd -- "$(dirname -- "$0")"
unit=wristgit-relay.service
bin=/opt/wristgit-relay/relay
config=/etc/wristgit-relay
fail() { echo "$1" >&2; exit 1; }
[[ $EUID == 0 ]] || fail '请使用 sudo bash update-native.sh'
[[ -f "$bin" && ! -L "$bin" && ! -L /opt/wristgit-relay ]] || fail '未找到原生安装'
systemctl is-active --quiet "$unit" || fail '原服务未运行，未修改'
[[ $(systemctl show -p ExecStart --value "$unit") == *"/opt/wristgit-relay/relay --native "* ]] || fail '不是标准 --native 服务，未修改'
case "$(uname -m)" in
    x86_64) arch=amd64 ;;
    aarch64|arm64) arch=arm64 ;;
    *) fail '不支持此架构' ;;
esac
sha256sum -c SHA256SUMS
staged=$(mktemp /opt/wristgit-relay/relay.new.XXXXXX)
trap 'rm -f -- "$staged"' EXIT
install -m 755 "relay-linux-$arch" "$staged"
runuser -u wristgit-relay -- "$staged" --check-native
# The update file service writes uploaded APKs under StateDirectory.
unitfile=$(systemctl show -p FragmentPath --value "$unit")
if [[ -f "$unitfile" ]] && ! grep -q '^StateDirectory=wristgit-relay$' "$unitfile"; then
    sed -i '/^PrivateTmp=yes$/a StateDirectory=wristgit-relay' "$unitfile"
    grep -q '^StateDirectory=wristgit-relay$' "$unitfile" || fail '无法更新 systemd 单元，未修改'
    systemctl daemon-reload
fi
# The update certificate is separate from the relay certificate and never rotated here.
if [[ ! -f "$config/update-cert.pem" ]]; then
    update_host=${WRISTGIT_UPDATE_HOST:-}
    if [[ -z "$update_host" ]] && command -v curl >/dev/null; then
        update_host=$(curl -fsS --max-time 8 https://api.ipify.org 2>/dev/null || true)
    fi
    if [[ -n "$update_host" ]]; then
        "$staged" --init-update-cert "$config" "$update_host"
        chown root:wristgit-relay "$config/update-cert.pem" "$config/update-key.pem"
        chmod 640 "$config/update-cert.pem" "$config/update-key.pem"
        chmod 600 "$config/update_cert_sha256.txt"
    else
        echo '警告：无法确定服务器公网 IP，未生成更新证书；应用会回退 GitHub 下载。可设置 WRISTGIT_UPDATE_HOST 后重试。' >&2
    fi
fi
backup=$(mktemp /opt/wristgit-relay/relay.backup.XXXXXX)
cp -p -- "$bin" "$backup"
mv -f -- "$staged" "$bin"
if systemctl restart "$unit" && sleep 2 && systemctl is-active --quiet "$unit"; then
    echo "已更新，原程序备份在 $backup。证书和令牌保持不变。"
else
    mv -f -- "$backup" "$bin"
    systemctl restart "$unit"
    fail '新服务未能启动，已恢复原程序'
fi
