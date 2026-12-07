# next-sqlparser

[![Java Version](https://img.shields.io/badge/Java-8+-orange.svg)](https://www.oracle.com/java/)
[![Maven](https://img.shields.io/badge/Maven-3.6+-blue.svg)](https://maven.apache.org/)
[![License](https://img.shields.io/badge/License-MIT-green.svg)](LICENSE)

一个多数据库 SQL 血缘解析器，支持 **Apache Spark SQL**、**Presto**、**StarRocks**、**Apache Hive** 和 **Huawei DWS (GaussDB(DWS))** 等主流数仓引擎的表级血缘、字段级血缘以及关联/过滤条件字段提取。

## 功能特性

- 🚀 **多数据库支持**：支持 Spark SQL（ANTLR4）、Presto（`presto-parser`）、StarRocks（ANTLR4）、Hive（ANTLR4）和 Huawei DWS（ANTLR4）
- 📊 **表级血缘解析**：识别读写物理表、目录（Catalog）、数据库（Database）、表别名及操作类型（`SELECT`、`INSERT`、`CREATE_TABLE_AS_SELECT`、`CREATE_VIEW`、`UPDATE`、`DELETE`、`MERGE`）
- 🔗 **字段级血缘穿透**：支持 CTE（`WITH`）、多层嵌套子查询、`UNION/INTERSECT/EXCEPT`、`LATERAL VIEW EXPLODE` / `UNNEST`、表值函数、窗口函数、`CASE WHEN`、`MERGE INTO` 等复杂 SQL 的字段血缘直达物理表
- 🔍 **关联与过滤字段收集**：精确提取 `JOIN ON/USING`、`WHERE`、`GROUP BY`、`HAVING`、`ORDER BY` 中涉及的底层物理表字段
- 📜 **多语句脚本解析**：支持按 `;` 安全切分 SQL 脚本，支持跨语句的 `USE db` 切换、临时视图/物化视图血缘穿透及 Spark 多路插入（Multi-Insert）
- 🧩 **多方式元数据注入**：通过 `MetadataProvider` 精确展开 `SELECT *` 与无列名 `INSERT`，内置手动/Map 注入、跨方言 `CREATE TABLE` DDL 解析注入、多引擎自适应 JDBC 实时注入（含缓存）及责任链组合
- 🏗️ **SPI 模块化扩展**：采用 Java SPI 机制与作用域推导引擎，易于扩展新的数据库方言

## 项目结构

```text
next-sqlparser/
├── next-sqlparser-api/          # 核心 API、血缘数据模型与通用作用域推导引擎
│   └── src/main/java/com/arlenet/sqlparser/
│       ├── api/                 # NextSqlParser、MetadataProvider、Factory & Loader
│       ├── constants/           # Environment 环境配置
│       ├── data/                # TableInfo、ColumnInfo、ColumnLineage、ConditionColumn、SqlLineageResult
│       ├── enums/               # DatabaseType、OperatorType、ConditionType
│       ├── exception/           # SqlParseException 统一解析异常
│       ├── lineage/             # Scope、RelationSource、OutputColumn、LineageContext
│       ├── metadata/            # InMemory、DdlMetadataExtractor、Jdbc、Caching & Composite
│       └── util/                # SqlSplitter 多语句切分工具
├── next-sqlparser-plugins/      # 数据库方言解析器插件父模块
│   ├── sqlparser-spark/         # Spark SQL 解析器（基于 Spark 官方 ANTLR4 语法）
│   ├── sqlparser-presto/        # Presto SQL 解析器（基于官方 presto-parser）
│   ├── sqlparser-starrocks/     # StarRocks SQL 解析器（基于 StarRocks 官方 ANTLR4 语法）
│   ├── sqlparser-hive/          # Hive SQL 解析器（基于 ANTLR4 Hive v3 语法）
│   └── sqlparser-huaweidws/     # Huawei DWS SQL 解析器（基于 ANTLR4 PostgreSQL/openGauss 语法）
├── next-sqlparser-all/          # 一键全量聚合包（API + 全部方言插件）
├── next-sqlparser-bom/          # Maven BOM（统一管理各模块依赖版本）
├── next-sqlparser-web/          # 图形化 SQL 血缘可视化解析工具（内嵌 Web UI + HTTP API）
├── next-sqlparser-test/         # JUnit 5 单元测试与示例工程
└── pom.xml                      # 聚合根 POM 文件
```

## 快速开始

### 环境要求

- Java 8 或更高版本
- Maven 3.6 或更高版本

### 构建与测试

```bash
# 构建并运行全部单元测试（默认开发版本 1.0.0-SNAPSHOT）
mvn clean package

# 指定正式版本号构建发版包（基于 ${revision} + flatten-maven-plugin）
mvn clean package -Drevision=1.0.0

# 启动图形化 SQL 血缘解析工具（默认端口 8080，默认扫描 ./drivers 外部 JDBC 驱动目录）
java -jar next-sqlparser-web/target/next-sqlparser-web-1.0.0-SNAPSHOT-shaded.jar --port=8080 --driver-dir=./drivers
```

### Maven 引入方式

```xml
<!-- 方式一：一键引入全部引擎 -->
<dependency>
    <groupId>com.arlenet</groupId>
    <artifactId>next-sqlparser-all</artifactId>
    <version>1.0.0-SNAPSHOT</version>
</dependency>

<!-- 方式二：通过 BOM 按需引入指定引擎 -->
<dependencyManagement>
    <dependencies>
        <dependency>
            <groupId>com.arlenet</groupId>
            <artifactId>next-sqlparser-bom</artifactId>
            <version>1.0.0-SNAPSHOT</version>
            <type>pom</type>
            <scope>import</scope>
        </dependency>
    </dependencies>
</dependencyManagement>
<dependencies>
    <dependency>
        <groupId>com.arlenet</groupId>
        <artifactId>next-sqlparser-api</artifactId>
    </dependency>
    <dependency>
        <groupId>com.arlenet</groupId>
        <artifactId>sqlparser-huaweidws</artifactId>
    </dependency>
</dependencies>
```

启动后浏览器访问 `http://localhost:8080`，支持选择 SQL 引擎、输入单条/多语句 SQL 脚本、交互式查看表级/字段级血缘图谱，并支持一键导出 **PNG / SVG / JSON**。

### 使用示例

#### 1. 单条 SQL 表血缘与字段血缘解析

```java
import com.arlenet.sqlparser.api.NextSqlParser;
import com.arlenet.sqlparser.api.NextSqlParserFactory;
import com.arlenet.sqlparser.data.ColumnLineage;
import com.arlenet.sqlparser.data.SqlLineageResult;
import com.arlenet.sqlparser.enums.ConditionType;
import com.arlenet.sqlparser.enums.DatabaseType;

NextSqlParser parser = NextSqlParserFactory.getInstance(DatabaseType.Spark);

String sql = "WITH cte_order AS (" +
             "  SELECT user_id, SUM(amount) AS total_amt FROM ods.orders WHERE dt = '2026-11-18' GROUP BY user_id" +
             ") " +
             "INSERT OVERWRITE TABLE dws.user_report " +
             "SELECT u.id AS uid, COALESCE(c.total_amt, 0) AS final_amt " +
             "FROM dim.users u LEFT JOIN cte_order c ON u.id = c.user_id";

SqlLineageResult result = parser.parse(sql).get(0);

// 1. 表级血缘
System.out.println("目标表: " + result.getTableLineage().getTargetTable());
System.out.println("来源表: " + result.getTableLineage().getSourceTables());

// 2. 字段直接血缘
for (ColumnLineage cl : result.getColumnLineages()) {
    System.out.printf("字段血缘: %s <- %s%n", cl.getTargetColumn(), cl.getSourceColumns());
}

// 3. 关联与过滤条件字段
System.out.println("JOIN 条件字段: " + result.getConditionColumnsByType(ConditionType.JOIN_ON));
System.out.println("WHERE 过滤字段: " + result.getConditionColumnsByType(ConditionType.WHERE));
```

#### 2. 多语句 SQL 脚本解析

```java
String script = "USE ads;" +
                "CREATE VIEW v_user_orders AS SELECT user_id, SUM(amount) AS amt FROM ods.orders GROUP BY user_id;" +
                "INSERT INTO rpt_user SELECT user_id, amt FROM v_user_orders WHERE amt > 100;";

List<SqlLineageResult> results = parser.parse(script);
```

#### 3. 注入元数据展开 `SELECT *` 与无列名 `INSERT`（手动 / DDL / JDBC / 组合）

```java
// 方式一：流式手动注入或直接解析 CREATE TABLE DDL 脚本
MetadataProvider manualProvider = MetadataProvider.inMemory()
        .addTable("ods.users", "id", "username", "email")
        .addDdl("CREATE TABLE dws.users_bak (uid BIGINT, uname STRING, uemail STRING) PARTITIONED BY (dt STRING);")
        .build();

// 方式二：基于 JDBC DataSource（或 url/user/password）动态读取表结构（内置 TTL + LRU 缓存与多引擎 Catalog/Schema 自动适配）
MetadataProvider jdbcProvider = MetadataProvider.jdbc(dataSource)
        .databaseType(DatabaseType.HuaweiDWS) // 可选，默认根据 JDBC 连接自动识别
        .build();

// 方式三：责任链组合（手动/DDL 优先，未命中自动穿透查询 JDBC）
Environment env = Environment.builder()
        .databaseType(DatabaseType.Spark)
        .defaultDatabase("ods")
        .metadataProvider(manualProvider.orElse(jdbcProvider))
        .build();

SqlLineageResult result = parser.parse("INSERT INTO dws.users_bak SELECT *, '2026-12-07' FROM users", env).get(0);
```

## 支持的数据库类型

| 数据库 | 枚举值 | 实现模块 | 解析引擎 |
|--------|--------|----------|----------|
| Spark | `DatabaseType.Spark` | `sqlparser-spark` | ANTLR4（Apache Spark 官方语法） |
| Presto | `DatabaseType.Presto` | `sqlparser-presto` | `com.facebook.presto:presto-parser` |
| StarRocks | `DatabaseType.StarRocks` | `sqlparser-starrocks` | ANTLR4（StarRocks 官方语法） |
| Hive | `DatabaseType.Hive` | `sqlparser-hive` | ANTLR4（Apache Hive v3 语法） |
| Huawei DWS | `DatabaseType.HuaweiDWS` | `sqlparser-huaweidws` | ANTLR4（PostgreSQL / openGauss / DWS 语法） |

## 许可证

本项目采用 MIT 许可证 - 查看 [LICENSE](LICENSE) 文件了解详情。
