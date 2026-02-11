# next-sqlparser

[![Java Version](https://img.shields.io/badge/Java-11+-orange.svg)](https://www.oracle.com/java/)
[![Maven](https://img.shields.io/badge/Maven-3.6+-blue.svg)](https://maven.apache.org/)
[![License](https://img.shields.io/badge/License-MIT-green.svg)](LICENSE)

一个多数据库SQL解析器，支持Spark、Presto和StarRocks等多种数据库的SQL语句解析。

## 功能特性

- 🚀 **多数据库支持**：支持Spark、Presto、StarRocks等主流数据库
- 📊 **表信息提取**：准确提取SQL中的表名、别名、目录和数据库信息
- 🔍 **操作类型识别**：识别SQL中的操作类型（SELECT、INSERT、UPDATE、DELETE等）
- 🏗️ **模块化设计**：采用SPI机制，便于扩展新的数据库支持
- 📦 **轻量级依赖**：使用Lombok减少样板代码，依赖简洁

## 项目结构

```
next-sqlparser/
├── next-sqlparser-api/          # 核心API模块
│   └── src/main/java/
│       └── com/arlenet/sqlparser/
│           ├── api/             # 解析接口定义
│           ├── data/            # 数据模型
│           ├── enums/           # 枚举类型
│           └── constants/       # 常量定义
├── sqlparser-presto/            # Presto解析器实现
├── sqlparser-spark/             # Spark解析器实现
├── next-sqlparser-test/         # 测试模块
└── pom.xml                      # 根POM文件
```

## 快速开始

### 环境要求

- Java 11 或更高版本
- Maven 3.6 或更高版本

### 构建项目

```bash
# 克隆项目
git clone <repository-url>
cd next-sqlparser

# 构建所有模块
mvn clean install
```

### 使用示例

```java
import com.arlenet.sqlparser.api.NextSqlParser;
import com.arlenet.sqlparser.api.NextSqlParserFactory;
import com.arlenet.sqlparser.data.TableInfo;
import com.arlenet.sqlparser.constants.Environment;
import com.arlenet.sqlparser.enums.DatabaseType;
import java.util.List;

// 创建Spark SQL解析器
Environment environment = new Environment();
environment.setDatabaseType(DatabaseType.Spark);
NextSqlParser parser = NextSqlParserFactory.getInstance(environment);

// 解析SQL
String sql = "SELECT * FROM users u JOIN orders o ON u.id = o.user_id WHERE o.amount > 100";
List<TableInfo> tableList = parser.parseTableList(sql);

// 输出解析结果
for (TableInfo tableInfo : tableList) {
    System.out.printf("表: %s.%s.%s, 别名: %s, 操作类型: %s%n",
        tableInfo.getCatalog(),
        tableInfo.getDatabase(),
        tableInfo.getTable(),
        tableInfo.getAlias(),
        tableInfo.getOperatorType());
}
```

## API文档

### 核心接口

#### NextSqlParser

主要的SQL解析接口，提供表信息解析功能。

```java
public interface NextSqlParser {
    /**
     * 解析SQL并返回SQL中的表及其操作类型
     * @param sql 要解析的SQL语句
     * @return 表信息列表
     */
    List<TableInfo> parseTableList(final String sql);
}
```

#### TableInfo

表信息数据模型，包含表的详细元数据。

```java
@Data
@AllArgsConstructor
public class TableInfo {
    private String catalog;      // 目录名
    private String database;     // 数据库名
    private String table;        // 表名
    private String alias;        // 表别名
    private OperatorType operatorType; // 操作类型
}
```

### 支持的数据库类型

| 数据库 | 枚举值 | 描述 |
|--------|--------|------|
| Spark | `DatabaseType.Spark` | Apache Spark SQL |
| Presto | `DatabaseType.Presto` | Facebook Presto |
| StarRocks | `DatabaseType.StarRocks` | StarRocks（原Apache Doris） |

## 扩展支持

项目采用Java SPI（Service Provider Interface）机制，可以轻松扩展支持新的数据库：

1. 创建新的解析器实现类，实现 `NextSqlParser` 接口
2. 在 `src/main/resources/META-INF/services/` 目录下创建服务配置文件
3. 在 `DatabaseType` 枚举中添加新的数据库类型

## 依赖说明

### 核心依赖

- **Lombok**：减少样板代码，提供数据注解支持
- **JUnit Jupiter**：单元测试框架

### 构建要求

- Maven Compiler Plugin：Java 11+
- UTF-8编码支持

## 贡献指南

1. Fork 项目
2. 创建特性分支 (`git checkout -b feature/AmazingFeature`)
3. 提交更改 (`git commit -m 'Add some AmazingFeature'`)
4. 推送到分支 (`git push origin feature/AmazingFeature`)
5. 打开 Pull Request

## 许可证

本项目采用 MIT 许可证 - 查看 [LICENSE](LICENSE) 文件了解详情。

## 作者

**arlen** - *项目创建者*

---

如果这个项目对您有帮助，请给个 ⭐️ 支持一下！
