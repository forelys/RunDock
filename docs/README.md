# RunDock 接续索引

接手时先看 `git status -sb` 与 `git log -3 --oneline`，有未提交修改时先确认它们属于哪一步。读[开发路线与模块边界](roadmap.md)确定本步范围，再打开下面的当前规格。只在这里维护进度与下一步。

## 当前进度

- **已验收**　[005 持久化执行记录与领取](specs/005-execution-claim.md) 通过 MySQL 并发领取、独立事务锁检查、排队与重放测试。启用 mysql 配置时异步提交，默认仍保留 [004](specs/004-workspace-lifetime.md) 同步行为。Docker 连接方式见 [003](specs/003-container-runner.md)。
- **边界**　单 JVM 准入，只有执行记录持久化。任务占用与容器库存尚未独立计数。无主动取消、重启核对或 Pi 接入。

## 下一步 · 006 执行完成与取消竞争

继续[路线第 2 步](roadmap.md)。先复跑 [MySQL 测试](../src/test/java/dev/serink/rundock/MysqlExecutionTest.java)，再写 `docs/specs/006-stop-race.md`。从 [ExecutionStore](../src/main/java/dev/serink/rundock/ExecutionStore.java) 的终态条件更新、[Workspace](../src/main/java/dev/serink/rundock/Workspace.java) 的执行锁入手。先用屏障复现完成先到、取消先到、启动中取消。取消请求不能等待整个执行锁，进程退出未确认时禁止新写入。最终用真实进程对照请求返回与退出时刻。新规格和测试尚未编写。

```powershell
.\scripts\test-mysql.ps1
```

## 按问题查找

| 问题 | 入口 |
| --- | --- |
| 一次性验证和多轮工作区分别何时释放资源？ | [开发路线第 1 步](roadmap.md) · [混合负载与容量验证](pi-evaluation.md) |
| Pi 怎么接入、哪些结论需要对照实验？ | [目标与模块边界](roadmap.md) · [Pi 工具、独立验收与四组实验](pi-evaluation.md) |
| 如何启动、调试和复现 HTTP 演示？ | [第一课](../README.md) · [分步请求](../lesson-01.http) · [演示脚本](../demo.ps1) |
| 如何验证虚拟机与容器，复查测试边界？ | [环境验证记录](environment.md) · [Docker 验证脚本](../scripts/check-docker.sh) |
| 重试、冲突、复测如何区分？ | [001 工作区与幂等](specs/001-workspace.md) · [接口测试](../src/test/java/dev/serink/rundock/WorkspaceApiTest.java) |
| 为什么慢任务会阻塞查询？ | [002 查询可用性](specs/002-history.md) · [Workspace](../src/main/java/dev/serink/rundock/Workspace.java) |
| 如何新增需求、提交和交接？ | [协作约定](../AGENTS.md) |

## 验证与追溯

在仓库根目录运行 `mvn.cmd test`，只看工作区逻辑可运行 `mvn.cmd "-Dtest=WorkspaceTest" test`。用 `git log --oneline -- docs/specs/001-workspace.md` 查规格变更，再用 `git show <提交号>` 看同一次提交里的测试或实现。现场运行结果以本次测试为准。
