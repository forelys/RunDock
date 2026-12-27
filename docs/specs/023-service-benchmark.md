# 023 单节点 HTTP 性能对照

同一 Linux 服务、订单镜像、两个执行线程、四个环境名额。Windows Node.js 客户端走 SSH 隧道。不调用模型，比较每轮新建、按需复用、预热一份并复用，每次申请全新工作区。首轮版本 0 预期两个公开断言失败，固定批量补丁后版本 1 两项通过。组内完成后用首个成功样本单独验收，记录隐藏测试与耗时。

低负载 3 个串行任务，任务间隔 1 秒。突发 3 个同时到达，持续 6 个每秒到达 1 个。每组客户端并发上限 3，单列等待。每种模式每组开始前检查库存和排空状态，首组前另跑一份预备任务。服务冷启动指镜像已缓存时新建容器。程序启动、拉镜像与模型时间不计入任务。

从实际发出申请到读到匹配的首轮报告计首轮等待，到第二份报告计两轮总计。中间清理与重建算入后者，最终冻结、释放、独立验收另计。计时按最近秩 P50/P95，逐项保留失败，缺报告不能记为零延迟。每次 HTTP 调用超时 30 秒，轮询截止 45 秒，清理遇忙最多再等 30 秒，组后排空宽限 75 秒。未确认释放或结果不符要标记，记录每组尝试数、命中分布、资源成本及残留。

## 从哪里开始复跑

直接核对[九组明细](../experiments/023-summary.md)，只需 Node.js 22.19 以上。在工程根目录执行以下命令。离线汇总剔除 prime，检查模式、负载、组数、任务序号和样本量，缺整组、缺任务或重复样本会报错。

```powershell
npm.cmd --prefix pi test
node.exe pi/bench-report.mjs docs/experiments/023-baseline.jsonl docs/experiments/023-warm.jsonl
```

重新采样使用 [022 部署步骤](022-linux-client.md) 和本次 JAR，专用节点无其他任务，服务保持默认四个环境名额、两个执行线程。安装好订单镜像，保留 SSH 隧道，部署者持有节点启动权限，客户端只需要 pi.env。每次切换等无凭据容量查询返回 401。输出文件必须为新文件，避免混入旧数据。

```powershell
# Ubuntu 上先在节点目录运行 RUNDOCK_WARM_PROJECT=0 bash node.sh restart
$env:RUNDOCK_URL='http://127.0.0.1:18123'
$client = Join-Path $HOME '.rundock'
node.exe "--env-file=$client/pi.env" pi/service-bench.mjs baseline target/base23.jsonl
# 完成且确认无占用后，在 Ubuntu 运行 RUNDOCK_WARM_PROJECT=1 bash node.sh restart
# 等待库存就绪，在首次领取前按下文取空闲内存
node.exe "--env-file=$client/pi.env" pi/service-bench.mjs warm target/warm23.jsonl
# 仅余库存后，在 Ubuntu 运行 RUNDOCK_WARM_PROJECT=0 bash node.sh restart
node.exe pi/bench-report.mjs target/base23.jsonl target/warm23.jsonl
```

Ubuntu 端用以下命令核对专用节点的实物。领取前应只有一个空闲容器，最后关闭池并等服务启动核对后，第一条命令应没有输出。另查带凭据的 `GET /workspaces/capacity`，核对 occupied、stock、admitted、busyWorkers 都为零。不要仅凭客户端任务已结束判断清理完成。

```bash
docker ps -aq --filter label=dev.serink.rundock.undefined.project=rundock
# 仅在首次领取前，确认单个库存后执行
docker stats --no-stream --format '{{.MemUsage}} {{.CPUPerc}}' "$(docker ps -q --filter label=dev.serink.rundock.undefined.project=rundock)"
```

## 口径和反例

- [负载脚本](../../pi/service-bench.mjs)通过 022 的 HTTP 客户端申请 ORDER_PROJECT。cold 每轮使用独立工作区，首轮释放后在新基线打补丁。reuse 一次按需创建，warm 先尝试领取库存，未命中回退按需。两者均在原区打补丁。每次执行重新启动 Python，预热只准备容器。三组都修改 pricing.py 和 refund.py，要求运行 ID 和源码版本匹配，公开结果从两项全失败变成两项全通过。冷组最终工作区只有一次运行，其余有两次。
- [统计规则](../../pi/bench-stats.mjs)保留已经取得的首轮结果。两轮总耗时只统计完成且冻结与释放无错误的任务。第二阶段从读到首轮报告开始，含首次 READY 确认、必要的释放和重建、提交补丁与复测。复测结束后的 READY 确认、冻结、最终释放另记。每组按任务序号取首个成功版本，在原工作区释放后抽验，独立验收耗时单列。
- 首轮是调用方首次看到断言结果的时刻，包含提交、网络和按 200 ms 间隔轮询完整报告的开销。暂未逐条流式上报断言。持续负载采用固定计划到达和三个客户端执行位，clientWaitMs 记录计划时间到实际发出的差值，不并入首轮。批次墙钟包含这段等待和末次释放，不包含组后排空检查或抽验。
- [ResourceJournal.allocate](../../src/main/java/dev/serink/rundock/workspace/ResourceJournal.java) 将进入同步方法前的等待与锁内资源领取或创建分开，后者含数据库和绑定开销。[Workspace.runClaimed](../../src/main/java/dev/serink/rundock/workspace/Workspace.java) 记录从 QUEUED 落地到进入执行的时间，含领取。execUs 包含调用执行器到取回报告的整段耗时。[项目程序](../../src/main/resources/project-runner.py)拆出解释器启动后的导入、解码与文件准备、pytest.main。各段使用本地单调时钟，禁止跨机时间戳相减。补充成本按同一进程组前与组后累计计数差计算，refillUs 只覆盖 createWarm 调用。
- [首次预跑](../experiments/023-preflight.jsonl)复测已通过，紧接着冻结收到 HTTP 409。执行先写 FINISHED，再在 finally 中恢复 READY，冻结入口单独检查空闲状态。两项状态之间存在可观察的窗口。实测响应只确认了冲突，未采集当时的服务端线程轨迹。脚本在两轮后都等待 READY，遇到意外终态直接失败，避免靠固定睡眠掩盖问题。该次样本单列，未计入正式数据。

