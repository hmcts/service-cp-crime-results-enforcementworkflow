package uk.gov.hmcts.cp.service;

import uk.gov.hmcts.cp.client.ResultNotificationBlobClient;
import uk.gov.hmcts.cp.entity.CaseMaterialStatus;
import uk.gov.hmcts.cp.entity.ResultNotificationStatus;

import java.util.UUID;

/**
 * Feature 005 FR-018, changed by feature 008: a team email's blobs (render payload and document) are purged only once the
 * email is {@code SENT} (Notify confirmed it) <b>and</b> the document is attached to the case material: the upload reads
 * the document, so a parked upload restarted after the email went must still find it. Each of the two steps calls this
 * after recording its own outcome; at least one of them then sees both done (each reads after its own commit). The
 * purge is idempotent.
 */
final class ResultNotificationBlobs {

    private ResultNotificationBlobs() {
    }

    /* default */ static void purgeIfDone(final ResultNotificationStore store, final ResultNotificationBlobClient blobClient, final UUID id) {
        store.find(id)
                .filter(row -> row.getStatus() == ResultNotificationStatus.SENT
                        && row.getCaseMaterialStatus() == CaseMaterialStatus.ATTACHED && row.getPurgedAt() == null)
                .ifPresent(row -> {
                    blobClient.purge(id);
                    store.markPurged(id);
                });
    }
}
