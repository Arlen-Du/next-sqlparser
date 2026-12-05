package com.arlenet.sqlparser.lineage;

import com.arlenet.sqlparser.api.MetadataProvider;
import com.arlenet.sqlparser.constants.Environment;
import com.arlenet.sqlparser.data.ColumnInfo;
import com.arlenet.sqlparser.data.ColumnLineage;
import com.arlenet.sqlparser.data.ConditionColumn;
import com.arlenet.sqlparser.data.LinageShip;
import com.arlenet.sqlparser.data.SqlLineageResult;
import com.arlenet.sqlparser.data.TableInfo;
import com.arlenet.sqlparser.data.TableLineage;
import com.arlenet.sqlparser.enums.ConditionType;
import com.arlenet.sqlparser.enums.OperatorType;
import lombok.Getter;
import lombok.Setter;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

/**
 * 一次 SQL 解析过程中的全局血缘上下文收集器
 */
@Getter
@Setter
public class LineageContext {
    private final Environment environment;
    private OperatorType statementOperatorType = OperatorType.SELECT;
    private TableInfo targetTable;
    private final List<String> insertTargetColumns = new ArrayList<>();
    private final Set<TableInfo> physicalTables = new LinkedHashSet<>();
    private final List<ConditionColumn> conditionColumns = new ArrayList<>();

    /**
     * 用于多语句脚本（如 Spark multiInsertQuery）拆分后的额外结果
     */
    private final List<SqlLineageResult> multiTargetResults = new ArrayList<>();

    /**
     * 会话级临时视图 / 视图注册表（跨语句传递血缘）
     */
    private final Map<String, Scope> sessionViews;

    /**
     * 当前语句顶层查询作用域
     */
    private Scope rootScope;

    /**
     * USE 语句切换的数据库/目录
     */
    private String switchedDatabase;
    private String switchedCatalog;

    public LineageContext(Environment environment) {
        this(environment, new LinkedHashMap<>());
    }

    public LineageContext(Environment environment, Map<String, Scope> sessionViews) {
        this.environment = environment != null ? environment : new Environment();
        this.sessionViews = sessionViews != null ? sessionViews : new LinkedHashMap<>();
    }

    public MetadataProvider getMetadataProvider() {
        return environment.getMetadataProvider();
    }

    public TableInfo registerPhysicalTable(String catalog, String database, String table, String alias, OperatorType operatorType) {
        String resolvedCatalog = (catalog != null && !catalog.isEmpty()) ? catalog : environment.getDefaultCatalog();
        String resolvedDb = (database != null && !database.isEmpty()) ? database : environment.getDefaultDatabase();
        TableInfo info = new TableInfo(resolvedCatalog, resolvedDb, table, alias, operatorType);
        physicalTables.add(info);
        if (operatorType != OperatorType.SELECT && targetTable == null) {
            targetTable = info;
            statementOperatorType = operatorType;
        }
        return info;
    }

    public void registerSessionView(TableInfo viewTable, Scope viewScope) {
        if (viewTable != null && viewScope != null) {
            boolean hasCatalog = viewTable.getCatalog() != null && !viewTable.getCatalog().isEmpty();
            boolean hasDatabase = viewTable.getDatabase() != null && !viewTable.getDatabase().isEmpty();
            if (!hasCatalog && !hasDatabase && viewTable.getTable() != null) {
                sessionViews.put(viewTable.getTable().toLowerCase(Locale.ROOT), viewScope);
            }
            sessionViews.put(viewTable.getFullTableName().toLowerCase(Locale.ROOT), viewScope);
        }
    }

    /**
     * 按库/目录上下文精确查找会话视图（避免跨库同名视图互相覆盖）
     */
    public Scope findSessionView(List<String> parts) {
        if (parts == null || parts.isEmpty() || sessionViews.isEmpty()) {
            return null;
        }
        String fullName = String.join(".", parts).toLowerCase(Locale.ROOT);
        Scope found = sessionViews.get(fullName);
        if (found != null) {
            return found;
        }
        String defCat = environment.getDefaultCatalog();
        String defDb = environment.getDefaultDatabase();
        if (parts.size() == 1) {
            String tbl = parts.get(0).toLowerCase(Locale.ROOT);
            if (defCat != null && !defCat.isEmpty() && defDb != null && !defDb.isEmpty()) {
                found = sessionViews.get((defCat + "." + defDb + "." + tbl).toLowerCase(Locale.ROOT));
                if (found != null) {
                    return found;
                }
            }
            if (defDb != null && !defDb.isEmpty()) {
                found = sessionViews.get((defDb + "." + tbl).toLowerCase(Locale.ROOT));
                if (found != null) {
                    return found;
                }
            }
        } else if (parts.size() == 2 && defCat != null && !defCat.isEmpty()) {
            found = sessionViews.get((defCat + "." + fullName).toLowerCase(Locale.ROOT));
            if (found != null) {
                return found;
            }
        }
        return null;
    }

    public void addCondition(ConditionType type, String expression, Set<ColumnInfo> columns) {
        if (columns != null && !columns.isEmpty()) {
            conditionColumns.add(ConditionColumn.builder()
                    .conditionType(type)
                    .expression(expression)
                    .columns(new LinkedHashSet<>(columns))
                    .build());
        }
    }

    public void addMultiTargetResult(SqlLineageResult result) {
        if (result != null) {
            multiTargetResults.add(result);
        }
    }

