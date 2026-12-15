#!/usr/bin/env bash
# 一条命令把当前代码同时推到两个库：
#   GitLab  https://gitlab.bitv-ex.com/zhangling/vllm  → master 分支（带完整历史）
#   GitHub  https://github.com/zbg-pro/vllm            → main 分支（快照，无历史）
#
# 为什么 GitHub 用快照：历史提交里有早期明文密钥，GitHub 推送保护会直接拒绝；
# 而改写历史会让 GitLab 上的副本分叉。所以 GitHub 只同步"当前代码状态"。
#
# 用法：
#   ./push.sh                  # 用时间戳作提交说明
#   ./push.sh "改动说明"        # 指定提交说明
#   ./push.sh --no-commit      # 不新建提交，直接推已有提交
set -euo pipefail
cd "$(dirname "$0")"

NO_COMMIT=0
if [ "${1:-}" = "--no-commit" ]; then
  NO_COMMIT=1
  shift
fi
MSG="${1:-sync: $(date '+%Y-%m-%d %H:%M')}"

if [ "$NO_COMMIT" = "0" ]; then
  if [ -n "$(git status --porcelain)" ]; then
    echo "① 提交改动：${MSG}"
    git add -A
    git commit -m "$MSG"
  else
    echo "① 工作区干净，直接用当前提交"
  fi
else
  echo "① 跳过提交，推送已有提交"
fi

echo "② 推 GitLab：origin/master（带历史）"
git push origin HEAD:master

echo "③ 推 GitHub：main（快照，无历史）"
TREE=$(git rev-parse 'HEAD^{tree}')
GH_TREE=""
if git fetch -q github main 2>/dev/null; then
  GH_TREE=$(git rev-parse -q --verify 'FETCH_HEAD^{tree}' 2>/dev/null || true)
fi
if [ "$TREE" = "$GH_TREE" ]; then
  echo "   内容已一致，跳过"
  GH_SHOW=$(git rev-parse --short FETCH_HEAD)
else
  COMMIT=$(git commit-tree "$TREE" -m "$MSG")
  git push -f github "${COMMIT}":refs/heads/main
  GH_SHOW=$(git rev-parse --short "$COMMIT")
fi

echo
echo "✔ 完成"
echo "   GitLab master  ← $(git rev-parse --short HEAD)  (本地分支 $(git rev-parse --abbrev-ref HEAD))"
echo "   GitHub main    ← ${GH_SHOW}"
