CREATE TABLE users (
    id uuid PRIMARY KEY,
    email text NOT NULL UNIQUE CHECK (email = lower(btrim(email)) AND email <> ''),
    password_hash text NOT NULL,
    role text NOT NULL CHECK (role IN ('BUYER', 'ORGANIZER'))
);

CREATE TABLE events (
    id uuid PRIMARY KEY,
    organizer_id uuid NOT NULL REFERENCES users(id),
    title text NOT NULL,
    venue text NOT NULL,
    starts_at timestamptz NOT NULL,
    status text NOT NULL CHECK (status IN ('DRAFT', 'PUBLISHED'))
);
CREATE INDEX events_publication_start_idx ON events (status, starts_at);

CREATE TABLE event_seats (
    event_id uuid NOT NULL REFERENCES events(id),
    seat_id text NOT NULL,
    row_label text NOT NULL,
    seat_number integer NOT NULL CHECK (seat_number > 0),
    display_label text NOT NULL,
    blocked boolean NOT NULL DEFAULT false,
    current_reservation_id uuid,
    PRIMARY KEY (event_id, seat_id),
    UNIQUE (event_id, display_label),
    CHECK (NOT blocked OR current_reservation_id IS NULL)
);
CREATE INDEX event_seats_reservation_idx ON event_seats (event_id, current_reservation_id);

CREATE TABLE reservations (
    id uuid PRIMARY KEY,
    event_id uuid NOT NULL REFERENCES events(id),
    buyer_id uuid NOT NULL REFERENCES users(id),
    state text NOT NULL CHECK (state IN ('HELD', 'CONFIRMED', 'CANCELLED', 'EXPIRED')),
    created_at timestamptz NOT NULL,
    expires_at timestamptz NOT NULL,
    confirmed_at timestamptz,
    cancelled_at timestamptz,
    UNIQUE (event_id, id)
);
CREATE INDEX reservations_held_expiry_idx ON reservations (expires_at) WHERE state = 'HELD';
CREATE INDEX reservations_buyer_event_idx ON reservations (buyer_id, event_id);

CREATE TABLE reservation_items (
    event_id uuid NOT NULL,
    reservation_id uuid NOT NULL,
    seat_id text NOT NULL,
    PRIMARY KEY (event_id, reservation_id, seat_id),
    FOREIGN KEY (event_id, reservation_id) REFERENCES reservations(event_id, id),
    FOREIGN KEY (event_id, seat_id) REFERENCES event_seats(event_id, seat_id)
);

ALTER TABLE event_seats ADD CONSTRAINT event_seats_current_item_fk
    FOREIGN KEY (event_id, current_reservation_id, seat_id)
    REFERENCES reservation_items(event_id, reservation_id, seat_id);

CREATE TABLE request_keys (
    actor_id uuid NOT NULL REFERENCES users(id),
    key uuid NOT NULL,
    fingerprint text NOT NULL,
    response_status integer,
    response_body jsonb,
    created_at timestamptz NOT NULL DEFAULT clock_timestamp(),
    CHECK ((response_status IS NULL) = (response_body IS NULL)),
    PRIMARY KEY (actor_id, key)
);
