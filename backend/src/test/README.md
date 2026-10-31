# 后端测试运行说明

后端测试分为默认离线回归和显式启用的本机 MySQL 集成回归。供应商调用使用 mock 或本机 HTTP 夹具；测试通过不能代替真实供应商能力、商业支付或完整安装验收。

## 默认回归

从仓库根目录执行：

```powershell
python scripts/manage.py check backend
```

需要 JDK 21 与 Maven。统一入口会避免覆盖运行中后端正在使用的 `backend/target`；先停止后端再检查，完成后通过原启动入口恢复。默认检查不继承 MySQL 测试启用变量，相应集成用例按环境条件跳过。报告位于 `backend/target/surefire-reports`，必须分别统计通过、失败、错误和跳过。

直接运行 `mvn test` 会继承当前进程环境；已经设置 MySQL 测试变量时，集成测试也可能执行。因此，日常离线检查优先使用统一入口。

## 本机 MySQL 集成回归

仅在本机 MySQL 已就绪时显式启用：

```powershell
$env:VIMIX_SDK_BILLING_TEST_JDBC_URL = 'jdbc:mysql://127.0.0.1:3306/mysql?useSSL=false&allowPublicKeyRetrieval=true'
python scripts/manage.py check backend --mysql
```

凭据由 `VIMIX_SDK_BILLING_TEST_DB_USER` 和 `VIMIX_SDK_BILLING_TEST_DB_PASSWORD` 指定；未设置时沿用仓库约定的本机开发凭据。不要把个人凭据写进命令文件或提交。相关夹具只接受回环连接，并创建、清理带随机后缀的私有测试库，不应传入日常业务数据库作为清理目标。

转写和部分存储回归使用各自的测试启用变量；以对应测试类的 `@EnabledIfEnvironmentVariable` 和夹具为准。开启一个变量不表示全部 MySQL 用例已经运行。

需要仅运行相关用例时，可在停止后端后，从 `backend` 目录使用 Maven 的测试选择器：

```powershell
mvn '-Dtest=TaskRecoveryServiceTest,AgentHostRecoveryClientTest' test
```

MySQL 专项使用同样的选择器，并显式保留所需测试变量。测试应验证真实事务、幂等与归属保护，不能通过释放未知用量、重新开启旧授权或删除账目来消除失败。

## 结果与维护

- 编译或类型检查通过不代表集成测试通过；跳过项不能计入通过项。
- SQL 映射、锁顺序、恢复状态或费用结算有变化时，补充相关私有库回归。
- 全量离线回归之后又修改代码时，至少重新运行受影响的测试，并记录验证先后顺序。
- 本机日志、测试库信息和构建输出留在忽略目录；可提交的验收记录应包含命令、环境条件、结果与边界，不包含令牌、用户正文或完整供应商响应。

当前 SDK 与业务恢复规则见[SDK 集成方案](../../../docs/02_开发/Agent内核SDK集成方案.md)，文档与制品一致性可从仓库根目录运行 `python scripts/check_repository.py` 核对。
