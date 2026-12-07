package com.arlenet.sqlparser.exception;

/**
 * 元数据加载或解析异常
 */
public class MetadataException extends RuntimeException {

    public MetadataException(String message) {
        super(message);
    }

    public MetadataException(String message, Throwable cause) {
        super(message, cause);
    }
}
