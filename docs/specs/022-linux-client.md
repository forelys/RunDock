# 022 Linux 单节点与独立 Pi 客户端

在 Ubuntu 同机运行 Java 21 控制服务、专用 MySQL 和本地 Docker。node 配置启用 mysql,docker 和鉴权，默认仅回环监听。Windows 客户端经 SSH 隧道连接，服务令牌只进 RunDock 请求，模型凭据只留客户端。保留旧的本地实验入口。

没有凭据、错误凭据返回 401。服务端把有效令牌映射到稳定调用方名称。创建时绑定工作区并写入数据库。其他调用方读取、修改、运行、查询历史、取消、续期、冻结、释放或验收同一工作区时统一返回 404。未绑定的历史记录默认拒绝。服务重启后所有权必须保留。容量只返回汇总。

客户端独立申请、续租、调用 Pi、冻结和释放。订单项目只在已释放且已冻结后允许独立验收，使用新容器，仅返回结果与计数。先验证两种身份、失效凭据和脚本链路，再记录真实 Pi 结果。

## 请求怎样绑定到资源

1. [WorkspaceAccess](../../src/main/java/dev/serink/rundock/workspace/WorkspaceAccess.java) 在 node 模式从 RUNDOCK_CLIENTS 读取调用方名称及对应的 Bearer 令牌。令牌由节点初始化时随机生成。缺配置、重复名称或重复令牌会阻止启动。客户端不能指定 owner。工作区接口统一使用 MVC 路由变量 id 校验归属，新增路由也应纳入[归属测试](../../src/test/java/dev/serink/rundock/workspace/NodeAuthTest.java)。
2. 冷启动写意图、预热领取写 CLAIMING 时，均在同一事务中插入 rundock_owner。数据库只记录调用方名称。轮换令牌应保留原名称，不能把曾用名称分给另一用户。归属记录在释放后保留，以便核对历史和验收。执行取消还要求工作区和运行标识同时匹配。
3. [客户端](../../pi/client.mjs) 接受 HTTPS 地址或回环 HTTP 地址，拒绝请求重定向。Pi 只拿到五个绑定工作区的工具。客户端每 20 秒尝试续期，即使会话异常也会请求释放。连接中断导致释放未确认时仍需依靠服务端租期和核对。
4. 客户端冻结最终版本并释放工作区，再调用 `POST /workspaces/{id}/accept`。[验收入口](../../src/main/java/dev/serink/rundock/workspace/AcceptanceController.java) 检查订单模板、冻结版本和 RELEASED 状态，条件不符返回 409。验收从数据库读取冻结修改，在新容器替换测试文件。验收占用同一环境配额，以 JUDGING 标记，重启时只清理。返回版本、公开运行次数、隐藏用例数、失败数和结论。重复调用会重新验收。

## 部署

节点使用独立普通用户目录。需要 Bash、Java 21、可使用本机 Docker 的用户、OpenSSL、flock，以及本地镜像 mysql:8.0、python:3.12-alpine、rundock-project:1。订单镜像按 [017～019](017-019-project.md) 构建。具体实测环境见[环境记录](../environment.md)。首次连接先核对 SSH 主机密钥。

在工程根目录打包并把运行文件传到新的专用目录。以下示例使用 PowerShell 7，VM 是已配置的 SSH 目标。

```powershell
$vm = Read-Host 'SSH target'
mvn.cmd -B -ntp package
ssh.exe $vm 'mkdir -m 700 -p ~/rundock-022'
scp.exe target/rundock-0.1.0-SNAPSHOT.jar "${vm}:rundock-022/rundock.jar"
scp.exe scripts/node.sh src/test/resources/order_hidden.py "${vm}:rundock-022/"
```

首次在 Ubuntu 端初始化。已有部署保留原 secrets 目录和数据卷。更新 JAR 前用 `bash node.sh stop` 停止原控制器，避免覆盖运行中的文件。

