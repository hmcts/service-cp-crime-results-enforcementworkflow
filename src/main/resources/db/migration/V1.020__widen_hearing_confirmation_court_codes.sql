-- Feature 008 review: a court centre code longer than 7 characters must not fail the save (the hearing-confirmed
-- message would be redelivered until dead-lettered, with the other cases of its event). The contract allows 7 for
-- courtHearingLocation, so a longer one is rejected by the gateway and parked, visibly. The table also holds the case
-- URN once Progression gives it (a case reference; no personal data).
ALTER TABLE hearing_confirmation ALTER COLUMN court_centre_code TYPE varchar(20);
ALTER TABLE hearing_confirmation ALTER COLUMN court_hearing_location TYPE varchar(20);
