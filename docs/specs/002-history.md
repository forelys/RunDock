# 002 · 慢任务运行时也能查询历史

**状态　草案，未实现。** 本次只解决读历史被慢执行阻塞的问题。保留同步提交的接口，不引入 Docker、持久化、取消和异步 HTTP。

## 问题与假设

当前 [Workspace](../../src/main/java/dev/serink/rundock/Workspace.java) 的 submit 和 history 都锁住同一个对象。前者等待 runner.execute 返回时，后者也无法进入。准备先用可控的等待复现，再决定锁的范围。

## 建议验收条件

| 条件 | 预期 |
| --- | --- |
| 已有完成记录 A，B 已进入执行器且停在测试屏障处，另一个线程查询历史 | 不释放 B，查询也能返回，内容只有 A |
| B 正在执行，又提交同一请求 | 执行器只运行一次。调用方最终得到相同的 runId 和报告 |
| B 正在执行，同一工作区提交 C | B 未结束前 C 不能进入执行器。B 结束后 C 能执行 |
| B 执行时抛出异常 | 后续请求仍能执行，不能遗留永久占用。异常是否保存为报告另行讨论 |

## 下一步可直接动手

1. 在 [WorkspaceTest](../../src/test/java/dev/serink/rundock/WorkspaceTest.java) 写 `historyReturnsWhileAnotherRunIsBlocked`。用一个信号表示 B 已进入执行器，另一个信号控制放行 B。等待信号成功后再异步查询历史，限时等待结果。测试结束在 finally 里放行 B，避免测试线程挂住。
2. 运行 `mvn.cmd "-Dtest=WorkspaceTest#historyReturnsWhileAnotherRunIsBlocked" test`。确认失败发生在读取历史等待超时，排除提交线程尚未启动等测试环境原因。
3. 比较两种方案。保留写入串行并发布只读快照，代价是复制开销。分开执行锁与记录锁，代价是需要明确加锁顺序。先测再选，检查 [001](001-workspace.md) 的回归用例。

记录实际失败原因、选择与验证结果后，再把索引中的本条状态改为完成。
