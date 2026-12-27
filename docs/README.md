# RunDock 接续索引

接手时先看 `git status -sb` 与 `git log -3 --oneline`，有未提交修改时先确认它们属于哪一步。读[开发路线与模块边界](roadmap.md)确定本步范围，再打开下面的当前规格。只在这里维护进度与下一步。

## 当前进度

**开发暂停，集中复盘。** 从[云沙箱服务的实际部署](../README.md#实际部署与职责)开始，先沿一次远程修复讲清调用方、控制服务和执行节点，再看 [006 停止竞争](specs/006-stop-race.md) 和 [007 重启核对](specs/007-reconcile.md)。当前没有新增开发任务。

- [016 三题配对](specs/016-pairs.md) 已完成。11 次启动，5 次模型请求中断，6 次独立通过。[配对汇总](experiments/016-coverage.json) 保留全部尝试与首次可判分两种口径。

- [015 百炼与分包](specs/015-bailian-modules.md) 已接入百炼，复测 6 次工具调用，公开测试与新容器验收均通过。工作区、调度、版本和运行时已分包。[联调轨迹](experiments/015-bailian-repeat.json)
- [013 并发梯度](specs/013-load.md) 真实 MySQL 与可控执行器完成 24 项，峰值 1、2、2。[012 混合容量](specs/012-capacity.md) 另测真实容器，联合打包 47 项通过，基准与 Pi 两项独立实测。013 在该次打包后定向通过。
- [011 同事件回放](specs/011-feedback.md) 两种格式均出现旧报告误判。[010 真实 Pi](specs/010-pi.md) 两次分摊任务均通过独立验收。[009](specs/009-versioned-edit.md) 受控修改，[008](specs/008-reuse-benchmark.md) 预热实验。
- [007](specs/007-reconcile.md) 限单控制器。[006](specs/006-stop-race.md) 运行中取消销毁工作区。[005](specs/005-execution-claim.md) 与 [003](specs/003-container-runner.md) 记录连接方式。

- [014 事件题](specs/014-event-tasks.md) 两题均完成真实修改、公开复测及全新容器验收。[三次百炼会话](experiments/014-event-trials.json) 含一次改期题请求失败。复用旧库前核对 exercise 列。

## 下一步 · 集中复盘

进入 pi 目录运行 `npm.cmd test`，当前 17 项通过。按 [016](specs/016-pairs.md) 的 --coverage 命令从已提交记录复算，不需要模型调用。配对链路达到本轮验收条件。复盘时结合 [011](specs/011-feedback.md) 区分旧报告误判、模型请求中断和独立验收失败。

## 按问题查找

| 问题 | 入口 |
| --- | --- |
| 一次性验证和多轮工作区分别何时释放资源？ | [开发路线第 1 步](roadmap.md) · [混合负载与容量验证](pi-evaluation.md) |
| Pi 怎么接入、哪些结论需要对照实验？ | [目标与模块边界](roadmap.md) · [Pi 工具、独立验收与四组实验](pi-evaluation.md) |
| 如何启动、调试和复现 HTTP 演示？ | [第一课](../README.md) · [分步请求](../lesson-01.http) · [演示脚本](../demo.ps1) |
| 如何验证虚拟机与容器，复查测试边界？ | [环境验证记录](environment.md) · [Docker 验证脚本](../scripts/check-docker.sh) |
| 重试、冲突、复测如何区分？ | [001 工作区与幂等](specs/001-workspace.md) · [接口测试](../src/test/java/dev/serink/rundock/workspace/WorkspaceApiTest.java) |
| 为什么慢任务会阻塞查询？ | [002 查询可用性](specs/002-history.md) · [Workspace](../src/main/java/dev/serink/rundock/workspace/Workspace.java) |
| 如何新增需求、提交和交接？ | [协作约定](../AGENTS.md) |

## 验证与追溯

在仓库根目录运行 `mvn.cmd test`，只看工作区逻辑可运行 `mvn.cmd "-Dtest=WorkspaceTest" test`。用 `git log --oneline -- docs/specs/001-workspace.md` 查规格变更，再用 `git show <提交号>` 看同一次提交里的测试或实现。现场运行结果以本次测试为准。
