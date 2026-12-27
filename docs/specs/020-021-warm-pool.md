# 020～021 服务端一次性预热池和重启核对

联合模式按基础镜像和订单镜像分别配置目标，默认均为零。后台补充，未命中走按需创建。库存、补充中、工作区和清理中合计最多四个，保留至少一个非库存位置。容量耗尽仍返回 429。申请响应区分命中和按需创建。

预热资源先写入创建意图，Docker 以物理资源标识和创建批次定位。只有就绪、未过期且与题目镜像匹配的容器能交付。两个申请同时竞争最后一份库存时只允许一次命中。由数据库事务把库存转成一个待交付工作区，不跨 Docker 调用。交付后永不回池。前台无需等待下一次补充。

重启时未写回的补充、过期或超额库存、领取已提交但未就绪的工作区一律核对后清理。已就绪的交付沿用原租期。未能查明归属、运行时不可达或删除未确认时保留占位，重复核对不多删、不重放任务。测试覆盖控制器丢失内存、独立进程领取中断、真实执行与再次核对。仅限单控制器独占数据库和执行节点，性能对照留到 023。

## 运行与观测

按 [003](003-container-runner.md) 配置 SSH 和已核对的主机公钥，用 [017～019](017-019-project.md) 的镜像构建命令准备订单环境。启动 mysql,docker 时 [建表脚本](../../src/main/resources/executions.sql) 新建 rundock_warm，沿用旧表原有列。仅在希望预热时给服务进程设置目标库存。例如在 PowerShell 中运行

```powershell
$env:RUNDOCK_WARM_PYTHON='1'
$env:RUNDOCK_WARM_PROJECT='1'
```

两个配置分别对应 rundock.warm.python、rundock.warm.project。要求非负且合计不超过 3，基础模板共用 python:3.12-alpine，订单项目使用 rundock-project:1。创建请求和原有调用方式相同。用 `GET /workspaces/capacity` 查看 environments，`POST /workspaces?exercise=ORDER_PROJECT` 返回 workspaceId 和 warmHit。工作区用完按原接口 DELETE。要关闭预热，把两个目标设为零再启动，存量未交付容器会被核对并回收。

| 计入 occupied 的阶段 | 口径 |
| --- | --- |
| warming / stock | 已写补充意图 / 记录就绪，领取前还会核实实际容器 |
| claiming / creating | 库存已转交、工作区未就绪 / 按需创建中 |
| ready / queued / running | 工作区可用 / 排队 / 执行 |
| cleaning | 工作区清理中和库存回收中，删除未确认仍占位 |

这些是数据库快照。过期库存可能要等一次扫描才从 stock 消失。工作线程和环境分别计数。没有合适的库存且四个位置都被占用时，保留其他镜像的库存并拒绝申请。库存限额只约束后台补充，不为某种请求提供容量保证。

## 领取与清理

1. [ResourceJournal](../../src/main/java/dev/serink/rundock/workspace/ResourceJournal.java) 启动时先核对，再启动单线程补充。每轮最多建一个，结束两秒后再检查。写完意图后释放准入锁，再调 Docker。核对跳过本次仍在创建的资源。库存从写意图起保留 180 秒，预热容器主进程上限 480 秒，留出工作区最长 240 秒和清理余量。冷启动仍用 300 秒。
2. [WarmPool.claim](../../src/main/java/dev/serink/rundock/workspace/WarmPool.java) 优先取临近过期的匹配资源，核对项目标签、物理 ID、批次、完整容器 ID、运行状态和镜像名。库存条件更新 STOCK → TRANSFERRED 和工作区插入 CLAIMING 同事务提交。插入失败就回滚。TRANSFERRED 只保留映射，工作区按 attempt_id 找回物理资源。冷启动仍以工作区 ID 定位。
3. CLAIMING → READY 后才能交付。工作区的空闲期从就绪起算，最大寿命从领取起算。Docker 标签沿用旧键名，预热路径下 workspace 标签值为物理 ID。业务执行与报告用逻辑工作区 ID。释放、重启查找与删除使用物理 ID 和创建批次。
4. 初次创建回包丢失，重启时对 WARMING 资源查证并清理。首次查到的完整 ID 在删除之前写回。若删除失败，后一次查询必须和已保存的 ID 匹配。过期或关闭预热后，走相同的 DRAINING → RELEASED 路径。已转交资源只走工作区回收。已提交 CLAIMING 且交付未完成时，重启会销毁该容器。READY 按 [007](007-reconcile.md) 核对租期、历史和归属，重启不续期。
5. 正常关闭等待补充线程结束，再清理未交付库存。崩溃后由重启核对接手。控制器仍需独占库和节点，前台申请与核对会串行等待部分 SSH 操作。暂未测量这种等待对延迟的影响。数据库无法和 Docker 原子提交，极端延迟下晚于查询才出现的容器依靠主进程寿命兜底。

## 联合回归记录

2026-12-27，Windows 临时 MySQL、Ubuntu 虚拟机 Docker，定向打包共 41 项通过，无跳过。包含下方的 14 项预热和恢复测试，以及工作区 API、生命周期、版本、SSH、项目验收和运行中停止等回归。完整选择器如下。

```text
-Dtest=WarmPoolTest,RecoveryTest,WarmDockerTest,DockerRecoveryTest,Workspace*Test,RevisionTest,SshCommandTest,OrderProjectTest,ExerciseTest,AllocationSourceTest,MysqlDockerTest#projectWorkflow+stopRemovesLiveContainerAndFencesNextSubmission
```

关键失败曾在 Docker 替身上复现。补充回包丢失，核对首次找到 A，删除未确认，下次同批次匹配到 B。修复前触发了对 B 的删除调用。加入首次完整 ID 写回后，B 不再被删除，名额仍被占用，直到重新匹配 A 并确认删除。另一个反例用重复工作区主键使转交事务在第二条 SQL 失败，回滚后库存仍为一份，可重新领取。

## 复现用例

使用独立 MySQL 实例脚本。运行下面的定向回归时保持外部预热配置为默认零，真实 HTTP 用例会自行开启一份订单库存。仅执行 Maven 默认测试会跳过这些环境用例。

```powershell
try {
    $env:MAVEN_ARGS='-Dtest=WarmPoolTest,RecoveryTest,WarmDockerTest,DockerRecoveryTest'
    .\scripts\test-mysql.ps1 -WithDocker
} finally {
    $env:MAVEN_ARGS=$null
}
```

- [WarmPoolTest](../../src/test/java/dev/serink/rundock/workspace/WarmPoolTest.java) 使用真实 MySQL 与 Docker 替身。重点观察两请求争抢最后一份库存、后台补充阻塞、满额、领取事务回滚、已交付工作区保留租期、过期与异常清理。
- [WarmDockerTest](../../src/test/java/dev/serink/rundock/workspace/WarmDockerTest.java) 使用真实 HTTP 和 Ubuntu Docker。订单申请命中，容器 ID 与库存一致，执行初版 pytest 并读到预期的两项业务失败。后台补充后占用 2，释放原工作区后只保留全新库存，关闭池后占用 0，两个物理容器都已查无。
- [DockerRecoveryTest](../../src/test/java/dev/serink/rundock/workspace/DockerRecoveryTest.java) 的独立子 JVM 在领取提交后以 74 退出。核对前 claiming=1、stock=0、occupied=1。新控制器连续核对两次，未恢复该工作区，未重放执行，容器消失，occupied=0。
