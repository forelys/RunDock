# RunDock 接续索引

接手时先看 `git status -sb` 与 `git log -3 --oneline`，有未提交修改时先确认它们属于哪一步。读[开发路线与模块边界](roadmap.md)确定本步范围，再打开下面的当前规格。只在这里维护进度与下一步。

## 当前进度

- **已验收**　[004 一次性验证与多轮保留](specs/004-workspace-lifetime.md) 覆盖单次失败回收与重放、多轮续期、到期拒绝与扫描回收。含 3 项真实 Docker 联调的打包共 21 项通过。测试时钟推进租期，真实调度器清理并核实资源。默认本地执行器，Docker 配置见 [003](specs/003-container-runner.md)。
- **边界**　单机内存记录，同区同步执行，最长寿命到达时运行中的任务等退出后再清理。未实现主动停止、重启核对、MySQL 或 Pi。固定样例不能代表 Agent 实际修复。

## 下一步 · 005 持久化执行记录与领取

按[路线第 2 步](roadmap.md)进入 A 前，先复跑基线，查[环境记录](environment.md)并验证 MySQL 服务与隔离测试库可用性。先写 `docs/specs/005-execution-claim.md`，约定同步接口如何迁移、提交响应、运行中重试、历史可见性。用两个线程竞争同一执行记录验证只有一个能领取，数据库事务不跨容器执行。规格和测试尚未编写。

```powershell
mvn.cmd "-Dtest=WorkspaceLifetimeTest,WorkspaceApiTest" test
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
