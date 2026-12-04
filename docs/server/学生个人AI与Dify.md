# 学生个人 AI、班级共享与 Dify

## 学生和教师入口

当前交付使用学生 Web 和管理 Web。学生在「个人中心 → 账号设置 → AI 连接」保存自己的连接，可更换、留空保留、测试或删除。个人连接可选择官方预设，也可填写兼容提供商的公网 HTTPS 地址。调整到其他目的地时需要填入新密钥。两条官方 DeepSeek 预设共享同一服务，可由本人保留密钥切换协议。

有效任教成员用教师账号进入管理 Web「班级与任务 → 班级 AI 共享」，选择自己任教的活动班级。具备原有管理权限的管理员可按班管理。共享默认关闭，提供人可用自己的密钥保存并显式启用。同班其他教师或管理员可以停用、删除，或另填自己的密钥替换。原提供人本人在允许的目的地范围内才可留空保留其密钥。提供人账户停用或失去该班管理资格时，学生不能再使用这份共享。

班级共享仅支持以下官方预设。教师端只管理共享设置。学生的复述正文、草稿、个人关键词、AI 提示和输出不出现在管理端。

| 预设 | 协议 | 提供商地址 |
| --- | --- | --- |
| OpenAI | Chat Completions | `https://api.openai.com/v1/chat/completions` |
| Anthropic | Messages | `https://api.anthropic.com/v1/messages` |
| DeepSeek | Chat Completions | `https://api.deepseek.com/chat/completions` |
| DeepSeek | Messages | `https://api.deepseek.com/anthropic/v1/messages` |

两个 DeepSeek 预设默认 `deepseek-flash`。依所选账号填写其他厂商的模型名称。 [OpenAI Chat Completions](https://developers.openai.com/api/reference/resources/chat/subresources/completions/methods/create) · [Anthropic Messages](https://platform.claude.com/docs/en/api/messages/create) · [DeepSeek 兼容协议](https://api-docs.deepseek.com/)

## 练习里的密钥选择

复述建议页面显示个人、班级或未配置。若显示班级来源，页面同时写明供应商，学生点击后才允许将练习内容送去模型。服务端依据练习实际的材料版本与班级、学生的有效成员身份检查。所选提供商、配置或资格在点击前变化时，先刷新并重新确认。旧客户端缺少班级确认时仍可使用其已有的个人连接。

个人配置优先。已有个人配置但密钥无效、请求失败或余额不足时，本次返回暂不可用，学生可继续手评。班级停用、提供人撤权、学生退出班级或配置换代后，后续请求使用前会重新核对。已经发给供应商的在途请求无法收回，过时结果会被丢弃。旧版复述建议在当前学生 Web 可用。F3 逐点预评和文字改评沿用同一来源规则，前端须在真实练习上下文提供班级确认。

## 课程 HTTP 与 HTTPS

默认的同源 HTTP Compose 入口可以保存。浏览器用 `crypto.getRandomValues()` 生成单次随机数，用 JWE Compact 将完整设置封装为 `RSA-OAEP-256` 与 `A256GCM`。流程经受限的一次性公钥，保护密钥和配置字段。浏览器没有 SubtleCrypto 时仍可正常封装；随机源不可用时阻止提交。普通 HTTPS 和受信代理的原安全渠道保持可用。

该封装能避免完整 Key 在正常 HTTP 请求中直接露出。HTTP 登录、会话、页面脚本和公钥本身无站点认证，能主动篡改网络的一方仍可拿到密钥。课程 HTTP 演示请用可撤销、低额度的测试 Key。已有 HTTPS 的部署继续用 HTTPS。 [RFC 7516](https://www.rfc-editor.org/rfc/rfc7516.html) · [RFC 7518](https://www.rfc-editor.org/rfc/rfc7518.html) · [Web Crypto API](https://www.w3.org/TR/webcrypto/)

保存两步都必须在同一用户且使用目标专用挑战。挑战约两分钟内有效，由数据库时间判定，提交成功后一次使用，成员、账号或配置状态变化会拒绝原请求。跨服务进程共享 MySQL 和稳定主密钥。网络错误时页面保留本次编辑，学生或教师显式重试会取新公钥。包络异常不会回退明文提交。

## 部署、升级和回滚

1. 服务端经部署环境注入 `AI_BYOK_MASTER_KEY`，值为 Base64 编码的 32 随机字节，稳定使用并独立保管。个人及班级密钥只保存 AES-GCM 密文。缺此配置时页面还可选预设或草拟，保存会提示不可用。多个 Spring 实例须使用同一个主密钥。切勿轮换或丢弃旧值后在不迁移的情况下继续运行。
2. 继续使用发布的 [BYOK Workflow](../../deploy/dify/byok-assessment-workflow.yml)，在 Spring 注入 `AI_DIFY_WORKFLOW_KEY`。它只授权调用 Dify，不是供应商密钥。缺 Dify 凭据时设置保存和个人连接测试仍可用，复述 AI 功能会提示不可用。已有 Dify 应用的输入、输出和发布版本无需重新设定。
3. 正式发布前备份并在隔离数据库验证 Flyway。V10 新建短期挑战表，V11 新建班级 AI 设置表。旧学生个人配置继续有效，无默认班级共享。按团队 `dev → main` 发布，管理员用常规 Compose 流程更新，在同源学生和管理 Web 使用合成账号做烟测。保留当前数据库和主密钥。
4. 若回滚，优先停止新版本业务并切回经过数据库兼容验证的旧应用镜像。保留已应用的迁移和数据，不盲目 repair、改历史或清库。若旧镜像无法在升级后的数据库上启动，由管理员根据事前备份与维护窗口执行经验证的恢复，并处理窗口内新增业务数据。先在隔离副本验证健康、登录、学生手评，再用于团队环境。
5. 烟测检查健康入口、学生 HTTP 保存与掩码、教师开启及停用班级共享、另一班不可见、学生确认后正常获得一次建议。使用课程专用测试密钥，不在截图、终端和日志中输出值。

默认 Compose 同源代理保留原请求 Host 和端口。若团队另行配置 HTTPS，将 Spring 限制在私网或回环，配置 `TRUSTED_PROXIES` 为直接代理 IP，由受信代理覆盖并传递准确的 `X-Forwarded-Proto`。若前置 HTTPS 网关后仍保留 HTTP 的内层 Nginx，确保受信链传递已验证的协议。实际跨源浏览器地址须符合 `CORS_ALLOWED_ORIGINS`，公开 HTTP 密钥封装只支持同源。

## Dify 数据边界

Dify Cloud Sandbox 延续课程选型，复述业务走两个出站阶段。PREPARE 生成该任务的提示和模型调用描述，Spring 用已确认的当前学生或其班级连接调用一次模型，FINALIZE 做结果校验，Spring 再核对来源、权限和复述版本。Dify 不接收供应商 Key。模型和 Dify 出站均走 HTTPS，运行日志可能包含本次业务所需的练习文本。无需公网回调。

课程选型时核查的机器为 2 vCPU、3.54 GiB 内存，已有 Java、MySQL 和 Nginx；自托管 Dify 官方最低要求 2 核和 4 GiB。Sandbox 的套餐额度以控制台为准，每次完整业务使用两个 Workflow run。 [Dify 自托管要求](https://github.com/langgenius/dify#quick-start) · [Dify Cloud 价格与配额](https://dify.ai/pricing) · [Dify Workflow API](https://docs.dify.ai/en/api-reference/guides/get-started)
