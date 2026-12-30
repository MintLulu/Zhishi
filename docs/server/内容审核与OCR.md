# 圈子审核和课件 OCR 联调

敏感词词表、归一化边界和当前验收状态见[敏感词词表与验收](敏感词词表与验收.md)。正式词表未审批前，不擅自扩大起始词表。

## 接口分工

新课件导入请看[多格式课件解析联调手册](课件解析联调.md)。下文单图接口继续兼容。

- 课件导入方使用登录凭证和当前班级上下文向 `POST /api/v1/materials/ocr` 发送 multipart 字段 `file`。只支持单张 PNG/JPEG，不超过 5 MiB 和 1200 万像素。返回 `data.text`、行数 `lines` 和最低行置信度 `confidence`，以及建议校对的行号 `reviewLines`。按换行从 1 开始计数，低于 0.85 的行只做提示，保留原文。空数组代表没有建议校对的行，不代表识别完全准确。旧服务返回 null 或没有此字段时，使用最低置信度提示整页校对。仅返回调用者，不写材料库。PDF 或幻灯片需要调用端按页渲染，逐页串行提交，用户校对后走已有材料保存流程。
- 发帖、编辑成果、评论及回复、班级公告写入前统一过滤，涉及正文、标签、课程、战报卡、公告标题和内容。命中返回 `data.filtered=true`。私人笔记、课件识别和举报原由不在公开文本范围内。2026-12-18 产品确认：举报理由、审核/处理理由等非公开文本**不纳入**敏感词替换，按原样保存并按现有权限展示（举报人、被处理发布者与有权限管理人员），本口径冻结，后续不改过滤规则。词库显式列出完整拼音和中英混写组合，不自动扩充同音字或首字母缩写。拉丁字母比较时忽略附加声调符号和大小写，统一兼容字符并跳过非字母数字字符。规则可能跨标点命中，避免使用过短或常见词。
- 发布者先向 `POST /api/v1/images` 提交同名文件字段。成功返回 `data.id` 和 `scanState`，CLEAN 可发布，BLURRED 只保存整图模糊副本。空结果或未命中且最低行置信度小于 0.65 返回 422，处理繁忙返回 429，超时或服务不可用返回 503。不能据此推断图片中所有文字均被识别。
- V11 新增审核字段。先登记 PENDING 空记录，推理完成后按尝试编号条件更新。失败为 BLOCKED，不保存本次上传内容。同一账号、同一重编码图片、尚未绑定帖子时复用 ID，45 秒内并发重试返回 409，失败可直接重传，已绑定后允许其他帖子独立使用。未绑定附件沿用一天清理策略。旧图默认 PENDING，原数据留库但不再对外展示，部署前需备份并安排历史图片复检或重新上传。不得直接批量改成 CLEAN。
- 服务端内置少量起始词条。上线前由负责人审批 UTF-8 词库，每行一个短语，# 开头为注释，每条归一化后 3 至 128 字，总计不超过 20 万字。运维按只读文件挂载并设置 `MODERATION_DICTIONARY=file:/etc/zhishi/moderation.txt`，重启 Java 后生效。旧帖子和已有审核结果不会自动重扫。

## Ubuntu 24.04 本机服务

在仓库根目录执行。需要 Python 3.12，模型随 rapidocr-onnxruntime 安装，运行时不用外部识别服务。

```bash
sudo apt-get install python3.12-venv libgl1 libglib2.0-0t64
id zhishi-ocr >/dev/null 2>&1 || sudo useradd --system --no-create-home --shell /usr/sbin/nologin zhishi-ocr
sudo install -d /opt/zhishi-ocr
sudo install -m 644 ocr/service.py ocr/courseware.py ocr/courseware_formats.py ocr/requirements.txt /opt/zhishi-ocr/
sudo python3.12 -m venv /opt/zhishi-ocr/.venv
sudo /opt/zhishi-ocr/.venv/bin/python -m pip install -r /opt/zhishi-ocr/requirements.txt
sudo install -m 644 ocr/zhishi-ocr.service /etc/systemd/system/
sudoedit /etc/zhishi-ocr.env
sudo chmod 600 /etc/zhishi-ocr.env
sudo systemctl daemon-reload
sudo systemctl enable --now zhishi-ocr
curl -fsS http://127.0.0.1:8091/health
```

在环境文件中分别设置 `OCR_BIND=127.0.0.1` 和 `OCR_TOKEN`。使用 `openssl rand -hex 32` 生成随机值，通过受控运行环境给 Java 注入同一个 OCR_TOKEN 和 `OCR_URL=http://127.0.0.1:8091/v1/recognize`。不要把密钥加入仓库、日志或 Web 配置。若 Java 在容器内，需将两处回环地址改为宿主机对应的私有网桥地址，仅放行后端来源，不向公网暴露 8091。确认网桥已就绪后再启动 OCR。不要向浏览器提供内部凭据。Java 未配置时仅识别和新图片上传不可用。

## 验证

本机隔离环境使用 `python -m uvicorn service:app --app-dir ocr --host 127.0.0.1 --port 8091 --no-access-log`。同一令牌下运行 `python ocr/test_service.py`，非 Windows 通过 OCR_TEST_FONT 指向中英文字体。执行 `mvn -B -ntp -f server/pom.xml verify`。参考 CI integration 准备独立双班测试数据和 TEST_* 变量，运行 `node scripts/test-image-lifecycle.mjs`。该脚本会切换测试班级发布设置，不要对线上运行。
