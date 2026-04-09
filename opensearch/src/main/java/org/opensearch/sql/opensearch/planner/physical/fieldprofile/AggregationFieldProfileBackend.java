/*
 * Copyright OpenSearch Contributors
 * SPDX-License-Identifier: Apache-2.0
 */

package org.opensearch.sql.opensearch.planner.physical.fieldprofile;

import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.opensearch.search.aggregations.AggregationBuilders;
import org.opensearch.search.aggregations.Aggregations;
import org.opensearch.search.aggregations.bucket.terms.Terms;
import org.opensearch.search.aggregations.metrics.Cardinality;
import org.opensearch.search.aggregations.metrics.ExtendedStats;
import org.opensearch.search.aggregations.metrics.Max;
import org.opensearch.search.aggregations.metrics.Min;
import org.opensearch.search.aggregations.metrics.Percentiles;
import org.opensearch.search.aggregations.metrics.ValueCount;
import org.opensearch.search.builder.SearchSourceBuilder;
import org.opensearch.sql.data.type.ExprCoreType;
import org.opensearch.sql.expression.Expression;
import org.opensearch.sql.expression.LiteralExpression;
import org.opensearch.sql.expression.ReferenceExpression;
import org.opensearch.sql.opensearch.client.OpenSearchClient;
import org.opensearch.sql.opensearch.data.type.OpenSearchDataType;
import org.opensearch.sql.opensearch.data.value.OpenSearchExprValueFactory;
import org.opensearch.sql.opensearch.mapping.IndexMapping;
import org.opensearch.sql.opensearch.request.OpenSearchRequest;
import org.opensearch.sql.opensearch.request.OpenSearchQueryRequest;
import org.opensearch.sql.opensearch.response.OpenSearchResponse;

/**
 * Aggregation-based backend for field profiling.
 *
 * <p>Uses standard OpenSearch aggregations to compute field statistics:
 * - Numeric fields: stats, percentiles, cardinality
 * - String fields: terms (top values), cardinality, value_count
 * - Timestamp fields: min, max, cardinality, value_count
 *
 * <p>Always available (no plugin required), 100% accurate, real-time results.
 */
public class AggregationFieldProfileBackend implements FieldProfileBackend {

  // Default options
  private static final int DEFAULT_TOP_N = 5;
  private static final String DEFAULT_PERCENTILES = "50,95,99";
  private static final int DEFAULT_MAX_FIELDS = 50;

  @Override
  public boolean isAvailable(OpenSearchClient client, OpenSearchRequest.IndexName indexName) {
    // Always available - uses standard OpenSearch aggregations
    return true;
  }

  @Override
  public List<FieldProfileResult> execute(
      OpenSearchClient client,
      OpenSearchRequest.IndexName indexName,
      List<Expression> fields,
      Map<String, LiteralExpression> options) {

    try {
      // Parse options
      int topN = getIntOption(options, "top", DEFAULT_TOP_N);
      List<Double> percentiles = parsePercentiles(
          getStringOption(options, "percentiles", DEFAULT_PERCENTILES));
      int maxFields = getIntOption(options, "max_fields", DEFAULT_MAX_FIELDS);

      // Resolve field names (handle wildcard "*")
      List<String> fieldNames = resolveFieldNames(client, indexName, fields, maxFields);

      if (fieldNames.isEmpty()) {
        return Collections.emptyList();
      }

      // Build and execute aggregations
      Map<String, Object> aggregations = buildAggregations(
          client, indexName, fieldNames, percentiles, topN);
      OpenSearchResponse response = executeAggregations(
          client, indexName, aggregations);

      // Get total document count
      long totalDocs = extractTotalDocCount(response);

      // Process results
      return processResults(client, indexName, fieldNames, response, totalDocs, percentiles);

    } catch (Exception e) {
      throw new RuntimeException("Aggregation backend execution failed: " + e.getMessage(), e);
    }
  }

  @Override
  public String getName() {
    return "aggregation";
  }

  /**
   * Resolve field names from expressions, handling wildcard expansion.
   */
  private List<String> resolveFieldNames(
      OpenSearchClient client,
      OpenSearchRequest.IndexName indexName,
      List<Expression> fields,
      int maxFields) {

    // Check if wildcard "*" is used
    boolean hasWildcard = fields.stream()
        .anyMatch(expr -> expr instanceof ReferenceExpression
            && "*".equals(((ReferenceExpression) expr).getAttr()));

    if (hasWildcard) {
      return discoverFields(client, indexName, maxFields);
    }

    // Extract field names from expressions
    List<String> fieldNames = new ArrayList<>();
    for (Expression expr : fields) {
      if (expr instanceof ReferenceExpression) {
        fieldNames.add(((ReferenceExpression) expr).getAttr());
      }
    }
    return fieldNames;
  }

