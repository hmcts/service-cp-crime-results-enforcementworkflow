-- Feature 008 (data-model §4, research R8; FR-018, FR-021): one row per prosecution case and hearing for the
-- hearing-confirmed / hearing-updated events, saved before the message is acknowledged. Ids, the sitting day and the
-- court location only; no personal data. Retention: not yet defined (O-6).
CREATE TABLE hearing_confirmation (
    id                      uuid         PRIMARY KEY,
    case_id                 uuid         NOT NULL,
    hearing_id              uuid         NOT NULL,
    event_name              varchar(80)  NOT NULL,
    event_created_at        timestamptz  NOT NULL,
    sitting_day             timestamptz  NOT NULL,
    court_centre_code       varchar(7)   NOT NULL,
    court_room_id           uuid,
    case_urn                varchar(30),
    court_hearing_location  varchar(7),
    status                  varchar(20)  NOT NULL,
    failure_kind            varchar(20),
    last_error              varchar(200),
    attempt_count           integer      NOT NULL DEFAULT 0,
    version                 bigint       NOT NULL,
    created_at              timestamptz  NOT NULL,
    updated_at              timestamptz  NOT NULL,
    CONSTRAINT uq_hearing_confirmation_case_hearing UNIQUE (case_id, hearing_id)
);

CREATE INDEX idx_hearing_confirmation_status_updated ON hearing_confirmation (status, updated_at);
