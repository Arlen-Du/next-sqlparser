package com.arlenet.sqlparser.web;

import com.arlenet.sqlparser.data.ColumnInfo;
import com.arlenet.sqlparser.data.ColumnLineage;
import com.arlenet.sqlparser.data.ConditionColumn;
import com.arlenet.sqlparser.data.SqlLineageResult;
import com.arlenet.sqlparser.data.TableInfo;
import com.arlenet.sqlparser.enums.OperatorType;
import com.arlenet.sqlparser.web.dto.GraphData;

import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

/**
 * 将一个或多个 SqlLineageResult 转换为分层血缘拓扑图（GraphData）
 */
public final class LineageGraphBuilder {

    private LineageGraphBuilder() {
    }

    public static GraphData build(SqlLineageResult result) {
        if (result == null) {
            return GraphData.builder().build();
        }
        return buildMerged(Collections.singletonList(result));
    }

    public static GraphData buildMerged(List<SqlLineageResult> results) {
        Map<String, NodeAccumulator> nodeMap = new LinkedHashMap<>();
        Map<String, GraphData.TableEdge> tableEdgeMap = new LinkedHashMap<>();
        Map<String, GraphData.ColumnEdge> colEdgeMap = new LinkedHashMap<>();

        Set<String> everSource = new LinkedHashSet<>();
        Set<String> everTarget = new LinkedHashSet<>();
        Set<String> everView = new LinkedHashSet<>();

        for (SqlLineageResult res : results) {
            if (res == null) {
                continue;
            }
            String opName = res.getOperatorType() != null ? res.getOperatorType().name() : OperatorType.SELECT.name();

            // 1. 注册表节点
            if (res.getTables() != null) {
                for (TableInfo t : res.getTables()) {
                    NodeAccumulator acc = getOrCreateNode(nodeMap, t);
                    if (t.getOperatorType() != null) {
                        acc.operatorTypes.add(t.getOperatorType().name());
                        if (t.getOperatorType() == OperatorType.SELECT) {
                            everSource.add(acc.id);
                        } else {
                            everTarget.add(acc.id);
                            if (t.getOperatorType() == OperatorType.CREATE_VIEW) {
                                everView.add(acc.id);
                            }
                        }
                    }
                }
            }

            // 2. 表级血缘边
            if (res.getTableLineage() != null) {
                TableInfo targetTable = res.getTableLineage().getTargetTable();
                String targetId;
                if (targetTable != null) {
                    NodeAccumulator targetAcc = getOrCreateNode(nodeMap, targetTable);
                    targetId = targetAcc.id;
                    everTarget.add(targetId);
                    if (targetTable.getOperatorType() == OperatorType.CREATE_VIEW) {
                        everView.add(targetId);
                    }
                } else if (res.getColumnLineages() != null && !res.getColumnLineages().isEmpty()) {
                    // 纯 SELECT 查询，目标表为虚拟 RESULT
                    TableInfo resultTable = new TableInfo(null, null, "RESULT", OperatorType.SELECT);
                    NodeAccumulator targetAcc = getOrCreateVirtualResultNode(nodeMap, resultTable);
                    targetId = targetAcc.id;
                    everTarget.add(targetId);
                } else {
                    targetId = null;
                }

                if (targetId != null && res.getTableLineage().getSourceTables() != null) {
                    for (TableInfo src : res.getTableLineage().getSourceTables()) {
                        NodeAccumulator srcAcc = getOrCreateNode(nodeMap, src);
                        everSource.add(srcAcc.id);
                        if (!srcAcc.id.equals(targetId)) {
                            String edgeKey = (srcAcc.id + "->" + targetId).toLowerCase(Locale.ROOT);
                            tableEdgeMap.putIfAbsent(edgeKey, GraphData.TableEdge.builder()
                                    .source(normalizeId(srcAcc.id))
                                    .target(normalizeId(targetId))
                                    .operatorType(opName)
                                    .build());
                        }
                    }
                }
            }

            // 3. 字段级血缘节点与边
            if (res.getColumnLineages() != null) {
                for (ColumnLineage cl : res.getColumnLineages()) {
                    if (cl.getTargetColumn() == null) {
                        continue;
                    }
                    ColumnInfo tgtCol = cl.getTargetColumn();
                    boolean isPureSelectResult = (res.getTableLineage() == null || res.getTableLineage().getTargetTable() == null)
                            && (tgtCol.getTableInfo() == null
                            || (tgtCol.getTableInfo().getCatalog() == null
                            && tgtCol.getTableInfo().getDatabase() == null
                            && "RESULT".equals(tgtCol.getTableInfo().getTable())));
                    TableInfo tgtTable = tgtCol.getTableInfo() != null
                            ? tgtCol.getTableInfo()
                            : new TableInfo(null, null, "RESULT", OperatorType.SELECT);
                    NodeAccumulator tgtAcc = isPureSelectResult
                            ? getOrCreateVirtualResultNode(nodeMap, tgtTable)
                            : getOrCreateNode(nodeMap, tgtTable);
                    String tgtColName = safeColName(tgtCol.getColumnName());
                    tgtAcc.ensureColumn(tgtColName);
                    everTarget.add(tgtAcc.id);

                    if (cl.getSourceColumns() != null) {
                        for (ColumnInfo srcCol : cl.getSourceColumns()) {
                            if (srcCol == null || srcCol.getTableInfo() == null) {
                                continue;
                            }
                            NodeAccumulator srcAcc = getOrCreateNode(nodeMap, srcCol.getTableInfo());
                            String srcColName = safeColName(srcCol.getColumnName());
                            GraphData.ColumnNode srcColNode = srcAcc.ensureColumn(srcColName);
                            GraphData.ColumnNode tgtColNode = tgtAcc.ensureColumn(tgtColName);
                            everSource.add(srcAcc.id);

                            String srcColId = srcColNode.getId();
                            String tgtColId = tgtColNode.getId();
                            String edgeKey = (srcColId + "->" + tgtColId).toLowerCase(Locale.ROOT);
                            colEdgeMap.putIfAbsent(edgeKey, GraphData.ColumnEdge.builder()
                                    .sourceTable(srcAcc.id)
                                    .sourceColumn(srcColNode.getName())
                                    .sourceId(srcColId)
                                    .targetTable(tgtAcc.id)
                                    .targetColumn(tgtColNode.getName())
                                    .targetId(tgtColId)
                                    .expression(cl.getExpression())
                                    .build());

                            if (!srcAcc.id.equals(tgtAcc.id)) {
                                String tEdgeKey = (srcAcc.id + "->" + tgtAcc.id).toLowerCase(Locale.ROOT);
                                tableEdgeMap.putIfAbsent(tEdgeKey, GraphData.TableEdge.builder()
                                        .source(normalizeId(srcAcc.id))
                                        .target(normalizeId(tgtAcc.id))
                                        .operatorType(opName)
                                        .build());
                            }
                        }
                    }
                }
            }

            // 4. 关联/过滤条件字段标注到对应表节点
            if (res.getConditionColumns() != null) {
                for (ConditionColumn cc : res.getConditionColumns()) {
                    String condType = cc.getConditionType() != null ? cc.getConditionType().name() : "CONDITION";
                    if (cc.getColumns() != null) {
                        for (ColumnInfo col : cc.getColumns()) {
                            if (col == null || col.getTableInfo() == null) {
                                continue;
                            }
                            NodeAccumulator acc = getOrCreateNode(nodeMap, col.getTableInfo());
                            String colName = safeColName(col.getColumnName());
                            acc.ensureColumn(colName).getConditionTypes().add(condType);
                        }
                    }
                }
            }
        }

        // 5. 计算拓扑层级（左 -> 右）
        Set<String> canonicalIds = new LinkedHashSet<>();
        for (NodeAccumulator acc : nodeMap.values()) {
            canonicalIds.add(acc.id);
        }
        Map<String, Integer> levels = computeLevels(canonicalIds, tableEdgeMap.values());

        List<GraphData.TableNode> nodes = new ArrayList<>(nodeMap.size());
        for (NodeAccumulator acc : nodeMap.values()) {
            String role;
            if (acc.virtualResult) {
                role = "RESULT";
            } else if (everView.contains(acc.id)) {
                role = "VIEW";
            } else if (everSource.contains(acc.id) && everTarget.contains(acc.id)) {
                role = "INTERMEDIATE";
            } else if (everTarget.contains(acc.id)) {
                role = "TARGET";
            } else {
                role = "SOURCE";
            }

            nodes.add(GraphData.TableNode.builder()
                    .id(acc.id)
                    .label(acc.label)
                    .catalog(acc.catalog)
                    .database(acc.database)
                    .table(acc.table)
                    .role(role)
                    .level(levels.getOrDefault(acc.id, 0))
                    .operatorTypes(acc.operatorTypes)
                    .columns(new ArrayList<>(acc.columns.values()))
                    .build());
        }

        return GraphData.builder()
                .nodes(nodes)
                .tableEdges(new ArrayList<>(tableEdgeMap.values()))
                .columnEdges(new ArrayList<>(colEdgeMap.values()))
                .build();
    }

