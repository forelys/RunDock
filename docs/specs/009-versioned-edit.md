# 009 版本化修改和独立验收

只在 mysql,docker 配置提供 allocation.py 一处末项金额表达式的读取和替换。版本从 0 开始。用受限语法生成 Python 源码，不接收自由命令和路径。只允许 total、share、整数、括号和加减乘。保存不可变版本和请求回执。原请求先重放，输入改变、旧版本或执行中写入返回冲突。

公开测试显式绑定版本。旧轮通过后，下一轮退出 7 不得沿用旧结果。冻结后拒绝再改，导出最终表达式，释放原环境并核对资源消失。用全新容器和独立输入判分。反例为仅能修复 0.10 的表达式。这个阶段以脚本驱动，真实 Pi 另做验收。

## HTTP 契约

从 [005](005-execution-claim.md) 创建 MULTI 工作区，下列路径均相对 /workspaces/{id}。每次新执行、修改成功会续期，重复修改不会。仅 mysql,docker 支持。初始模板由 Java 生成，补丁存 MySQL，版本对应的完整 Python 源码通过标准输入发给容器。没有开放宿主机文件访问或通用代码执行。

| 请求 | 输入与结果 |
| --- | --- |
| GET /source | 返回 version、expression、code，起点为版本 0 |
| POST /patch | `{"requestId":"p1","baseVersion":0,"expression":"total - 2 * share"}`，只替换末项。数字为单个 0 至 9，表达式最长 96 字符 |
| POST /runs | `{"requestId":"r1","scenario":"PUBLIC_V1","sourceVersion":1}`，返回执行 ID。原请求按版本重放，新请求基线冲突 409 |
| GET /runs | 按 runId 取当轮的 sourceVersion、scenario 和 report。无报告不得引用其他轮 |
| POST /freeze?version=1 | 冻结并导出指定当前版本，禁止新修改与新公开测试，历史重放仍可用 |

新测试库按 executions.sql 初始化。复用 005 至 008 的旧库时，先检查 rundock_execution 是否缺少 source_version，缺少时由库管理员执行一次 `ALTER TABLE rundock_execution ADD COLUMN source_version INT NULL`。初始化脚本不会自动修改旧表。工作区删除后仍保留历史和版本记录，暂未设留存周期。

## 2026-12-27 验收

先写表达式和回执测试，起初缺少实现。3 项定向测试通过。真实 HTTP、MySQL 和 Docker 脚本在版本 0 测试失败，修改重放后版本保持 1，错误基线 409，版本 1 测试通过，旧执行重放仍失败。随后退出 7 得到空报告，冻结后修改 409。确认原容器消失再创建独立容器，分别检查 10、12、11 和 1 分的逐项金额。正确补丁通过，额外加上 10 倍总额再减 1 的过拟合表达式被拒。见 [脚本测试](../../src/test/java/dev/serink/rundock/runtime/MysqlDockerTest.java)。本阶段没有模型调用。
