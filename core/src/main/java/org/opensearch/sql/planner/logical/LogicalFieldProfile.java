/*
 * Copyright OpenSearch Contributors
 * SPDX-License-Identifier: Apache-2.0
 */

package org.opensearch.sql.planner.logical;

import java.util.Arrays;
import java.util.List;
import java.util.Map;
import lombok.EqualsAndHashCode;
import lombok.Getter;
import lombok.ToString;
import org.opensearch.sql.expression.Expression;
import org.opensearch.sql.expression.LiteralExpression;

/**
 * Logical Field Profile Plan.
 *
 * <p>Represents the fieldprofile command which provides comprehensive field statistics
 * including cardinality, null rates, percentiles (for numeric), and top values (for strings).
 *
 * <p>Syntax: source=index | fieldprofile [options] field1, field2, ...
 *
 * <p>Options:
 * - top=N: Number of top values for categorical fields (default: 5)
 * - percentiles="p1,p2,p3": Percentiles for numeric fields (default: "50,95,99")
 * - max_fields=N: Maximum fields when using wildcard (default: 50)
 * - sample=N: Sample size for performance (optional)
 */
@Getter
@ToString
@EqualsAndHashCode(callSuper = true)
public class LogicalFieldProfile extends LogicalPlan {

  /** Fields to profile. */
  private final List<Expression> fields;

  /** Options for field profiling (top, percentiles, max_fields, sample). */
  private final Map<String, LiteralExpression> options;

  /**
   * Constructor of LogicalFieldProfile.
   *
   * @param child     child logical plan
   * @param fields    list of fields to profile
   * @param options   profiling options (top, percentiles, max_fields, sample)
   */
  public LogicalFieldProfile(
      LogicalPlan child,
      List<Expression> fields,
      Map<String, LiteralExpression> options) {
    super(Arrays.asList(child));
    this.fields = fields;
    this.options = options;
  }

  @Override
  public <R, C> R accept(LogicalPlanNodeVisitor<R, C> visitor, C context) {
    return visitor.visitFieldProfile(this, context);
  }
}