    private static Map<String, Integer> computeLevels(
            Set<String> nodeIds, Iterable<GraphData.TableEdge> edges) {
        Map<String, Integer> levelMap = new LinkedHashMap<>();
        for (String id : nodeIds) {
            levelMap.put(id, 0);
        }
        int maxIterations = Math.max(1, nodeIds.size());
        for (int iter = 0; iter < maxIterations; iter++) {
            boolean changed = false;
            for (GraphData.TableEdge edge : edges) {
                if (edge.getSource().equals(edge.getTarget())) {
                    continue;
                }
                int srcLevel = levelMap.getOrDefault(edge.getSource(), 0);
                int tgtLevel = levelMap.getOrDefault(edge.getTarget(), 0);
                if (tgtLevel <= srcLevel) {
                    levelMap.put(edge.getTarget(), srcLevel + 1);
                    changed = true;
                }
            }
            if (!changed) {
                break;
            }
        }
        return levelMap;
    }

    private static NodeAccumulator getOrCreateNode(Map<String, NodeAccumulator> map, TableInfo tableInfo) {
        String id = tableInfo.getFullTableName();
        String key = id.toLowerCase(Locale.ROOT);
        return map.computeIfAbsent(key, k -> new NodeAccumulator(
                key, id, tableInfo.getCatalog(), tableInfo.getDatabase(), tableInfo.getTable(), false));
    }

