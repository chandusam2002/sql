/*
 * Copyright OpenSearch Contributors
 * SPDX-License-Identifier: Apache-2.0
 */

package org.opensearch.sql.opensearch.planner.physical.fieldprofile;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import lombok.Builder;
import lombok.Getter;
import lombok.Setter;

/**
 * Result of profiling a single field.
 *
 * <p>Contains comprehensive field statistics including cardinality, null rates,
 * percentiles (for numeric fields), and top values (for string fields).
 */
@Getter
@Setter
@Builder
public class FieldProfileResult {

  /** Field name. */
  private String fieldName;

  /** Field data type (numeric, string, timestamp, boolean, object, unknown). */
  private String dataType;

  /** Total document count in the index. */
  private long totalCount;

  /** Count of documents where field is not null. */
  private Long nonNullCount;

  /** Count of documents where field is null. */
  private Long nullCount;

  /** Percentage of null values. */
  private Double nullPercent;

  /** Number of distinct values (cardinality). */
  private Long distinctCount;

  // Numeric field statistics

  /** Mean value (numeric fields only). */
  private Double mean;

  /** Minimum value (numeric fields only). */
  private Double min;

  /** Maximum value (numeric fields only). */
  private Double max;

  /** Standard deviation (numeric fields only). */
  private Double stddev;

  /** Percentile values (numeric fields only). */
  private Map<String, Double> percentiles;

  // String field statistics

  /** Top N values with counts (string fields only). */
  private String topValues;  // JSON string: [{"value":"...", "count":123}, ...]

  // Timestamp field statistics

  /** Minimum timestamp value (timestamp fields only). */
  private String minTimestamp;

  /** Maximum timestamp value (timestamp fields only). */
  private String maxTimestamp;

  /**
   * Convert result to LinkedHashMap for creating ExprTupleValue.
   *
   * @return map of column names to values
   */
  public LinkedHashMap<String, Object> toMap() {
    LinkedHashMap<String, Object> map = new LinkedHashMap<>();
    map.put("field_name", fieldName);
    map.put("data_type", dataType);
    map.put("total_count", totalCount);
    map.put("non_null_count", nonNullCount);
    map.put("null_count", nullCount);
    map.put("null_percent", nullPercent);
    map.put("distinct_count", distinctCount);
    map.put("mean", mean);
    map.put("min", min != null ? min : minTimestamp);
    map.put("max", max != null ? max : maxTimestamp);
    map.put("stddev", stddev);

    // Add percentile columns if present
    if (percentiles != null) {
      for (Map.Entry<String, Double> entry : percentiles.entrySet()) {
        map.put(entry.getKey(), entry.getValue());
      }
    }

    map.put("top_values", topValues);

    return map;
  }
}