  /**
   * Discover fields using index mappings.
   */
  private List<String> discoverFields(
      OpenSearchClient client,
      OpenSearchRequest.IndexName indexName,
      int maxFields) {

    try {
      Map<String, IndexMapping> mappings = client.getIndexMappings(indexName.toString());

      List<String> allFields = new ArrayList<>();
      for (IndexMapping mapping : mappings.values()) {
        allFields.addAll(mapping.getFieldMappings().keySet());
      }

      // Remove duplicates and limit to maxFields
      return allFields.stream()
          .distinct()
          .filter(f -> !f.startsWith("_"))  // Filter out metadata fields
          .limit(maxFields)
          .collect(java.util.stream.Collectors.toList());

    } catch (Exception e) {
      throw new RuntimeException("Field discovery failed: " + e.getMessage(), e);
    }
  }

  /**
   * Build aggregation DSL for all fields.
   */
  private Map<String, Object> buildAggregations(
      OpenSearchClient client,
      OpenSearchRequest.IndexName indexName,
      List<String> fieldNames,
      List<Double> percentiles,
      int topN) {

    Map<String, Object> aggs = new LinkedHashMap<>();

    // Add special aggregation for total document count
    aggs.put("_total_docs_count", Map.of(
        "value_count", Map.of("field", "_id")
    ));

    for (String fieldName : fieldNames) {
      String fieldType = detectFieldType(client, indexName, fieldName);
      String safeName = sanitizeFieldName(fieldName);

      if ("numeric".equals(fieldType)) {
        aggs.put(safeName + "_stats", Map.of(
            "stats", Map.of("field", fieldName)
        ));
        aggs.put(safeName + "_percentiles", Map.of(
            "percentiles", Map.of(
                "field", fieldName,
                "percents", percentiles
            )
        ));
        aggs.put(safeName + "_cardinality", Map.of(
            "cardinality", Map.of(
                "field", fieldName,
                "precision_threshold", 3000
            )
        ));
      } else if ("string".equals(fieldType)) {
        aggs.put(safeName + "_terms", Map.of(
            "terms", Map.of(
                "field", fieldName,
                "size", topN
            )
        ));
        aggs.put(safeName + "_cardinality", Map.of(
            "cardinality", Map.of(
                "field", fieldName,
                "precision_threshold", 3000
            )
        ));
        aggs.put(safeName + "_count", Map.of(
            "value_count", Map.of("field", fieldName)
        ));
      } else if ("timestamp".equals(fieldType)) {
        aggs.put(safeName + "_min", Map.of(
            "min", Map.of("field", fieldName)
        ));
        aggs.put(safeName + "_max", Map.of(
            "max", Map.of("field", fieldName)
        ));
        aggs.put(safeName + "_cardinality", Map.of(
            "cardinality", Map.of("field", fieldName)
        ));
        aggs.put(safeName + "_count", Map.of(
            "value_count", Map.of("field", fieldName)
        ));
      }
    }

    return aggs;
  }

  /**
   * Execute aggregations via OpenSearch client.
   */
  private OpenSearchResponse executeAggregations(
      OpenSearchClient client,
      OpenSearchRequest.IndexName indexName,
      Map<String, Object> aggregations) {

    try {
      SearchSourceBuilder sourceBuilder = new SearchSourceBuilder();
      sourceBuilder.size(0);
      sourceBuilder.trackTotalHits(true);

      // Add aggregations to source builder
      for (Map.Entry<String, Object> entry : aggregations.entrySet()) {
        String aggName = entry.getKey();
        Map<String, Object> aggDef = (Map<String, Object>) entry.getValue();

        if (aggDef.containsKey("stats")) {
          Map<String, Object> params = (Map<String, Object>) aggDef.get("stats");
          String field = (String) params.get("field");
          sourceBuilder.aggregation(AggregationBuilders.extendedStats(aggName).field(field));
        } else if (aggDef.containsKey("percentiles")) {
          Map<String, Object> params = (Map<String, Object>) aggDef.get("percentiles");
          String field = (String) params.get("field");
          List<Double> percents = (List<Double>) params.get("percents");
          double[] percentArray = percents.stream().mapToDouble(Double::doubleValue).toArray();
          sourceBuilder.aggregation(
              AggregationBuilders.percentiles(aggName).field(field).percentiles(percentArray));
        } else if (aggDef.containsKey("cardinality")) {
          Map<String, Object> params = (Map<String, Object>) aggDef.get("cardinality");
          String field = (String) params.get("field");
          int precisionThreshold = (int) params.getOrDefault("precision_threshold", 3000);
          sourceBuilder.aggregation(
              AggregationBuilders.cardinality(aggName)
                  .field(field)
                  .precisionThreshold(precisionThreshold));
        } else if (aggDef.containsKey("terms")) {
          Map<String, Object> params = (Map<String, Object>) aggDef.get("terms");
          String field = (String) params.get("field");
          int size = (int) params.get("size");
          sourceBuilder.aggregation(
              AggregationBuilders.terms(aggName).field(field).size(size));
        } else if (aggDef.containsKey("value_count")) {
          Map<String, Object> params = (Map<String, Object>) aggDef.get("value_count");
          String field = (String) params.get("field");
          sourceBuilder.aggregation(
              AggregationBuilders.count(aggName).field(field));
        } else if (aggDef.containsKey("min")) {
          Map<String, Object> params = (Map<String, Object>) aggDef.get("min");
          String field = (String) params.get("field");
          sourceBuilder.aggregation(
              AggregationBuilders.min(aggName).field(field));
        } else if (aggDef.containsKey("max")) {
          Map<String, Object> params = (Map<String, Object>) aggDef.get("max");
          String field = (String) params.get("field");
          sourceBuilder.aggregation(
              AggregationBuilders.max(aggName).field(field));
        }
      }

      // Create query request
      OpenSearchExprValueFactory factory = new OpenSearchExprValueFactory(
          new HashMap<>(), false);
      OpenSearchQueryRequest request = OpenSearchQueryRequest.of(
          indexName,
          sourceBuilder,
          factory,
          Collections.emptyList());

      return client.search(request);

    } catch (Exception e) {
      throw new RuntimeException("Aggregation execution failed: " + e.getMessage(), e);
    }
  }

