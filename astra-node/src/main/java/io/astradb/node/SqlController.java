package io.astradb.node;

import io.astradb.node.service.SqlExecutionService;
import io.astradb.queryexecutor.model.SqlExecutionResult;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import org.springframework.http.MediaType;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/** REST API for SQL statement execution. */
@RestController
@RequestMapping("/api/v1/sql")
public class SqlController {

  private final SqlExecutionService sqlExecutionService;

  public SqlController(SqlExecutionService sqlExecutionService) {
    this.sqlExecutionService = sqlExecutionService;
  }

  @PostMapping(
      value = "/execute",
      consumes = MediaType.APPLICATION_JSON_VALUE,
      produces = MediaType.APPLICATION_JSON_VALUE)
  public SqlExecutionResult execute(@Valid @RequestBody SqlRequest request) {
    return sqlExecutionService.execute(request.sql());
  }

  public record SqlRequest(@NotBlank String sql) {}
}
