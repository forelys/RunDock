# RunDock 接续索引

接手时先看 `git status -sb` 与 `git log -3 --oneline`，有未提交修改时先确认它们属于哪一步。读[开发路线与模块边界](roadmap.md)确定本步范围，再打开下面的当前规格。只在这里维护进度与下一步。

## 当前进度

- [007 重启核对](specs/007-reconcile.md) 已通过真实子 JVM 中断、重建控制器与 Docker 对照验证。只支持单控制器、同库同 Docker 守护进程，使用 mysql,docker 配置。
- [006 停止竞争](specs/006-stop-race.md) 对运行中取消销毁工作区。[005](specs/005-execution-claim.md) 记录 MySQL 配置。Docker 连接方式见 [003](specs/003-container-runner.md)。

## 下一步 · 008 复用与预热对照

按[路线第 4 步](roadmap.md)先跑 `mvn.cmd "-Dtest=BenchmarkTest" test`。初测缺 scripts/bench-plan.json。用相同脚本对比逐轮新建、复用和固定池，保留原始数据。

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
