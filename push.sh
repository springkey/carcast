#!/usr/bin/env bash
# 用法：先在 GitHub 网页建一个空的公开仓库（名字建议 carcast，不要勾选 README），然后：
#   bash push.sh <你的GitHub用户名>
set -euo pipefail
GH_USER="${1:?用法: bash push.sh <GitHub用户名>}"
cd "$(dirname "$0")"
git init -q 2>/dev/null || true
git add -A
git -c user.name="GW" -c user.email="173472163@qq.com" commit -qm "CarCast v1.10.2: source + release-signed apk" 2>/dev/null || true
git branch -M main
git remote remove origin 2>/dev/null || true
git remote add origin "https://github.com/${GH_USER}/carcast.git"
echo "即将推送到 https://github.com/${GH_USER}/carcast"
git push -u origin main
echo
echo "发布 APK 供公开下载：仓库页 → Releases → Create a new release → Tag 填 v1.10.2"
echo "  附件拖入 apk/CarCast-v1.10.2.apk → Publish release"
echo "  直链形如：https://github.com/${GH_USER}/carcast/releases/download/v1.10.2/CarCast-v1.10.2.apk"
