"""Vimix 数据库初始化、重置与状态检查。由 scripts\\manage.py 调用，也可直接运行。

本机开发默认连接 root / "123456"（个人工程规范的本机约定）；非本机环境必须通过
VIMIX_DB_* 环境变量提供独立账号，且禁止使用本机默认密码。
"""

from __future__ import annotations

import argparse
import hashlib
import os
import sys
from dataclasses import dataclass
from pathlib import Path

import pymysql
from pymysql.constants import CLIENT

DATABASE_DIR = Path(__file__).resolve().parent
LOCAL_PASSWORD = "123456"


@dataclass(frozen=True)
class DbTarget:
    host: str
    port: int
    user: str
    password: str
    database: str
    environment: str


def load_target(database_override: str | None) -> DbTarget:
    environment = os.environ.get("VIMIX_ENV", "local")
    target = DbTarget(
        host=os.environ.get("VIMIX_DB_HOST", "127.0.0.1"),
        port=int(os.environ.get("VIMIX_DB_PORT", "3306")),
        user=os.environ.get("VIMIX_DB_USER", "root"),
        password=os.environ.get("VIMIX_DB_PASSWORD", LOCAL_PASSWORD),
        database=database_override or os.environ.get("VIMIX_DB_NAME", "vimix"),
        environment=environment,
    )
    if environment != "local" and (target.user == "root" or target.password == LOCAL_PASSWORD):
        raise SystemExit("非本机环境禁止使用本机开发数据库账号或密码，请设置独立的 VIMIX_DB_USER / VIMIX_DB_PASSWORD")
    return target


def connect(target: DbTarget, with_database: bool) -> pymysql.connections.Connection:
    return pymysql.connect(
        host=target.host,
        port=target.port,
        user=target.user,
        password=target.password,
        database=target.database if with_database else None,
        charset="utf8mb4",
        autocommit=True,
        client_flag=CLIENT.MULTI_STATEMENTS,
    )


def split_statements(sql: str) -> list[str]:
    statements: list[str] = []
    buffer: list[str] = []
    for line in sql.splitlines():
        stripped = line.strip()
        if not buffer and (not stripped or stripped.startswith("--")):
            continue
        buffer.append(line)
        if stripped.endswith(";"):
            statements.append("\n".join(buffer))
            buffer = []
    if any(part.strip() for part in buffer):
        statements.append("\n".join(buffer))
    return statements


def ensure_migration_table(conn: pymysql.connections.Connection) -> None:
    with conn.cursor() as cursor:
        cursor.execute(
            """CREATE TABLE IF NOT EXISTS schema_migration (
                 file_name VARCHAR(120) NOT NULL PRIMARY KEY,
                 checksum CHAR(64) NOT NULL,
                 status VARCHAR(12) NOT NULL,
                 applied_at DATETIME(3) NOT NULL
               ) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4"""
        )


def applied_files(conn: pymysql.connections.Connection) -> dict[str, tuple[str, str]]:
    with conn.cursor() as cursor:
        cursor.execute("SELECT file_name, checksum, status FROM schema_migration")
        return {row[0]: (row[1], row[2]) for row in cursor.fetchall()}


def apply_file(conn: pymysql.connections.Connection, path: Path, key: str) -> None:
    sql = path.read_text(encoding="utf-8")
    checksum = hashlib.sha256(sql.encode("utf-8")).hexdigest()
    with conn.cursor() as cursor:
        cursor.execute(
            "REPLACE INTO schema_migration (file_name, checksum, status, applied_at) VALUES (%s,%s,'RUNNING',UTC_TIMESTAMP(3))",
            (key, checksum),
        )
        for statement in split_statements(sql):
            cursor.execute(statement)
        cursor.execute("UPDATE schema_migration SET status='APPLIED' WHERE file_name=%s", (key,))
    print(f"已执行 {key}")


def ordered_files(with_dev_seed: bool) -> list[tuple[str, Path]]:
    files = [("schema/" + p.name, p) for p in sorted((DATABASE_DIR / "schema").glob("*.sql"))]
    files += [("upgrade/" + p.name, p) for p in sorted((DATABASE_DIR / "upgrade").glob("*.sql"))]
    seeds = sorted((DATABASE_DIR / "seed").glob("*.sql"))
    for seed in seeds:
        if "development" in seed.name and not with_dev_seed:
            continue
        files.append(("seed/" + seed.name, seed))
    return files


def migrate(target: DbTarget, with_dev_seed: bool) -> None:
    if with_dev_seed and target.environment != "local":
        raise SystemExit("开发种子只允许在 local 环境执行")
    with connect(target, with_database=False) as conn, conn.cursor() as cursor:
        cursor.execute(
            f"CREATE DATABASE IF NOT EXISTS `{target.database}` DEFAULT CHARACTER SET utf8mb4 COLLATE utf8mb4_0900_ai_ci"
        )
    with connect(target, with_database=True) as conn:
        ensure_migration_table(conn)
        done = applied_files(conn)
        for key, path in ordered_files(with_dev_seed):
            checksum = hashlib.sha256(path.read_text(encoding="utf-8").encode("utf-8")).hexdigest()
            previous = done.get(key)
            if previous and previous[1] == "APPLIED":
                if previous[0] != checksum:
                    raise SystemExit(f"{key} 已执行但内容被修改；已执行的迁移不得改写，请新增 upgrade 文件")
                continue
            if previous and previous[1] == "RUNNING":
                raise SystemExit(f"{key} 上次执行未完成，DDL 不能自动回滚，请人工核对后执行 reset（仅本机）")
            apply_file(conn, path, key)


def reset(target: DbTarget, with_dev_seed: bool) -> None:
    if target.environment != "local":
        raise SystemExit("reset 只允许在 local 环境执行")
    with connect(target, with_database=False) as conn, conn.cursor() as cursor:
        cursor.execute(f"DROP DATABASE IF EXISTS `{target.database}`")
    print(f"已删除本机数据库 {target.database}")
    migrate(target, with_dev_seed)


def status(target: DbTarget) -> None:
    with connect(target, with_database=True) as conn:
        ensure_migration_table(conn)
        done = applied_files(conn)
        expected = dict(ordered_files(with_dev_seed=target.environment == "local"))
        for key in sorted(done.keys() | expected.keys()):
            previous = done.get(key)
            if previous is None:
                print(f"{'PENDING':8} {key}")
                continue
            checksum, state = previous
            if key in expected:
                current = hashlib.sha256(expected[key].read_text(encoding="utf-8").encode("utf-8")).hexdigest()
                if checksum != current:
                    state = "CHANGED"
            print(f"{state:8} {key} {checksum[:12]}")


def main(argv: list[str]) -> int:
    parser = argparse.ArgumentParser(description="Vimix 数据库维护")
    parser.add_argument("command", choices=["migrate", "reset", "status"])
    parser.add_argument("--database", help="目标库名，默认 VIMIX_DB_NAME 或 vimix")
    parser.add_argument("--with-dev-seed", action="store_true", help="执行本机开发种子（仅 local）")
    args = parser.parse_args(argv)
    target = load_target(args.database)
    if args.command == "migrate":
        migrate(target, args.with_dev_seed)
    elif args.command == "reset":
        reset(target, args.with_dev_seed)
    else:
        status(target)
    return 0


if __name__ == "__main__":
    sys.exit(main(sys.argv[1:]))
