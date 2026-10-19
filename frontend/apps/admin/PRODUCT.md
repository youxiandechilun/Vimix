# Vimix 管理后台

<!-- impeccable:product-schema 1 -->

## Platform

web

## Users

管理员维护用户、会员套餐、积分包、模型价格、订单、计费、任务、通道和审计记录。

## Product Purpose

提供与桌面创作工作台分离的运营管理界面，所有业务数据、身份和权限以服务端为准。

## Capabilities and Constraints

沿用现有 Vue 3、TypeScript、Element Plus、Pinia 和 Vue Router。业务规则与范围由 `E:\Vimix\docs\01_需求\PRD.md` 维护，本文件只记录此管理端的界面约束，不另行定义业务。

列表支持筛选、分页和行选择。没有服务端批量操作的资源不展示虚假的批量动作。写操作保留原因确认、请求中状态和草稿保护。

## Brand Commitments

保留 Vimix 名称和准确中文文案。用户明确要求传统后台管理系统：一级与二级菜单都带图标，表格首列可勾选，切换页面与打开、关闭表单使用淡入淡出。用户明确拒绝原绿色风格。

## Evidence on Hand

当前本机真实接口与开发数据可用于验证管理流程，开发模拟模型不代表真实模型或支付已完成联调。服务地址与启动命令由 `E:\Vimix\README.md` 维护。

## Product Principles

- 操作和状态清晰，遵守常见管理后台的导航与表格习惯。
- 刷新失败保留内容，编辑失败保留输入。
- 数据先校验再展示，权限和保存结果以服务端为准。
