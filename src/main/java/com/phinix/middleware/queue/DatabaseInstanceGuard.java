package com.phinix.middleware.queue;

import com.phinix.middleware.shared.Hashing;
import jakarta.annotation.PreDestroy;
import org.springframework.boot.sql.init.dependency.DependsOnDatabaseInitialization;
import org.springframework.stereotype.Component;

import javax.sql.DataSource;
import java.sql.Connection;
import java.sql.SQLException;

/** Preserve the original single-instance guarantee when moving from a file DB to MySQL. */
@Component
@DependsOnDatabaseInitialization
public class DatabaseInstanceGuard {
    private final Connection lockConnection;
    private final String lockName;

    public DatabaseInstanceGuard(DataSource source) throws SQLException {
        Connection connection = source.getConnection();
        if (!"MySQL".equalsIgnoreCase(connection.getMetaData().getDatabaseProductName())) {
            connection.close();
            lockConnection = null;
            lockName = null;
            return;
        }
        String name = "phinix:" + Hashing.sha256(connection.getCatalog()).substring(0, 48);
        try (var statement = connection.prepareStatement("SELECT GET_LOCK(?, 0)")) {
            statement.setString(1, name);
            try (var result = statement.executeQuery()) {
                if (!result.next() || result.getInt(1) != 1)
                    throw new IllegalStateException("Another middleware instance already owns this MySQL database");
            }
        } catch (SQLException | RuntimeException failure) {
            connection.close();
            throw failure;
        }
        lockConnection = connection;
        lockName = name;
    }

    public synchronized void assertOwned() {
        if (lockConnection == null) return;
        try (var statement = lockConnection.prepareStatement("SELECT IS_USED_LOCK(?) = CONNECTION_ID()")) {
            statement.setString(1, lockName);
            try (var result = statement.executeQuery()) {
                if (!result.next() || result.getInt(1) != 1)
                    throw new IllegalStateException("MySQL instance lock was lost; restart the middleware");
            }
        } catch (SQLException failure) {
            throw new IllegalStateException("MySQL instance lock connection failed; restart the middleware", failure);
        }
    }

    public boolean healthy() {
        try { assertOwned(); return true; }
        catch (IllegalStateException unavailable) { return false; }
    }

    @PreDestroy
    public synchronized void close() throws SQLException {
        if (lockConnection == null || lockConnection.isClosed()) return;
        try (var statement = lockConnection.prepareStatement("SELECT RELEASE_LOCK(?)")) {
            statement.setString(1, lockName);
            statement.execute();
        } finally { lockConnection.close(); }
    }
}
