> **⚠️ 非权威历史文档**：本文件是 nop-db-migration v0 期的历史设计稿，内容已过时，不作为当前能力与用法的依据。权威使用文档见 `docs-for-ai/03-modules/nop-db-migration.md`；设计决策以 `ai-dev/design/nop-db-migration/`（00–04 五篇）为准。本目录仅作历史记录保留。

# Nop 数据库迁移机制

## 概述

Nop 数据库迁移机制是一个类似 Flyway/Liquibase 的数据库版本管理工具，专门为 Nop 平台设计。它结合了 Flyway 的易用性和 Liquibase 的数据库无关性，并深度集成到 Nop 平台的可逆计算架构中。

## 核心特性

### 1. 易用性（类似 Flyway）
- ✅ 每个迁移一个文件
- ✅ 文件名即版本号
- ✅ 简单直观的 XML DSL
- ✅ 零配置即可开始

### 2. 数据库无关（类似 Liquibase）
- ✅ 使用抽象的变更类型
- ✅ 支持多数据库方言
- ✅ 自动类型映射
- ✅ 数据库特定 SQL 支持

### 3. Nop 平台集成
- ✅ 基于 xdef 元模型定义
- ✅ 支持 Delta 定制
- ✅ XPL 脚本支持
- ✅ 与 ORM 模型联动

### 4. 企业级特性
- ✅ 完善的回滚机制
- ✅ 前置条件检查
- ✅ 校验和验证
- ✅ 多环境支持
- ✅ 执行历史记录

## 快速开始

### 1. 创建第一个迁移

在 `src/main/resources/db/migration/` 目录下创建文件：

**V1.0.0__init_schema.migration.xml**

```xml
<?xml version="1.0" encoding="UTF-8"?>
<migration xmlns="/nop/schema/db-migration/migration.xdef"
           version="1.0.0"
           description="初始化用户表">
    
    <changeset>
        <createTable name="t_user" remark="用户表">
            <columns>
                <column name="user_id" type="VARCHAR" size="32" 
                        primaryKey="true" nullable="false"/>
                <column name="user_name" type="VARCHAR" size="100" 
                        nullable="false"/>
                <column name="email" type="VARCHAR" size="200"/>
                <column name="create_time" type="TIMESTAMP" 
                        nullable="false"/>
            </columns>
            <uniqueConstraint name="uk_email" columnNames="email"/>
        </createTable>
    </changeset>
</migration>
```

### 2. 配置应用

在 `application.yaml` 中启用迁移：

```yaml
nop:
  db:
    migration:
      enabled: true
      locations:
        - classpath:/db/migration/
```

### 3. 执行迁移

```bash
# 启动应用时自动执行
java -jar app.jar

# 或手动执行
java -jar app.jar --db-migration migrate
```

## 文档

- [设计文档](./design.md) - 详细的设计理念和实现机制
- [快速参考](./quick-reference.md) - 常用语法和命令速查
- [设计总结](./design-summary.md) - 设计决策和实现建议

## 示例

完整的示例文件位于：
`nop-kernel/nop-xdefs/src/test/resources/_vfs/nop/schema/db-migration/examples/`

## 对比其他方案

| 特性 | Flyway | Liquibase | Nop Migration |
|------|--------|-----------|---------------|
| 易用性 | ⭐⭐⭐⭐⭐ | ⭐⭐⭐ | ⭐⭐⭐⭐⭐ |
| 数据库无关 | ⭐⭐⭐ | ⭐⭐⭐⭐⭐ | ⭐⭐⭐⭐⭐ |
| 回滚支持 | ⭐⭐ | ⭐⭐⭐⭐ | ⭐⭐⭐⭐ |
| DSL 表达能力 | ⭐⭐ | ⭐⭐⭐⭐ | ⭐⭐⭐⭐⭐ |
| 差量定制 | ❌ | ❌ | ⭐⭐⭐⭐⭐ |
| XPL 脚本支持 | ❌ | ❌ | ⭐⭐⭐⭐⭐ |
| ORM 集成 | ⭐⭐ | ⭐⭐ | ⭐⭐⭐⭐⭐ |

本目录为历史设计稿，非权威，本节不再维护当前状态。当前能力与状态见 `docs-for-ai/03-modules/nop-db-migration.md`；设计决策以 `ai-dev/design/nop-db-migration/`（00–04 五篇）为准；历史状态以 git 历史为准。
