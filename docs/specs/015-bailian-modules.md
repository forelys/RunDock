# 015 百炼评测与模块拆分

显式 Pi 联调默认选择百炼，保留本机模式。历史回放默认仍用 Ollama，避免自动批量调用付费接口。缺配置时直接报错。

按业务模块组织 Java 包，HTTP 层只转换请求和响应，应用服务协调工作区，调度与执行记录、源码版本、运行时各自集中维护。禁止领域对象引用控制器。保留原 URL、默认配置和回收行为，清除旧编译类的干扰后回归。

## 百炼接入

Node 22.23.2。按 [010](010-pi.md) 安装 Pi，配好 MySQL、SSH 与 Docker 测试环境。将 RUNDOCK_QWEN_ENV 设为外部 .env 的绝对路径，支持 QWEN_API_KEY 和 QWEN_MODEL_ID。也可直接使用这两个环境变量。百炼默认 qwen3.8-flash，固定北京地域地址，不采用外部文件里的其他服务地址。无需将密钥复制进工程。调用会产生模型用量。仅发送内置练习和工具结果。

首次联调 [记录](../experiments/015-bailian-first.json) 中，版本 1 和 2 通过，但模型又改成等价写法，达到第 13 次工具启动预算后中止。版本 3 的最终公开结果未由模型读取，独立容器通过。旧日志的 provider request failed 是中止的笼统标记。随后单独记录预算中止，强化百炼提示中的结束条件。

在 [003](003-container-runner.md) 的连接环境内运行以下命令。默认单次运行，不自动重试。复现本机模型见 [010](010-pi.md)。

```powershell
try {
    $env:RUNDOCK_PI='true'
    $env:RUNDOCK_PROVIDER='bailian'
    $env:RUNDOCK_QWEN_ENV='D:\path\to\external\.env'
    $env:MAVEN_ARGS='-Dtest=MysqlDockerTest#piSession'
    .\scripts\test-mysql.ps1 -WithDocker
    if ($LASTEXITCODE) { throw 'Test failed' }
    $dir = Get-ChildItem target/pi-trial-* -Directory | Sort-Object CreationTime -Descending | Select-Object -First 1
    node.exe pi/summarize.mjs $dir.FullName
} finally {
    $env:RUNDOCK_PI=$env:RUNDOCK_PROVIDER=$env:RUNDOCK_QWEN_ENV=$env:MAVEN_ARGS=$null
}
```

## Java 包与分层

生产代码与测试都按业务分包。沿提交测试这个用例阅读即可。

1. [workspace](../../src/main/java/dev/serink/rundock/workspace) 内的 WorkspaceController 校验请求并返回 HTTP 状态，WorkspaceAdvice 映射异常。WorkspaceService 查找工作区、选择执行路径并安排回收。Workspace 维护租期、互斥与释放规则。
2. [execution](../../src/main/java/dev/serink/rundock/execution) 的 ExecutionDispatcher 负责准入、调度和取消，ExecutionStore 维护执行记录。调度器通过 ExecutionTarget 回调 Workspace，避免执行包反向依赖工作区包。
3. [revision](../../src/main/java/dev/serink/rundock/revision) 集中维护表达式校验、源码版本和冻结。领域对象只接收补丁字段，HTTP 请求类型不会传入版本库。
4. [runtime](../../src/main/java/dev/serink/rundock/runtime) 用 TestRunner 统一执行入口，具体实现处理本地样例或 SSH 与 Docker。

调试时在 WorkspaceController.submit、WorkspaceService.submit 和 ExecutionDispatcher.submit 设置断点。默认模式只经过前两处，启用 mysql 后才会进入第三处。回归时同时检查 HTTP 状态、并发领取和容器释放。

## 验证

[第二轮轨迹](../experiments/015-bailian-repeat.json) 中，qwen3.8-flash 用 6 次工具调用完成 2 次公开执行。版本 0 退出码为 0，但 passed 为 false。模型将末项改为 `total - 2 * share`，读取版本 1 通过的报告后主动结束。会话耗时 15.344 秒，不含新容器验收。冻结版本 1 后释放旧容器，独立判分通过。两次提示不同，不能推断模型优劣或成功率。

移开旧 classes 和 test-classes 后执行 `mvn.cmd -o test`，22 项通过，28 项按条件跳过。`node.exe --test pi/*.test.mjs` 通过 9 项。执行 `jdeps.exe -verbose:package -filter:package target/classes` 检查内部依赖，workspace 依赖 execution、revision 和 runtime，execution 仅依赖 runtime，无包环。

开启 RUNDOCK_PI 后运行 ".\scripts\test-mysql.ps1 -WithDocker" 联合打包，MySQL、Docker 和百炼共 50 项，49 项通过，仅跳过单独启用的性能基准。包含执行与停止竞争、进程中断后核对、容器释放和真实 Pi 会话。
