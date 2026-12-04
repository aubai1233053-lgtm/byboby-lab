package com.bybobylab.database;

import java.util.List;

/**
 * One schema step of one module. Versions are per module and applied in ascending order exactly once;
 * the applied steps are recorded in the {@code schema_migrations} table.
 */
public record Migration(String module, int version, String description, List<String> statements) {
    public Migration(String module, int version, String description, String... statements) {
        this(module, version, description, List.of(statements));
    }
}
