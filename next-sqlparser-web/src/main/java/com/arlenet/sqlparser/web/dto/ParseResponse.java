package com.arlenet.sqlparser.web.dto;

import com.arlenet.sqlparser.data.SqlLineageResult;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.util.ArrayList;
import java.util.List;

/**
 * SQL 解析响应 DTO
 */
@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class ParseResponse {
    private boolean success;
    private String engine;
    private long elapsedMs;
    private String errorMessage;
    private Integer errorLine;
    private Integer errorColumn;
    @Builder.Default
    private List<StatementResultDto> statements = new ArrayList<>();
    private GraphData mergedGraph;

    @Data
    @Builder
    @NoArgsConstructor
    @AllArgsConstructor
    public static class StatementResultDto {
        private int index;
        private String sql;
        private String operatorType;
        private SqlLineageResult lineage;
        private GraphData graph;
    }
}
