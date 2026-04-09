# Field Profile Backend Selection Strategy

**Date**: 2026-04-09  
**Status**: Design Document

## Overview

The `fieldprofile` PPL command supports two execution backends:

1. **Aggregation Backend** - Uses standard OpenSearch aggregations (always available)
2. **Plugin Backend** - Uses opensearch-field-profiles plugin for faster execution (requires plugin)

This document describes the strategy for choosing between backends.

## Backend Comparison

| Aspect | Aggregation Backend | Plugin Backend |
|--------|---------------------|----------------|
| **Availability** | Always (built-in) | Requires plugin installation |
| **Performance** | Baseline (411ms for 1M docs) | 4.2x faster (98ms for 1M docs) |
| **Accuracy** | 100% exact | 99%+ (probabilistic structures) |
| **Metadata** | None | Requires pre-computed sketches |
| **Freshness** | Real-time | Depends on sketch refresh (hourly) |
| **Complexity** | Moderate | Low (queries metadata index) |
| **Best For** | Small datasets, exact results | Large datasets, frequent queries |

## Backend Selection Algorithm

### Option 1: Automatic Selection (Recommended)

```java
public enum FieldProfileBackend {
  AGGREGATION,  // Standard OpenSearch aggregations
  PLUGIN        // opensearch-field-profiles plugin
}

public FieldProfileBackend selectBackend(
    OpenSearchClient client,
    String indexPattern,
    int documentCount) {
  
  // Check if plugin is installed and metadata exists
  boolean pluginAvailable = checkPluginAvailability(client, indexPattern);
  
  if (!pluginAvailable) {
    // Plugin not available, use aggregations
    return FieldProfileBackend.AGGREGATION;
  }
  
  // Plugin available - use heuristics to choose
  if (documentCount < 10_000) {
    // Small dataset - aggregations are fast enough
    return FieldProfileBackend.AGGREGATION;
  }
  
  // Large dataset - use plugin for better performance
  return FieldProfileBackend.PLUGIN;
}

private boolean checkPluginAvailability(
    OpenSearchClient client,
    String indexPattern) {
  
  try {
    // Check if fieldprofile-metadata index exists
    String metadataIndex = "fieldprofile-metadata";
    boolean indexExists = client.indices().exists(metadataIndex);
    
    if (!indexExists) {
      return false;
    }
    
    // Check if metadata for this index pattern exists
    String docIdPrefix = indexPattern.replace("*", "star");
    SearchResponse response = client.search(
        metadataIndex,
        QueryBuilders.prefixQuery("_id", docIdPrefix)
    );
    
    return response.hits().total() > 0;
    
  } catch (Exception e) {
    // Plugin not available or error occurred
    return false;
  }
}
```

### Option 2: Explicit User Control (Alternative)

Add a `backend` option to the command:

```sql
-- Force aggregation backend
source=logs-* | fieldprofile backend="aggregation" field1, field2

-- Force plugin backend (error if not available)
source=logs-* | fieldprofile backend="plugin" field1, field2

-- Auto-select (default)
source=logs-* | fieldprofile field1, field2
```

## Implementation Architecture

### Physical Planner Structure

```
LogicalFieldProfile
        ↓
   DefaultImplementor
        ↓
   [Backend Selection]
        ↓
   ┌────────────────────┬────────────────────┐
   ↓                    ↓                    ↓
AggregationBackend  PluginBackend    (Future: SketchBackend)
```

### Backend Interface

```java
/**
 * Backend for executing field profile queries.
 */
public interface FieldProfileBackend {
  
  /**
   * Check if this backend is available for the given index.
   *
   * @param client        OpenSearch client
   * @param indexPattern  Index pattern
   * @return true if backend is available
   */
  boolean isAvailable(OpenSearchClient client, String indexPattern);
  
  /**
   * Execute field profiling.
   *
   * @param client   OpenSearch client
   * @param index    Index pattern
   * @param fields   Fields to profile
   * @param options  Profiling options
   * @return         Field profile results
   */
  List<FieldProfileResult> execute(
      OpenSearchClient client,
      String indexPattern,
      List<String> fields,
      Map<String, LiteralExpression> options);
  
  /**
   * Get backend name for logging/debugging.
   */
  String getName();
}
```

### Backend Implementations

```java
/**
 * Aggregation-based backend using standard OpenSearch aggregations.
 */
public class AggregationFieldProfileBackend implements FieldProfileBackend {
  
  @Override
  public boolean isAvailable(OpenSearchClient client, String indexPattern) {
    // Always available
    return true;
  }
  
  @Override
  public List<FieldProfileResult> execute(...) {
    // Build aggregation DSL
    // Execute query
    // Map results
    return results;
  }
  
  @Override
  public String getName() {
    return "aggregation";
  }
}

/**
 * Plugin-based backend using opensearch-field-profiles plugin.
 */
public class PluginFieldProfileBackend implements FieldProfileBackend {
  
  @Override
  public boolean isAvailable(OpenSearchClient client, String indexPattern) {
    // Check if metadata index exists and has data for this index
    return checkMetadataExists(client, indexPattern);
  }
  
  @Override
  public List<FieldProfileResult> execute(...) {
    // Query fieldprofile-metadata index
    // Deserialize sketches if needed
    // Map results
    return results;
  }
  
  @Override
  public String getName() {
    return "plugin";
  }
}
```

### Physical Plan Factory

