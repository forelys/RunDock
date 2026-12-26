# RunDock 接续索引

接手时先看 `git status -sb` 与 `git log -3 --oneline`，有未提交修改时先确认它们属于哪一步。读[开发路线与模块边界](roadmap.md)确定本步范围，再打开下面的当前规格。只在这里维护进度与下一步。

## 当前进度

- **已实现**　JDK 21、Spring Boot、内存工作区、同步执行两个内置分摊样例。支持创建工作区、提交与查询历史。服务重启后记录消失。
- **已验收**　[002 慢任务与历史查询](specs/002-history.md) 已拆分工作区锁和记录锁。慢执行期间能读已完成历史，同区提交保持串行。8 个测试通过。
- **边界**　Linux 虚拟机已独立通过 Docker 环境测试。Java 服务尚未接入 Docker、MySQL 或 Pi。重启恢复、预热与评测均为设计，002 不引入这些依赖。

## 下一步 · 003 从 Java 提交到容器执行、结果查询与释放

执行节奏见[工程约定](../AGENTS.md#开发节奏)。先确定连接方式，再用固定样例打通 Java 调用、容器执行、报告查询和释放。验证同区多轮保留文件、单次进程异常后工作区仍可用、释放后新环境读不到旧报告。记录可复跑命令和实际观察。

1. 按[路线第 1 步](roadmap.md)复查[环境记录](environment.md)，对照 [TestRunner](../src/main/java/dev/serink/rundock/TestRunner.java) 的输入输出。先在仓库根目录复跑本地基线。

   ```powershell
   mvn.cmd "-Dtest=WorkspaceTest" test
   ```

2. 连接方案未定。先写 `docs/specs/003-container-runner.md`，明确 Java 如何调用虚拟机内 Docker、固定样例如何返回结果、执行失败如何识别。新用例尚未编写，先写再跑。本步不接 MySQL 或 Pi。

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
