---
title: AI设置
language_tabs:
  - shell: Shell
  - http: HTTP
  - javascript: JavaScript
  - ruby: Ruby
  - python: Python
  - php: PHP
  - java: Java
  - go: Go
toc_footers: []
includes: []
search: true
code_clipboard: true
highlight_theme: darkula
headingLevel: 2
generator: "@tarslib/widdershins v4.0.30"

---

# AI设置

Base URLs:

# Authentication

# Default

## PUT 非本班教师修改ai配置

PUT /admin/classes/27f98f07-9aaf-4b02-ba27-d4fa83864c55/ai/settings

> Body 请求参数

```json
{ "protocol": "OPENAI_CHAT_COMPLETIONS", "endpoint": "...", "enabled": true }

```

### 请求参数

|名称|位置|类型|必选|说明|
|---|---|---|---|---|
|Authorization|header|string| 否 |none|
|Content-Type|header|string| 否 |none|
|body|body|object| 是 |none|

> 返回示例

> 403 Response

```json
{
  "code": "string",
  "message": "string",
  "data": null,
  "requestId": "string"
}
```

### 返回结果

|状态码|状态码含义|说明|数据模型|
|---|---|---|---|
|403|[Forbidden](https://tools.ietf.org/html/rfc7231#section-6.5.3)|none|Inline|

### 返回数据结构

状态码 **403**

|名称|类型|必选|约束|中文名|说明|
|---|---|---|---|---|---|
|» code|string|true|none||none|
|» message|string|true|none||none|
|» data|null|true|none||none|
|» requestId|string|true|none||none|

## GET AI Key 明文泄露

GET /admin/classes/27f98f07-9aaf-4b02-ba27-d4fa83864c55/ai/settings

> Body 请求参数

```json

```

### 请求参数

|名称|位置|类型|必选|说明|
|---|---|---|---|---|
|Authorization|header|string| 否 |none|
|body|body|object| 是 |none|

> 返回示例

> 403 Response

```json
{
  "code": "string",
  "message": "string",
  "data": null,
  "requestId": "string"
}
```

### 返回结果

|状态码|状态码含义|说明|数据模型|
|---|---|---|---|
|403|[Forbidden](https://tools.ietf.org/html/rfc7231#section-6.5.3)|none|Inline|

### 返回数据结构

状态码 **403**

|名称|类型|必选|约束|中文名|说明|
|---|---|---|---|---|---|
|» code|string|true|none||none|
|» message|string|true|none||none|
|» data|null|true|none||none|
|» requestId|string|true|none||none|

# 数据模型