```java
public class FieldProfilePhysicalPlanFactory {
  
  private final List<FieldProfileBackend> backends;
  
  public FieldProfilePhysicalPlanFactory() {
    this.backends = Arrays.asList(
        new PluginFieldProfileBackend(),     // Try plugin first (faster)
        new AggregationFieldProfileBackend() // Fallback to aggregations
    );
  }
  
  public PhysicalPlan create(
      LogicalFieldProfile logicalPlan,
      OpenSearchClient client) {
    
    String indexPattern = getIndexPattern(logicalPlan);
    
    // Try backends in order of preference
    for (FieldProfileBackend backend : backends) {
      if (backend.isAvailable(client, indexPattern)) {
        log.info("Using {} backend for fieldprofile", backend.getName());
        return new FieldProfilePhysicalPlan(logicalPlan, backend);
      }
    }
    
    throw new IllegalStateException("No available backend for fieldprofile");
  }
}
```

## Plugin Metadata Index Structure

The plugin backend queries the `fieldprofile-metadata` index:

```json
{
  "_index": "fieldprofile-metadata",
  "_id": "logs-star_severityNumber",
  "_source": {
    "index_pattern": "logs-*",
    "field_name": "severityNumber",
    "field_type": "numeric",
    "doc_count": 1000000,
    "created_at": "2026-04-09T10:00:00Z",
    "updated_at": "2026-04-09T12:00:00Z",
    "stats": {
      "count": 1000000,
      "null_count": 0,
      "cardinality": 5,
      "min": 1.0,
      "max": 17.0,
      "mean": 9.2,
      "stddev": 3.54,
      "sum": 9200000.0
    },
    "percentiles": {
      "p50": 9.0,
      "p90": 16.0,
      "p95": 17.0,
      "p99": 17.0
    },
    "top_values": null,
    "cardinality_class": "filter",
    "query_guidance": "Safe for GROUP BY, WHERE clauses",
    "hll": "base64_encoded_hyperloglog",
    "bloom": "base64_encoded_bloom_filter",
    "tdigest": "base64_encoded_tdigest",
    "cms": "base64_encoded_count_min_sketch"
  }
}
```

## Decision Matrix

| Scenario | Backend Choice | Rationale |
|----------|---------------|-----------|
| Plugin not installed | Aggregation | Only option available |
| Plugin installed, <10K docs | Aggregation | Aggregations fast enough |
| Plugin installed, >10K docs, metadata fresh | Plugin | 4.2x faster |
| Plugin installed, metadata stale (>24h) | Aggregation | Prefer fresh data |
| User specifies backend option | User choice | Respect explicit preference |

## Configuration

Add configuration options to OpenSearch SQL plugin settings:

```yaml
opensearch.sql.fieldprofile:
  # Enable/disable plugin backend
  plugin.enabled: true
  
  # Threshold for switching to plugin backend (document count)
  plugin.threshold: 10000
  
  # Maximum metadata staleness before falling back to aggregations
  plugin.max_staleness_hours: 24
  
  # Prefer exact results over performance
  prefer_exact: false
```

## Error Handling

```java
try {
  // Try plugin backend first
  if (pluginBackend.isAvailable(client, indexPattern)) {
    return pluginBackend.execute(client, indexPattern, fields, options);
  }
} catch (Exception e) {
  log.warn("Plugin backend failed, falling back to aggregations: {}", e.getMessage());
}

// Fallback to aggregation backend
return aggregationBackend.execute(client, indexPattern, fields, options);
```

## Performance Monitoring

Add metrics to track backend selection:

```java
public class FieldProfileMetrics {
  private final Counter aggregationBackendUsage;
  private final Counter pluginBackendUsage;
  private final Histogram queryLatency;
  
  public void recordBackendSelection(String backend) {
    if ("aggregation".equals(backend)) {
      aggregationBackendUsage.inc();
    } else if ("plugin".equals(backend)) {
      pluginBackendUsage.inc();
    }
  }
  
  public void recordQueryLatency(String backend, long latencyMs) {
    queryLatency.labels(backend).observe(latencyMs);
  }
}
```

## Testing Strategy

### Unit Tests
- Test backend selection logic with various scenarios
- Test plugin availability check
- Test fallback behavior

### Integration Tests
- Test with plugin installed and metadata available
- Test with plugin not installed (aggregation fallback)
- Test with plugin installed but no metadata (aggregation fallback)
- Test performance comparison between backends

## Future Enhancements

1. **Hybrid Approach**: Use plugin for cardinality/percentiles, aggregations for real-time null counts
2. **Partial Metadata**: Query plugin for some fields, aggregations for others
3. **Metadata Refresh**: Trigger sketch rebuild if metadata is stale
4. **Backend Hints**: Allow users to hint preferred backend in query
5. **Cost-Based Selection**: Use query optimizer to choose backend based on cost model

## References

- **Plugin Repository**: https://github.com/chandusam2002/opensearch-field-profiles
- **Plugin Branch**: feat/merge-field-profiles-implementation
- **Performance Benchmarks**: `/Users/jsamire/observability-stack/examples/field-profiles-examples/SUMMARY.md`
- **Intelligence Layer Paper**: `/Users/jsamire/observability-stack/examples/fieldprofile-poc/intelligence-layer-paper.pdf`

## Implementation Priority

1. **Phase 2a** (Current): Implement aggregation backend (always works)
2. **Phase 2b** (Next): Implement plugin backend (if plugin installed)
3. **Phase 2c** (Future): Add backend selection logic and configuration