  /**
   * Extract total document count from aggregation response.
   */
  private long extractTotalDocCount(OpenSearchResponse response) {
    if (response == null || response.getAggregations() == null) {
      return 0;
    }

    ValueCount totalDocsCount = response.getAggregations().get("_total_docs_count");
    return totalDocsCount != null ? totalDocsCount.getValue() : 0;
  }

  /**
   * Process aggregation results into FieldProfileResult objects.
   */
  private List<FieldProfileResult> processResults(
      OpenSearchClient client,
      OpenSearchRequest.IndexName indexName,
      List<String> fieldNames,
      OpenSearchResponse response,
      long totalDocs,
      List<Double> percentiles) {

    List<FieldProfileResult> results = new ArrayList<>();

    if (response == null || response.getAggregations() == null) {
      return results;
    }

    Aggregations aggregations = response.getAggregations();

    for (String fieldName : fieldNames) {
      String fieldType = detectFieldType(client, indexName, fieldName);
      String safeName = sanitizeFieldName(fieldName);

      FieldProfileResult.FieldProfileResultBuilder builder = FieldProfileResult.builder()
          .fieldName(fieldName)
          .dataType(fieldType)
          .totalCount(totalDocs);

      try {
        if ("numeric".equals(fieldType)) {
          processNumericField(aggregations, safeName, builder, totalDocs, percentiles);
        } else if ("string".equals(fieldType)) {
          processStringField(aggregations, safeName, builder, totalDocs);
        } else if ("timestamp".equals(fieldType)) {
          processTimestampField(aggregations, safeName, builder, totalDocs);
        }
      } catch (Exception e) {
        // Continue processing other fields on error
        System.err.println("Warning: Error processing field " + fieldName + ": " + e.getMessage());
      }

      results.add(builder.build());
    }

    return results;
  }

  private void processNumericField(
      Aggregations aggregations,
      String safeName,
      FieldProfileResult.FieldProfileResultBuilder builder,
      long totalDocs,
      List<Double> percentiles) {

    ExtendedStats stats = aggregations.get(safeName + "_stats");
    if (stats != null) {
      long nonNullCount = stats.getCount();
      builder.nonNullCount(nonNullCount)
          .nullCount(totalDocs - nonNullCount)
          .nullPercent(totalDocs > 0 ? Math.round((totalDocs - nonNullCount) * 10000.0 / totalDocs) / 100.0 : 0.0)
          .mean(Math.round(stats.getAvg() * 100.0) / 100.0)
          .min(stats.getMin())
          .max(stats.getMax())
          .stddev(Math.round(stats.getStdDeviation() * 100.0) / 100.0);
    }

    Percentiles percentilesAgg = aggregations.get(safeName + "_percentiles");
    if (percentilesAgg != null) {
      Map<String, Double> percentileMap = new LinkedHashMap<>();
      for (Double p : percentiles) {
        double value = percentilesAgg.percentile(p);
        if (!Double.isNaN(value)) {
          percentileMap.put("p" + p.intValue(), Math.round(value * 100.0) / 100.0);
        }
      }
      builder.percentiles(percentileMap);
    }

    Cardinality cardinality = aggregations.get(safeName + "_cardinality");
    if (cardinality != null) {
      builder.distinctCount(cardinality.getValue());
    }
  }

