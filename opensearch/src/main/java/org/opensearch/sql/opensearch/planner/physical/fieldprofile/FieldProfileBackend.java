/*
 * Copyright OpenSearch Contributors
 * SPDX-License-Identifier: Apache-2.0
 */

package org.opensearch.sql.opensearch.planner.physical.fieldprofile;

import java.util.List;
import java.util.Map;
import org.opensearch.sql.expression.Expression;
import org.opensearch.sql.expression.LiteralExpression;
import org.opensearch.sql.opensearch.client.OpenSearchClient;
import org.opensearch.sql.opensearch.request.OpenSearchRequest;

/**
 * Backend interface for executing field profile queries.
 *
 * <p>Supports multiple execution strategies:
 * - Aggregation Backend: Uses standard OpenSearch aggregations (always available)
 * - Plugin Backend: Uses opensearch-field-profiles plugin for faster execution (requires plugin)
 */
public interface FieldProfileBackend {

  /**
   * Check if this backend is available for the given index.
   *
   * @param client        OpenSearch client
   * @param indexName     Index pattern
   * @return true if backend is available and can be used
   */
  boolean isAvailable(OpenSearchClient client, OpenSearchRequest.IndexName indexName);

  /**
   * Execute field profiling and return results.
   *
   * @param client        OpenSearch client
   * @param indexName     Index pattern
   * @param fields        Fields to profile (field references)
   * @param options       Profiling options (top, percentiles, max_fields, sample)
   * @return              List of field profile results (one per field)
   */
  List<FieldProfileResult> execute(
      OpenSearchClient client,
      OpenSearchRequest.IndexName indexName,
      List<Expression> fields,
      Map<String, LiteralExpression> options);

  /**
   * Get backend name for logging and debugging.
   *
   * @return backend name
   */
  String getName();
}
