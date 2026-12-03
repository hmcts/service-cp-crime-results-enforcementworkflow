package uk.gov.hmcts.cp.enforcementworkflowsimulator.catalogue;

import java.util.List;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class CatalogueLoaderTest {

    private final Catalogue catalogue = new CatalogueLoader().load();

    @Test
    void maps_request_names_that_do_not_camel_case_to_their_real_property() {
        assertThat(catalogue.propertiesFor("Defendant Account")).containsExactly("defendant");
        assertThat(catalogue.propertiesFor("Account Offences and Penalties")).containsExactly("offences");
        assertThat(catalogue.propertiesFor("Account Terms to Pay")).containsExactly("terms");
        assertThat(catalogue.propertiesFor("CT Account Bank Details")).containsExactly("ctBankDetails");
        assertThat(catalogue.propertiesFor("Days Before Release of Warrant"))
                .containsExactly("daysBeforeReleaseWarrant");
    }

    @Test
    void maps_account_history_to_both_history_properties() {
        assertThat(catalogue.propertiesFor("Account History"))
                .containsExactlyInAnyOrder("paymentHistory", "transactionHistory");
    }

    @Test
    void resolves_gob_to_cp_result_code_aliases() {
        assertThat(catalogue.fieldsFor("DW")).isEqualTo(catalogue.fieldsFor("WC"));
        assertThat(catalogue.fieldsFor("TFOUT")).isEqualTo(catalogue.fieldsFor("TFOOUT"));
        assertThat(catalogue.fieldsFor("WWDN")).isEqualTo(catalogue.fieldsFor("WDN"));
    }

    @Test
    void returns_no_fields_for_codes_with_no_table_row() {
        assertThat(catalogue.fieldsFor("NOENF")).isEmpty();
        assertThat(catalogue.fieldsFor("WDN")).isEmpty();
        assertThat(catalogue.fieldsFor("WWDN")).isEmpty();
    }

    @Test
    void exposes_the_root_property_of_a_nested_path() {
        // BA 2026-11-20: Balance Outstanding is GOB's accountBalance, like Total Balance
        assertThat(catalogue.fieldPath("Balance Outstanding").rootProperty()).isEqualTo("accountBalance");
        assertThat(catalogue.fieldPath("Account Total").rootProperty()).isEqualTo("offences");
        assertThat(catalogue.fieldPath("Account Total").baseline()).isTrue();
        assertThat(catalogue.fieldPath("Payment Terms").rootProperty()).isEqualTo("terms");
        assertThat(catalogue.fieldPath("Total Balance").rootProperty()).isEqualTo("accountBalance");
    }

    @Test
    void flags_labels_that_have_no_property_in_the_contract() {
        // CCT-1222 table (2026-12-03): start and end time of offence are the offence's timeOfOffence now, and the
        // process server, the clamping contractor and the periodic orders' arrears are not GOB data
        final List<String> unmapped =
                List.of("Date of Offence", "Reserve Terms", "Reason for decision", "[Directions]",
                        "Process Server Name", "Clamping Contractor name", "Contractor's Name", "Contractor's Address",
                        "Periodic Orders - Arrears");
        for (final String label : unmapped) {
            assertThat(catalogue.fieldPath(label).unmapped())
                    .as("label %s must be marked unmapped", label).isTrue();
            assertThat(catalogue.fieldPath(label).reason())
                    .as("label %s must carry a reason", label).isNotBlank();
        }
    }

    @Test
    void properties_for_returns_an_immutable_list() {
        final List<String> properties = catalogue.propertiesFor("Defendant Account");
        assertThatThrownBy(() -> properties.add("somethingElse"))
                .isInstanceOf(UnsupportedOperationException.class);
    }

    // Finding I3: field-paths.yaml has rows that deliberately target the same schema path. Map.copyOf(...) (the previous
    // implementation) returns a map whose iteration order is randomised per JVM, so which of them a last-write-wins
    // consumer sees last would flip between restarts. CatalogueLoader now wraps the already file-ordered LinkedHashMap
    // instead, so fieldPaths() iterates in file order deterministically, every time. Since 2026-12-03 the pair is "Date
    // Imposed" (the offence's, CCT-1222 table) and the baseline row "Offence Date Imposed" (the warrant contact pair it
    // replaced is no longer emitted); pinned here so a regression back to Map.copyOf(), or a reordering of the two rows
    // in field-paths.yaml, is caught rather than silently reintroducing non-determinism.
    @Test
    void preserves_catalogue_file_order_deterministically_for_a_path_written_by_two_labels() {
        final List<String> labelsTargetingDateImposed = catalogue.fieldPaths().values().stream()
                .filter(fieldPath -> !fieldPath.unmapped())
                .filter(fieldPath -> "offences.offence[0].dateImposed".equals(fieldPath.path()))
                .map(FieldPath::label)
                .toList();

        assertThat(labelsTargetingDateImposed)
                .as("file order must be preserved, with the baseline row \"Offence Date Imposed\" placed last")
                .containsExactly("Date Imposed", "Offence Date Imposed");
    }

    // CCT-1222 table (2026-12-03): Date Imposed is the offence's; start and end time are the offence's single time
    @Test
    void cct_1222_table_labels_should_target_the_agreed_paths() {
        assertThat(catalogue.fieldPath("Start time of offence").path()).isEqualTo("offences.offence[0].timeOfOffence");
        assertThat(catalogue.fieldPath("End time of offence").path()).isEqualTo("offences.offence[0].timeOfOffence");
        assertThat(catalogue.fieldPath("Date Imposed").path()).isEqualTo("offences.offence[0].dateImposed");
        assertThat(catalogue.fieldPath("Account Date Imposed").path()).isEqualTo("accountDateImposed");
    }
}
