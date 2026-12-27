# 001 · 区分网络重试与新一轮复测

范围为单进程、内存工作区、同步执行内置测试。本规格根据第一课已有实现回填，基线提交为 `0e03502`。不保证重启后去重，不处理外部任务的执行恢复。

## 可观察的行为

| 编号 | 给定条件与动作 | 应观察到 | 测试方法 |
| --- | --- | --- | --- |
| A | 逐项舍入导致合计为 0.09，重试同一请求后，再换输入复用原标识 | 首次 HTTP 200 且断言失败，重试返回原报告，输入冲突返回 409，历史不增加 | failedAssertionIsRecordedAndRetryIsNotARetest |
| B | 两个工作区都用同一个请求标识 | 两边独立保存，互不冲突 | keyIsScopedToOneWorkspace |
| C | 工作区不存在、标识非法或样例不受支持 | 分别返回 404 或 400，不新增执行记录 | unknownWorkspacesAndInvalidInputsDoNotExecute |
| D | 12 个线程同时在同一工作区提交同一请求 | 返回同一执行，历史一条，底层执行器调用计数为 1 | simultaneousRetriesInvokeRunnerOnlyOnce |
| E | 同一工作区连续使用不同请求标识，测试输入完全相同 | 两次均执行，runId 不同，两条历史按顺序保留 | sameInputWithANewRequestIdRunsAgain |

## 关键取舍

客户端第一次发送前就生成 requestId。丢失响应时客户端没有服务端生成的 runId，仍可凭 requestId 找回结果。用输入内容本身去重会合并 E 中两次有意发起的测试。当前输入只有 scenario，直接比较枚举就能识别冲突。

[Workspace.submit](../../src/main/java/dev/serink/rundock/workspace/Workspace.java) 对单个工作区的查重、执行、保存加锁。并发 Map 只能保证单次操作安全，两个线程可能都查到空并分别调用执行器。D 对执行次数做断言，能观察到仅检查历史条数会遗漏的问题。第一版慢执行会拖住同工作区的历史查询，后续改动见 [002](002-history.md)。

## 验证入口

- [WorkspaceApiTest](../../src/test/java/dev/serink/rundock/workspace/WorkspaceApiTest.java) 覆盖 A、B、C，[WorkspaceTest](../../src/test/java/dev/serink/rundock/workspace/WorkspaceTest.java) 覆盖 D、E。
- 在仓库根目录运行 `mvn.cmd test`。观察请求和结果可按 [第 1 课](../../README.md) 启动服务并运行 [demo.ps1](../../demo.ps1)。
- A–D 随第一课入库。E 是补充的回归用例。2026-12-22 执行 `mvn.cmd -o -B -ntp test`，3 个接口测试、2 个工作区测试全部通过。后续改并发模型时要保留这五条对外行为，若有意改变接口，先更新对应验收条件。