```bash
cd ~/rundock-022
bash node.sh init
RUNDOCK_WARM_PROJECT=1 bash node.sh start
curl -s -o /dev/null -w '%{http_code}\n' http://127.0.0.1:18080/workspaces/capacity
```

启动后等待无凭据查询返回 401。脚本在后台启动控制器，启动详情见 node.log。默认预热目标为零，环境变量仅对本次启动生效。`bash node.sh restart` 只重启控制器。停止控制器后，如需暂停专用数据库，可执行 `docker stop rundock-022-mysql`，下次 start 会沿用原数据卷。脚本不配置系统开机自启。

## 客户端与复现

Windows 端只需 Node.js 22.19 以上和 pi 目录依赖。部署者为调用方单独分发客户端配置，真实 Pi 只需要 pi.env。peer.env 仅用于双身份联调，数据库和服务配置留在 Linux 节点。客户端配置存放在仅当前用户可读的目录，勿提交。以下示例接续上面的 PowerShell 会话。

```powershell
npm.cmd --prefix pi ci
$client = Join-Path $HOME '.rundock'
New-Item -ItemType Directory -Force -Path $client | Out-Null
scp.exe "${vm}:rundock-022/secrets/pi.env" $client
scp.exe "${vm}:rundock-022/secrets/peer.env" $client
ssh.exe -N -o ExitOnForwardFailure=yes -L 127.0.0.1:18123:127.0.0.1:18080 $vm
```

保留隧道，另开终端运行。脚本先完成双身份断言、修复和独立验收，不产生模型用量。

```powershell
$client = Join-Path $HOME '.rundock'
$env:RUNDOCK_URL='http://127.0.0.1:18123'
$auth = @("--env-file=$client/pi.env","--env-file=$client/peer.env")
node.exe @auth pi/remote-smoke.mjs
node.exe @auth pi/remote-smoke.mjs before "$client/restart.json"
# 在 Ubuntu 端执行 bash node.sh restart，服务就绪后在 60 秒空闲期内接续
node.exe @auth pi/remote-smoke.mjs after "$client/restart.json"
```

真实 Pi 按 [015](015-bailian-modules.md) 配好外部 RUNDOCK_QWEN_ENV，再执行 `node.exe "--env-file=$client/pi.env" pi/remote.mjs`。这会使用模型额度。输出在 target/pi-remote-*，用 `node.exe pi/summarize.mjs <会话目录>` 核对。保留本地旧入口 pi/run.mjs 和本地测试的无鉴权行为，不能把旧模式作为远程服务使用。

## 实测与限制

| 验证项 | 观察 |
| --- | --- |
| 真实 HTTP 脚本 | 预热命中和关闭预热后的按需申请各一次。无令牌、错误令牌均 401，跨身份查询、修改、取消、释放与验收均 404。两次各执行公开测试两轮，版本 1 隐藏用例均 5/5 通过 |
| 进程重启 | 预热领取后重启 Linux Java 进程，原调用方读取版本 0，工作区仍为 READY，空闲截止时间按毫秒比较相同。另一身份读取、查历史、删除均被拒绝。原调用方正常释放 |
| [真实 Pi 记录](../experiments/022-remote-pi.json) | 百炼 qwen3.8-flash 一次会话，命中订单库存。10 次工具调用，初版两项失败，两个模块一次提交，版本 1 公开 2/2，独立 5/5，轨迹重放匹配冻结文件 |
| 回收 | 关闭预热再次联调后，occupied、busyWorkers、admitted 均为 0 |

默认 Java 回归 24 项通过，42 项依赖环境而跳过。另用临时 MySQL 运行 NodeAuthTest、WarmPoolTest、RecoveryTest，共 10 项通过，Docker 使用替身。Pi 端 21 项通过。真实部署结果单列，未将脚本或替身计作模型会话。

此处仅验证单控制器、单 Linux 节点和固定调用方。没有实现用户系统、按用户分配资源额度或动态吊销。持有同一令牌的进程共享同一身份。隧道负责跨机传输，节点没有对公网提供 TLS 入口。此次没有比较性能。
