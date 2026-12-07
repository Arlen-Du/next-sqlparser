package com.arlenet.sqlparser.metadata;

import javax.sql.DataSource;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.SQLException;
import java.util.Objects;
import java.util.Properties;

/**
 * JDBC 连接提供者函数式接口，解耦 DataSource 与 DriverManager
 */
@FunctionalInterface
public interface ConnectionSupplier {

    /**
     * 获取一个可用的数据库连接（调用方负责在使用完毕后 close）
     *
     * @return JDBC Connection
     * @throws SQLException 连接获取失败时抛出
     */
    Connection getConnection() throws SQLException;

    static ConnectionSupplier of(DataSource dataSource) {
        Objects.requireNonNull(dataSource, "dataSource must not be null");
        return dataSource::getConnection;
    }

    static ConnectionSupplier of(String url, String username, String password) {
        Objects.requireNonNull(url, "jdbc url must not be null");
        return () -> {
            if ((username == null || username.isEmpty()) && (password == null || password.isEmpty())) {
                return DriverManager.getConnection(url);
            }
            return DriverManager.getConnection(url, username, password);
        };
    }

    static ConnectionSupplier of(String url, Properties properties) {
        Objects.requireNonNull(url, "jdbc url must not be null");
        return () -> properties == null
                ? DriverManager.getConnection(url)
                : DriverManager.getConnection(url, properties);
    }
}
