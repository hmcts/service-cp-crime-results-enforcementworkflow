package uk.gov.hmcts.cp.mapper;

import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;
import uk.gov.hmcts.cp.client.ReferenceDataClient;
import uk.gov.hmcts.cp.config.HearingResultProperties;
import uk.gov.hmcts.cp.event.HearingResultedEvent.JudicialResultPrompt;
import uk.gov.hmcts.cp.service.ResolvedCodes;
import uk.gov.hmcts.cp.service.ResolvedResult;

import java.math.BigDecimal;
import java.util.List;
import java.util.Optional;

/**
 * Resolves {@code enforcement.transferLjaCode} (CIMD-4254) for a TFOOUT result ({@code cp.hearing-result.transfer-lja-result-code}):
 * read from its own captured "Courthouse ..." NAMEADDRESS prompts (organisation name, address lines 1-2, postcode -
 * {@code cp.hearing-result.transfer-court-*-prompt-references}), matched against reference data's
 * {@code /organisationunits} ({@link ReferenceDataClient#findLjaCodeByCourtHouseDetails}) to find the destination
 * court's {@code lja} code.
 * <p>
 * Note (not acted on): the gateway contract's own description text for {@code transferLjaCode} calls it "an existing
 * GoB Enforcer ID (CTENCFIL.CODE)" - apparently copied from the field above it ({@code enforcementOverrideLjaCode},
 * which cites a different table, CTCDCFIL). The field's name and CIMD-4254's own worked example both point to the
 * reference-data {@code lja} value instead, which is what this resolver reads.
 */
@Component
@RequiredArgsConstructor
public class TransferLjaCodeResolver {

    private final HearingResultProperties properties;
    private final ReferenceDataClient referenceDataClient;

    public TransferLjaCodeOutcome resolve(final ResolvedCodes codes) {
        final List<ResolvedResult> matching = codes.results().stream()
                .filter(result -> properties.getTransferLjaResultCode().equals(result.gobCode()))
                .toList();
        TransferLjaCodeOutcome outcome = new TransferLjaCodeOutcome.None();
        if (!matching.isEmpty()) {
            final Optional<String> name = value(matching, properties.getTransferCourtNamePromptReferences());
            final Optional<String> address1 = value(matching, properties.getTransferCourtAddress1PromptReferences());
            final Optional<String> address2 = value(matching, properties.getTransferCourtAddress2PromptReferences());
            final Optional<String> postcode = value(matching, properties.getTransferCourtPostcodePromptReferences());
            outcome = name.isEmpty() || address1.isEmpty() || address2.isEmpty() || postcode.isEmpty()
                    ? unsendable(MappingFailureReason.TRANSFER_LJA_CODE_MISSING, "destination court details prompt missing")
                    : fromReferenceData(name.get(), address1.get(), address2.get(), postcode.get());
        }
        return outcome;
    }

    private TransferLjaCodeOutcome fromReferenceData(final String name, final String address1, final String address2,
                                                      final String postcode) {
        final Optional<String> lja = referenceDataClient.findLjaCodeByCourtHouseDetails(name, address1, address2, postcode);
        return lja.isEmpty()
                ? unsendable(MappingFailureReason.TRANSFER_LJA_CODE_NOT_IN_LOOKUP, "destination court not found, or ambiguous, in reference data")
                : parse(lja.get())
                        .<TransferLjaCodeOutcome>map(TransferLjaCodeOutcome.Resolved::new)
                        .orElseGet(() -> unsendable(MappingFailureReason.TRANSFER_LJA_CODE_UNREADABLE, "destination court's lja is not a number"));
    }

    private static Optional<BigDecimal> parse(final String lja) {
        Optional<BigDecimal> parsed;
        try {
            parsed = Optional.of(new BigDecimal(lja.strip()));
        } catch (final NumberFormatException e) {
            parsed = Optional.empty();
        }
        return parsed;
    }

    private static Optional<String> value(final List<ResolvedResult> matching, final List<String> references) {
        return matching.stream()
                .flatMap(result -> result.prompts().stream())
                .filter(prompt -> references.contains(prompt.promptReference()))
                .map(JudicialResultPrompt::value)
                .filter(value -> value != null && !value.isBlank())
                .map(String::strip)
                .findFirst();
    }

    private static TransferLjaCodeOutcome.Unsendable unsendable(final MappingFailureReason reason, final String detail) {
        return new TransferLjaCodeOutcome.Unsendable(reason, detail);
    }
}
