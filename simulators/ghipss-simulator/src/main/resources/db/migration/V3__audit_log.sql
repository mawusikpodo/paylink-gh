-- #131: privileged actions, who did them and how they ended (docs/design/audit-log.md).
-- The same in every service that has privileged actions: libs/common's AuditTableIT fails if a
-- service's copy differs from libs/common/src/main/resources/gh/paylink/common/audit/audit_log.sql.
CREATE TABLE audit_log (
    id             BIGINT        GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
    occurred_at    TIMESTAMPTZ   NOT NULL,
    actor          VARCHAR(200)  NOT NULL,
    action         VARCHAR(50)   NOT NULL,
    target         VARCHAR(200)  NOT NULL,
    outcome        VARCHAR(10)   NOT NULL,
    correlation_id VARCHAR(100),
    detail         VARCHAR(1000),
    CONSTRAINT audit_log_outcome_ck CHECK (outcome IN ('SUCCEEDED', 'FAILED'))
);

CREATE INDEX audit_log_occurred_at_idx ON audit_log (occurred_at);
CREATE INDEX audit_log_target_idx ON audit_log (target);

-- Append-only, for every user: the services connect as a superuser, which grants cannot restrict,
-- but a trigger still applies to it. Only DDL (dropping the trigger) gets past this.
CREATE FUNCTION audit_log_append_only() RETURNS trigger
    LANGUAGE plpgsql AS $$
BEGIN
    RAISE EXCEPTION 'audit_log is append-only: % refused', TG_OP
        USING ERRCODE = 'insufficient_privilege';
END
$$;

CREATE TRIGGER audit_log_no_update_or_delete
    BEFORE UPDATE OR DELETE ON audit_log
    FOR EACH ROW EXECUTE FUNCTION audit_log_append_only();

CREATE TRIGGER audit_log_no_truncate
    BEFORE TRUNCATE ON audit_log
    FOR EACH STATEMENT EXECUTE FUNCTION audit_log_append_only();
