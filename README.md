# RunDock · 工作区与容器执行

[进度、规格与下一步](docs/README.md) · [开发路线与模块边界](docs/roadmap.md) · [Git 与测试协作约定](AGENTS.md)

这一课要回答一个问题。**第一次请求没有收到响应，客户端重新提交，服务端应该再跑一次测试吗？**

默认使用本地 Java 执行器，支持两种分摊算法和 EXIT_7 退出样例。使用 [Docker 模式](docs/specs/003-container-runner.md) 可在 Linux 容器内运行固定 Python 样例并跨轮保留文件。默认同步模式的记录保存在内存。启用 [MySQL 异步模式](docs/specs/005-execution-claim.md) 后执行记录持久化，工作区仍在内存。暂未接入模型，不接受任意代码。

在 Windows 上安装 MySQL 并将 bin 加入 PATH 后，先运行 `mvn.cmd package` 缓存依赖，再用 PowerShell 7 运行 `.\scripts\test-mysql.ps1`。脚本在独立临时库验证并发领取与重试，结束后清理临时库。下方教学演示使用默认同步模式。

默认多轮工作区空闲 60 秒后过期，最长 240 秒。启动后运行 `.\scripts\demo-lifetime.ps1` 可演示一次性失败重放和多轮续期。接口、过期竞争与复跑步骤见 [004 工作区生命周期](docs/specs/004-workspace-lifetime.md)。

异步取消演示使用 `.\scripts\demo-cancel.ps1`，需要 mysql 配置。运行中取消将销毁整个工作区，包括其中的临时文件。见 [006 停止竞争](docs/specs/006-stop-race.md)。

同时启用 mysql,docker 时，启动会按数据库创建意图和容器标签进行[重启核对](docs/specs/007-reconcile.md)。必须独占数据库，连接同一 Docker 主机。已过期或执行状态不明的已确认归属容器会被清理。

受控练习可通过 [009 源码与版本接口](docs/specs/009-versioned-edit.md) 修改末项表达式并按版本测试。旧库升级前先检查该文档的列迁移说明。[复用与预热实验](docs/specs/008-reuse-benchmark.md) 另行运行。

[Pi 本机评测](docs/specs/010-pi.md) 使用 Ollama 和四个受限任务工具。真实会话轨迹、模型自报与独立验收分开记录。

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

## 只追这条调用链

1. [WorkspaceController](src/main/java/dev/serink/rundock/WorkspaceController.java) 把 HTTP 请求映射到工作区。workspaceId 确定在哪组历史记录中查找。不同工作区都可以使用 a。
2. [Workspace.submit](src/main/java/dev/serink/rundock/Workspace.java) 判断同一个 requestId 是否已存在。只允许一个枚举参数，所以直接比较 scenario 即可。遇到相同输入返回旧结果，遇到冲突返回 409，只有首次提交才调用执行器。
3. [TestRunner](src/main/java/dev/serink/rundock/TestRunner.java) 规定执行器的输入与结果。[LocalTestRunner](src/main/java/dev/serink/rundock/LocalTestRunner.java) 做两种分摊计算。以后可替换具体执行器，复用请求语义和测试。

在 IDEA 里给 Workspace.submit 的 runs.get、runner.execute、runs.put 打断点。按顺序提交四次，预期查重四次、执行两次、写入两次。也可以直接调试 [接口测试](src/test/java/dev/serink/rundock/WorkspaceApiTest.java) 的第一个用例，省去手动发请求。

## 为什么只用 ConcurrentHashMap 还不够

最外层的 Map 负责按 ID 找到工作区。假设同一个工作区内只有各自独立的线程安全 get 和 put，两条线程仍然可能先后查到空值，各自执行一次，然后把结果写到同一个键下。最后历史里只有一条记录，执行成本却已经发生两次。

本课采用每个 Workspace 对象一把锁，覆盖查重、执行、保存三个步骤。不同工作区使用不同的锁。这里有意让同一个工作区串行执行，因为测试以后可能会修改同一份文件。

[并发测试](src/test/java/dev/serink/rundock/WorkspaceTest.java) 让 12 个线程在屏障处集合，再一同提交。除了比较返回结果，还对执行器计数。可以用下面的命令单独跑它。

```powershell
mvn.cmd "-Dtest=WorkspaceTest" test
```

## 本课边界与练习

第一课的实现让历史查询也等待执行。第二课将记录锁独立出来，查询可以在慢任务运行时读取已完成的记录。同区提交仍然串行。进程重启、执行器在写入报告前抛出异常时，内存表也无法判断之前究竟有没有执行。现在不承诺跨故障只执行一次。服务仅用于本地短时实验，暂未加入历史清理与容量上限。

练习：在第 5 个请求后，保留 BALANCE_LAST，把 requestId 改成 c。预期结果是第三条记录、第三个 runId、断言仍通过。试着解释用输入内容本身做唯一键会有什么问题。

延伸练习见 [002 慢任务与历史查询](docs/specs/002-history.md)。让执行器停在可控的屏障处，检查查询能否读到之前完成的记录。比较只读快照和分开加锁时，还要验证相同请求不会重复执行、不同请求不会同时写同一个工作区。这个问题可以在本地独立复现。
