# Field Profile Command - Implementation Status

**Branch**: `feat/fieldprofile-command`  
**Date**: 2026-04-09  
**Status**: Phase 1 Complete (Parser & AST)

## Overview

This document tracks the implementation progress of the `fieldprofile` PPL command for OpenSearch. The command provides single-pass field profiling with comprehensive statistics similar to Splunk's `fieldsummary`.

## Completed Tasks (Phase 1: Parser & AST Layer)

### ✅ 1. Lexer Updates
**File**: `ppl/src/main/antlr/OpenSearchPPLLexer.g4`

Added tokens:
- `FIELDPROFILE` - Main command keyword (line 30)
- `PERCENTILES` - Option for custom percentiles (line 160)
- `MAX_FIELDS` - Option to limit field discovery (line 161)
- `SAMPLE` - Option for sampling (line 162)

### ✅ 2. Parser Grammar
**File**: `ppl/src/main/antlr/OpenSearchPPLParser.g4`

Added rules:
- `fieldprofileCommand` - Main command rule (line 378-380)
- `fieldprofileOption` - Options rule with named alternatives (line 382-387)
- Added to `commands` list (line 97)
- Added to `commandName` list (line 117)

**Grammar Structure**:
```antlr
fieldprofileCommand
   : FIELDPROFILE fieldprofileOption* fieldList
   ;

fieldprofileOption
   : TOP EQUAL topN = integerLiteral
   | PERCENTILES EQUAL percentiles = stringLiteral
   | MAX_FIELDS EQUAL maxFields = integerLiteral
   | SAMPLE EQUAL sampleSize = integerLiteral
   ;
```

### ✅ 3. AST Node
**File**: `core/src/main/java/org/opensearch/sql/ast/tree/FieldProfile.java`

Created `FieldProfile` AST node class:
- Extends `UnresolvedPlan`
- Contains `options` (List<Argument>) and `fields` (List<Field>)
- Implements visitor pattern with `visitFieldProfile` method
- Follows same structure as other command nodes (e.g., Dedupe, Head)

### ✅ 4. Visitor Interface
**File**: `core/src/main/java/org/opensearch/sql/ast/AbstractNodeVisitor.java`

Added:
- Import for `FieldProfile` (line 61)
- `visitFieldProfile(FieldProfile node, C context)` method (line 319-321)

### ✅ 5. AST Builder
**File**: `ppl/src/main/java/org/opensearch/sql/ppl/parser/AstBuilder.java`

Added:
- Import for `FieldprofileCommandContext` (line 19)
- Import for `FieldProfile` (line 87)
- `visitFieldprofileCommand` method (line 846-878)

**Implementation Details**:
- Parses all four option types (top, percentiles, max_fields, sample)
- Converts options to `Argument` objects with proper types
- Extracts field list using existing `getFieldList` helper
- Returns constructed `FieldProfile` node

## Command Syntax

```sql
-- Basic usage
source = logs-* | fieldprofile severityNumber

-- Multiple fields
source = logs-* | fieldprofile severityNumber, severityText, traceId

-- With options
source = logs-* | fieldprofile top=10 percentiles="50,90,95,99" severityNumber, latencyMs

-- All fields with limit
source = logs-* | fieldprofile max_fields=20 *

-- With sampling
source = logs-* | fieldprofile sample=10000 *
```

## Remaining Tasks (Phase 2: Logical & Physical Planning)

### 🔲 6. Logical Plan Node
**File**: `core/src/main/java/org/opensearch/sql/planner/logical/LogicalFieldProfile.java` (NEW)

**Tasks**:
- Create `LogicalFieldProfile` extends `LogicalPlan`
- Include resolved fields and options
- Implement visitor pattern for logical planner

**Example**:
```java
public class LogicalFieldProfile extends LogicalPlan {
  private final List<ReferenceExpression> fields;
  private final Map<String, Literal> options;
  
  @Override
  public <R, C> R accept(LogicalPlanNodeVisitor<R, C> visitor, C context) {
    return visitor.visitFieldProfile(this, context);
  }
}
```

### 🔲 7. Logical Planner Integration
**File**: `ppl/src/main/java/org/opensearch/sql/ppl/*/LogicalPlanBuilder.java` or similar

**Tasks**:
- Add `visitFieldProfile` method to convert AST → Logical Plan
- Resolve field references
- Validate options (e.g., percentiles format, numeric ranges)
- Handle wildcard field expansion logic

### 🔲 8. Physical Plan Node
**File**: `opensearch/src/main/java/org/opensearch/sql/opensearch/storage/script/aggregation/FieldProfileAggregation.java` (NEW)

**Tasks**:
- Create physical plan node for field profiling
- Implement field discovery using `_field_caps` API when `*` is used
- Implement type detection from field mappings
- Build OpenSearch aggregation DSL

**Key Components**:
```java
public class FieldProfileAggregation extends PhysicalPlan {
  // 1. Field discovery (if wildcard)
  private List<String> discoverFields(String indexPattern, int maxFields);
  
  // 2. Type detection per field
  private FieldType detectType(String fieldName);
  
  // 3. DSL builder
  private AggregationBuilder buildAggregations(List<String> fields, Map<String, Literal> options);
}
```

### 🔲 9. Aggregation DSL Builder
**Subtasks**:
- Build type-specific aggregations:
  - **Numeric**: `stats`, `percentiles`, `cardinality`
  - **String**: `terms` (top values), `cardinality`, `value_count`, `min/max` (scripted for length)
  - **Timestamp**: `min`, `max`, `cardinality`
- Handle custom percentiles from options
- Handle custom top-N from options
- Add sampling support if specified

