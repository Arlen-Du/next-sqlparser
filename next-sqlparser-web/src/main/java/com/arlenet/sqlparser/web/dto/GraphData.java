package com.arlenet.sqlparser.web.dto;

import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;

/**
 * 前端血缘拓扑图数据结构（支持表级与字段级视图）
 */
@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class GraphData {
    @Builder.Default
    private List<TableNode> nodes = new ArrayList<>();
    @Builder.Default
    private List<TableEdge> tableEdges = new ArrayList<>();
    @Builder.Default
    private List<ColumnEdge> columnEdges = new ArrayList<>();

    @Data
    @Builder
    @NoArgsConstructor
    @AllArgsConstructor
    public static class TableNode {
        private String id;
        private String label;
        private String catalog;
        private String database;
        private String table;
        /**
         * SOURCE / INTERMEDIATE / TARGET / VIEW / RESULT
         */
        private String role;
        private int level;
        @Builder.Default
        private Set<String> operatorTypes = new LinkedHashSet<>();
        @Builder.Default
        private List<ColumnNode> columns = new ArrayList<>();
    }

    @Data
    @Builder
    @NoArgsConstructor
    @AllArgsConstructor
    public static class ColumnNode {
        private String id;
        private String name;
        @Builder.Default
        private Set<String> conditionTypes = new LinkedHashSet<>();
    }

    @Data
    @Builder
    @NoArgsConstructor
    @AllArgsConstructor
    public static class TableEdge {
        private String source;
        private String target;
        private String operatorType;
    }

    @Data
    @Builder
    @NoArgsConstructor
    @AllArgsConstructor
    public static class ColumnEdge {
        private String sourceTable;
        private String sourceColumn;
        private String sourceId;
        private String targetTable;
        private String targetColumn;
        private String targetId;
        private String expression;
    }
}
