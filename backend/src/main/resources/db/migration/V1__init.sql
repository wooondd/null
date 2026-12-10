-- Smart Parking — schema iniziale del backend.
-- Prerequisito (eseguito da un amministratore del database, non dall'applicazione):
--   CREATE EXTENSION IF NOT EXISTS postgis;

CREATE TABLE app_user (
    id                  UUID PRIMARY KEY,
    -- Identità esterna (OIDC): issuer + subject. Nessuna email o nome salvati.
    identity_issuer     TEXT NOT NULL,
    identity_subject    TEXT NOT NULL,
    max_duration_min    INTEGER NOT NULL DEFAULT 240 CHECK (max_duration_min BETWEEN 15 AND 1440),
    max_spend_cents     BIGINT  NOT NULL DEFAULT 1000 CHECK (max_spend_cents BETWEEN 50 AND 10000),
    -- Riferimento al metodo di pagamento tokenizzato presso il PSP (mai dati di carta).
    payment_method_ref  TEXT,
    payment_method_label TEXT,
    push_token          TEXT,
    push_platform       TEXT,
    created_at          TIMESTAMPTZ NOT NULL,
    UNIQUE (identity_issuer, identity_subject)
);

CREATE TABLE refresh_token (
    token_hash  TEXT PRIMARY KEY,           -- SHA-256 del token: il token in chiaro non è mai salvato
    user_id     UUID NOT NULL REFERENCES app_user(id) ON DELETE CASCADE,
    family_id   UUID NOT NULL,              -- catena di rotazione: il riuso di un token revoca l'intera famiglia
    expires_at  TIMESTAMPTZ NOT NULL,
    used_at     TIMESTAMPTZ,
    revoked_at  TIMESTAMPTZ
);
CREATE INDEX refresh_token_family ON refresh_token(family_id);

CREATE TABLE vehicle (
    id              UUID PRIMARY KEY,
    user_id         UUID NOT NULL REFERENCES app_user(id) ON DELETE CASCADE,
    name            TEXT NOT NULL,
    plate_encrypted TEXT NOT NULL,          -- AES-GCM, chiave applicativa (KMS in produzione)
    plate_hash      TEXT NOT NULL,          -- HMAC-SHA256 per unicità senza decifrare
    vehicle_type    TEXT NOT NULL CHECK (vehicle_type IN ('CAR', 'MOTORCYCLE')),
    created_at      TIMESTAMPTZ NOT NULL,
    UNIQUE (user_id, plate_hash)
);

CREATE TABLE zone_pack (
    pack_id             TEXT PRIMARY KEY,
    data_version        TEXT NOT NULL,
    municipality_code   TEXT NOT NULL,
    municipality_name   TEXT NOT NULL,
    content             TEXT NOT NULL,      -- JSON esatto distribuito ai dispositivi
    signature           TEXT NOT NULL,      -- Ed25519 su content (base64)
    key_id              TEXT NOT NULL,
    bbox                GEOMETRY(Polygon, 4326) NOT NULL,
    imported_at         TIMESTAMPTZ NOT NULL
);

CREATE TABLE zone (
    id              TEXT PRIMARY KEY,
    pack_id         TEXT NOT NULL REFERENCES zone_pack(pack_id) ON DELETE CASCADE,
    name            TEXT NOT NULL,
    operator_id     TEXT NOT NULL,
    source          TEXT NOT NULL,
    geom            GEOMETRY(Polygon, 4326) NOT NULL CHECK (ST_IsValid(geom))
);
CREATE INDEX zone_geom ON zone USING GIST (geom);

CREATE TABLE parking_session (
    id                  UUID PRIMARY KEY,   -- generato dal dispositivo
    user_id             UUID REFERENCES app_user(id) ON DELETE SET NULL,
    vehicle_id          UUID REFERENCES vehicle(id) ON DELETE SET NULL,
    zone_id             TEXT NOT NULL,
    zone_data_version   TEXT NOT NULL,
    operator_id         TEXT NOT NULL,
    status              TEXT NOT NULL CHECK (status IN ('STARTING','ACTIVE','UNCERTAIN','STOPPING','STOPPED','SETTLED','FAILED')),
    operator_ref        TEXT,
    start_at            TIMESTAMPTZ NOT NULL,
    paid_until          TIMESTAMPTZ,
    stop_at             TIMESTAMPTZ,
    final_amount_cents  BIGINT,
    authorized_cents    BIGINT,
    -- Solo il punto di sosta (mai il percorso); azzerato dopo il periodo di conservazione.
    park_point          GEOGRAPHY(Point, 4326),
    park_accuracy_m     DOUBLE PRECISION,
    last_error          TEXT,
    created_at          TIMESTAMPTZ NOT NULL,
    updated_at          TIMESTAMPTZ NOT NULL
);
-- Una sola sosta aperta per veicolo, garantito dal database.
CREATE UNIQUE INDEX one_open_session_per_vehicle ON parking_session(vehicle_id)
    WHERE status IN ('STARTING', 'ACTIVE', 'UNCERTAIN', 'STOPPING');
CREATE INDEX parking_session_user ON parking_session(user_id, created_at DESC);
CREATE INDEX parking_session_open ON parking_session(status) WHERE status NOT IN ('SETTLED', 'FAILED');

-- Movimenti di pagamento. Un solo movimento per (sessione, tipo): il doppio addebito è impossibile a livello di schema.
CREATE TABLE payment (
    id              UUID PRIMARY KEY,
    session_id      UUID NOT NULL REFERENCES parking_session(id),
    kind            TEXT NOT NULL CHECK (kind IN ('AUTHORIZATION', 'CAPTURE', 'VOID', 'REFUND')),
    amount_cents    BIGINT NOT NULL CHECK (amount_cents >= 0),
    psp_reference   TEXT,
    status          TEXT NOT NULL CHECK (status IN ('SUCCEEDED', 'DECLINED', 'PENDING')),
    created_at      TIMESTAMPTZ NOT NULL,
    UNIQUE (session_id, kind)
);

-- Chiavi di idempotenza delle richieste dei dispositivi.
CREATE TABLE idempotency_record (
    user_id         UUID NOT NULL REFERENCES app_user(id) ON DELETE CASCADE,
    idem_key        TEXT NOT NULL,
    request_hash    TEXT NOT NULL,
    response        TEXT,                   -- NULL = richiesta in corso
    created_at      TIMESTAMPTZ NOT NULL,
    PRIMARY KEY (user_id, idem_key)
);

-- Registro di audit immutabile delle operazioni su soste e pagamenti (nessuna coordinata).
CREATE TABLE audit_log (
    id          BIGSERIAL PRIMARY KEY,
    at          TIMESTAMPTZ NOT NULL,
    session_id  UUID,
    action      TEXT NOT NULL,
    detail      TEXT
);
