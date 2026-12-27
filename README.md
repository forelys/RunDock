# RunDock · 面向编程 Agent 的云沙箱服务

[进度、规格与下一步](docs/README.md) · [开发路线与模块边界](docs/roadmap.md) · [Git 与测试协作约定](AGENTS.md)

RunDock 是一个**面向远程代码修复与自动化评测的云沙箱服务原型**。编程 Agent 在同一工作区里提交修改、运行测试、根据报告继续修改。RunDock 通过 HTTP 接收请求，管理执行名额、工作区租期和远端容器。Pi Coding Agent 是首个真实调用方。

假设用户在测试运行中点击停止，然后关闭了编程页面。页面可以立刻消失，远端进程仍可能在写文件。谁来阻止下一轮写入？如果控制服务也重启了，谁来找回或清理那个容器？这两个问题决定了服务的设计。

## 实际部署与职责

```text
Windows 宿主机
  独立 Node.js 客户端 ── Pi 会话、受限工具、工作区生命周期
          │ HTTP + Bearer，经 SSH 本地端口转发
Ubuntu 虚拟机
  Spring Boot 控制服务 ── MySQL 保存归属、版本、执行记录和资源状态
          ├─ 本机 Docker ── 工作区容器，运行 Python 公开测试
          └─ 独立验收容器 ── 原环境释放后重建冻结版本，运行隐藏用例
```

**部署边界**　[022 单节点部署和客户端](docs/specs/022-linux-client.md)已在同一台物理机的 Windows 与 Ubuntu 虚拟机之间验证。node 模式按调用方令牌校验工作区归属，服务与数据库只监听节点回环地址。旧的本地演示和联合测试入口仍保留，未启用调用方鉴权。仅用于受控环境，未验证公网部署、多租户强隔离、多节点调度或高可用。

**服务端性能对照**　在上述节点回放同一份订单修复，比较逐轮新建、按需复用和单份预热。[复跑步骤与口径](docs/specs/023-service-benchmark.md) · [九组实测明细](docs/experiments/023-summary.md)

## 一次修复如何完成

1. 评测程序为任务申请工作区。Pi 通过适配器读取源码和版本，提交公开测试，凭 `runId` 查询本轮结果。
2. Pi 按基线版本提交表达式或多文件修改，服务端保存新版本并串行复测。HTTP 重试沿用请求标识，主动复测使用新标识。
3. 评测程序冻结最终版本，释放原环境并确认容器消失，再在新容器中用隐藏样例判分。支持金额分摊、改期事件、请求去重和[订单结算项目](docs/specs/017-019-project.md)。订单项目单独构建 pytest 镜像，开放四个文件，其中两个业务模块可写。暂不接受任意项目上传或 Shell 命令。

| 故障场景 | 服务如何处理 | 可复现的证据 |
| --- | --- | --- |
| 用户取消时测试恰好结束 | 条件更新决定完成或停止，运行中取消获胜后先封闭工作区，清理确认后再记取消终态 | [迟到完成与真实进程检查](docs/specs/006-stop-race.md) |
| 容器创建成功后，控制器没来得及写回 ID 就退出 | 根据创建意图和标签核对归属，接回仍有效的原实例，无法确认归属时暂缓处理 | [子 JVM 中断与对照容器](docs/specs/007-reconcile.md) |
| 模型只改到能通过公开样例 | 由评测程序在全新容器里独立验收 | [常量补丁反例](docs/specs/014-event-tasks.md) |

预热容器在工作区申请前创建，按物理资源 ID 和创建批次核对。领取事务提交后，工作区接管同一份配额。未完成交付就中断的容器在重启时清理，交付过的容器只供该工作区使用。见[服务端预热与重启核对](docs/specs/020-021-warm-pool.md)。

## 运行模式

| Spring 配置 | 可复现的场景 | 入口 |
| --- | --- | --- |
| node | Linux 同机控制和执行、远程 Pi、工作区归属与独立验收 | [部署与验证](docs/specs/022-linux-client.md) |
| 默认 | Java 同步执行、重试、历史查询、一次性与多轮工作区 | 下方快速上手、[生命周期](docs/specs/004-workspace-lifetime.md) |
| docker | 真实容器、跨轮文件、异常退出与释放 | [连接与资源限制](docs/specs/003-container-runner.md) |
| mysql | 异步领取、运行中重试、取消与超时竞争 | [隔离测试库](docs/specs/005-execution-claim.md)、[停止竞争](docs/specs/006-stop-race.md) |
| mysql,docker | 按归属重启核对、限额、按版本修复与验收 | [故障实验](docs/specs/007-reconcile.md)、[修改契约](docs/specs/009-versioned-edit.md)、[容量](docs/specs/012-capacity.md) |

联合模式需独占数据库且连接同一 Docker 守护进程。对于确认归属的过期或未决环境，启动时可能执行清理。旧数据库先核对 [009](docs/specs/009-versioned-edit.md) 和 [014](docs/specs/014-event-tasks.md) 的迁移说明。多轮工作区默认空闲 60 秒，最长 240 秒。运行中取消会销毁整个工作区，丢弃临时文件。

预热默认关闭。联合模式可设置 `RUNDOCK_WARM_PYTHON` 和 `RUNDOCK_WARM_PROJECT`，目标合计最多 3。创建响应中的 `warmHit` 表示本次是否领取库存。`GET /workspaces/capacity` 可查预热、领取和回收状态。

