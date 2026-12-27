# 005 持久化执行记录与领取

启用 mysql 配置时原 runs 接口切换为异步。默认配置保留 004。工作区仍在内存，执行记录由 MySQL 保存。先在独立测试库验收。

- 新请求先写 QUEUED，返回 202 和 runId。相同工作区、请求标识、样例重试返回原记录，进行中 202，终态 200。换样例 409。GET runs 包含进行中记录，按插入顺序排列。历史可独立于工作区读取。
- 两线程争抢同一行，只有 QUEUED 条件更新影响一行的线程能启动。领取与完成各自提交，执行期间其他连接可操作该行。完成只允许 RUNNING 进入 FINISHED。执行器异常标记 UNKNOWN，拒绝继续写入并清理工作区，不自动重跑。
- 单机每区最多一个待处理或执行中任务，重复请求不占新名额。并发上限 2，另允许等待 4 项，超额 429 且不落无主记录。同区忙返回 409。排队时不按空闲回收，超过最长寿命则拒绝启动。
- 暂不处理重启后未决记录、主动取消、持久化工作区或多实例调度。

## 运行与观察

Windows、PowerShell 7、JDK 21、Maven 和 MySQL 9.0.1。确保 mysqld、mysql、mysqladmin 可用。测试使用本机 MySQL 二进制、临时数据目录与随机回环端口，忽略已有服务的配置，初始化期间不监听网络。运行时仅授予测试账号在 rundock_it 的建表、查询、插入与更新权限。脚本结束时关闭实例并删除本次临时目录。

```powershell
mvn.cmd package
.\scripts\test-mysql.ps1 -CheckOnly
.\scripts\test-mysql.ps1
```

联合验证按 [003](003-container-runner.md) 核对虚拟机指纹并设置连接变量，将 try 块内的 Maven 命令换为 `.\scripts\test-mysql.ps1 -WithDocker`。不要将凭据写入仓库。

持续使用需提供独立 MySQL 库和环境变量 RUNDOCK_DB_URL、RUNDOCK_DB_USER、RUNDOCK_DB_PASSWORD。URL 使用 JDBC 格式。启动时在该库执行 [建表脚本](../../src/main/resources/executions.sql)。选择 mysql 或 mysql,docker 配置。以下演示只需 mysql，使用默认本地样例。

```powershell
java.exe -jar target/rundock-0.1.0-SNAPSHOT.jar --spring.profiles.active=mysql
```

另开终端提交。第一次响应是受理时的快照，执行可能先于响应送达而结束。用 GET 查询最新状态。原 demo.ps1 期望同步结果，只适用于未启用 mysql 的配置。

```powershell
$root = 'http://127.0.0.1:18080/workspaces'
$id = (Invoke-RestMethod -Method Post -Uri "${root}?mode=ONCE").workspaceId
$body = @{requestId='a'; scenario='BALANCE_LAST'} | ConvertTo-Json
Invoke-RestMethod -Method Post -Uri "$root/$id/runs" -ContentType application/json -Body $body
Invoke-RestMethod -Uri "$root/$id/runs"
Invoke-RestMethod -Uri "$root/$id"
```

## 关键决策

1. [调度入口](../../src/main/java/dev/serink/rundock/execution/ExecutionDispatcher.java) 在单 JVM 内串行处理准入。先检查同键重放，再检查工作区和总名额。数据库唯一键为工作区与区分大小写的 requestId。当前输入只有固定样例，后续加入补丁时还需绑定版本。
2. [执行记录](../../src/main/java/dev/serink/rundock/execution/ExecutionStore.java) 通过独立自动提交语句读写。两个线程都可看到 QUEUED，但只有一个能把它改成 RUNNING。终态写回也检查来源状态。只有执行记录落库，未实现重启后重新调度。受理后若数据库或服务中断，行可能停留在 QUEUED 或 RUNNING，需后续核对。
3. [工作区](../../src/main/java/dev/serink/rundock/workspace/Workspace.java) 绑定排队的 runId。排队时 DELETE 与续期返回 409，运行中沿用 004 等待锁的语义。FINISHED 包含断言失败与退出 7，业务结果另看 exitCode 与 report。UNKNOWN 代表启动或执行结果无法确认。EXPIRED 代表排队超过工作区最长寿命，未调用执行器。结果提交与资源释放是两个时刻。
4. 固定两个工作线程与六个总名额。工作线程负责执行和同步清理，慢清理也占名额。闲置容器数量尚未限制。数据库使用 DriverManagerDataSource，每次操作新建连接，未做吞吐优化。重启后只可按原工作区 ID 查询已有历史，提交需要存活的内存工作区。

## 2026-12-26 验收

- 先运行首次提交测试，旧实现预期 202 实际 200。实现后，联合打包 30 项通过，失败、错误、跳过均为 0。
- [MySQL 与可控执行器](../../src/test/java/dev/serink/rundock/workspace/MysqlExecutionTest.java) 用屏障让两个线程争同一行，领取结果一真一假，执行器调用一次。旧完成写入被拒绝。另一个测试让执行器等待，用独立连接执行 SELECT ... FOR UPDATE NOWAIT 成功读到 RUNNING，确认领取行锁没有跨执行持有。运行中重试返回原 ID，换参数 409，第七项 429 且无记录。覆盖排队过期与执行结果未知。
- [真实 HTTP、MySQL 与 Docker](../../src/test/java/dev/serink/rundock/runtime/MysqlDockerTest.java) 一次性提交返回 202，完成后按标签查无容器，库中合计 0.10，历史唯一，重放返回 200 与原结果。未在真实容器中注入取消或进程失联。
