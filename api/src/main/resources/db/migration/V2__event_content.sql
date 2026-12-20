ALTER TABLE events
    ADD COLUMN category text NOT NULL DEFAULT 'Other' CHECK (category IN ('Music', 'Comedy', 'Theatre', 'Talks', 'Other')),
    ADD COLUMN description text NOT NULL DEFAULT '',
    ADD COLUMN artwork_key text NOT NULL DEFAULT '';
