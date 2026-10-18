#!/usr/bin/env sh
# 转发到统一 Python 入口，保留参数与退出码。
DIR=$(cd "$(dirname "$0")" && pwd)
exec python "$DIR/manage.py" "$@"
