# 004 一次性验证与多轮保留

- POST /workspaces 默认 MULTI，传 ?mode=ONCE 创建一次性工作区。首次执行结束先记结果再释放，退出 7 也要清理。执行器异常没有可信结果，仍关闭并尝试回收。同键同输入重放已保存的单次结果，换输入 409，新键 410。
- GET /workspaces/{id} 查询状态和期限。POST /workspaces/{id}/renew 仅允许未到期的 MULTI。就绪或真实执行完成后空闲 60 秒，显式续期重新计时，均不超过开始创建后 240 秒。Docker 300 秒兜底。一次性等待首次提交也有空闲期限。读历史、查状态、重试均不续期。
- 到点即拒绝新执行与续期，不能等后台扫描才生效。每秒扫描，回收前在同区锁内复核状态、快照版本和期限。反例为扫描拿到旧快照后续期成功，旧扫描不能删除新租期。运行中不按空闲回收。
- 清理未确认时禁止新写入，允许重复 DELETE 和扫描重试。历史保留到应用退出。跨区容量、执行中强停、重启核对分别留给 A 和 B。

## 复现与边界

按 [README](../../README.md) 启动本地服务，运行 `.\scripts\demo-lifetime.ps1`。以下请求使用 PowerShell，便于单独观察多轮模式。

```powershell
$root = 'http://127.0.0.1:18080/workspaces'
$id = (Invoke-RestMethod -Method Post -Uri $root).workspaceId
Invoke-RestMethod -Uri "$root/$id"
Invoke-RestMethod -Method Post -Uri "$root/$id/renew"
Start-Sleep -Seconds 62
Invoke-RestMethod -Uri "$root/$id"
```

状态查询返回 mode、state、expiresAt、maxUntil、version。READY 进入 RUNNING 后没有空闲期限。执行结束重新计算，超过最长寿命则直接清理。EXPIRED 表示已过期且尚未开始删除。CLEANING 表示已关闭入口但清理未确认。RELEASED 表示释放成功。只有 READY 下的 MULTI 可续期，ONCE 就绪时续期返回 409，过期或关闭后返回 410。原多轮模式关闭后保持 003 的提交语义，仍可 GET 历史。

单机用不可变快照发布状态。扫描在锁外筛选，拿到工作区锁后比较版本并重新检查期限。续期先完成则旧快照失效，回收先开始则续期不能复活容器。运行中提交与续期沿用同区串行，状态查询不持有执行锁。扫描按固定延迟串行执行，远程清理可能拖慢下一轮，过期拒绝不依赖扫描完成。

一次性结果入历史后才尝试清理。清理失败时首次请求可收到 502，重放可读已保存结果，查状态确认是否仍待清理。多轮执行器调用异常沿用 003 行为，不刷新原截止时间。未实现远端进程强停，应用最长寿命约束新操作，已运行任务仍等返回或 Docker 兜底。服务重启丢失内存记录。

本地验证运行 `mvn.cmd "-Dtest=WorkspaceLifetimeTest,WorkspaceApiTest" test`。真实联调按 [003](003-container-runner.md) 开启 DockerIntegrationTest，使用测试时钟推进空闲期限，保留真实的 Spring 定时器、HTTP、SSH 与容器。

## 2026-12-26 验收

- 初次运行 singleUseReplaysFailureButRefusesNewRuns，第二个请求预期 410，实际 200。实现后通过。两组屏障测试分别验证扫描读旧版本后续期成功、清理已取得工作区锁后续期失败。
- 含 3 项真实 Docker 测试的打包 21 项全过。ONCE 退出 7 后重放前后均查无容器。MULTI 在第 50 秒续期，第 61 秒仍读到 0.09，第二轮退出后推进 60 秒，后台清理后按标签查无容器，迟到续期返回 410。这里的秒数为应用测试时钟。
- 补测清理响应丢失后重放与扫描重试、执行跨过最长寿命后释放。默认 20 项通过，3 项 Docker 测试按配置跳过。本地打包服务运行演示脚本通过。
