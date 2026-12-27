# 003 固定样例的容器执行与释放

默认本地运行。docker 配置通过校验主机密钥的 SSH 调用虚拟机 Docker CLI，不开放 Docker TCP 端口。每个工作区一个限时容器，同区共用 /work。只接受枚举，脚本随服务发布。

- ROUND_EACH 得到 0.09，BALANCE_LAST 得到 0.10，后者从文件读到上轮 0.09。断言失败仍是进程正常完成。
- 成功后 EXIT_7 必须记录退出码 7 和空报告，重试返回同一记录。下一次正常执行能读到上次成功写入的金额。只用本次标准输出生成报告。传输失败或未知退出不伪造样例结果。
- DELETE /workspaces/{id} 等待执行结束，确认释放后返回 204，重复释放返回 204。历史可查，提交返回 410。实测检查容器消失、新区无旧文件。

暂不做任意代码、持久化、主动停止、续期和重启核对。SSH 每次命令单独建连，先换取易复现，暂不评估延迟。

## 复跑真实链路

在受控 Linux 虚拟机中准备本地镜像 python:3.12-alpine，确认普通用户能运行 docker。先从虚拟机控制台用 `ssh-keygen -lf /etc/ssh/ssh_host_ed25519_key.pub` 核对指纹。在仓库目录使用 PowerShell 7，首次连接仅在指纹一致时接受。

```powershell
$env:RUNDOCK_SSH_HOST = Read-Host 'VM host'
$env:RUNDOCK_SSH_USER = Read-Host 'VM user'
$env:RUNDOCK_KNOWN_HOSTS = Join-Path $HOME '.ssh/known_hosts'
ssh.exe -o HostKeyAlgorithms=ssh-ed25519 "$env:RUNDOCK_SSH_USER@$env:RUNDOCK_SSH_HOST" 'docker image inspect python:3.12-alpine --format "{{.Id}}"'
if ($LASTEXITCODE) { throw 'Check SSH and Docker first' }
$env:RUNDOCK_INTEGRATION = 'true'
try {
    $env:RUNDOCK_SSH_PASSWORD = Read-Host 'VM password' -MaskInput
    mvn.cmd "-Dtest=DockerIntegrationTest" test
} finally {
    $env:RUNDOCK_SSH_PASSWORD = $null
    $env:RUNDOCK_INTEGRATION = $null
}
```

手动演示可先打包，再把 try 中的 Maven 命令换成 `java.exe -jar target/rundock-0.1.0-SNAPSHOT.jar --spring.profiles.active=docker`。沿用第一课的提交请求，增加 EXIT_7，最后 DELETE /workspaces/{id}。不要把密码写入配置或命令历史。当前仅支持 SSH 22 端口与密码认证。

## 取舍与证据

- [接口测试](../../src/test/java/dev/serink/rundock/workspace/WorkspaceApiTest.java) 新增 EXIT_7 后先得到 400。实现后 200 表示本轮已有终态，分别检查 exitCode 与 report.passed。清理失败时禁止继续执行，允许再次 DELETE。
- [真实 HTTP 测试](../../src/test/java/dev/serink/rundock/runtime/DockerIntegrationTest.java) 在随机端口启动应用。首次联调打包 10 项全过。首轮 0.09，第二轮读到 0.09 并通过，第三轮退出 7 且重试返回相同记录，第四轮仍读到 0.10。查询恰好四条，两次释放均按标签查无容器，新区 previousActual 为空。
- [容器执行器](../../src/main/java/dev/serink/rundock/runtime/DockerTestRunner.java) 用 sleep 300 和 --rm 限制容器总寿命。/work 是 4 MiB 临时文件系统。仅保留上一轮金额，历史报告在 Java 内存。默认本地模式不模拟文件，previousActual 恒为空。
- SSH 等待命令结束最多 15 秒，标准输出超过 8 KiB 仍消费并拒绝解析，丢弃标准错误。传输异常或报告无效返回 502，不写完成记录。断连不能证明进程已停止，重试可能重复执行。容器自行到期后服务也尚未同步状态。只用于固定样例。
