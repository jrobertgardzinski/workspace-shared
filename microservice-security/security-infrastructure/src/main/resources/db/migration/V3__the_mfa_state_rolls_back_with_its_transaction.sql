-- The five short-lived MFA stores (sign-ins and step-ups in flight, half-finished enrolments,
-- step-up elevations, spent TOTP steps) kept their state in process memory, while every scenario
-- that writes to them runs in ONE transaction of this database. A rollback does not take back a
-- write to memory: a scenario that consumed a one-shot elevation and then failed left the change
-- it guarded undone and the elevation spent. Memory also tied them to one instance of the service.
-- Here they become rows, so they commit and roll back with everything else the scenario wrote.
--
-- What these tables do NOT hold, on purpose:
--   * no factor material. A chain names the factors it still owes by what identifies them in
--     enrolled_factors (the address and the type) and reads them back through the factor
--     repository, which decrypts a TOTP seed. Copying the factors in would have put every seed of
--     a sign-in in flight next to it. A half-finished TOTP enrolment has no enrolled row to point
--     at yet, so its seed is stored the way enrolled_factors stores one: AES-GCM ciphertext.
--   * no access token and no ticket in the clear. Both are looked up by their SHA-256, as sessions
--     are. A step-up must hand its token back to elevate it at the end, so that one column holds
--     ciphertext under the same key as the seeds (security.mfa.secret-key).
--   * no code: a challenge is its code's hash, its expiry and what the client may see anyway.
--
-- Expiry is decided when a row is read (an expired row is as good as absent), and each write also
-- deletes a bounded batch of expired rows, skipping any another transaction holds.

CREATE TABLE pending_authentications (
    ticket_hash           VARCHAR(64)   PRIMARY KEY,   -- SHA-256 of the ticket the client holds
    email                 VARCHAR(255)  NOT NULL,
    source_ip             VARCHAR(64),                 -- where the sign-in began; NULL: no sign-in attempt behind it
    source_user_agent     TEXT,
    factor_types          VARCHAR(32)[] NOT NULL,      -- the factors still owed, in order: enrolled_factors (email, type)
    challenge_code_hash   VARCHAR(255),                -- the current factor's challenge, if it has one
    challenge_expires_at  TIMESTAMP,
    challenge_public_data TEXT,
    attempts_left         INT           NOT NULL,
    expires_at            TIMESTAMP     NOT NULL
);
CREATE INDEX idx_pending_authentications_expires_at ON pending_authentications (expires_at);

CREATE TABLE step_up_tickets (
    ticket_hash           VARCHAR(64)   PRIMARY KEY,
    email                 VARCHAR(255)  NOT NULL,
    access_token          TEXT          NOT NULL,      -- the session to elevate: ciphertext, never the token
    action                VARCHAR(64)   NOT NULL,
    chain_email           VARCHAR(255)  NOT NULL,      -- the factor chain, as in pending_authentications
    source_ip             VARCHAR(64),
    source_user_agent     TEXT,
    factor_types          VARCHAR(32)[] NOT NULL,
    challenge_code_hash   VARCHAR(255),
    challenge_expires_at  TIMESTAMP,
    challenge_public_data TEXT,
    attempts_left         INT           NOT NULL,
    expires_at            TIMESTAMP     NOT NULL
);
CREATE INDEX idx_step_up_tickets_expires_at ON step_up_tickets (expires_at);

CREATE TABLE enrolment_challenges (
    id                    VARCHAR(320)  PRIMARY KEY,   -- user_email|factor_type, the trick enrolled_factors uses
    user_email            VARCHAR(255)  NOT NULL,
    factor_type           VARCHAR(32)   NOT NULL,
    secret_material       TEXT,                        -- a TOTP seed as ciphertext; an address as it is
    challenge_code_hash   VARCHAR(255),
    challenge_expires_at  TIMESTAMP,
    challenge_public_data TEXT,
    attempts_left         INT           NOT NULL,
    deadline              TIMESTAMP     NOT NULL       -- the challenge's expiry, or the store's own window
);
CREATE INDEX idx_enrolment_challenges_deadline ON enrolment_challenges (deadline);

CREATE TABLE session_elevations (
    id             VARCHAR(128) PRIMARY KEY,           -- SHA-256 of the access token | the action
    elevated_until TIMESTAMP    NOT NULL
);
CREATE INDEX idx_session_elevations_until ON session_elevations (elevated_until);

CREATE TABLE spent_totp_steps (
    factor_id    VARCHAR(320) PRIMARY KEY,             -- enrolled_factors.id: user_email|type
    highest_step BIGINT       NOT NULL                 -- 30-second steps since the epoch
);
CREATE INDEX idx_spent_totp_steps_step ON spent_totp_steps (highest_step);
