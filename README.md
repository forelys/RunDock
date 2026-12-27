# RunDock · 面向编程 Agent 的云沙箱服务

RunDock 为**远程代码修复与自动化评测**提供按任务分配的工作区。编程 Agent 可以在同一环境里读代码、提交补丁、反复运行测试。任务结束后，服务释放原环境，在全新容器中重建最终版本并独立验收。

**Java 21 · Spring Boot · MySQL · Docker · Node.js · Python / pytest**

[整体架构](#整体架构) · [核心技术难点](#核心技术难点) · [快速开始](#快速开始) · [Linux 节点部署](docs/specs/022-linux-client.md)

## 业务场景 · 让 Agent 修复订单结算

一笔订单实付 1001 分，退回三件商品中的两件。先把单件退款向下取整到分再乘数量会得到 666 分，按总额计算应退 667 分。另一个缺陷出现在优惠券面额超过商品总价时，订单会出现负数。

评测程序将这项任务交给 Pi Coding Agent。RunDock 将一次修复拆成可追溯的多轮执行，由独立验收决定最终补丁是否通过。

| 阶段 | Agent 与评测程序 | RunDock |
| --- | --- | --- |
| 定位缺陷 | 读取订单入口、业务模块和公开测试，运行基线 | 分配工作区，返回关联运行 ID 和源码版本的失败报告 |
| 修改与复测 | 一次提交 `pricing.py` 和 `refund.py` 的修改，根据报告继续修复 | 校验基线版本和允许修改的路径，整批生成一个新版本，串行执行 pytest |
| 独立验收 | 评测程序冻结选定版本，释放工作区并请求判分 | 从初始模板和冻结补丁重建项目，在新容器中运行 Agent 不可见的隐藏用例 |

即使补丁在原工作区通过了公开测试，依赖上轮临时文件或只覆盖已知样例的修复仍可能在独立验收时失败。

[订单项目源码](src/main/resources/orders-v1) · [Pi 工具适配](pi/tools.mjs) · [独立验收入口](src/main/java/dev/serink/rundock/workspace/AcceptanceController.java)

## 整体架构

```mermaid
flowchart TB
    A["Pi Coding Agent"] -->|读文件、提交补丁、运行测试| C["Node.js 评测客户端"]
    C -->|HTTP + Bearer| API
    subgraph node1["Linux 单节点"]
        subgraph app["Spring Boot 控制服务"]
            API["接口与工作区归属校验"] --> W["工作区与版本管理"]
            W --> D["执行调度与停止裁决"]
            W --> R["资源分配与重启核对"]
            API --> J["冻结版本验收"]
        end
        W --> DB[("MySQL")]
        D --> DB
        R --> DB
        J -->|读取冻结补丁| DB
        J -->|申请与释放验收环境| R
        R -->|创建、领取、回收| S["Docker 工作区容器"]
        D -->|执行公开测试| S
        J -->|重建并判分| T["Docker 独立验收容器"]
    end
```

**工作区按任务分配，执行名额按轮次申请。** Agent 分析失败原因时，工作区继续保留，执行线程可以服务其他任务。同一工作区内的修改与测试串行，多个工作区共享有界执行队列。调用方失联后，空闲期限和最长寿命限制环境占用。

- **客户端**管理会话、续租、冻结和释放。Pi 只能通过绑定到当前工作区的工具操作项目，模型凭据留在客户端。
- **控制服务**根据令牌识别调用方，校验工作区归属。MySQL 保存源码版本、执行状态和资源归属，Docker 负责运行实际进程。
- **执行环境**使用预置镜像和固定测试入口，限制 CPU、内存和进程数，关闭容器网络，以非特权用户运行，根文件系统只读。

当前采用单控制器、单执行节点，面向受控项目模板。仅候选代码和测试在容器内执行。暂不开放任意仓库导入、通用 Shell 或多租户公网访问。

## 核心技术难点

### 1. 测试完成和用户取消同时发生，谁决定最终结果？

如果取消接口直接写入“已取消”，旧进程可能仍在写文件。若执行线程随后又把结果写成“已完成”，调用方还会看到互相矛盾的状态。

RunDock 将**决定停止原因**和**确认进程退出**分开处理。完成、取消和超时通过 MySQL 条件更新竞争同一条执行记录。

| 先发生的状态变更 | 后续处理 |
| --- | --- |
| 排队时取消 | `QUEUED → CANCELLED`，工作线程无法再领取执行权 |
| 完成先提交 | `RUNNING → FINISHED`，迟到的取消请求返回已有结果 |
| 取消或超时先提交 | 进入 `STOPPING` 或 `TIMING_OUT`，拒绝迟到的完成回写，禁止下一轮写入 |

运行中停止会销毁整个工作区容器，代价是丢失临时文件。只有执行器返回且资源释放得到确认，才进入 `CANCELLED` 或 `TIMED_OUT`。清理失败时保留中间状态，等待重试。

[状态更新 SQL](src/main/java/dev/serink/rundock/execution/ExecutionStore.java) · [执行调度](src/main/java/dev/serink/rundock/execution/ExecutionDispatcher.java) · [并发时序测试](src/test/java/dev/serink/rundock/workspace/MysqlExecutionTest.java)

### 2. Docker 已经创建容器，服务却在写回容器 ID 前崩溃，如何恢复？

数据库事务无法覆盖 Docker 操作。RunDock 先持久化创建意图，再为容器写入项目、资源标识和创建批次标签。控制器重启时逐条核对数据库记录与 Docker 实物。

- **唯一匹配且仍可用**，接管原容器，沿用原租期。确认实例不存在时，关闭对应资源记录。
- **已过期或有未决执行**，按归属清理。无法还原的执行结果标为 `UNKNOWN`，保留已确认的报告和停止原因，避免盲目重跑。
- **查询失败、匹配多个实例或完整 ID 冲突**，保留配额并等待再次核对。宁可暂时减少可用容量，也要避免误删其他任务的容器。

[资源记录与核对](src/main/java/dev/serink/rundock/workspace/ResourceJournal.java) · [恢复测试](src/test/java/dev/serink/rundock/workspace/RecoveryTest.java) · [Docker 故障测试](src/test/java/dev/serink/rundock/workspace/DockerRecoveryTest.java)

### 3. 网络重试、主动复测和旧报告如何区分？

客户端在提交前生成 `requestId`。同一工作区内，同标识、同输入的重试返回原执行，输入冲突返回 HTTP 409。主动复测使用新的请求标识。读取结果时再核对服务端生成的 `runId` 和 `sourceVersion`，防止把旧版本的通过报告算给新补丁。

多文件补丁以 `baseVersion` 为前提，任一修改校验失败则整批拒绝。执行记录进入 `FINISHED` 只表示本轮报告可读，下一次修改或冻结还要等工作区恢复 `READY`。

[版本管理](src/main/java/dev/serink/rundock/revision/RevisionStore.java) · [工作区状态](src/main/java/dev/serink/rundock/workspace/Workspace.java) · [多文件补丁](src/main/java/dev/serink/rundock/revision/OrderProject.java)

### 4. 怎样复用环境，同时避免跨任务污染？

**任务内复用，任务间销毁。** 同一任务的后续测试复用原容器。可选的[预热池](src/main/java/dev/serink/rundock/workspace/WarmPool.java)只保存尚未交付的干净容器，领取时用事务把库存和配额转交给一个工作区。库存耗尽时按需创建，后台异步补充，已交付的实例永不回池。

预热默认关闭。它提前完成容器创建，仍需为每轮测试启动 Python 并导入依赖，因此要分别衡量工作区申请耗时和首轮报告等待时间。

## 快速开始

**体验 HTTP 接口**　准备 JDK 21 和 Maven 3.9，在仓库根目录运行默认同步模式。此模式使用内存工作区和内置 Java 样例，无需 Docker、MySQL 或模型密钥。

```sh
mvn package
java -jar target/rundock-0.1.0-SNAPSHOT.jar
```

服务默认监听 `127.0.0.1:18080`。在另一个 PowerShell 终端运行 `./demo.ps1`，或逐条发送 [HTTP 示例](lesson-01.http)，观察请求重试、输入冲突和主动复测的区别。

**运行完整修复流程**　按 [Linux 节点与远程客户端部署指南](docs/specs/022-linux-client.md)配置 MySQL、Docker、订单镜像和调用方令牌。可先用[固定补丁脚本](pi/remote-smoke.mjs)验证工作区归属与独立验收，再接入 [Pi 客户端](pi/remote.mjs)。

[运行模式与调试指南](docs/getting-started.md) · [开发路线](docs/roadmap.md) · [设计与规格索引](docs/README.md)
