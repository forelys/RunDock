# RunDock 接续索引

接手时先看 `git status -sb` 与 `git log -3 --oneline`，有未提交修改时先确认它们属于哪一步。读[开发路线与模块边界](roadmap.md)确定本步范围，再打开下面的当前规格。只在这里维护进度与下一步。

## 当前进度

- **已实现**　JDK 21、Spring Boot、内存工作区、同步执行两个内置分摊样例。支持创建工作区、提交与查询历史。服务重启后记录消失。
- **下一步**　按[路线第 1 步](roadmap.md)继续 [002 慢任务与历史查询](specs/002-history.md)。在 [WorkspaceTest](../src/test/java/dev/serink/rundock/WorkspaceTest.java) 先写 `historyReturnsWhileAnotherRunIsBlocked`，让 B 停在执行器内，验证查询能否只返回已完成的 A。写完再运行 `mvn.cmd "-Dtest=WorkspaceTest#historyReturnsWhileAnotherRunIsBlocked" test`，确认失败发生在查询等待，再选锁方案。本步保留同步提交，不接外部依赖。
- **边界**　Linux 虚拟机已独立通过 Docker 环境测试。Java 服务尚未接入 Docker、MySQL 或 Pi。重启恢复、预热与评测均为设计，002 不引入这些依赖。

## 按问题查找

| 问题 | 入口 |
| --- | --- |
| Pi 怎么接入、哪些结论需要对照实验？ | [目标与模块边界](roadmap.md) · [Pi 工具、独立验收与四组实验](pi-evaluation.md) |
| 如何启动、调试和复现 HTTP 演示？ | [第一课](../README.md) · [分步请求](../lesson-01.http) · [演示脚本](../demo.ps1) |
| 如何验证虚拟机与容器，复查测试边界？ | [环境验证记录](environment.md) · [Docker 验证脚本](../scripts/check-docker.sh) |
| 重试、冲突、复测如何区分？ | [001 工作区与幂等](specs/001-workspace.md) · [接口测试](../src/test/java/dev/serink/rundock/WorkspaceApiTest.java) |
| 为什么慢任务会阻塞查询？ | [002 查询可用性](specs/002-history.md) · [Workspace](../src/main/java/dev/serink/rundock/Workspace.java) |
| 如何新增需求、提交和交接？ | [协作约定](../AGENTS.md) |

## 验证与追溯

在仓库根目录运行 `mvn.cmd test`，只看工作区逻辑可运行 `mvn.cmd "-Dtest=WorkspaceTest" test`。用 `git log --oneline -- docs/specs/001-workspace.md` 查规格变更，再用 `git show <提交号>` 看同一次提交里的测试或实现。现场运行结果以本次测试为准。
