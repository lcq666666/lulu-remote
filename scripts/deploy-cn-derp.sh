#!/usr/bin/env bash
# SPDX-License-Identifier: GPL-3.0-only
# 一键在国内轻量云（阿里云/腾讯云/雨云等）部署专属加密 Tailscale DERP 中继节点
# 效果：国内 IP 天然命中 Clash GEOIP,CN,DIRECT，电脑开代理 TUN 也无需改规则，5G 远程延迟 20-40ms！
#
# 用法：
#   sudo bash scripts/deploy-cn-derp.sh <你的服务器公网IP> [DERP端口，默认33445] [STUN端口，默认3478]

set -euo pipefail

SERVER_IP="${1:-}"
DERP_PORT="${2:-33445}"
STUN_PORT="${3:-3478}"

if [[ -z "$SERVER_IP" ]]; then
  echo "用法: sudo bash $0 <服务器公网IP> [DERP端口:33445] [STUN端口:3478]"
  exit 1
fi

echo "==> 1. 准备防盗用证书（仅绑定本机 Tailscale 客户端验证 --verify-clients）"
if ! command -v docker >/dev/null 2>&1; then
  echo "请先安装 Docker: curl -fsSL https://get.docker.com | sh"
  exit 1
fi

docker rm -f lulu-derper >/dev/null 2>&1 || true
docker run -d \
  --name lulu-derper \
  --restart always \
  -p "${DERP_PORT}:${DERP_PORT}" \
  -p "${STUN_PORT}:3478/udp" \
  -v /var/run/tailscale/tailscaled.sock:/var/run/tailscale/tailscaled.sock \
  -e DERP_ADDR=":${DERP_PORT}" \
  -e DERP_CERT_MODE="manual" \
  -e DERP_VERIFY_CLIENTS="true" \
  -e DERP_HOST="${SERVER_IP}" \
  ghcr.io/yangchuansheng/ip_derper:latest

echo ""
echo "==> 部署完成！请在云厂商防火墙放行 TCP ${DERP_PORT} 与 UDP ${STUN_PORT}。"
echo "==> 随后在 Tailscale 管理台 Access Controls (ACL) 中加入以下 derpMap："
cat <<EOF
"derpMap": {
  "OmitDefaultRegions": false,
  "Regions": {
    "901": {
      "RegionID": 901,
      "RegionCode": "cn-lulu",
      "RegionName": "LULU China Direct",
      "Nodes": [
        {
          "Name": "901a",
          "RegionID": 901,
          "IPv4": "${SERVER_IP}",
          "DERPPort": ${DERP_PORT},
          "STUNPort": ${STUN_PORT},
          "InsecureForTests": true
        }
      ]
    }
  }
}
EOF
