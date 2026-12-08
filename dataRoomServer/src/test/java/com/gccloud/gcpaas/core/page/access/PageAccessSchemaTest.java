package com.gccloud.gcpaas.core.page.access;

import org.junit.jupiter.api.Test;
import org.springframework.core.io.FileSystemResource;
import org.springframework.jdbc.datasource.init.ResourceDatabasePopulator;

import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.List;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;

class PageAccessSchemaTest {

    @Test
    void h2InitializationIsAdditiveAndPreservesExistingPageUserAndGrantRows() throws Exception {
        try (Connection connection = connection()) {
            populate(connection);
            try (Statement statement = connection.createStatement()) {
                statement.executeUpdate("INSERT INTO dr_page (id, code, name, create_user) "
                        + "VALUES ('existing-page', 'legacy-page', 'Legacy page', 'old-account')");
                statement.executeUpdate("INSERT INTO dr_user (id, account, username, password, role) "
                        + "VALUES ('existing-user', 'legacy-user', 'Legacy user', 'unused-test-value', 'sharer')");
                try (ResultSet rows = statement.executeQuery("SELECT COUNT(*) FROM dr_page_acl")) {
                    assertTrue(rows.next());
                    assertEquals(0, rows.getInt(1), "Old pages must not receive implicit grants");
                }
                statement.executeUpdate("INSERT INTO dr_page_acl (id, page_code, subject_type, subject_id, can_view) "
                        + "VALUES ('existing-grant', 'legacy-page', 'USER', 'existing-user', TRUE)");
            }
            populate(connection);
            try (Statement statement = connection.createStatement()) {
                try (ResultSet rows = statement.executeQuery("SELECT code, create_user FROM dr_page WHERE id = 'existing-page'")) {
                    assertTrue(rows.next());
                    assertEquals("legacy-page", rows.getString(1));
                    assertEquals("old-account", rows.getString(2));
                }
                try (ResultSet rows = statement.executeQuery("SELECT role FROM dr_user WHERE id = 'existing-user'")) {
                    assertTrue(rows.next());
                    assertEquals("sharer", rows.getString(1));
                }
                try (ResultSet rows = statement.executeQuery("SELECT can_view, can_edit, can_publish, can_delete, can_share "
                        + "FROM dr_page_acl WHERE id = 'existing-grant'")) {
                    assertTrue(rows.next());
                    assertTrue(rows.getBoolean(1));
                    for (int index = 2; index <= 5; index++) assertFalse(rows.getBoolean(index));
                    assertFalse(rows.next());
                }
            }
        }
    }

    @Test
    void schemaEnforcesUniqueSubjectsAndValidSubjectTypes() throws Exception {
        try (Connection connection = connection()) {
            populate(connection);
            try (Statement statement = connection.createStatement()) {
                statement.executeUpdate("INSERT INTO dr_page_acl (id, page_code, subject_type, subject_id) "
                        + "VALUES ('grant-1', 'page-1', 'ROLE', 'sharer')");
                assertThrows(SQLException.class, () -> statement.executeUpdate(
                        "INSERT INTO dr_page_acl (id, page_code, subject_type, subject_id) "
                                + "VALUES ('grant-2', 'page-1', 'ROLE', 'sharer')"));
                assertThrows(SQLException.class, () -> statement.executeUpdate(
                        "INSERT INTO dr_page_acl (id, page_code, subject_type, subject_id) "
                                + "VALUES ('grant-3', 'page-1', 'ACCOUNT', 'sharer')"));
                // A user ID and a role code remain distinct subjects even if their strings match.
                assertDoesNotThrow(() -> statement.executeUpdate(
                        "INSERT INTO dr_page_acl (id, page_code, subject_type, subject_id) "
                                + "VALUES ('grant-4', 'page-1', 'USER', 'sharer')"));
            }
        }
    }

    @Test
    void mysqlAndPostgresUpgradeScriptsOnlyAddAclTable() throws Exception {
        for (String database : List.of("mysql", "pg")) {
            String file = "dataroom_page_acl." + database + ".upgrade.sql";
            String sql = Files.readString(resolve("../doc/sql/" + file, "doc/sql/" + file));
            assertTrue(sql.contains("CREATE TABLE IF NOT EXISTS dr_page_acl"));
            assertTrue(sql.contains("UNIQUE (page_code, subject_type, subject_id)"));
            String statements = sql.lines().filter(line -> !line.stripLeading().startsWith("--"))
                    .reduce("", (left, right) -> left + "\n" + right);
            for (String statement : statements.split(";")) {
                if (statement.isBlank()) continue;
                assertTrue(statement.strip().matches("(?is)CREATE\\s+(?:"
                                + "TABLE\\s+IF\\s+NOT\\s+EXISTS\\s+dr_page_acl\\b"
                                + "|INDEX\\s+IF\\s+NOT\\s+EXISTS\\s+idx_page_acl_subject\\b).*"),
                        "ACL upgrade must only create the ACL table and its subject index");
            }
            String all = Files.readString(resolve("../doc/sql/dataroom_" + database + ".all.sql",
                    "doc/sql/dataroom_" + database + ".all.sql"));
            assertTrue(all.contains("CREATE TABLE IF NOT EXISTS dr_page_acl"));
        }
    }

    private Connection connection() throws Exception {
        Class.forName("org.h2.Driver");
        return DriverManager.getConnection("jdbc:h2:mem:acl_schema_" + UUID.randomUUID()
                + ";CASE_INSENSITIVE_IDENTIFIERS=TRUE");
    }

    private void populate(Connection connection) {
        new ResourceDatabasePopulator(new FileSystemResource(resolve(
                "src/main/resources/h2/dataroom_h2.all.sql",
                "dataRoomServer/src/main/resources/h2/dataroom_h2.all.sql"))).populate(connection);
    }

    private Path resolve(String... candidates) {
        for (String candidate : candidates) {
            if (Files.exists(Path.of(candidate))) return Path.of(candidate);
        }
        throw new IllegalStateException("Schema not found: " + String.join(", ", candidates));
    }
}