    /**
     * 根据顶层查询 Scope 和目标表构建最终的 SqlLineageResult
     */
    public SqlLineageResult buildResult(Scope rootScope) {
        if (!multiTargetResults.isEmpty()) {
            return multiTargetResults.get(multiTargetResults.size() - 1);
        }
        return buildSingleResult(
                statementOperatorType, targetTable, insertTargetColumns,
                physicalTables, conditionColumns, rootScope);
    }

    public SqlLineageResult buildSingleResult(
            OperatorType opType,
            TableInfo tgtTable,
            List<String> tgtCols,
            Set<TableInfo> tables,
            List<ConditionColumn> conds,
            Scope rootScope) {

        Set<TableInfo> sourceTables = new LinkedHashSet<>();
        for (TableInfo t : tables) {
            if (t.getOperatorType() == OperatorType.SELECT) {
                sourceTables.add(t);
            }
        }

        TableLineage tableLineage = TableLineage.builder()
                .targetTable(tgtTable)
                .sourceTables(sourceTables)
                .build();

        List<ColumnLineage> columnLineages = new ArrayList<>();
        List<LinageShip<ColumnInfo>> edges = new ArrayList<>();

        if (rootScope != null) {
            List<OutputColumn> outputs = rootScope.getOutputColumns();
            List<String> targetColNames = resolveTargetColumnNames(opType, outputs, tgtTable, tgtCols);

            TableInfo colOwnerTable = tgtTable != null
                    ? new TableInfo(tgtTable.getCatalog(), tgtTable.getDatabase(), tgtTable.getTable(), tgtTable.getOperatorType())
                    : new TableInfo(null, null, "RESULT", OperatorType.SELECT);

            // 若 SELECT 仅返回单个未展开的通配符 *，而目标列已知多列（如 INSERT INTO t(a,b) SELECT * FROM s），按目标列逐一展开
            if (outputs.size() == 1 && "*".equals(outputs.get(0).getName()) && targetColNames.size() > 1) {
                OutputColumn starOut = outputs.get(0);
                for (String targetColName : targetColNames) {
                    ColumnInfo targetCol = new ColumnInfo(colOwnerTable, targetColName, targetColName);
                    Set<ColumnInfo> normalizedSources = new LinkedHashSet<>();
                    for (ColumnInfo src : starOut.getSourceColumns()) {
                        if ("*".equals(src.getColumnName()) && targetColName != null && !"*".equals(targetColName)) {
                            normalizedSources.add(new ColumnInfo(src.getTableInfo(), targetColName));
                        } else {
                            normalizedSources.add(src);
                        }
                    }
                    columnLineages.add(ColumnLineage.builder()
                            .targetColumn(targetCol)
                            .sourceColumns(normalizedSources)
                            .expression(starOut.getExpression())
                            .build());
                    for (ColumnInfo src : normalizedSources) {
                        edges.add(new LinageShip<>(src, targetCol));
                    }
                }
            } else {
                for (int i = 0; i < outputs.size(); i++) {
                    OutputColumn out = outputs.get(i);
                    String targetColName = i < targetColNames.size() ? targetColNames.get(i) : out.getName();
                    ColumnInfo targetCol = new ColumnInfo(colOwnerTable, targetColName, out.getName());

                    Set<ColumnInfo> normalizedSources = new LinkedHashSet<>();
                    for (ColumnInfo src : out.getSourceColumns()) {
                        if ("*".equals(src.getColumnName()) && targetColName != null && !"*".equals(targetColName)) {
                            normalizedSources.add(new ColumnInfo(src.getTableInfo(), targetColName));
                        } else {
                            normalizedSources.add(src);
                        }
                    }

                    columnLineages.add(ColumnLineage.builder()
                            .targetColumn(targetCol)
                            .sourceColumns(normalizedSources)
                            .expression(out.getExpression())
                            .build());

                    for (ColumnInfo src : normalizedSources) {
                        edges.add(new LinageShip<>(src, targetCol));
                    }
                }
            }
        }

        return SqlLineageResult.builder()
                .operatorType(opType)
                .tables(new ArrayList<>(tables))
                .tableLineage(tableLineage)
                .columnLineages(columnLineages)
                .columnLineageEdges(edges)
                .conditionColumns(new ArrayList<>(conds))
                .build();
    }

    private List<String> resolveTargetColumnNames(
            OperatorType opType, List<OutputColumn> outputs, TableInfo tgtTable, List<String> tgtCols) {
        if (tgtCols != null && !tgtCols.isEmpty()) {
            return tgtCols;
        }
        // 仅对按位置映射目标列的语句（INSERT / CTAS / CREATE VIEW）从元数据按序补全列名；
        // UPDATE / MERGE 的 OutputColumn.name 本身已是明确的被更新列名，不可按表元数据位置覆盖。
        boolean positionalMapping = opType == OperatorType.INSERT
                || opType == OperatorType.CREATE_TABLE_AS_SELECT
                || opType == OperatorType.CREATE_VIEW;
        if (positionalMapping && tgtTable != null && getMetadataProvider() != null) {
            List<String> metaCols = getMetadataProvider().getTableColumns(
                    tgtTable.getCatalog(), tgtTable.getDatabase(), tgtTable.getTable());
            if (metaCols != null && !metaCols.isEmpty()) {
                return metaCols;
            }
        }
        List<String> names = new ArrayList<>(outputs.size());
        for (OutputColumn out : outputs) {
            names.add(out.getName());
        }
        return names;
    }
}
