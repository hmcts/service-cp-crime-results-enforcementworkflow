package uk.gov.hmcts.cp.config;

import org.springframework.boot.context.properties.bind.Binder;
import org.springframework.context.annotation.Condition;
import org.springframework.context.annotation.ConditionContext;
import org.springframework.core.type.AnnotatedTypeMetadata;

/**
 * True when the umbrella enforcement feature flag is on, read the way {@link EnforcementFlag} reads it (Tech Lead review,
 * 2026-12-23): Spring's boolean conversion, so {@code true}, {@code on}, {@code yes} and {@code 1} all mean on, in any
 * case. {@code @ConditionalOnProperty(havingValue = "true")} matched only the text {@code true}: with
 * {@code ENFORCEMENT_ENABLED=1} the rest of enforcement ran while the GOV.UK Notify reply processor did not, so every
 * team email waited for a reply that was never read and was parked as outcome unknown. A value that is not a boolean
 * fails startup here, as it does in {@link EnforcementFlag}.
 */
public class EnforcementEnabledCondition implements Condition {

    @Override
    public boolean matches(final ConditionContext context, final AnnotatedTypeMetadata metadata) {
        return Binder.get(context.getEnvironment()).bind(EnforcementFlag.PROPERTY, Boolean.class).orElse(false);
    }
}
