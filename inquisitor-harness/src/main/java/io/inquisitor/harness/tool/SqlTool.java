/*
 * Copyright 2026 the original author or authors.
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 *      https://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 */

package io.inquisitor.harness.tool;

import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.Map;

import javax.sql.DataSource;

import io.inquisitor.harness.logging.SqlLogger;
import io.inquisitor.harness.logging.plain.PlainSqlLogger;
import lombok.val;
import org.jspecify.annotations.Nullable;
import org.springframework.ai.tool.annotation.Tool;
import org.springframework.ai.tool.annotation.ToolParam;
import org.springframework.dao.DataAccessException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.StatementCallback;

/**
 * Tool that lets the LLM run SQL (read <em>and</em> write) against a registered
 * datasource — typically to set up or verify state around the API calls it makes.
 *
 * <p>A statement producing a result set (SELECT, etc.) is returned as rows; any
 * other statement returns the affected row count. SQL errors are returned as a
 * readable string rather than thrown. A missing {@code sql} or an unknown
 * {@code datasource} is returned as a {@linkplain ToolErrors tool error} before
 * anything is executed.
 */
public class SqlTool {

    private static final String DEFAULT_DATASOURCE = "default";

    private final DataSourceRegistry registry;
    private final SqlLogger logger;

    public SqlTool(DataSourceRegistry registry) {
        this(registry, new PlainSqlLogger());
    }

    public SqlTool(DataSourceRegistry registry, SqlLogger logger) {
        this.registry = registry;
        this.logger = logger;
    }

    @Tool(description = "Execute a SQL statement against a datasource. A query (SELECT) returns its rows; "
            + "an INSERT/UPDATE/DELETE/DDL statement returns the number of affected rows. "
            + "Use this to set up or verify database state.")
    public String sqlQuery(
            @ToolParam(required = false,
                    description = "datasource name; omit when there is only one (the application's database)")
            @Nullable String datasource,
            @ToolParam(description = "the SQL statement to execute") String sql) {

        // Spring AI binds an argument the model left out as null, whatever the schema says.
        val notExecuted = "The statement was not executed.";
        if (ToolErrors.isMissing(sql)) {
            val error = ToolErrors.rejected("the sql argument is missing", notExecuted,
                    "Call sqlQuery again with sql set to the statement to execute.");
            logger.statementFailed(new SqlLogger.Request(displayDatasourceName(datasource), "?"), error);
            return error;
        }
        final DataSource dataSource;
        try {
            dataSource = registry.resolve(datasource);
        } catch (IllegalArgumentException | IllegalStateException e) {
            val error = ToolErrors.rejected(
                    ToolErrors.withoutPeriod(e.getMessage(), "the datasource could not be resolved"),
                    notExecuted,
                    "Call sqlQuery again with datasource set to one of " + registry.names()
                            + ", or omit it when there is only one.");
            logger.statementFailed(new SqlLogger.Request(displayDatasourceName(datasource), sql), error);
            return error;
        }
        try {
            return execute(dataSource, datasource, sql);
        } catch (RuntimeException e) {
            val error = ToolErrors.unexpected("sqlQuery", e);
            logger.statementFailed(new SqlLogger.Request(displayDatasourceName(datasource), sql), error);
            return error;
        }
    }

    private String execute(DataSource dataSource, @Nullable String datasource, String sql) {
        val request = new SqlLogger.Request(displayDatasourceName(datasource), sql);
        logger.statementStarted(request);
        val jdbcTemplate = new JdbcTemplate(dataSource);
        try {
            val result = jdbcTemplate.execute((StatementCallback<String>) statement -> {
                if (statement.execute(sql)) {
                    try (val resultSet = statement.getResultSet()) {
                        return formatRows(resultSet);
                    }
                }
                return "Updated " + statement.getUpdateCount() + " row(s).";
            });
            logger.statementCompleted(request, new SqlLogger.Response(result));
            return result;
        } catch (DataAccessException e) {
            val error = "SQL error: " + e.getMostSpecificCause().getMessage();
            logger.statementFailed(request, error);
            return error;
        }
    }

    private static String displayDatasourceName(@Nullable String datasource) {
        return datasource == null || datasource.isBlank()
                ? DEFAULT_DATASOURCE
                : datasource.strip();
    }

    private static String formatRows(@Nullable ResultSet resultSet) throws SQLException {
        if (resultSet == null) {
            return "0 row(s): []";
        }
        val metaData = resultSet.getMetaData();
        val columnCount = metaData.getColumnCount();
        val rows = new ArrayList<Map<String, Object>>();
        while (resultSet.next()) {
            val row = new LinkedHashMap<String, Object>();
            for (int column = 1; column <= columnCount; column++) {
                row.put(metaData.getColumnLabel(column), resultSet.getObject(column));
            }
            rows.add(row);
        }
        return rows.size() + " row(s): " + rows;
    }
}