**实验记录**　[三题真实反馈对照](docs/specs/016-pairs.md) · [事件题修复与独立验收](docs/specs/014-event-tasks.md) · [百炼接入与模块说明](docs/specs/015-bailian-modules.md) · [60 项复用与预热实验](docs/specs/008-reuse-benchmark.md) · [Pi 真实修复轨迹](docs/specs/010-pi.md) · [旧报告误判与追加核验](docs/specs/011-feedback.md)

在 Windows 安装 MySQL 并把 bin 加入 PATH 后，先运行 `mvn.cmd package` 缓存依赖，再用 PowerShell 7 运行 `.\scripts\test-mysql.ps1`。脚本新建独立临时库，退出时清理。默认演示使用 `.\scripts\demo-lifetime.ps1`，异步取消演示用 `.\scripts\demo-cancel.ps1`。

## 先跑一次

使用 JDK 21 和 Maven 3.9，在当前目录打开 PowerShell。也可以在 IDEA 里打开本目录的 pom.xml，运行 RunDockApplication。

```powershell
mvn.cmd package
java.exe -jar target/rundock-0.1.0-SNAPSHOT.jar
```

应用只监听本机 127.0.0.1，默认端口 18080。保持它运行，在同一目录打开第二个终端。

```powershell
.\demo.ps1
```

也可以在支持 HTTP Client 的 IDE 里逐段运行 [lesson-01.http](lesson-01.http)。脚本每次都新建工作区。两个演示方式选一个就够了。调试完在启动应用的终端按 Ctrl+C。

## 先猜结果，再看报告

把 0.10 元分给三个资源。ROUND_EACH 把每份舍入到分，得到 0.03、0.03、0.03。BALANCE_LAST 把前两项从总额中扣掉，最后一项拿到 0.04。我们只检查合计是否等于 0.10。

| 第几次提交 | requestId | scenario | 预期 | 工作区历史条数 |
| --- | --- | --- | --- | --- |
| 1 | a | ROUND_EACH | HTTP 200，实际 0.09，断言失败 | 1 |
| 2 | a | ROUND_EACH | 仍是第一次的 runId，返回原报告 | 1 |
| 3 | a | BALANCE_LAST | HTTP 409，同一请求标识下输入冲突 | 1 |
| 4 | b | BALANCE_LAST | 新 runId，实际 0.10，断言通过 | 2 |

第一个反直觉点是 HTTP 200 和 passed=false 可以同时成立。服务成功跑完了一个能暴露业务错误的用例。以后 Agent 如果只看 HTTP 状态码，就会把错误的分摊实现判断为正确。

第二个反直觉点是，客户端如果收不到第一次响应，也拿不到服务端生成的 runId。所以用于识别重试的 requestId 必须在第一次发出请求前就由客户端确定。换一轮复测时，即便输入相同，也可以提交新标识。

## 默认同步模式的调用链

1. [WorkspaceController](src/main/java/dev/serink/rundock/workspace/WorkspaceController.java) 校验请求，由 [WorkspaceService](src/main/java/dev/serink/rundock/workspace/WorkspaceService.java) 按 workspaceId 查找工作区，选择同步或异步执行。不同工作区都可以使用 a。
2. [Workspace.submit](src/main/java/dev/serink/rundock/workspace/Workspace.java) 判断同一个 requestId 是否已存在。只允许一个枚举参数，所以直接比较 scenario 即可。遇到相同输入返回旧结果，遇到冲突返回 409，只有首次提交才调用执行器。
3. [TestRunner](src/main/java/dev/serink/rundock/runtime/TestRunner.java) 规定执行器的输入与结果。[LocalTestRunner](src/main/java/dev/serink/rundock/runtime/LocalTestRunner.java) 做两种分摊计算。以后可替换具体执行器，复用请求语义和测试。

在 IDEA 里给 Workspace.submit 的 runs.get、runner.execute、runs.put 打断点。按顺序提交四次，预期查重四次、执行两次、写入两次。也可以直接调试 [接口测试](src/test/java/dev/serink/rundock/workspace/WorkspaceApiTest.java) 的第一个用例，省去手动发请求。

## 为什么只用 ConcurrentHashMap 还不够

最外层的 Map 负责按 ID 找到工作区。假设同一个工作区内只有各自独立的线程安全 get 和 put，两条线程仍然可能先后查到空值，各自执行一次，然后把结果写到同一个键下。最后历史里只有一条记录，执行成本却已经发生两次。

本课采用每个 Workspace 对象一把锁，覆盖查重、执行、保存三个步骤。不同工作区使用不同的锁。这里有意让同一个工作区串行执行，因为测试以后可能会修改同一份文件。

[并发测试](src/test/java/dev/serink/rundock/workspace/WorkspaceTest.java) 让 12 个线程在屏障处集合，再一同提交。除了比较返回结果，还对执行器计数。可以用下面的命令单独跑它。

```powershell
mvn.cmd "-Dtest=WorkspaceTest" test
```

## 本课边界与练习

第一课的实现让历史查询也等待执行。第二课将记录锁独立出来，查询可以在慢任务运行时读取已完成的记录。同区提交仍然串行。进程重启或执行器在写入报告前抛出异常时，内存表无法判断之前究竟有没有执行。异步模式也不承诺跨故障只执行一次。服务仅用于本地短时实验，暂未加入历史清理。

练习：在第 5 个请求后，保留 BALANCE_LAST，把 requestId 改成 c。预期结果是第三条记录、第三个 runId、断言仍通过。试着解释用输入内容本身做唯一键会有什么问题。

延伸练习见 [002 慢任务与历史查询](docs/specs/002-history.md)。让执行器停在可控的屏障处，检查查询能否读到之前完成的记录。比较只读快照和分开加锁时，还要验证相同请求不会重复执行、不同请求不会同时写同一个工作区。这个问题可以在本地独立复现。
