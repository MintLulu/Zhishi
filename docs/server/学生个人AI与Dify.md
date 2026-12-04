# 学生个人 AI 与 Dify 部署

## 需求与使用

学生自己选择模型厂商，使用自己的 API Key 和额度。现有外部 AI 范围是旧版复述建议、F3 预评、F3 文字改评。材料提取和追问规则在本地运行，管理端和后台清理任务没有模型调用。原有手评、记录归属、版本冲突和薄弱点规则继续生效。

Web 打开「个人中心 → 账号设置 → AI 连接」，Flutter 打开首页「AI 连接设置」。可用官方预设，也可填兼容服务的完整 HTTPS 地址和模型。先保存，再用「测试已保存的连接」检查模型响应。换模型可留空 Key 并保留原连接。更换服务时重新输入 Key。两个 DeepSeek 官方预设允许在原 Key 下互换。可随时替换或删除。表单只显示是否已保存或可用。

| 协议 | 官方服务地址 | DeepSeek 官方地址 |
| --- | --- | --- |
| OpenAI Chat Completions | `https://api.openai.com/v1/chat/completions` | `https://api.deepseek.com/chat/completions` |
| Anthropic Messages | `https://api.anthropic.com/v1/messages` | `https://api.deepseek.com/anthropic/v1/messages` |

两组 DeepSeek 预设默认模型 `deepseek-flash`。[OpenAI Chat Completions](https://developers.openai.com/api/reference/resources/chat/subresources/completions/methods/create) · [Anthropic Messages](https://platform.claude.com/docs/en/api/messages/create) · [DeepSeek API](https://api-docs.deepseek.com/)

## 部署选择

使用 Dify Cloud Sandbox，采用只出站的两阶段工作流。在小组机于北京时间 2026-12-03 22:53:40 的 SSH 核查中，观察到 2 vCPU、总内存 3.54 GiB、可用 2.20 GiB、零交换区、39 GiB 磁盘余 30.3 GiB，负载 0.47 / 0.14 / 0.03。已有 MySQL、Java 和 Nginx，当时本机没有 443 监听。Dify 官方自托管 Compose 指南的最低配置为 2 核和 4 GiB。团队据此选 Cloud，且无需暴露回调服务。[Dify 自托管最低配置](https://github.com/langgenius/dify#quick-start)

选型时，Sandbox 为 1 个工作区成员、5 个应用、每月 5,000 次 API 请求和 30 天日志。正常业务使用两个独立 Workflow run，约占两次 API 请求，理论上约 2,500 次完整业务，实际还要留出测试及失败配额。额度以控制台与官方页最新口径为准。[Dify Cloud 价格与配额](https://dify.ai/pricing)

## 服务端与 Workflow

1. 将 [BYOK Workflow](../../deploy/dify/byok-assessment-workflow.yml) 导入为一个新应用并发布。它的业务提示与检查在 Dify Code 节点中执行。原有 Workflow 可以保留维护，新的 Spring 业务只配置新应用权限。
2. 通过部署环境或密钥管理器为 Spring 注入 `AI_DIFY_WORKFLOW_KEY` 和 `AI_BYOK_MASTER_KEY`。前者是新应用的 App API Key，只用于稳定的 `https://api.dify.ai/v1/workflows/run`。后者是持久的、Base64 编码的 32 随机字节，用于用户 Provider Key 的 AES-256-GCM 加密。数据库只存密文与连接元数据，主密钥应独立备份且部署间保持稳定。主密钥错误时既有 Key 无法解密，需要恢复原主密钥或让学生重新保存。升级不会把旧共享 Key 迁给任一账号。
3. 生产先在受信入口配置 HTTPS。学生端与 API 均用 HTTPS；如果 TLS 在代理终止，只信任预置的直接代理，并由它设置唯一且准确的 `X-Forwarded-Proto`，覆盖客户提供的同名头。默认 Docker 发布入口本身是 HTTP，接在 HTTPS 网关后必须由受信链把已经验证的协议正确传达给 Spring。学生端也会在非回环的 HTTP 页面或 API 禁用密钥录入和发送。`AI_ALLOW_LOOPBACK_HTTP=true` 仅用于一次本机回环测试，发布 Compose 固定关闭。

用一层 Nginx 直接终止 TLS 时，将 Spring 限制在回环或私网，配置 `TRUSTED_PROXIES` 为这层 Nginx 直连 Spring 的地址。在 TLS 站点代理 API 时设置 `proxy_set_header X-Forwarded-Proto $scheme` 和 `proxy_set_header Host $host`，并将公开站点的完整 HTTPS Origin 加入 `CORS_ALLOWED_ORIGINS`。若保留默认 Compose 的内层 Nginx，需由部署者把经过验证的 HTTPS 状态传给 Spring。内层代理收到普通客户端头时仍应覆写，禁止直接透传。

### 请求边界

同一业务调用按以下顺序执行：

- Spring 校验登录归属、阶段和限流后，用同一匿名用户及随机关联 ID 运行 Workflow 的 PREPARE。Dify 根据业务操作生成提示词和模型调用描述。
- Spring 核对操作、关联标识、输入与边界后，按发起学生保存的连接只调用一次提供商。地址锁定为学生确认的公网 HTTPS 端点，防止 DNS 校验结果与连接不一致，同时验证证书和主机名。
- Spring 把模型最终文本交给同一 Workflow 的 FINALIZE。Dify 校验预评证据或对话范围，Spring 再校验模型来源、配置世代、业务合约、归属和复述 revision。旧建议同样经过两阶段。

Workflow 输入是 `stage`、`operation`、`correlation_id`、`request_json` 和 `model_text`。`operation` 为 `PREASSESS`、`CHAT` 或 `SUGGEST`。`request_json` 是不含顶层 operation 的任务 JSON 文本，`model_text` 在 PREPARE 中为空。End 变量 `result` 是 JSON 字符串，包含阶段、操作、关联 ID，以及调用描述或校验后的业务结果。任何阶段不可用时保留原手动流程。两次 run 独立计费和记录，靠相关 ID 查询成对的结果。

Provider Key 仅由 Spring 发给该用户的目标厂商。应用只向 Cloud Workflow 传所需文字和模型结果，运行日志可能保存这些文字。测试使用合成练习，不把真实学生内容用于部署验收。[Dify Workflow API](https://docs.dify.ai/en/api-reference/guides/get-started) · [Dify 运行日志](https://docs.dify.ai/en/cloud/use-dify/monitor/logs)
