# RunDock 接续索引

接手时先看 `git status -sb` 与 `git log -3 --oneline`，有未提交修改时先确认它们属于哪一步。读[开发路线与模块边界](roadmap.md)确定本步范围，再打开下面的当前规格。只在这里维护进度与下一步。

## 当前进度

**[023 服务端性能对照](specs/023-service-benchmark.md) 已完成。** [九组数据](experiments/023-summary.md)共 36 项任务，9 次独立抽验通过。三档负载下按需复用均缩短两轮耗时，预热未稳定缩短首轮等待。已关闭库存并确认零残留。

- [022 Linux 单节点与远程 Pi](specs/022-linux-client.md) 已打通。两个调用方验证了工作区归属与服务重启，预热和按需两条脚本路径均通过。[真实 Pi](experiments/022-remote-pi.json) 调用 10 次工具，版本 1 公开测试 2/2、独立验收 5/5。

- [020～021 一次性预热与回收](specs/020-021-warm-pool.md) 已完成。真实 HTTP 验证订单镜像领取、执行、补充和关池清理。子 JVM 在领取事务提交后退出，重启核对两次后占用为零。

- **[017 至 019 订单项目](specs/017-019-project.md) 已打通。** Pi 读取四个文件，一次修改两个业务模块，公开复测 2/2、新容器独立验收 5/5。[两次真实会话](experiments/019-order-project.json) 含首次模型请求中断。复现前在执行节点构建 rundock-project:1。

- [016 三题配对](specs/016-pairs.md) 已完成。11 次启动，5 次模型请求中断，6 次独立通过。[配对汇总](experiments/016-coverage.json) 保留全部尝试与首次可判分两种口径。

- [015 百炼与分包](specs/015-bailian-modules.md) 已接入百炼，复测 6 次工具调用，公开测试与新容器验收均通过。工作区、调度、版本和运行时已分包。[联调轨迹](experiments/015-bailian-repeat.json)
- [013 并发梯度](specs/013-load.md) 真实 MySQL 与可控执行器完成 24 项，峰值 1、2、2。[012 混合容量](specs/012-capacity.md) 另测真实容器，联合打包 47 项通过，基准与 Pi 两项独立实测。013 在该次打包后定向通过。
- [011 同事件回放](specs/011-feedback.md) 两种格式均出现旧报告误判。[010 真实 Pi](specs/010-pi.md) 两次分摊任务均通过独立验收。[009](specs/009-versioned-edit.md) 受控修改，[008](specs/008-reuse-benchmark.md) 预热实验。
- [007](specs/007-reconcile.md) 限单控制器。[006](specs/006-stop-race.md) 运行中取消销毁工作区。[005](specs/005-execution-claim.md) 与 [003](specs/003-container-runner.md) 记录连接方式。

- [014 事件题](specs/014-event-tasks.md) 两题均完成真实修改、公开复测及全新容器验收。[三次百炼会话](experiments/014-event-trials.json) 含一次改期题请求失败。复用旧库前核对 exercise 列。

## 下一步 · 集中复盘

先运行 `node.exe pi/bench-report.mjs docs/experiments/023-baseline.jsonl docs/experiments/023-warm.jsonl`。从低负载三次命中却没缩短首轮等待切入，再对照[预跑 409](experiments/023-preflight.jsonl)追到 Workspace.runClaimed 和 WorkspaceService.freeze，区分执行终态与工作区就绪。实验 C 到此收尾，后续复盘回到 [A 停止竞争](specs/006-stop-race.md)和 [B 重启核对](specs/007-reconcile.md)。

## 按问题查找

| 问题 | 入口 |
| --- | --- |
| 一次性验证和多轮工作区分别何时释放资源？ | [开发路线第 1 步](roadmap.md) · [混合负载与容量验证](pi-evaluation.md) |
| Pi 怎么接入、哪些结论需要对照实验？ | [目标与模块边界](roadmap.md) · [Pi 工具、独立验收与四组实验](pi-evaluation.md) |
| 如何启动、调试和复现 HTTP 演示？ | [运行与调试](getting-started.md) · [分步请求](../lesson-01.http) · [演示脚本](../demo.ps1) |
| 如何验证虚拟机与容器，复查测试边界？ | [环境验证记录](environment.md) · [Docker 验证脚本](../scripts/check-docker.sh) |
| 重试、冲突、复测如何区分？ | [001 工作区与幂等](specs/001-workspace.md) · [接口测试](../src/test/java/dev/serink/rundock/workspace/WorkspaceApiTest.java) |
| 为什么慢任务会阻塞查询？ | [002 查询可用性](specs/002-history.md) · [Workspace](../src/main/java/dev/serink/rundock/workspace/Workspace.java) |
| 如何新增需求、提交和交接？ | [协作约定](../AGENTS.md) |

## 验证与追溯

在仓库根目录运行 `mvn.cmd test`，只看工作区逻辑可运行 `mvn.cmd "-Dtest=WorkspaceTest" test`。用 `git log --oneline -- docs/specs/001-workspace.md` 查规格变更，再用 `git show <提交号>` 看同一次提交里的测试或实现。现场运行结果以本次测试为准。
