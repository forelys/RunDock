# 017 至 019 订单项目工作区

允许列出项目文件、读取两个业务模块、订单入口和公开测试。只修改业务模块。按相对路径精确替换唯一片段，拒绝越界、重复路径、只读文件和空修改。批量修改只增一个版本，任一文件失败均不写入。同标识同内容重试返回原回执，错基线或冻结后新写入拒绝。

金额为整数分。优惠券最多抵扣商品总额，按退款数量占比向下取整计算退款。初版过度抵扣且先做整数除法。公开测试暴露两个故障。用只会通过公开样例的补丁验证隐藏用例的独立性。

以 MySQL 快照为准。运行时把该版本写入同一沙箱，固定 pytest 入口。Pi 先查目录与文件，再测初版、改两个模块、复测。评测器冻结并导出补丁，确认旧环境释放后用基线和最终修改在新环境重建。隐藏用例只给验收器。脚本和真实模型证据分列。

## 接口和存储

1. 在 mysql,docker 联合模式下调用 `POST /workspaces?exercise=ORDER_PROJECT`。初版来自 [orders-v1](../../src/main/resources/orders-v1/)。`GET /workspaces/{id}/files` 列出路径和可写集合，附加 `?path=pricing.py` 读取单个文件。路径只匹配固定键。
2. `POST /workspaces/{id}/files` 接收下例。每个文件只替换一个唯一片段，保留签名，最多十一行简单赋值及返回。订单入口和测试只读。版本冲突返回 409，路径或片段无效返回 400。
3. `POST /workspaces/{id}/runs` 指定 PUBLIC_V1、sourceVersion 和新的 requestId。查询 runs 时按 runId 匹配。驱动正常返回且测试失败时，退出码仍为零，需要看 report.passed 和 report.project。报告带总数、失败数和最多 700 字符的 pytest 摘要。
4. `POST /workspaces/{id}/freeze?version=1` 固定版本。评测器把两个业务模块相对基线的变更导出为 patch.json，只保存发生改变的文件全文。释放后读取该文件，重建项目并替换测试入口。隐藏用例只在测试资源中，验收容器由评测器单独创建并清理。

```json
{
  "baseVersion": 0,
  "requestId": "fix-order",
  "edits": [
    {"path":"pricing.py","before":"subtotal - coupon","after":"max(0, subtotal - coupon)"},
    {"path":"refund.py","before":"paid // quantity * returned","after":"paid * returned // quantity"}
  ]
}
```

[RevisionStore](../../src/main/java/dev/serink/rundock/revision/RevisionStore.java) 在工作区锁内先查重，再比对基线和冻结状态。全部修改在内存验证后，把原始编辑列表和相对初版的累计变更写入 rundock_project 同一行。读取任一回执无需逐步回放。代价是重复存储小文件，单控制器锁也不支持多实例同时冻结和写入。基线 orders-v1 必须保持不变。已有库按 [executions.sql](../../src/main/resources/executions.sql) 新增表。

[测试驱动](../../src/main/resources/project-runner.py) 用固定目录和文件名在 /work 临时盘还原版本，每次新开 Python 进程，先检查两个模块的语法树，再运行 pytest。数据库保存修改，容器文件只是执行副本。语法树不允许的程序会产生失败报告。范围限于预置整数计算题，未开放通用 Python、任意仓库和命令执行。

## 复现

执行节点准备好 python:3.12-alpine 后，在 Linux 仓库根目录执行 `docker build --pull=false -t rundock-project:1 - < scripts/project.Dockerfile`。构建时需要获取依赖，运行时禁网。按 [003](003-container-runner.md) 配好 SSH，再按 [015](015-bailian-modules.md) 准备 Pi 依赖和外部模型配置。以下命令分别验证脚本和真实会话，最后一项会产生模型用量。

```powershell
npm.cmd --prefix pi test
try {
    $env:MAVEN_ARGS='-Dtest=MysqlDockerTest#projectWorkflow,RevisionTest,OrderProjectTest'
    .\scripts\test-mysql.ps1 -WithDocker
    $env:RUNDOCK_PROJECT_PI='true'
    $env:RUNDOCK_PROVIDER='bailian'
    $env:MAVEN_ARGS='-Dtest=MysqlDockerTest#projectPi'
    .\scripts\test-mysql.ps1 -WithDocker
} finally {
    $env:MAVEN_ARGS=$null
    $env:RUNDOCK_PROJECT_PI=$null
    $env:RUNDOCK_PROVIDER=$null
}
```

## 证据

脚本反例实测公开 2/2 通过、隐藏 0/5 通过。原金额分摊的版本重试与独立验收回归通过。测试分别断言旧容器消失、新容器验收后清理。Pi 工具测试 19 项通过。

- [脚本反例和真实会话入口](../../src/test/java/dev/serink/rundock/runtime/MysqlDockerTest.java) 分别是 projectWorkflow、projectPi。脚本故意使用 `667 * returned // 2`，恰好命中公开样例中的 0 件和 2 件。换成实付 550 分、3 件退 1 件，预期 183 分，这段代码给出 333 分。
- [两次真实会话](../experiments/019-order-project.json) 使用百炼 qwen3.8-flash。首次第 9 次工具调用发起复测后模型连接中断，未冻结、未判分。第二次调用 10 次，读取四个文件，初版两项均失败，分别得到 -200 分和 666 分。一次提交改为限制最低实付为零、先乘再整除，版本 1 公开测试 2/2 通过。释放后独立容器 5/5 通过，轨迹核对通过。此处的 10 次是工具调用数，公开执行只有 2 次。
- 原始会话目录位于 target/pi-trial-*。用 `node.exe pi/summarize.mjs <目录>` 检查，入库记录删除回答并为执行标识取别名。单次成功只证明这套提示和受控项目的链路可用。
