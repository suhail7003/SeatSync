package com.seatsync;

import java.util.UUID;
import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.ApplicationRunner;
import org.springframework.context.annotation.Profile;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.crypto.bcrypt.BCryptPasswordEncoder;
import org.springframework.stereotype.Component;
import org.springframework.transaction.support.TransactionTemplate;

/** Explicitly opt-in demo fixtures. Never enable the local profile in production. */
@Component
@Profile("local")
public class LocalSeed implements ApplicationRunner {
    private final JdbcTemplate jdbc;
    private final TransactionTemplate transactions;

    public LocalSeed(JdbcTemplate jdbc, TransactionTemplate transactions) {
        this.jdbc = jdbc;
        this.transactions = transactions;
    }

    @Override
    public void run(ApplicationArguments args) {
        transactions.executeWithoutResult(status -> seed());
    }

    private void seed() {
        String hash = new BCryptPasswordEncoder().encode("seatsync-local-demo");
        user("00000000-0000-0000-0000-000000000001", "buyer1@seatsync.local", hash, "BUYER");
        user("00000000-0000-0000-0000-000000000002", "buyer2@seatsync.local", hash, "BUYER");
        user("00000000-0000-0000-0000-000000000003", "organizer1@seatsync.local", hash, "ORGANIZER");
        user("00000000-0000-0000-0000-000000000004", "organizer2@seatsync.local", hash, "ORGANIZER");
        UUID organizer = UUID.fromString("00000000-0000-0000-0000-000000000003");
        event(organizer, 1, "After Hours", "The Willow Room", "Music",
            "An intimate evening of live jazz, warm acoustics and late-night improvisation.", "after-hours", 30, 4, 10, true, "SeatSync Demo");
        event(organizer, 3, "Between the Lines", "Northlight Theatre", "Theatre",
            "A contemporary stage play about the things we say and the things we leave unsaid.", "between-the-lines", 35, 6, 12, true, null);
        event(organizer, 4, "The Sunday Stand-up", "The Corner Club", "Comedy",
            "A rotating lineup of comedians, fresh material and a room full of laughs.", "sunday-stand-up", 42, 6, 10, true, null);
        event(organizer, 5, "Resonance", "Studio 08", "Music",
            "An immersive set of electronic music, layered rhythms and atmospheric sound.", "resonance", 49, 8, 10, true, null);
        event(organizer, 6, "The Art of Slowing Down", "Common Ground", "Talks",
            "A conversation about creativity, attention and finding more space in everyday life.", "slowing-down", 56, 6, 8, true, null);
        event(organizer, 7, "Golden Hour Sessions", "Sundown Hall", "Music",
            "Acoustic performances and stripped-back arrangements in a relaxed setting.", "golden-hour", 63, 6, 10, true, null);
        event(organizer, 2, "Open Studio", "Common Ground", "Talks",
            "An evening of conversations with independent artists.", "", 70, 4, 10, false, "Draft Demo");
    }

    private void event(UUID organizer, int number, String title, String venue, String category,
                       String description, String artwork, int days, int rows, int columns,
                       boolean published, String legacyTitle) {
        UUID id = UUID.fromString("10000000-0000-0000-0000-" + String.format("%012d", number));
        int inserted = jdbc.update("""
            INSERT INTO events (id, organizer_id, title, venue, starts_at, status, category, description, artwork_key)
            VALUES (?, ?, ?, ?, clock_timestamp() + (? * interval '1 day'), ?, ?, ?, ?)
            ON CONFLICT (id) DO NOTHING
            """, id, organizer, title, venue, days, published ? "PUBLISHED" : "DRAFT", category, description, artwork);
        int upgraded = legacyTitle == null ? 0 : jdbc.update("""
            UPDATE events SET title=?, venue=?, category=?, description=?, artwork_key=?
            WHERE id=? AND organizer_id=? AND title=? AND venue='Demo Hall' AND category='Other'
              AND description='' AND artwork_key=''
            """, title, venue, category, description, artwork, id, organizer, legacyTitle);
        // Preserve existing layouts, reservation pointers, publication status and start dates.
        if (inserted == 0 && (upgraded == 0 || published ||
            jdbc.queryForObject("SELECT count(*) FROM event_seats WHERE event_id=?", Integer.class, id) != 0)) return;
        for (char row = 'A'; row < 'A' + rows; row++) {
            for (int column = 1; column <= columns; column++) {
                String label = row + Integer.toString(column);
                jdbc.update("""
                    INSERT INTO event_seats (event_id, seat_id, row_label, seat_number, display_label)
                    VALUES (?, ?, ?, ?, ?) ON CONFLICT (event_id, seat_id) DO NOTHING
                    """, id, label, Character.toString(row), column, label);
            }
        }
    }

    private void user(String id, String email, String hash, String role) {
        jdbc.update("""
            INSERT INTO users (id, email, password_hash, role) VALUES (?, ?, ?, ?)
            ON CONFLICT (id) DO NOTHING
            """, UUID.fromString(id), email, hash, role);
    }
}

