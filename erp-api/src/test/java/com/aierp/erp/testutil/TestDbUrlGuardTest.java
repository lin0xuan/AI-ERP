package com.aierp.erp.testutil;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class TestDbUrlGuardTest {
    @Test void rejectsLocal3306EvenForTestDatabase() {
        var e = assertThrows(IllegalStateException.class,
                () -> TestDbUrlGuard.requireIsolated("jdbc:mysql://127.0.0.1:3306/operations_test?useSSL=false", "operations_test"));
        assertTrue(e.getMessage().contains("3306"), e.getMessage());
    }

    @Test void rejectsBusinessDatabaseName() {
        assertThrows(IllegalStateException.class,
                () -> TestDbUrlGuard.requireIsolated("jdbc:mysql://127.0.0.1:23316/qihang-erp?useSSL=false", "operations_test"));
    }

    @Test void rejectsRemoteHost() {
        assertThrows(IllegalStateException.class,
                () -> TestDbUrlGuard.requireIsolated("jdbc:mysql://10.0.0.8:23316/operations_test", "operations_test"));
    }

    @Test void acceptsLocalIsolatedPortAndDatabase() {
        assertDoesNotThrow(() -> TestDbUrlGuard.requireIsolated("jdbc:mysql://127.0.0.1:23316/operations_test?useSSL=false", "operations_test"));
        assertDoesNotThrow(() -> TestDbUrlGuard.requireIsolated("jdbc:mysql://localhost:23316/datacenter_test", "datacenter_test"));
        assertDoesNotThrow(() -> TestDbUrlGuard.requireIsolated(null, "operations_test"));
    }
}