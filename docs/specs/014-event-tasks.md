# 014 改期与去重的真实 Agent 修改及独立验收

先在本地用纯函数验证两题判分规则，再接入版本化补丁。改期事件仅当新版本严格大于已保存版本才接受，重复请求仅当该请求标识未出现才执行。两题都从无条件接受开始。公开用例和独立用例分开，独立用例须能拒绝只会返回 false 的过拟合实现。测试数据仅由验收程序读取。

初次运行提示缺少 events.mjs，加入本地样例后两题均通过判分器回归测试。

## 联调契约

创建工作区时绑定题目，默认分摊。两道事件题只开放单个布尔表达式，拒绝跨题变量、语句和函数调用。沿用版本、幂等和冻结规则。公开测试只返回当前样例的期望与实际值。常量 False 可通过公开测试，必须被独立判分拒绝。每题启动独立 Pi 会话，确认初版失败、真实补丁、对应版本复测和正常结束。释放旧容器后只用题目和冻结表达式重建，在新容器跑隐藏用例并确认清理。

## 入口与边界

- `POST /workspaces?exercise=RESCHEDULE` 从 `accept(saved, incoming)` 开始，只允许两个整数变量间的一次比较或布尔常量。公开输入为已存 3、收到 2，预期拒绝。
- `POST /workspaces?exercise=DUPLICATE_REQUEST` 从 `accept(seen, request_id)` 开始，只允许一次成员判断或布尔常量。公开输入为已见 a、再次收到 a，预期拒绝。
- 两题都从 `return True` 开始。工具仍是读、改、测、查。公开报告用 `event.expected` 和 `event.actual` 记录布尔值，沿用 `passed`。题目写入创建意图，源版本按工作区绑定，补丁请求不能切换题目。省略参数仍选 ALLOCATION。
- [模板与公开测试](../../src/main/java/dev/serink/rundock/revision/Exercise.java) 随生产代码打包。[隐藏用例](../../src/test/resources/event-cases.json) 只由 Node 本地测试和 [Java 验收器](../../src/test/java/dev/serink/rundock/runtime/MysqlDockerTest.java) 使用。验收器在确认原容器已删除后重建代码，在全新容器内逐项判断布尔值，最后按归属删除并核实。
- 新测试库自动建表。复用旧库先检查列，缺失时执行一次 `ALTER TABLE rundock_workspace ADD COLUMN exercise VARCHAR(32) NOT NULL DEFAULT 'ALLOCATION'`，旧行按分摊题处理。建表脚本不会自动升级旧表。

## 复现

在仓库根目录运行 `node.exe --test pi/*.test.mjs`。按 [015](015-bailian-modules.md) 准备依赖及外部模型配置，在 [003](003-container-runner.md) 的连接环境中执行。以下命令会启动两个独立付费会话。只验证脚本反例时改用 `MysqlDockerTest#publicPassCanStillFailHiddenCases` 并移除模型环境变量。

```powershell
$start = Get-Date
try {
    $env:RUNDOCK_PROVIDER='bailian'
    $env:RUNDOCK_QWEN_ENV='D:\path\to\external\.env'
    $env:RUNDOCK_EVENT_PI='true'
    $env:MAVEN_ARGS='-Dtest=MysqlDockerTest#eventPi'
    .\scripts\test-mysql.ps1 -WithDocker
} finally {
    $env:RUNDOCK_EVENT_PI=$env:RUNDOCK_PROVIDER=$env:RUNDOCK_QWEN_ENV=$env:MAVEN_ARGS=$null
    Get-ChildItem target/pi-trial-* -Directory |
        Where-Object CreationTime -ge $start |
        ForEach-Object { node.exe pi/summarize.mjs $_.FullName }
}
```

只重跑一题可将 RUNDOCK_EVENT_PI 设为 RESCHEDULE 或 DUPLICATE_REQUEST。每次重跑使用新会话和工作区，保留前一次记录。

Maven 通过只说明试验程序执行完毕。查看每条摘要的 publicPass、accepted 和 verifiedRepair。最后一项另查初版失败、改动对应冻结表达式、相同运行标识的最终版报告和主动结束。脚本反例、模型修复及隐藏判分分开记。

## 实测结果

[三次会话的脱敏轨迹](../experiments/014-event-trials.json) 使用百炼 qwen3.8-flash 和 structured 格式。会话耗时不含创建、回收和独立验收。

| 尝试 | 工具次数 | 耗时 | 冻结表达式 | 结果 |
| --- | --- | --- | --- | --- |
| 改期首次 | 3 | 21.389 秒 | 无 | 读取初版失败后模型请求报错，未判分，具体原因未知 |
| 去重 | 6 | 13.999 秒 | `request_id not in seen` | 版本 1 公开通过，主动结束，隐藏 4 项通过 |
| 改期重跑 | 6 | 14.457 秒 | `incoming > saved` | 版本 1 公开通过，主动结束，隐藏 4 项通过 |

两次成功会话均先读文件、提交测试并读到版本 0 失败，再提交补丁、复测、读取版本 1 通过。独立容器反例另测，两个常量 False 都获公开通过但隐藏失败，两个参考解均获隐藏通过。尚未做反馈格式配对，不能据此推断效果差异。

首轮 MySQL、Docker 和模型联合回归 55 项，52 通过，2 跳过，唯一失败为改期首次。补充按题选择后仅重跑改期，1 项通过，打包成功。默认 Maven 回归 23 通过、30 按条件跳过，Node 11 项通过。首次失败未被覆盖。
