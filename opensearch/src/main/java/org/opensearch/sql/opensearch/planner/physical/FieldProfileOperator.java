/*
 * Copyright OpenSearch Contributors
 * SPDX-License-Identifier: Apache-2.0
 */

package org.opensearch.sql.opensearch.planner.physical;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import lombok.EqualsAndHashCode;
import lombok.Getter;
import lombok.ToString;
import org.opensearch.sql.data.model.ExprTupleValue;
import org.opensearch.sql.data.model.ExprValue;
import org.opensearch.sql.data.model.ExprValueUtils;
import org.opensearch.sql.expression.Expression;
import org.opensearch.sql.expression.LiteralExpression;
import org.opensearch.sql.opensearch.client.OpenSearchClient;
import org.opensearch.sql.opensearch.planner.physical.fieldprofile.AggregationFieldProfileBackend;
import org.opensearch.sql.opensearch.planner.physical.fieldprofile.FieldProfileBackend;
import org.opensearch.sql.opensearch.planner.physical.fieldprofile.FieldProfileResult;
import org.opensearch.sql.opensearch.planner.physical.fieldprofile.PluginFieldProfileBackend;
import org.opensearch.sql.opensearch.request.OpenSearchRequest;
import org.opensearch.sql.planner.physical.PhysicalPlan;
import org.opensearch.sql.planner.physical.PhysicalPlanNodeVisitor;

/**
 * Field Profile Physical Operator.
 *
 * <p>Executes field profiling using a dual-backend strategy:
 * - Plugin Backend: Uses opensearch-field-profiles plugin for 4.2x faster execution (if available)
 * - Aggregation Backend: Uses standard OpenSearch aggregations (always available fallback)
 *
 * <p>Backend selection is automatic based on plugin availability and dataset size.
 * This operator returns one row per field with all computed statistics.
 */
@ToString
@EqualsAndHashCode(callSuper = false)
public class FieldProfileOperator extends PhysicalPlan {

  @Getter private final PhysicalPlan input;
  @Getter private final List<Expression> fields;
  @Getter private final Map<String, LiteralExpression> options;

  private final OpenSearchClient client;
  private final OpenSearchRequest.IndexName indexName;

  @EqualsAndHashCode.Exclude
  private List<ExprValue> results;

  @EqualsAndHashCode.Exclude
  private int currentIndex = 0;

  // Available backends (in order of preference)
  private static final List<FieldProfileBackend> BACKENDS = Arrays.asList(
      new PluginFieldProfileBackend(),     // Try plugin first (4.2x faster)
      new AggregationFieldProfileBackend() // Always available fallback
  );

  /**
   * Constructor for FieldProfileOperator.
   *
   * @param input        input physical plan (typically a table scan)
   * @param fields       fields to profile
   * @param options      profiling options (top, percentiles, max_fields, sample)
   * @param client       OpenSearch client for executing queries
   * @param indexName    index pattern to profile
   */
  public FieldProfileOperator(
      PhysicalPlan input,
      List<Expression> fields,
      Map<String, LiteralExpression> options,
      OpenSearchClient client,
      OpenSearchRequest.IndexName indexName) {
    this.input = input;
    this.fields = fields;
    this.options = options;
    this.client = client;
    this.indexName = indexName;
  }

  @Override
  public <R, C> R accept(PhysicalPlanNodeVisitor<R, C> visitor, C context) {
    return null;
  }

  @Override
  public List<PhysicalPlan> getChild() {
    return Collections.singletonList(input);
  }

  @Override
  public boolean hasNext() {
    return currentIndex < results.size();
  }

  @Override
  public ExprValue next() {
    return results.get(currentIndex++);
  }

  @Override
  public void open() {
    super.open();
    this.results = executeFieldProfiling();
  }

  /**
   * Execute field profiling using backend selection strategy.
   *
   * @return list of results (one row per field)
   */
  private List<ExprValue> executeFieldProfiling() {
    try {
      // Select backend (plugin if available, otherwise aggregation)
      FieldProfileBackend backend = selectBackend();

      // Log backend selection
      System.out.println("Field profiling using " + backend.getName() + " backend");

      // Execute field profiling using selected backend
      List<FieldProfileResult> results = backend.execute(client, indexName, fields, options);

      // Convert results to ExprValue rows
      return convertResults(results);

    } catch (Exception e) {
      throw new RuntimeException("Failed to execute field profiling: " + e.getMessage(), e);
    }
  }

  /**
   * Select the best available backend.
   * Tries backends in order of preference (plugin first, then aggregation).
   */
  private FieldProfileBackend selectBackend() {
    for (FieldProfileBackend backend : BACKENDS) {
      if (backend.isAvailable(client, indexName)) {
        return backend;
      }
    }

    // This should never happen since aggregation backend is always available
    throw new IllegalStateException("No available backend for field profiling");
  }

  /**
   * Convert FieldProfileResult objects to ExprValue rows.
   */
  private List<ExprValue> convertResults(List<FieldProfileResult> results) {
    List<ExprValue> rows = new ArrayList<>();

    for (FieldProfileResult result : results) {
      LinkedHashMap<String, ExprValue> row = new LinkedHashMap<>();

      // Convert each field to ExprValue
      row.put("field_name", ExprValueUtils.stringValue(result.getFieldName()));
      row.put("data_type", ExprValueUtils.stringValue(result.getDataType()));
      row.put("total_count", ExprValueUtils.longValue(result.getTotalCount()));

      // Nullable fields
      row.put("non_null_count", result.getNonNullCount() != null
          ? ExprValueUtils.longValue(result.getNonNullCount())
          : ExprValueUtils.nullValue());
      row.put("null_count", result.getNullCount() != null
          ? ExprValueUtils.longValue(result.getNullCount())
          : ExprValueUtils.nullValue());
      row.put("null_percent", result.getNullPercent() != null
          ? ExprValueUtils.doubleValue(result.getNullPercent())
          : ExprValueUtils.nullValue());
      row.put("distinct_count", result.getDistinctCount() != null
          ? ExprValueUtils.longValue(result.getDistinctCount())
          : ExprValueUtils.nullValue());

      // Numeric stats
      row.put("mean", result.getMean() != null
          ? ExprValueUtils.doubleValue(result.getMean())
          : ExprValueUtils.nullValue());
      row.put("min", result.getMin() != null
          ? ExprValueUtils.doubleValue(result.getMin())
          : (result.getMinTimestamp() != null
              ? ExprValueUtils.stringValue(result.getMinTimestamp())
              : ExprValueUtils.nullValue()));
      row.put("max", result.getMax() != null
          ? ExprValueUtils.doubleValue(result.getMax())
          : (result.getMaxTimestamp() != null
              ? ExprValueUtils.stringValue(result.getMaxTimestamp())
              : ExprValueUtils.nullValue()));
      row.put("stddev", result.getStddev() != null
          ? ExprValueUtils.doubleValue(result.getStddev())
          : ExprValueUtils.nullValue());

      // Percentiles (if present)
      if (result.getPercentiles() != null) {
        for (Map.Entry<String, Double> entry : result.getPercentiles().entrySet()) {
          row.put(entry.getKey(), ExprValueUtils.doubleValue(entry.getValue()));
        }
      }

      // Top values for string fields
      row.put("top_values", result.getTopValues() != null
          ? ExprValueUtils.stringValue(result.getTopValues())
          : ExprValueUtils.nullValue());

      rows.add(new ExprTupleValue(row));
    }

    return rows;
  }
}
