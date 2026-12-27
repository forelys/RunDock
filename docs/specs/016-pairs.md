# 016 三题真实反馈配对

首轮固定每题每组一次，共六个全新会话。金额分摊和请求去重先 structured，改期先 text。只改变 get_result 的 JSON 或逐字段文本展示。每题两组共用提示，要求末次回答 PASS vN 或 UNKNOWN，按原文复核。每次从版本 0 开始，串行，新工作区、冻结、释放、独立容器判分和清理。历史记录不入组。失败保留，不自动补跑。

使用百炼 qwen3.8-flash，Pi 1.12.0，thinking off，单次输出上限 600 Token，上下文 8192。四个工具，沿用第 13 次工具启动时中止、170 秒会话中止、120 次 HTTP 请求预算。沿用 Ubuntu 虚拟机 Docker、python:3.12-alpine 与 PUBLIC_V1。

按[评测方案](../pi-evaluation.md)分开计算全部尝试和可判分通过率。旧版本报告不能支持当前通过，隐藏失败不能单独归为误报。分母为零返回 null。中途出错不删除尝试，缺少使用量不填零。只验证链路和样本差异，不做统计推断。

## 复现

按 [015 百炼配置](015-bailian-modules.md) 安装依赖并在 [003](003-container-runner.md) 的连接环境中操作。默认测试不调用模型。在仓库根目录运行以下命令，完整批次会产生六次真实会话的模型用量。脚本通过临时 MySQL 和虚拟机 Docker 执行，运行前确保没有其他并行批次。

```powershell
npm.cmd --prefix pi test
$start = Get-Date
try {
    $env:RUNDOCK_QWEN_ENV='D:\path\to\external\.env'
    $env:RUNDOCK_PAIRS='true'
    $env:RUNDOCK_PAIR_SLOTS='1,2,3,4,5,6'
    $env:MAVEN_ARGS='-Dtest=MysqlDockerTest#pairedPi'
    .\scripts\test-mysql.ps1 -WithDocker
} finally {
    $env:RUNDOCK_QWEN_ENV=$env:RUNDOCK_PAIRS=$env:RUNDOCK_PAIR_SLOTS=$env:MAVEN_ARGS=$null
    Get-ChildItem target/pi-pairs-* -Directory | Where-Object CreationTime -ge $start |
        ForEach-Object { node.exe pi/pairs.mjs $_.FullName }
}
```

[清单](../../pi/plan.json) 下标从 1 开始。RUNDOCK_PAIR_SLOTS 只接受递增、不重复的场次序号。每批输出到独立目录。若某次未完成，Maven 和汇总脚本都会返回非零状态，仍能从标准输出取得摘要。只保存脱敏摘要，不提交原始目录。按时间顺序合并时，用 `node.exe pi/pairs.mjs --coverage docs/experiments/016-first.json docs/experiments/016-supplement.json`。all 包含所有已启动场次，paired 对每题每组只选第一次有独立判分的结果，两边都可判分才计入配对。隐藏判错同样是有效判分。

## 首轮与补测规则

[首轮轨迹](../experiments/016-first.json) 中，JSON 和文本各发起 3 次，各通过 1 次，另各 2 次未判分。六场中没有一题两组同时可判分。第 3 场读到版本 1 的公开通过后，最后一次模型请求中断，未冻结、未独立验收。首轮分类器将错误信息中的 443 标为 HTTP 状态，无法从脱敏记录证实该状态或具体原因。后续只从消息开头识别状态码。

只补测首轮缺失的 1、2、3、5 场。为降低建连失败的影响，从补测开始对百炼端点的明确建连失败最多额外连接两次，计入原会话时限，记录在 connections 中。已建立连接后的中断、HTTP 错误和工具写入不重放。规则变更和跨批次顺序均限制了因果解释。
