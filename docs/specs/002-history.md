# 002 · 慢任务运行时也能查询历史

**已验收。** 本次只解决读历史被慢执行阻塞的问题。保留同步提交的接口，不引入 Docker、持久化、取消和异步 HTTP。

## 问题与假设

原先 [Workspace](../../src/main/java/dev/serink/rundock/workspace/Workspace.java) 的 submit 和 history 都锁住同一个对象。前者等待 runner.execute 返回时，后者也无法进入。

## 验收条件

| 条件 | 预期 |
| --- | --- |
| 已有完成记录 A，B 已进入执行器且停在测试屏障处，另一个线程查询历史 | 不释放 B，查询也能返回，内容只有 A |
| B 正在执行，又提交同一请求 | 执行器只运行一次。调用方最终得到相同的 runId 和报告 |
| B 正在执行，同一工作区提交 C | B 未结束前 C 不能进入执行器。B 结束后 C 能执行 |
| B 执行时抛出异常 | 后续请求仍能执行，不能遗留永久占用。异常是否保存为报告另行讨论 |

## 如何排除测试本身造成的阻塞

1. 在 [WorkspaceTest](../../src/test/java/dev/serink/rundock/workspace/WorkspaceTest.java) 里先完成 A。用两个独立信号表示 B 已进入执行器、允许 B 返回。不要靠休眠推测 B 何时开始。
2. 给提交和查询各留一个线程。若共用单线程池，查询会排在 B 后面，即使实现正确也会超时。查询线程在调用 `history()` 前发出已启动信号，主线程收到信号后再限时等待查询结果。
3. 无论断言是否通过，在关闭线程池**之前**用 `finally` 放行 B。所有屏障等待都设超时，B 的保护超时要覆盖查询窗口。正常路径等 B 结束后再查一次，确认历史按顺序包含 A、B。

## 选择与代价

保留 submit 的工作区锁，覆盖查重、执行和保存。访问 LinkedHashMap 时再短暂持有 runs 锁。history 只获取 runs 锁，在锁内复制已完成记录。锁的顺序只能是工作区到 runs，不允许持有 runs 时调用执行器或反向申请工作区锁。

若每次写入都发布完整的不可变快照，读取更轻，但写入 n 条记录累计要复制 O(n²) 个引用。本次沿用查询时 O(n) 复制，慢执行不阻塞历史查询，但复制期间写入仍需等记录锁。同步重试和其他提交仍要等待执行结束。

## 2026-12-26 验证记录

- **红灯**　在基线 `8470320` 上添加 historyReturnsWhileAnotherRunIsBlocked。两个启动信号均通过，随后 history.get 等待 2 秒抛出 TimeoutException。2 秒只是测试保护窗口，不是性能指标。
- **绿灯**　`dd1f14a` 拆锁后同一用例通过。B 放行前历史只有 A，等待 B 提交完成后再次查询依次得到 A、B。
- **回归**　`46f0a49` 补充 retrySharesResultAndNextRunWaitsForBlockedRun 与 runnerExceptionDoesNotBlockLaterSubmissions。前者验证重试与 B 返回同一结果，B、C 共进入执行器两次。后者在执行器抛错后换线程提交，避免重入掩盖问题。两项均直接通过。
- 在仓库根目录运行 `mvn.cmd "-Dtest=WorkspaceTest#historyReturnsWhileAnotherRunIsBlocked" test` 可复跑核心用例。全量 `mvn.cmd -o -B -ntp test` 通过 5 个工作区测试和 3 个接口测试，覆盖 [001](001-workspace.md)。
