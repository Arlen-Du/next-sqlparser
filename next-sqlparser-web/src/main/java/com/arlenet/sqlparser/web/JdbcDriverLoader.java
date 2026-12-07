package com.arlenet.sqlparser.web;

import java.io.File;
import java.net.URL;
import java.net.URLClassLoader;
import java.sql.Connection;
import java.sql.Driver;
import java.sql.DriverManager;
import java.sql.DriverPropertyInfo;
import java.sql.SQLException;
import java.sql.SQLFeatureNotSupportedException;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Properties;
import java.util.ServiceLoader;
import java.util.Set;
import java.util.logging.Logger;

/**
 * JDBC 驱动动态加载器
 * <p>
 * 支持从外部目录（默认 ./drivers 或通过 --driver-dir 指定）动态加载第三方 JDBC 驱动 Jar，
 * 并兼容 Huawei DWS (jdbc:gaussdb:// / jdbc:dws://) 自动回退内置 PostgreSQL 协议驱动。
 */
public final class JdbcDriverLoader {

    private static final Set<String> LOADED_DIRS = Collections.synchronizedSet(new HashSet<>());
    private static final Set<String> REGISTERED_DRIVER_CLASSES = Collections.synchronizedSet(new HashSet<>());
    private static volatile URLClassLoader externalClassLoader;

    private JdbcDriverLoader() {
    }

    /**
     * 扫描指定目录下的全部 .jar 文件并注册其中的 java.sql.Driver
     *
     * @param dirPath 驱动目录路径
     * @return 新注册的驱动类名列表
     */
    public static synchronized List<String> loadDriversFromDirectory(String dirPath) {
        if (dirPath == null || dirPath.trim().isEmpty()) {
            return Collections.emptyList();
        }
        File dir = new File(dirPath.trim());
        if (!dir.exists() || !dir.isDirectory()) {
            return Collections.emptyList();
        }
        String absPath = dir.getAbsolutePath();
        if (!LOADED_DIRS.add(absPath)) {
            return Collections.emptyList();
        }

        File[] jars = dir.listFiles((d, name) -> name.toLowerCase(Locale.ROOT).endsWith(".jar"));
        if (jars == null || jars.length == 0) {
            return Collections.emptyList();
        }

        List<URL> urls = new ArrayList<>(jars.length);
        for (File jar : jars) {
            try {
                urls.add(jar.toURI().toURL());
            } catch (Exception ignored) {
            }
        }
        if (urls.isEmpty()) {
            return Collections.emptyList();
        }

        ClassLoader parent = externalClassLoader != null
                ? externalClassLoader
                : JdbcDriverLoader.class.getClassLoader();
        URLClassLoader loader = new URLClassLoader(urls.toArray(new URL[0]), parent);
        externalClassLoader = loader;

        List<String> newlyRegistered = new ArrayList<>();
        ServiceLoader<Driver> serviceLoader = ServiceLoader.load(Driver.class, loader);
        for (Driver driver : serviceLoader) {
            String clsName = driver.getClass().getName();
            if (REGISTERED_DRIVER_CLASSES.add(clsName)) {
                try {
                    DriverManager.registerDriver(new DriverShim(driver));
                    newlyRegistered.add(clsName);
                } catch (SQLException ignored) {
                }
            }
        }
        return newlyRegistered;
    }

    /**
     * 按类名显式加载并注册 JDBC 驱动（同时检索当前类加载器与外部驱动类加载器）
     */
    public static void ensureDriverLoaded(String driverClassName) throws SQLException {
        if (driverClassName == null || driverClassName.trim().isEmpty()) {
            return;
        }
        String trimmed = driverClassName.trim();
        try {
            Class.forName(trimmed);
            return;
        } catch (ClassNotFoundException ignored) {
        }

        URLClassLoader ext = externalClassLoader;
        if (ext != null) {
            try {
                Class<?> clazz = Class.forName(trimmed, true, ext);
                if (Driver.class.isAssignableFrom(clazz) && REGISTERED_DRIVER_CLASSES.add(trimmed)) {
                    Driver driver = (Driver) clazz.getDeclaredConstructor().newInstance();
                    DriverManager.registerDriver(new DriverShim(driver));
                }
                return;
            } catch (Exception e) {
                throw new SQLException("加载外部 JDBC 驱动类失败: " + trimmed + " (" + e.getMessage() + ")", e);
            }
        }
        throw new SQLException("未找到指定的 JDBC 驱动类: " + trimmed + "，请将对应驱动 Jar 放入 ./drivers 目录");
    }

    /**
     * 解析实际可用的 JDBC URL（若输入为 jdbc:gaussdb:// 或 jdbc:dws:// 且未安装官方驱动，自动兼容回退为 jdbc:postgresql://）
     */
    public static String resolveCompatibleJdbcUrl(String rawUrl) {
        if (rawUrl == null) {
            return null;
        }
        String url = rawUrl.trim();
        String lower = url.toLowerCase(Locale.ROOT);
        if (lower.startsWith("jdbc:gaussdb://") || lower.startsWith("jdbc:opengauss://") || lower.startsWith("jdbc:dws://")) {
            try {
                DriverManager.getDriver(url);
                return url;
            } catch (SQLException ignored) {
                int schemeEnd = url.indexOf("://");
                if (schemeEnd > 0) {
                    return "jdbc:postgresql" + url.substring(schemeEnd);
                }
            }
        }
        return url;
    }

    /**
     * 代理包装外部 ClassLoader 加载的 Driver，绕过 DriverManager 的调用者类加载器可见性限制
     */
    private static final class DriverShim implements Driver {
        private final Driver delegate;

        DriverShim(Driver delegate) {
            this.delegate = delegate;
        }

        @Override
        public Connection connect(String url, Properties info) throws SQLException {
            return delegate.connect(url, info);
        }

        @Override
        public boolean acceptsURL(String url) throws SQLException {
            return delegate.acceptsURL(url);
        }

        @Override
        public DriverPropertyInfo[] getPropertyInfo(String url, Properties info) throws SQLException {
            return delegate.getPropertyInfo(url, info);
        }

        @Override
        public int getMajorVersion() {
            return delegate.getMajorVersion();
        }

        @Override
        public int getMinorVersion() {
            return delegate.getMinorVersion();
        }

        @Override
        public boolean jdbcCompliant() {
            return delegate.jdbcCompliant();
        }

        @Override
        public Logger getParentLogger() throws SQLFeatureNotSupportedException {
            return delegate.getParentLogger();
        }
    }
}