    private static NodeAccumulator getOrCreateVirtualResultNode(Map<String, NodeAccumulator> map, TableInfo tableInfo) {
        String key = "__virtual_result__";
        return map.computeIfAbsent(key, k -> new NodeAccumulator(
                "result", "RESULT", null, null, "RESULT", true));
    }

    private static String normalizeId(String id) {
        return id == null ? null : id.toLowerCase(Locale.ROOT);
    }

    private static String safeColName(String name) {
        return (name == null || name.trim().isEmpty()) ? "*" : name.trim();
    }

    private static final class NodeAccumulator {
        final String id;
        final String label;
        final String catalog;
        final String database;
        final String table;
        final boolean virtualResult;
        final Set<String> operatorTypes = new LinkedHashSet<>();
        final Map<String, GraphData.ColumnNode> columns = new LinkedHashMap<>();

        NodeAccumulator(String id, String label, String catalog, String database, String table, boolean virtualResult) {
            this.id = id;
            this.label = label;
            this.catalog = catalog;
            this.database = database;
            this.table = table;
            this.virtualResult = virtualResult;
        }

        GraphData.ColumnNode ensureColumn(String colName) {
            String key = colName.toLowerCase(Locale.ROOT);
            return columns.computeIfAbsent(key, k -> GraphData.ColumnNode.builder()
                    .id(id + "." + key)
                    .name(colName)
                    .build());
        }
    }
}
