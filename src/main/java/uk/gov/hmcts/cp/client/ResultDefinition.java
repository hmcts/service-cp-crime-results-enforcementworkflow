package uk.gov.hmcts.cp.client;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;

import java.util.List;
import java.util.UUID;

/**
 * The fields this service reads from reference data's {@code get-result-definition} response:
 * {@code shortCode} and {@code libraCode} (R4-R6, R16, R21 — the code sent to GOB/Libra is
 * {@code libraCode} when reference data has one, else {@code shortCode}), and — CIMD-4256 —
 * {@code resultDefinitionGroup} and a direct {@code enforcerCode} value where reference data
 * carries one on the definition itself, plus {@code prompts[]} to find the {@code enforcerCode}
 * prompt's {@code fixedListId} when it does not.
 */
@JsonIgnoreProperties(ignoreUnknown = true)
public record ResultDefinition(String shortCode, String libraCode, String resultDefinitionGroup, String enforcerCode, List<Prompt> prompts) {

    public ResultDefinition {
        prompts = prompts != null ? prompts : List.of();
    }

    /** {@code libraCode} when reference data has one, else {@code shortCode} (R21: the code sent as GOB's {@code resultCode}). */
    public String resolvedCode() {
        return libraCode != null && !libraCode.isBlank() ? libraCode : shortCode;
    }

    /** One result-definition prompt: its {@code reference} (e.g. {@code enforcerCode}) and, for a {@code FIXL} prompt, its {@code fixedListId}. */
    @JsonIgnoreProperties(ignoreUnknown = true)
    public record Prompt(String reference, UUID fixedListId) {
    }
}
