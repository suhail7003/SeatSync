package com.seatsync;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;

@Testcontainers
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.NONE)
@ActiveProfiles("local")
class DatabaseFoundationTest {
    @Container static final PostgreSQLContainer<?> DB = new PostgreSQLContainer<>("postgres:16.6");

    @DynamicPropertySource
    static void database(DynamicPropertyRegistry registry) {
        registry.add("spring.datasource.url", DB::getJdbcUrl);
        registry.add("spring.datasource.username", DB::getUsername);
        registry.add("spring.datasource.password", DB::getPassword);
    }

    @Autowired JdbcTemplate jdbc;
    @Autowired LocalSeed seed;
    @Autowired ApplicationArguments arguments;

    @Test
    void migrationAndRepeatableSeedProduceExpectedFutureEvent() {
        seed.run(arguments);
        assertThat(jdbc.queryForObject("SELECT count(*) FROM events WHERE status='PUBLISHED' AND artwork_key<>''", Integer.class)).isEqualTo(6);
        assertThat(jdbc.queryForObject("SELECT count(*) FROM users", Integer.class)).isEqualTo(4);
        assertThat(jdbc.queryForObject("SELECT count(*) FROM events WHERE starts_at > clock_timestamp()", Integer.class)).isEqualTo(7);
        assertThat(jdbc.queryForObject("SELECT count(*) FROM event_seats", Integer.class)).isEqualTo(400);
        assertThat(jdbc.queryForObject("SELECT count(*) FROM event_seats WHERE event_id='10000000-0000-0000-0000-000000000001' AND seat_id IN ('A7','A8')", Integer.class)).isEqualTo(2);
    }

    @Test
    void seatPointerCannotReferToReservationWithoutMatchingItem() {
        UUID event = UUID.fromString("10000000-0000-0000-0000-000000000001");
        assertThatThrownBy(() -> jdbc.update("UPDATE event_seats SET current_reservation_id = ? WHERE event_id = ? AND seat_id = 'A7'", UUID.randomUUID(), event))
            .isInstanceOf(DataIntegrityViolationException.class);
    }
}

