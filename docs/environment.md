# 开发环境验证

## Linux 单节点

022 实测 Windows 运行 Node.js 与 Pi，SSH 隧道连到 Ubuntu 24.04.3 LTS 虚拟机。普通用户在独立目录使用 OpenJDK 21.0.13.1 运行控制服务，同机 Docker 运行 MySQL 8.0.41、订单工作区及独立验收容器。服务端口 18080，专用 MySQL 映射端口 13322，均只绑定节点回环地址。数据库由单独数据卷保存。见[部署步骤与复测结果](specs/022-linux-client.md)。

[023 服务端性能对照](specs/023-service-benchmark.md)沿用 022 节点与隧道，Windows 使用 Node.js 22.23.2，不调用模型。虚拟机 2 vCPU、3868 MiB 可见内存，Linux 6.8.0-90-generic，Docker 28.5.1，amd64。订单镜像已缓存，镜像 ID 为 `sha256:6600c78f298476a7e112e7f9e355046adaa04d1190df2c95c5b2509f7bd30cfc`。每容器 0.5 CPU、128 MiB、32 个进程上限，工作目录为 4 MiB tmpfs。两档库存使用同一个计时版 JAR，SHA-256 为 `d73f2109c0b06f1c3ff0e037efa1a69ee318ed6c82204439422788d354804fc8`。

## 旧联合模式的部署边界

Pi 与 Spring Boot 在 Windows 宿主机上通过回环 HTTP 通信。Java 通过 SSH 管理 Ubuntu 虚拟机上的 Docker，测试使用 Windows 上的临时 MySQL 实例。远程执行指控制器跨网络调用虚拟机里的运行时，未验证跨公网部署。联合联调证据见 [007 故障恢复](specs/007-reconcile.md) 和 [016 真实配对](specs/016-pairs.md)。

## 订单项目执行环境

在同一 Ubuntu 节点构建 [rundock-project:1](../scripts/project.Dockerfile)，基于 python:3.12-alpine 单独安装 pytest 8.3.5 及依赖。构建需要依赖源，执行使用本地镜像、禁网、只读根目录、非特权用户和 4 MiB 的 /work 临时盘。原有三题仍用基础镜像。实测见 [017～019](specs/017-019-project.md)。

## 初期分项验证记录

2026-12-22 在 Windows 主机与一台 Ubuntu 虚拟机上分别验证。主机运行 Java 服务，虚拟机通过 SSH 执行固定的 Docker 测试。尚未把 Java 的 TestRunner 接到容器，也没有给 Docker 守护进程新增网络监听。

## Windows 上验证工程

使用 JDK 21.0.4、Maven 3.9.6。在仓库根目录执行 `mvn.cmd -B -ntp package`，依赖已缓存时可以加 `-o`。本次离线构建成功，3 个接口测试和 2 个工作区测试通过。按[运行与调试](getting-started.md)运行 JAR 和 demo.ps1，确认同一请求重试复用 runId，换参数复用原标识返回 409，新请求复测后历史共两条。

## Linux 上验证容器

环境为 Ubuntu 24.04.3 LTS、x86_64、2 个逻辑 CPU、约 3.8 GiB 内存。Docker 客户端与引擎均为 28.5.1，存储驱动 overlay2，cgroup v2。普通开发账号能通过本机 Unix socket 访问 Docker。本次仅在该组合上验证。

在虚拟机的仓库根目录执行以下命令。脚本默认只使用本地镜像。若虚拟机尚未准备镜像，先执行 `docker pull python:3.12-alpine`。

```sh
sh scripts/check-docker.sh
```

也可在 Windows 的 PowerShell 中从仓库根目录通过 SSH 传入脚本。将示例中的 user 和 vm-host 换成自己的账号与已核对身份的主机，密码只在 SSH 交互提示中输入。

```powershell
Get-Content -Raw -Encoding UTF8 .\scripts\check-docker.sh | ssh.exe user@vm-host "tr -d '\r' | sh -s"
```

[验证脚本](../scripts/check-docker.sh)启动两个先后独立的临时容器，关闭网络、根文件系统只读、使用非特权 UID，把临时报告写到 /work 的 tmpfs。退出时按本次取得的容器 ID 清理，容器本身还设置了 120 秒退出和自动删除。脚本会强制回收自己创建的测试容器，保留镜像。测试仅使用内置样例。

| 验收项 | 本次观察 |
| --- | --- |
| 容器内运行条件 | Python 3.12.16，UID 65534，根文件系统只读，网络仅 lo |
| cgroup v2 配额 | cpu.max 为 50000 100000，memory.max 为 134217728，pids.max 为 32 |
| 同工作区多轮执行 | 首轮合计 0.09，故意退出的中间进程返回 7，下一轮仍能读到报告，末项 0.04，合计 0.10 |
| 释放与重新分配 | 新容器读不到第一轮报告，脚本返回 0，结束后带验证标签的容器共 0 个 |

本次拉取的镜像摘要为 `python@sha256:3ed2b2d6f92e4b4fce1ae0ea0e6759f05799626387ec288962e947565ab7d3dc`。标签会更新，复测差异时先核对镜像。测试结束时虚拟机根分区可用空间约 4.5 GiB，大量构建或预热实验前应重新检查。

## 2026-12-26 Java 联调

Windows JDK 21 通过 JSch 0.2.26 校验 SSH 主机密钥，在原 Ubuntu 虚拟机以普通用户执行 Docker CLI。使用缓存镜像，未开放 Docker TCP 端口。真实 HTTP 集成测试通过，复跑步骤和边界见 [003](specs/003-container-runner.md)。仅验证固定样例。

## 2026-12-26 MySQL 隔离测试

Windows 本地 MySQL 9.0.1，Connector/J 9.7.0，Spring JDBC 6.2.18。系统已安装 MySQL 服务。使用 [独立实例脚本](../scripts/test-mysql.ps1) 另建临时数据目录，随机回环端口，独立测试账号，实际查询 VERSION() 和 DATABASE() 得到 9.0.1 与 rundock_it。未使用已有实例的数据或账号。

Windows 下先确认 mysqladmin 正常关闭服务并检查数据目录对应的进程，再清理临时文件。若 Spring Boot 打包无法重命名 JAR，先检查是否有上次演示仍占用文件。复跑方式见 [005](specs/005-execution-claim.md)。

## 从实验得到的设计约束

把工作区寿命与单次测试进程寿命分开。容器主进程在运行时，一次 docker exec 失败仍可保留前一次的文件。销毁工作区才丢弃临时文件。Java 接入时应分别记录执行的退出结果与工作区的可用状态。这里只验证了正常生命周期和指定进程退出，不覆盖重启恢复、任意不可信代码隔离或跨网络调用故障。