## 2026-12-27 实测

[部署环境](../environment.md)固定镜像、容器配额和服务版本。先关闭池，[基线](../experiments/023-baseline.jsonl)按低负载、突发、持续顺序执行，突发先复用再逐轮新建，另外两档顺序相反。重启控制器启用一份库存后跑[预热组](../experiments/023-warm.jsonl)。两次服务启动各有一次额外的预备任务和独立验收。固定顺序未随机化，不能消除宿主机波动。每格只有 3 或 6 个任务，最近秩 P95 就是样本最大值。

### 复用省在哪里

- 每轮新建与按需复用各 12 个任务，前者需要 24 个业务容器，后者需要 12 个。低负载、突发、持续三档的两轮总耗时 P50 依次从 20.173、44.501、40.124 秒降至 15.477、33.565、30.769 秒，分别降低约 23%、25%、23%。在每个逐轮新建样本中先把中途释放和再次申请相加，再取组内 P50，分别为 3.900、11.865、9.869 秒。这段开销在复用路径中消失。各任务仍要重新导入依赖并运行 pytest。
- 按需复用突发组 index 2 的首次申请用时 13.049 秒，其中等待进入资源锁 6.410 秒，锁内创建和绑定 6.567 秒，另有执行排队 0.398 秒。排队慢时要先区分卡在申请还是执行。可在 [ResourceJournal.allocate](../../src/main/java/dev/serink/rundock/workspace/ResourceJournal.java) 和 Workspace.runClaimed 对照打点。
- 持续组计划每秒一个，客户端并发达到 3 后等待前序任务释放。逐轮新建与按需复用的最大发送延迟分别为 50.917、38.324 秒。这是两批有限的排队样本，不能推算持续每秒处理一个请求的能力。

### 预热节省了申请时间，但首轮收益不稳定

| 负载 | 命中 | 申请 P50，按需 → 预热 | 首轮报告 P50，按需 → 预热 | 两轮合计 P50，按需 → 预热 |
| --- | --- | --- | --- | --- |
| 低负载 | 3/3 | 2.264 → 0.575 秒 | 8.771 → 9.490 秒 | 15.477 → 16.540 秒 |
| 突发 | 1/3 | 6.481 → 4.495 秒 | 17.785 → 17.599 秒 | 33.565 → 36.557 秒 |
| 持续 | 3/6 | 5.617 → 1.867 秒 | 16.681 → 17.057 秒 | 30.769 → 30.092 秒 |

- 低负载全部命中，首轮执行器耗时 P50 却从 4.813 秒增至 6.590 秒，其中导入从 2.522 秒增至 3.152 秒。申请提前完成，后续执行仍占主要时间。后台补充与执行争用资源是可能原因，缺少控制补充时机的独立实验，不能确定因果。
- 突发组唯一命中项首轮 10.752 秒，未命中两项分别为 17.599 和 25.805 秒。持续组命中与未命中首轮 P50 为 15.607 和 22.164 秒。先到的请求更容易命中，不能把这个差值全归给预热。持续组预热后两轮 P50 略短，但整批用时从 74.624 秒增至 81.871 秒，包含最终释放的完成速率也下降。本节点保留按需复用，库存默认关闭。
- 空闲库存占 1/4 环境名额。首次领取前 Docker stats 单次读数 396 KiB / 128 MiB、CPU 0.00%，不含宿主机 Docker 守护进程。正式任务共命中 7/12，组内按需新建 5 次、补充 7 次，补充调用累计 36.942 秒，失败 0 次。进程从启动到结束共创建库存 9 次，累计 43.346 秒，包含初始准备和预备任务后的补充。后台耗时可能与前台重叠。预热改变创建时机，已交付环境仍全部销毁。

### 验收与收尾

正式任务 36/36，72 轮公开报告符合预期，失败、超时、429 均为 0。九组各抽一份冻结补丁，独立容器共通过 45/45 项隐藏用例。两次成功预备和一次失败预跑另计。每组抽验后仅保留目标库存，关闭池重启后 occupied、stock、admitted、busyWorkers 全为 0，Docker 按项目标签查询含已退出容器也为 0。计时版服务和原专用数据库继续运行。

[归档校验测试](../../pi/bench-evidence.test.mjs)复核版本、断言、抽验、库存和失败样本。[统计测试](../../pi/bench.test.mjs)覆盖缺组、重复样本、无效报告、超时、分位数与 READY 等待。Node.js 全部 28 项通过。Windows 隔离环境中 Maven 曾在 JVM attach 管道访问失败后挂起。在隔离环境外重跑 `mvn.cmd -B -ntp -o test`，25 项通过，42 项环境相关用例跳过，0 失败。Linux 真实服务结果由上述 HTTP 实验单独验证。
