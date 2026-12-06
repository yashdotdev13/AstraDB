package io.astradb.node;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.file.Path;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.boot.builder.SpringApplicationBuilder;
import org.springframework.context.ConfigurableApplicationContext;

class SqlPersistenceIntegrationTests {

  private final ObjectMapper objectMapper = new ObjectMapper();
  private final HttpClient httpClient = HttpClient.newHttpClient();

  @TempDir Path tempDir;

  @Test
  void shouldPreserveSqlDataAfterNodeRestart() throws Exception {
    ConfigurableApplicationContext firstNode = startNode();

    try {
      int port = getPort(firstNode);

      JsonNode insertResult =
          executeSql(port, "INSERT INTO users (id, name, age) VALUES (1, 'Yash', 21)");

      assertEquals("INSERT", insertResult.path("statementType").asText());
      assertEquals(1, insertResult.path("affectedRows").asInt());

      JsonNode firstSelect = executeSql(port, "SELECT * FROM users");
      assertUserRow(firstSelect);
    } finally {
      firstNode.close();
    }

    // Start a fresh application context using the same persistent storage.
    ConfigurableApplicationContext restartedNode = startNode();

    try {
      int port = getPort(restartedNode);

      JsonNode secondSelect = executeSql(port, "SELECT * FROM users");
      assertUserRow(secondSelect);
    } finally {
      restartedNode.close();
    }
  }

  private ConfigurableApplicationContext startNode() {
    return new SpringApplicationBuilder(AstraNodeApplication.class)
        .run(
            "--server.port=0",
            "--astra.sql.storage.database-path=" + tempDir.resolve("sql-db"),
            "--astra.sql.storage.wal-path=" + tempDir.resolve("sql-wal/astra.wal"),
            "--astra.raft.storage-path=" + tempDir.resolve("raft"),
            "--astra.raft.snapshot-storage-path=" + tempDir.resolve("raft-snapshots"));
  }

  private int getPort(ConfigurableApplicationContext context) {
    Integer port = context.getEnvironment().getProperty("local.server.port", Integer.class);
    assertNotNull(port, "Spring Boot did not expose the local server port");
    return port;
  }

  private JsonNode executeSql(int port, String sql) throws Exception {
    String requestBody = objectMapper.writeValueAsString(Map.of("sql", sql));

    HttpRequest request =
        HttpRequest.newBuilder()
            .uri(URI.create("http://localhost:" + port + "/api/v1/sql/execute"))
            .header("Content-Type", "application/json")
            .POST(HttpRequest.BodyPublishers.ofString(requestBody))
            .build();

    HttpResponse<String> response = httpClient.send(request, HttpResponse.BodyHandlers.ofString());

    assertEquals(200, response.statusCode(), response.body());

    return objectMapper.readTree(response.body());
  }

  @Test
  void shouldExecuteMultipleDmlStatementsAndPreserveResultsAfterRestart() throws Exception {
    ConfigurableApplicationContext firstNode = startNode();

    try {
      int port = getPort(firstNode);

      JsonNode firstInsert =
          executeSql(port, "INSERT INTO users (id, name, age) VALUES (1, 'Yash', 21)");
      JsonNode secondInsert =
          executeSql(port, "INSERT INTO users (id, name, age) VALUES (2, 'Asha', 24)");
      JsonNode thirdInsert =
          executeSql(port, "INSERT INTO users (id, name, age) VALUES (3, 'Rahul', 26)");

      assertEquals(1, firstInsert.path("affectedRows").asInt());
      assertEquals(1, secondInsert.path("affectedRows").asInt());
      assertEquals(1, thirdInsert.path("affectedRows").asInt());

      JsonNode updateResult = executeSql(port, "UPDATE users SET age = 22 WHERE id = 1");

      assertEquals("UPDATE", updateResult.path("statementType").asText());
      assertEquals(1, updateResult.path("affectedRows").asInt());

      JsonNode deleteResult = executeSql(port, "DELETE FROM users WHERE id = 2");

      assertEquals("DELETE", deleteResult.path("statementType").asText());
      assertEquals(1, deleteResult.path("affectedRows").asInt());

      assertFinalUsers(executeSql(port, "SELECT * FROM users"));
    } finally {
      firstNode.close();
    }

    ConfigurableApplicationContext restartedNode = startNode();

    try {
      int port = getPort(restartedNode);

      assertFinalUsers(executeSql(port, "SELECT * FROM users"));
    } finally {
      restartedNode.close();
    }
  }

  private void assertFinalUsers(JsonNode result) {
    JsonNode rows = result.path("rows");

    assertEquals(2, rows.size());

    boolean foundYash = false;
    boolean foundRahul = false;

    for (JsonNode row : rows) {
      JsonNode values = row.path("values");
      int id = values.get(0).asInt();

      if (id == 1) {
        assertEquals("Yash", values.get(1).asText());
        assertEquals(22, values.get(2).asInt());
        foundYash = true;
      } else if (id == 3) {
        assertEquals("Rahul", values.get(1).asText());
        assertEquals(26, values.get(2).asInt());
        foundRahul = true;
      } else {
        throw new AssertionError("Unexpected user ID: " + id);
      }
    }

    assertEquals(true, foundYash, "Updated Yash row should exist");
    assertEquals(true, foundRahul, "Rahul row should exist");
  }

  private void assertUserRow(JsonNode result) {
    JsonNode rows = result.path("rows");

    assertEquals(1, rows.size());

    JsonNode values = rows.get(0).path("values");

    assertEquals(3, values.size());
    assertEquals(1, values.get(0).asInt());
    assertEquals("Yash", values.get(1).asText());
    assertEquals(21, values.get(2).asInt());
  }
}
