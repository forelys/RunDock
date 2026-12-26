# RunDock 接续索引

接手时先看 `git status -sb` 与 `git log -3 --oneline`，有未提交修改时先确认它们属于哪一步。读[开发路线与模块边界](roadmap.md)确定本步范围，再打开下面的当前规格。只在这里维护进度与下一步。

## 当前进度

- [010 Pi 工具](specs/010-pi.md) 真实本地模型在分摊练习中完成两次独立尝试，均通过公开测试和独立验收。暂不能归因于反馈格式。[009](specs/009-versioned-edit.md) 为受控表达式契约，[008](specs/008-reuse-benchmark.md) 保留虚拟机负载数据。
- [007](specs/007-reconcile.md) 限单控制器、同库同 Docker 守护进程。[006](specs/006-stop-race.md) 运行中取消销毁工作区。[005](specs/005-execution-claim.md) 和 [003](specs/003-container-runner.md) 记录配置。

## 下一步 · 011 离线回放

按[评测方案](pi-evaluation.md)复核同一批事件的文本与结构化反馈，先测缺报告、迟到旧结果等反例。先运行 `node.exe --test pi/tools.test.mjs`。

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
