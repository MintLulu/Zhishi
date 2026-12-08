# 管理员全局材料管理 Implementation Plan

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:subagent-driven-development (recommended) or superpowers:executing-plans to implement this plan task-by-task. Steps use checkbox (`- [ ]`) syntax for tracking.

**Goal:** 实现超级管理员跨班级材料列表、组合筛选与批量删除。

**Architecture:** 独立的管理员专用 API 返回班级材料和课程号；独立 Vue 组件呈现高级设置的材料模块。删除用软删除并逐项反馈，保留历史。

**Tech Stack:** Spring Boot、MySQL、Vue 3、TypeScript、Element Plus。

**Spec:** docs/superpowers/specs/2026-12-08-admin-global-materials-design.md

## Global Constraints
- 以 docs/智识有方-需求更新.md 的 4.3.4 为准。
- 接口只允许 ADMIN；教师不能靠直接请求读取跨班级数据。
- 现有班级材料页和学生个人材料保持原权限与交互。

## Review Focus
- 同名课程在不同班级必须保留班级与课程号两层标识。
- 删除材料存在已有复述时必须保留复述历史。
- 多选中包含已删除或不存在材料时必须逐项返回结果。
- 教师访问全局列表和删除接口必须拒绝。
- 跨班级切换后高级设置列表不能缩为当前班级。

## Task 1：管理员全局材料 API
- [ ] 写失败测试：两班同名课程及课程号、班级筛选、课程号筛选、名称搜索、教师 403。
- [ ] 运行指定测试并确认因接口缺失失败。
- [ ] 在 server/src/main/java/cn/zhishi/admin/ 中新增独立控制器，提供 GET /api/v1/admin/global/materials；仅查询 TEACHER_CLASS 且排除 DELETED。
- [ ] 运行指定测试及服务端测试集。

## Task 2：批量删除 API
- [ ] 写失败测试：批量软删除、部分失败、重复删除、审计和教师 403；确认失败。
- [ ] 增加 POST /api/v1/admin/global/materials/batch-delete，参数 IDs，逐项事务处理并返回结果；保留材料历史及引用。
- [ ] 运行指定测试及服务端测试集。

## Task 3：高级设置材料页面
- [ ] 写 UI 回归检查：管理员可见入口，教师不可见；组合筛选、班级和课程号列、删除确认与逐项结果。
- [ ] 新增 admin-web/src/components/GlobalMaterials.vue，独立于班级下拉状态，接入管理员导航。
- [ ] 运行管理端构建与相关 UI 检查。

## Task 4：集成与提交
- [ ] 运行项目要求的 CI 同等检查，逐项核对需求。
- [ ] 检查 diff，提交、推送并创建 PR；等待全部检查通过后再合并。