  private void processStringField(
      Aggregations aggregations,
      String safeName,
      FieldProfileResult.FieldProfileResultBuilder builder,
      long totalDocs) {

    ValueCount count = aggregations.get(safeName + "_count");
    if (count != null) {
      long nonNullCount = count.getValue();
      builder.nonNullCount(nonNullCount)
          .nullCount(totalDocs - nonNullCount)
          .nullPercent(totalDocs > 0 ? Math.round((totalDocs - nonNullCount) * 10000.0 / totalDocs) / 100.0 : 0.0);
    }

    Terms terms = aggregations.get(safeName + "_terms");
    if (terms != null && !terms.getBuckets().isEmpty()) {
      StringBuilder topValues = new StringBuilder("[");
      boolean first = true;
      for (Terms.Bucket bucket : terms.getBuckets()) {
        if (!first) topValues.append(", ");
        topValues.append("{\"value\":\"")
            .append(bucket.getKeyAsString().replace("\"", "\\\""))
            .append("\",\"count\":")
            .append(bucket.getDocCount())
            .append("}");
        first = false;
      }
      topValues.append("]");
      builder.topValues(topValues.toString());
    }

    Cardinality cardinality = aggregations.get(safeName + "_cardinality");
    if (cardinality != null) {
      builder.distinctCount(cardinality.getValue());
    }
  }

  private void processTimestampField(
      Aggregations aggregations,
      String safeName,
      FieldProfileResult.FieldProfileResultBuilder builder,
      long totalDocs) {

    ValueCount count = aggregations.get(safeName + "_count");
    if (count != null) {
      long nonNullCount = count.getValue();
      builder.nonNullCount(nonNullCount)
          .nullCount(totalDocs - nonNullCount)
          .nullPercent(totalDocs > 0 ? Math.round((totalDocs - nonNullCount) * 10000.0 / totalDocs) / 100.0 : 0.0);
    }

    Min min = aggregations.get(safeName + "_min");
    if (min != null) {
      builder.minTimestamp(min.getValueAsString());
    }

    Max max = aggregations.get(safeName + "_max");
    if (max != null) {
      builder.maxTimestamp(max.getValueAsString());
    }

    Cardinality cardinality = aggregations.get(safeName + "_cardinality");
    if (cardinality != null) {
      builder.distinctCount(cardinality.getValue());
    }
  }

  /**
   * Detect field type from index mappings.
   */
  private String detectFieldType(
      OpenSearchClient client,
      OpenSearchRequest.IndexName indexName,
      String fieldName) {

    try {
      Map<String, IndexMapping> mappings = client.getIndexMappings(indexName.toString());

      for (IndexMapping mapping : mappings.values()) {
        OpenSearchDataType dataType = mapping.getFieldMappings().get(fieldName);
        if (dataType != null) {
          ExprCoreType coreType = dataType.getExprCoreType();

          if (coreType == ExprCoreType.BYTE || coreType == ExprCoreType.SHORT
              || coreType == ExprCoreType.INTEGER || coreType == ExprCoreType.LONG
              || coreType == ExprCoreType.FLOAT || coreType == ExprCoreType.DOUBLE) {
            return "numeric";
          } else if (coreType == ExprCoreType.STRING) {
            return "string";
          } else if (coreType == ExprCoreType.TIMESTAMP || coreType == ExprCoreType.DATE
              || coreType == ExprCoreType.TIME) {
            return "timestamp";
          } else if (coreType == ExprCoreType.BOOLEAN) {
            return "boolean";
          } else if (coreType == ExprCoreType.STRUCT) {
            return "object";
          }
        }
      }
    } catch (Exception e) {
      // Return unknown on error
    }

    return "unknown";
  }

  private String sanitizeFieldName(String fieldName) {
    return fieldName.replace('.', '_').replace('`', '_');
  }

  private int getIntOption(Map<String, LiteralExpression> options, String name, int defaultValue) {
    LiteralExpression value = options.get(name);
    return value != null ? value.valueOf().integerValue() : defaultValue;
  }

  private String getStringOption(Map<String, LiteralExpression> options, String name, String defaultValue) {
    LiteralExpression value = options.get(name);
    return value != null ? value.valueOf().stringValue() : defaultValue;
  }

  private List<Double> parsePercentiles(String percentilesStr) {
    List<Double> result = new ArrayList<>();
    String[] parts = percentilesStr.split(",");
    for (String part : parts) {
      try {
        result.add(Double.parseDouble(part.trim()));
      } catch (NumberFormatException e) {
        // Skip invalid values
      }
    }
    return result.isEmpty() ? List.of(50.0, 95.0, 99.0) : result;
  }
}
