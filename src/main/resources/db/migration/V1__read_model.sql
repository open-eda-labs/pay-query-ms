-- Leitura do pay-query-ms, no esquema query do papel pay_query (db/roles.sql do pay-platform).
-- Montada só por eventos; dinheiro em centavos, bigint (int64).

-- payment.updated: a linha guarda a maior versão vista do agregado.
CREATE TABLE payment (
    payment_id    text PRIMARY KEY,
    account_id    text   NOT NULL,
    version       bigint NOT NULL,
    status        text   NOT NULL,
    amount_cents  bigint NOT NULL,
    end_to_end_id text   NOT NULL
);

-- ledger.changed: estado inteiro da conta, na maior versão vista.
CREATE TABLE account (
    account_id      text PRIMARY KEY,
    version         bigint NOT NULL,
    posted_cents    bigint NOT NULL,
    available_cents bigint NOT NULL
);

-- Lançamentos de ledger.changed: fatos imutáveis, entram em qualquer ordem e uma vez só.
CREATE TABLE entry (
    entry_id     text PRIMARY KEY,
    account_id   text        NOT NULL,
    payment_id   text        NOT NULL,
    amount_cents bigint      NOT NULL,
    kind         text        NOT NULL,
    booked_at    timestamptz NOT NULL
);
CREATE INDEX entry_by_account ON entry (account_id, booked_at, entry_id);

-- Repetição: o par ce-source e ce-id já aplicado.
CREATE TABLE processed_event (
    source text NOT NULL,
    id     text NOT NULL,
    PRIMARY KEY (source, id)
);

-- Evento inválido: guardado aqui, confirmado, e a fila segue.
CREATE TABLE quarantine (
    id          bigint GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
    subject     text        NOT NULL,
    ce_source   text,
    ce_id       text,
    reason      text        NOT NULL,
    body        bytea       NOT NULL,
    received_at timestamptz NOT NULL DEFAULT now()
);
