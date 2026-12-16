-- Payment controls are fixed from creation (V10). The service never changes them,
-- and the database now refuses any change too, for every role, so neither the runtime
-- credential nor an injected statement can raise a VRP limit or swap a bulk file hash
-- without an event:
--   * consents: an UPDATE that changes a vrp_* or bulk_* column is refused;
--   * consent_vrp_periodic_limits: UPDATE is refused; DELETE is refused while the
--     consent row exists (the ON DELETE CASCADE of a deleted consent still works);
--     INSERT is accepted only for a VRP consent INSERTED by the same transaction.
--     created_xact_id records that transaction: a trigger sets it on INSERT
--     (whatever the statement says) and keeps it on UPDATE, so updating an older
--     consent does not make it "new" again.
--   * consents: consent_id, customer_id and participant_id never change;
--   * TRUNCATE of either table is refused.
-- A runtime-role INSERT must start a consent in its initial state (PENDING, nothing
-- authorised or revoked): R__runtime_role_grants.sql installs that trigger, because
-- only it knows the runtime role.
-- The functions resolve names in this schema with pg_temp last, so a temporary
-- table named consents cannot stand in for the real one.
-- The runtime role also loses DELETE on consents (the service never deletes one; a
-- delete and re-insert would otherwise replace the controls) and UPDATE and DELETE
-- on the limits table (R__runtime_role_grants.sql).

ALTER TABLE consents ADD COLUMN created_xact_id xid8;

COMMENT ON COLUMN consents.created_xact_id IS
    'Transaction that inserted the row; set and kept by trg_consent_created_xact_id (V11). Not mapped by the service.';

CREATE FUNCTION stamp_consent_created_xact_id() RETURNS trigger
    LANGUAGE plpgsql AS $$
BEGIN
    IF TG_OP = 'INSERT' THEN
        NEW.created_xact_id := pg_current_xact_id();
    ELSE
        NEW.created_xact_id := OLD.created_xact_id;
    END IF;
    RETURN NEW;
END
$$;

CREATE TRIGGER trg_consent_created_xact_id
    BEFORE INSERT OR UPDATE ON consents
    FOR EACH ROW
    EXECUTE FUNCTION stamp_consent_created_xact_id();

CREATE FUNCTION refuse_consent_payment_control_change() RETURNS trigger
    LANGUAGE plpgsql AS $$
BEGIN
    RAISE EXCEPTION 'payment controls of consent % are fixed from creation', OLD.consent_id
        USING ERRCODE = 'integrity_constraint_violation';
END
$$;

CREATE TRIGGER trg_consent_payment_controls_fixed
    BEFORE UPDATE ON consents
    FOR EACH ROW
    WHEN ((OLD.vrp_maximum_individual_amount, OLD.vrp_currency, OLD.vrp_valid_from, OLD.vrp_valid_to,
           OLD.bulk_file_hash, OLD.bulk_file_type, OLD.bulk_transaction_count, OLD.bulk_control_sum, OLD.bulk_currency)
          IS DISTINCT FROM
          (NEW.vrp_maximum_individual_amount, NEW.vrp_currency, NEW.vrp_valid_from, NEW.vrp_valid_to,
           NEW.bulk_file_hash, NEW.bulk_file_type, NEW.bulk_transaction_count, NEW.bulk_control_sum, NEW.bulk_currency))
    EXECUTE FUNCTION refuse_consent_payment_control_change();

-- The keys a TPP, the customer or another table refer to never change, for any role:
-- renaming a consent (and inserting a new one under its id) would otherwise swap its
-- declared controls, and changing its customer or participant would hand it to
-- someone else, both without an event.
CREATE FUNCTION refuse_consent_key_change() RETURNS trigger
    LANGUAGE plpgsql AS $$
BEGIN
    RAISE EXCEPTION 'consent_id, customer_id and participant_id of consent % never change', OLD.consent_id
        USING ERRCODE = 'integrity_constraint_violation';
END
$$;

CREATE TRIGGER trg_consent_keys_fixed
    BEFORE UPDATE ON consents
    FOR EACH ROW
    WHEN ((OLD.consent_id, OLD.customer_id, OLD.participant_id)
          IS DISTINCT FROM (NEW.consent_id, NEW.customer_id, NEW.participant_id))
    EXECUTE FUNCTION refuse_consent_key_change();

-- TRUNCATE skips row triggers, so it is refused outright on both tables (cleanup
-- deletes the consents instead; the cascade passes the limit guard).
CREATE FUNCTION refuse_payment_control_truncate() RETURNS trigger
    LANGUAGE plpgsql AS $$
BEGIN
    RAISE EXCEPTION 'TRUNCATE of % is refused: payment controls are fixed from creation', TG_TABLE_NAME
        USING ERRCODE = 'integrity_constraint_violation';
END
$$;

CREATE TRIGGER trg_consents_no_truncate
    BEFORE TRUNCATE ON consents
    FOR EACH STATEMENT
    EXECUTE FUNCTION refuse_payment_control_truncate();

CREATE TRIGGER trg_consent_vrp_periodic_limits_no_truncate
    BEFORE TRUNCATE ON consent_vrp_periodic_limits
    FOR EACH STATEMENT
    EXECUTE FUNCTION refuse_payment_control_truncate();

CREATE FUNCTION guard_consent_vrp_periodic_limit() RETURNS trigger
    LANGUAGE plpgsql AS $$
BEGIN
    IF TG_OP = 'UPDATE' THEN
        RAISE EXCEPTION 'periodic limits of consent % are fixed from creation', OLD.consent_id
            USING ERRCODE = 'integrity_constraint_violation';
    END IF;
    IF TG_OP = 'DELETE' THEN
        IF EXISTS (SELECT 1 FROM consents c WHERE c.consent_id = OLD.consent_id) THEN
            RAISE EXCEPTION 'periodic limits of consent % are fixed from creation', OLD.consent_id
                USING ERRCODE = 'integrity_constraint_violation';
        END IF;
        RETURN OLD;
    END IF;
    -- INSERT: only with a VRP consent this transaction inserted.
    IF NOT EXISTS (SELECT 1 FROM consents c
                    WHERE c.consent_id = NEW.consent_id
                      AND c.vrp_maximum_individual_amount IS NOT NULL
                      AND c.created_xact_id = pg_current_xact_id()) THEN
        RAISE EXCEPTION 'periodic limits of consent % are fixed from creation', NEW.consent_id
            USING ERRCODE = 'integrity_constraint_violation';
    END IF;
    RETURN NEW;
END
$$;

CREATE TRIGGER trg_consent_vrp_periodic_limits_fixed
    BEFORE INSERT OR UPDATE OR DELETE ON consent_vrp_periodic_limits
    FOR EACH ROW
    EXECUTE FUNCTION guard_consent_vrp_periodic_limit();

DO $$
BEGIN
    EXECUTE format('ALTER FUNCTION stamp_consent_created_xact_id() SET search_path = %I, pg_temp', current_schema());
    EXECUTE format('ALTER FUNCTION refuse_consent_payment_control_change() SET search_path = %I, pg_temp', current_schema());
    EXECUTE format('ALTER FUNCTION guard_consent_vrp_periodic_limit() SET search_path = %I, pg_temp', current_schema());
    EXECUTE format('ALTER FUNCTION refuse_consent_key_change() SET search_path = %I, pg_temp', current_schema());
    EXECUTE format('ALTER FUNCTION refuse_payment_control_truncate() SET search_path = %I, pg_temp', current_schema());
END
$$;
