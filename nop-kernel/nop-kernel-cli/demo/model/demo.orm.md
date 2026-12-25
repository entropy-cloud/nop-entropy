# AI模型管理

- extends: 
- registerShortName: true
- appName: nop-ai
- entityPackageName: io.nop.ai.dao.entity
- basePackageName: io.nop.ai
- maven.groupId: io.github.entropy-cloud
- maven.artifactId: nop-ai
- maven.version: 
- platformVersion: 
- useStdSysFields: 
- dialect: 
- moduleName: 
- deltaDir: 
- useCoreModule: 
- allowIdAsColName: true

## 1 gen-extends

## 2 post-extends

## 3 域定义

## 4 字典定义

### 4.1 ai/message_type

- 中文名: 消息类型
- 值类型: 
- 英文名: 
- 描述: 对话消息的角色类型

#### 4.1.1 字典项

|值|名称|代码|英文名|描述|
| --- | --- | --- | --- | --- | 
| 002 | 用户 | USER |  | 用户输入消息 | 
| 003 | 助手 | TOOL |  | AI回复消息 | 


### 4.2 ai/project_language

- 中文名: 项目语言
- 值类型: 
- 英文名: 
- 描述: 项目使用的编程语言类型

#### 4.2.1 字典项

|值|名称|代码|英文名|描述|
| --- | --- | --- | --- | --- | 
| 001 | Java | JAVA |  | Java语言项目 | 
| 002 | Python | PYTHON |  | Python语言项目 | 
| 003 | JavaScript | JAVASCRIPT |  | JavaScript/TypeScript项目 | 
| 004 | Go | GO |  | Go语言项目 | 
| 005 | C# | CSHARP |  | C#语言项目 | 
| 006 | C++ | CPP |  | C++语言项目 | 
| 007 | 其他语言 | OTHER |  | 其他编程语言 | 


### 4.3 ai/rule_type

- 中文名: 规则类型
- 值类型: 
- 英文名: 
- 描述: 项目规则分类

#### 4.3.1 字典项

|值|名称|代码|英文名|描述|
| --- | --- | --- | --- | --- | 
| 001 | 编码规范 | CODING_STYLE |  | 代码格式和命名规则 | 
| 002 | 安全规则 | SECURITY |  | 安全检测和防护规则 | 
| 003 | 性能规则 | PERFORMANCE |  | 性能优化规则 | 
| 004 | 架构规则 | ARCHITECTURE |  | 系统架构约束 | 
| 005 | 自定义规则 | CUSTOM |  | 用户自定义规则 | 


### 4.4 ai/config_type

- 中文名: 配置类型
- 值类型: 
- 英文名: 
- 描述: 项目配置项的数据类型

#### 4.4.1 字典项

|值|名称|代码|英文名|描述|
| --- | --- | --- | --- | --- | 
| 001 | 文本 | TEXT |  | 字符串类型配置 | 
| 002 | 数值 | NUMBER |  | 数字类型配置 | 
| 003 | 布尔 | BOOLEAN |  | 真假值配置 | 


### 4.5 ai/model_provider

- 中文名: AI供应商
- 值类型: 
- 英文名: 
- 描述: 第三方AI服务提供商

#### 4.5.1 字典项

|值|名称|代码|英文名|描述|
| --- | --- | --- | --- | --- | 
| 001 | OpenAI | OPENAI |  | OpenAI服务 | 
| 002 | Claude | CLAUDE |  | Claude服务 | 
| 003 | 本地模型 | LOCAL |  | 本地部署模型 | 


### 4.6 ai/requirement_type

- 中文名: 需求类型
- 值类型: 
- 英文名: 
- 描述: 需求条目的分类

#### 4.6.1 字典项

|值|名称|代码|英文名|描述|
| --- | --- | --- | --- | --- | 
| 001 | 总览 | OVERVIEW |  | 需求概览 | 
| 002 | 模块 | MODULE |  | 功能模块需求 | 
| 003 | 用例 | CASE |  | 测试用例需求 | 


### 4.7 ai/status_type

- 中文名: 状态类型
- 值类型: 
- 英文名: 
- 描述: 数据记录状态

#### 4.7.1 字典项

|值|名称|代码|英文名|描述|
| --- | --- | --- | --- | --- | 
| 001 | 草稿 | DRAFT |  | 可编辑状态 | 
| 002 | 初步定稿 | PRE_FINAL |  | 需人工确认 | 
| 003 | 最终定稿 | FINAL |  | 不可修改状态 | 


### 4.8 ai/file_format

- 中文名: 文件格式
- 值类型: 
- 英文名: 
- 描述: 知识库文档格式类型

#### 4.8.1 字典项

|值|名称|代码|英文名|描述|
| --- | --- | --- | --- | --- | 
| 001 | 纯文本 | TEXT |  | 无格式文本 | 
| 002 | Markdown | MARKDOWN |  | Markdown格式 | 


### 4.9 ai/module_type

- 中文名: 模块类型
- 值类型: 
- 英文名: 
- 描述: DSL生成模块分类

#### 4.9.1 字典项

|值|名称|代码|英文名|描述|
| --- | --- | --- | --- | --- | 
| 001 | ORM模块 | ORM |  | 数据库模型 | 
| 002 | API模块 | API |  | 服务接口 | 
| 003 | UI模块 | UI |  | 页面定义 | 


## 5 实体定义

- 对象名: 
- 类名: 


- 对象名: 
- 类名: 


- 对象名: 
- 类名: 


- 对象名: 
- 类名: 


- 对象名: 
- 类名: 


- 对象名: 
- 类名: 


- 对象名: 
- 类名: 


- 对象名: 
- 类名: 


- 对象名: 
- 类名: 


- 对象名: 
- 类名: 


- 对象名: 
- 类名: 


- 对象名: 
- 类名: 


- 对象名: 
- 类名: 


- 对象名: 
- 类名: 


- 对象名: 
- 类名: 