**Example DSL Output**:
```json
{
  "size": 0,
  "aggs": {
    "severityNumber_stats": {"stats": {"field": "severityNumber"}},
    "severityNumber_percentiles": {"percentiles": {"field": "severityNumber", "percents": [50, 95, 99]}},
    "severityNumber_cardinality": {"cardinality": {"field": "severityNumber"}}
  }
}
```

### 🔲 10. Result Mapper
**File**: `opensearch/src/main/java/org/opensearch/sql/opensearch/storage/script/aggregation/FieldProfileResultMapper.java` (NEW)

**Tasks**:
- Convert OpenSearch aggregation response → Tabular output (one row per field)
- Map aggregation buckets to output schema:
  - `field_name`, `data_type`, `total_count`, `null_count`, `null_percent`
  - `distinct_count` (from cardinality agg)
  - `mean`, `min`, `max`, `stddev`, `p50`, `p95`, `p99` (from stats/percentiles)
  - `top_values` (from terms agg)
  - `min_length`, `max_length` (from scripted aggs for strings)

**Output Schema**:
```
field_name | data_type | total_count | non_null_count | null_count | distinct_count | mean | min | max | stddev | p50 | p95 | p99 | top_values
-----------|-----------|-------------|----------------|------------|----------------|------|-----|-----|--------|-----|-----|-----|------------
severityNumber | numeric | 10000 | 10000 | 0 | 5 | 9.2 | 1 | 17 | 3.54 | 9.0 | 17.0 | 17.0 | null
```

### 🔲 11. Tests

#### Unit Tests
**File**: `ppl/src/test/java/org/opensearch/sql/ppl/parser/FieldProfileParserTest.java` (NEW)

Test cases:
- Parse single field: `fieldprofile field1`
- Parse multiple fields: `fieldprofile field1, field2, field3`
- Parse with options: `fieldprofile top=10 percentiles="50,95,99" field1`
- Parse wildcard: `fieldprofile max_fields=20 *`
- Parse with sampling: `fieldprofile sample=10000 *`
- Parse invalid syntax (expect errors)

#### Integration Tests
**File**: `integ-test/src/test/java/org/opensearch/sql/ppl/FieldProfileCommandIT.java` (NEW)

Test cases:
- Execute against real OpenSearch index with numeric fields
- Execute against index with string fields
- Execute against index with mixed types
- Verify output schema correctness
- Verify statistics accuracy (compare to manual aggregations)
- Test wildcard field discovery
- Test with sampling
- Test with large cardinality fields

### 🔲 12. Documentation

**Files to Create/Update**:
- `docs/user/ppl/cmd/fieldprofile.rst` - User documentation with examples
- Update `docs/user/ppl/index.rst` - Add fieldprofile to command list
- `CHANGELOG.md` - Document new feature

**Documentation Sections**:
1. Overview and use cases
2. Syntax and options
3. Examples (basic, advanced, with options)
4. Output schema reference
5. Performance considerations
6. Comparison to workaround queries

## Testing the Current Implementation

### Build and Test Parser Changes

```bash
cd /Users/jsamire/opensearch-workspace/sql

# Build the project (compiles ANTLR grammars)
./gradlew build

# Run PPL parser tests
./gradlew :ppl:test

# Run specific test if available
./gradlew :ppl:test --tests "*FieldProfile*"
```

### Manual Testing

After Phase 2 is complete, test with:

```bash
# Start OpenSearch locally
# Use REST API or OpenSearch Dashboards Dev Tools

POST /_plugins/_ppl
{
  "query": "source=logs-* | fieldprofile severityNumber, severityText"
}
```

## Implementation Priorities

**High Priority** (Required for MVP):
1. Logical Plan Node (Task 6)
2. Logical Planner Integration (Task 7)
3. Physical Plan Node with DSL builder (Tasks 8-9)
4. Result Mapper (Task 10)
5. Basic integration tests (Task 11)

**Medium Priority** (Polish):
1. Comprehensive unit tests
2. User documentation
3. Performance optimizations

**Low Priority** (Future enhancements):
1. Sampling support (complex, may defer)
2. Advanced string length statistics
3. Custom error messages

## Known Limitations (To Address)

1. **No filter integration** - Cannot chain after `| where` (need to implement filter push-down)
2. **No grouping support** - Cannot profile per-group like `| fieldprofile * by service`
3. **Field name escaping** - Dotted fields like `resource.attributes.x` may need special handling
4. **Wildcard performance** - Profiling 100+ fields may be slow (consider max_fields default)

## Next Steps

1. **Regenerate ANTLR parsers**: `./gradlew :ppl:generateGrammarSource`
2. **Create LogicalFieldProfile** class (Task 6)
3. **Implement logical planner visitor** (Task 7)
4. **Create physical plan with DSL builder** (Tasks 8-9)
5. **Test end-to-end** with integration tests

## References

- **Implementation Guide**: `/Users/jsamire/observability-stack/docs/fieldprofile-implementation-guide.md`
- **POC Implementation**: `/Users/jsamire/observability-stack/examples/fieldprofile-poc/`
- **OpenSearch SQL Plugin**: https://github.com/opensearch-project/sql
- **PPL Documentation**: https://github.com/opensearch-project/sql/tree/main/docs/user/ppl

## Notes

- Phase 1 (Parser & AST) is complete and ready for code review
- Phase 2 (Logical & Physical Planning) requires deeper knowledge of OpenSearch SQL planner architecture
- Consider breaking Phase 2 into separate PRs for easier review:
  - PR 1: Parser & AST (current changes)
  - PR 2: Logical planning
  - PR 3: Physical planning & execution
  - PR 4: Tests & documentation
