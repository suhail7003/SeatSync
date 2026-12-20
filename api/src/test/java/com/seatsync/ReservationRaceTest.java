package com.seatsync;

import static org.assertj.core.api.Assertions.*;
import java.util.*;
import java.util.concurrent.*;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;

@Testcontainers
@SpringBootTest(webEnvironment=SpringBootTest.WebEnvironment.NONE, properties={"spring.datasource.hikari.maximum-pool-size=25", "seatsync.expiry.enabled=false"})
class ReservationRaceTest {
    @Container static final PostgreSQLContainer<?> DB = new PostgreSQLContainer<>("postgres:16.6");
    @DynamicPropertySource static void database(DynamicPropertyRegistry r) {
        r.add("spring.datasource.url",DB::getJdbcUrl); r.add("spring.datasource.username",DB::getUsername); r.add("spring.datasource.password",DB::getPassword);
    }
    @Autowired JdbcTemplate db;
    @Autowired ReservationService service;
    @Autowired org.springframework.transaction.support.TransactionTemplate transactions;
    @Autowired com.fasterxml.jackson.databind.ObjectMapper json;
    UUID event;
    UUID organizer;
    List<UUID> buyers;

    @BeforeEach void fixture() {
        organizer=UUID.randomUUID(); event=UUID.randomUUID(); buyers=new ArrayList<>();
        db.update("INSERT INTO users VALUES (?,?,?,?)",organizer,organizer+"@test.local","hash","ORGANIZER");
        for (int i=0;i<20;i++) { UUID buyer=UUID.randomUUID(); buyers.add(buyer); db.update("INSERT INTO users VALUES (?,?,?,?)",buyer,buyer+"@test.local","hash","BUYER"); }
        db.update("INSERT INTO events (id,organizer_id,title,venue,starts_at,status) VALUES (?,?,?, ?, clock_timestamp()+interval '1 day', 'PUBLISHED')",event,organizer,"Test","Hall");
        for (int i=7;i<=9;i++) db.update("INSERT INTO event_seats(event_id,seat_id,row_label,seat_number,display_label) VALUES (?,?,'A',?,?)",event,"A"+i,i,"A"+i);
    }

    @Test void twentyBuyersRaceForOneSeat() throws Exception {
        ExecutorService pool=Executors.newFixedThreadPool(20);
        CyclicBarrier barrier=new CyclicBarrier(20);
        try {
            List<Future<ReservationService.Result>> futures=new ArrayList<>();
            for (UUID buyer:buyers) futures.add(pool.submit(() -> { barrier.await(30,TimeUnit.SECONDS); return service.hold(buyer,UUID.randomUUID(),event,List.of("A7")); }));
            List<ReservationService.Result> results=new ArrayList<>();
            for (Future<ReservationService.Result> f:futures) results.add(f.get(60,TimeUnit.SECONDS));
            assertThat(results.stream().filter(r->r.status()==201).count()).isEqualTo(1);
            assertThat(results.stream().filter(r->r.code().equals("SEAT_UNAVAILABLE")).count()).isEqualTo(19);
            assertThat(db.queryForObject("SELECT count(*) FROM reservations WHERE event_id=? AND state='HELD'",Integer.class,event)).isEqualTo(1);
            assertThat(db.queryForObject("SELECT count(*) FROM event_seats s JOIN reservations r ON r.id=s.current_reservation_id WHERE s.event_id=? AND s.seat_id='A7' AND r.state='HELD'",Integer.class,event)).isEqualTo(1);
        } finally { pool.shutdownNow(); }
    }

    @Test void expiredGroupCannotStealReassignedSeat() {
        var first=service.hold(buyers.get(0),UUID.randomUUID(),event,List.of("A7","A8"));
        db.update("UPDATE reservations SET expires_at=clock_timestamp()-interval '1 second' WHERE id=?",first.reservationId());
        var second=service.hold(buyers.get(1),UUID.randomUUID(),event,List.of("A7"));
        assertThat(second.status()).isEqualTo(201);
        service.expireBatch(100);
        var late=service.confirm(buyers.get(0),UUID.randomUUID(),first.reservationId());
        assertThat(late.code()).isEqualTo("HOLD_EXPIRED");
        UUID owner=db.queryForObject("SELECT current_reservation_id FROM event_seats WHERE event_id=? AND seat_id='A7'",UUID.class,event);
        assertThat(owner).isEqualTo(second.reservationId());
        assertThat(db.queryForObject("SELECT current_reservation_id FROM event_seats WHERE event_id=? AND seat_id='A8'",UUID.class,event)).isNull();
        System.out.printf("Original reservation: %s; new reservation: %s; A7 owner: %s; A8 owner: none; audit: passed%n",first.reservationId(),second.reservationId(),owner);
    }

    @Test void replayIsIdenticalAndChangedRequestIsRejected() {
        UUID key=UUID.randomUUID();
        var first=service.hold(buyers.get(0),key,event,List.of("A8","A7"));
        assertThat(service.hold(buyers.get(0),key,event,List.of("A7","A8"))).isEqualTo(first);
        assertThat(service.hold(buyers.get(0),key,event,List.of("A9")).code()).isEqualTo("KEY_REUSED");
        assertThat(db.queryForObject("SELECT count(*) FROM reservations WHERE event_id=?",Integer.class,event)).isEqualTo(1);
    }

    @Test void failedItemInsertionRollsBackReservationAndRequestKey() {
        UUID key=UUID.randomUUID();
        db.execute("CREATE FUNCTION reject_test_item() RETURNS trigger LANGUAGE plpgsql AS $$ BEGIN IF NEW.seat_id = 'A8' THEN RAISE EXCEPTION 'forced failure'; END IF; RETURN NEW; END $$");
        db.execute("CREATE TRIGGER reject_test_item BEFORE INSERT ON reservation_items FOR EACH ROW EXECUTE FUNCTION reject_test_item()");
        try {
            assertThatThrownBy(() -> service.hold(buyers.get(0),key,event,List.of("A7","A8"))).isInstanceOf(RuntimeException.class);
            assertThat(db.queryForObject("SELECT count(*) FROM reservations WHERE event_id=?",Integer.class,event)).isZero();
            assertThat(db.queryForObject("SELECT count(*) FROM request_keys WHERE actor_id=? AND key=?",Integer.class,buyers.get(0),key)).isZero();
            assertThat(db.queryForObject("SELECT count(*) FROM event_seats WHERE event_id=? AND current_reservation_id IS NOT NULL",Integer.class,event)).isZero();
        } finally { db.execute("DROP TRIGGER reject_test_item ON reservation_items"); db.execute("DROP FUNCTION reject_test_item()"); }
        assertThat(service.hold(buyers.get(0),key,event,List.of("A7","A8")).status()).isEqualTo(201);
    }
    @AfterEach void auditAllCommittedState() throws Exception {
        try (var stream=getClass().getResourceAsStream("/audit/reservation_audit.sql")) {
            String sql=new String(Objects.requireNonNull(stream).readAllBytes(),java.nio.charset.StandardCharsets.UTF_8);
            assertThat(db.queryForList(sql)).as("independent reservation audit").isEmpty();
        }
    }

    @Test void overlappingGroupsRemainAtomicWithReversedInput() throws Exception {
        ExecutorService pool=Executors.newFixedThreadPool(2); CyclicBarrier gate=new CyclicBarrier(2);
        try {
            Future<ReservationService.Result> left=pool.submit(()->{gate.await(10,TimeUnit.SECONDS);return service.hold(buyers.get(0),UUID.randomUUID(),event,List.of("A8","A7"));});
            Future<ReservationService.Result> right=pool.submit(()->{gate.await(10,TimeUnit.SECONDS);return service.hold(buyers.get(1),UUID.randomUUID(),event,List.of("A9","A8"));});
            var a=left.get(30,TimeUnit.SECONDS); var b=right.get(30,TimeUnit.SECONDS);
            assertThat(List.of(a.status(),b.status())).containsExactlyInAnyOrder(201,409);
            var winner=a.status()==201?a:b; List<String> expected=a.status()==201?List.of("A7","A8"):List.of("A8","A9");
            assertThat(db.query("SELECT seat_id FROM reservation_items WHERE reservation_id=? ORDER BY seat_id",(rs,n)->rs.getString(1),winner.reservationId())).containsExactlyElementsOf(expected);
            String unused=a.status()==201?"A9":"A7";
            assertThat(db.queryForObject("SELECT current_reservation_id FROM event_seats WHERE event_id=? AND seat_id=?",UUID.class,event,unused)).isNull();
        } finally {pool.shutdownNow();}
    }

    @Test void tenParallelRetriesShareOneEffectAndRejectChangedInput() throws Exception {
        ExecutorService pool=Executors.newFixedThreadPool(10); CyclicBarrier gate=new CyclicBarrier(10); UUID key=UUID.randomUUID();
        try {
            List<Future<ReservationService.Result>> futures=new ArrayList<>();
            for(int i=0;i<10;i++) futures.add(pool.submit(()->{gate.await(10,TimeUnit.SECONDS);return service.hold(buyers.get(0),key,event,List.of("A7","A8"));}));
            var first=futures.get(0).get(30,TimeUnit.SECONDS); assertThat(first.status()).isEqualTo(201);
            for(var f:futures) assertThat(f.get(30,TimeUnit.SECONDS)).isEqualTo(first);
            assertThat(service.hold(buyers.get(0),key,event,List.of("A9")).code()).isEqualTo("KEY_REUSED");
            assertThat(db.queryForObject("SELECT count(*) FROM reservations WHERE event_id=?",Integer.class,event)).isEqualTo(1);
            assertThat(db.queryForObject("SELECT count(*) FROM reservation_items WHERE reservation_id=?",Integer.class,first.reservationId())).isEqualTo(2);
        } finally {pool.shutdownNow();}
    }

    @Test void confirmationReadsTimeAfterWaitingForSeatLock() throws Exception {
        var held=service.hold(buyers.get(0),UUID.randomUUID(),event,List.of("A7"));
        ExecutorService pool=Executors.newSingleThreadExecutor();
        try (var connection=Objects.requireNonNull(db.getDataSource()).getConnection()) {
            connection.setAutoCommit(false);
            try (var lock=connection.prepareStatement("SELECT seat_id FROM event_seats WHERE event_id=? AND seat_id='A7' FOR UPDATE")) { lock.setObject(1,event); lock.executeQuery().close(); }
            Future<ReservationService.Result> pending=pool.submit(()->service.confirm(buyers.get(0),UUID.randomUUID(),held.reservationId()));
            awaitBlockedSeatLock();
            try (var expire=connection.prepareStatement("UPDATE reservations SET expires_at=clock_timestamp()-interval '1 second' WHERE id=?")) { expire.setObject(1,held.reservationId()); expire.executeUpdate(); }
            connection.commit();
            assertThat(pending.get(30,TimeUnit.SECONDS).code()).isEqualTo("HOLD_EXPIRED");
            assertThat(db.queryForObject("SELECT current_reservation_id FROM event_seats WHERE event_id=? AND seat_id='A7'",UUID.class,event)).isNull();
        } finally {pool.shutdownNow();}
    }
    private void awaitBlockedSeatLock() throws Exception {
        long deadline=System.nanoTime()+TimeUnit.SECONDS.toNanos(10);
        while(System.nanoTime()<deadline) {
            Integer waiting=db.queryForObject("SELECT count(*) FROM pg_stat_activity WHERE datname=current_database() AND wait_event_type='Lock' AND query LIKE '%event_seats%' AND query LIKE '%FOR UPDATE%'",Integer.class);
            if(waiting!=null && waiting>0) return;
            Thread.sleep(20); // Poll an observable lock state, rather than guessing race ordering.
        }
        throw new AssertionError("Confirmation did not wait for the seat lock");
    }

    @Test void cancelAndRebookHaveOnlyLegalOutcomes() throws Exception {
        var old=service.hold(buyers.get(0),UUID.randomUUID(),event,List.of("A7"));
        ExecutorService pool=Executors.newFixedThreadPool(2); CyclicBarrier gate=new CyclicBarrier(2);
        try {
            Future<ReservationService.Result> cancel=pool.submit(()->{gate.await();return service.cancel(buyers.get(0),UUID.randomUUID(),old.reservationId());});
            Future<ReservationService.Result> rebook=pool.submit(()->{gate.await();return service.hold(buyers.get(1),UUID.randomUUID(),event,List.of("A7"));});
            assertThat(cancel.get(30,TimeUnit.SECONDS).code()).isEqualTo("CANCELLED"); var result=rebook.get(30,TimeUnit.SECONDS);
            assertThat(result.status()).isIn(201,409);
            UUID pointer=db.queryForObject("SELECT current_reservation_id FROM event_seats WHERE event_id=? AND seat_id='A7'",UUID.class,event);
            if(result.status()==201) assertThat(pointer).isEqualTo(result.reservationId()); else assertThat(pointer).isNull();
        } finally {pool.shutdownNow();}
    }

    @Test void blockAndHoldHaveOnlyLegalOutcomes() throws Exception {
        ExecutorService pool=Executors.newFixedThreadPool(2); CyclicBarrier gate=new CyclicBarrier(2);
        try {
            Future<ReservationService.Result> block=pool.submit(()->{gate.await();return service.setBlocked(organizer,UUID.randomUUID(),event,List.of("A7"),true);});
            Future<ReservationService.Result> hold=pool.submit(()->{gate.await();return service.hold(buyers.get(0),UUID.randomUUID(),event,List.of("A7"));});
            var b=block.get(30,TimeUnit.SECONDS);var h=hold.get(30,TimeUnit.SECONDS);
            if(b.status()==200) {assertThat(h.code()).isEqualTo("SEAT_UNAVAILABLE");assertThat(db.queryForObject("SELECT blocked FROM event_seats WHERE event_id=? AND seat_id='A7'",Boolean.class,event)).isTrue();}
            else {assertThat(b.code()).isEqualTo("SEAT_UNAVAILABLE");assertThat(h.status()).isEqualTo(201);}
        } finally {pool.shutdownNow();}
    }

    @Test void concurrentCleanersCannotRemoveReassignedSeat() throws Exception {
        var old=service.hold(buyers.get(0),UUID.randomUUID(),event,List.of("A7","A8"));
        db.update("UPDATE reservations SET expires_at=clock_timestamp()-interval '1 second' WHERE id=?",old.reservationId());
        ReservationService secondInstance=new ReservationService(db,transactions,json,java.time.Duration.ofMinutes(5));
        var replacement=secondInstance.hold(buyers.get(1),UUID.randomUUID(),event,List.of("A7"));
        ExecutorService pool=Executors.newFixedThreadPool(2); CyclicBarrier gate=new CyclicBarrier(2);
        try {
            Future<Integer> one=pool.submit(()->{gate.await();return service.expireBatch(100);});
            Future<Integer> two=pool.submit(()->{gate.await();return secondInstance.expireBatch(100);});
            one.get(30,TimeUnit.SECONDS);two.get(30,TimeUnit.SECONDS);
            assertThat(db.queryForObject("SELECT current_reservation_id FROM event_seats WHERE event_id=? AND seat_id='A7'",UUID.class,event)).isEqualTo(replacement.reservationId());
            assertThat(db.queryForObject("SELECT current_reservation_id FROM event_seats WHERE event_id=? AND seat_id='A8'",UUID.class,event)).isNull();
        } finally {pool.shutdownNow();}
    }
    @Test void confirmationAndExpiryAtDeadlineCannotConfirmExpiredHold() throws Exception {
        var held=service.hold(buyers.get(0),UUID.randomUUID(),event,List.of("A7"));
        db.update("UPDATE reservations SET expires_at=clock_timestamp()-interval '1 second' WHERE id=?",held.reservationId());
        ExecutorService pool=Executors.newFixedThreadPool(2); CyclicBarrier gate=new CyclicBarrier(2);
        try {
            Future<ReservationService.Result> confirm=pool.submit(()->{gate.await();return service.confirm(buyers.get(0),UUID.randomUUID(),held.reservationId());});
            Future<Integer> cleanup=pool.submit(()->{gate.await();return service.expireBatch(100);});
            assertThat(confirm.get(30,TimeUnit.SECONDS).code()).isEqualTo("HOLD_EXPIRED");cleanup.get(30,TimeUnit.SECONDS);
            assertThat(db.queryForObject("SELECT state FROM reservations WHERE id=?",String.class,held.reservationId())).isEqualTo("EXPIRED");
        } finally {pool.shutdownNow();}
    }
    @Test void independentAuditDetectsDuplicateClaimsAndPointerMismatch() throws Exception {
        var first=service.hold(buyers.get(0),UUID.randomUUID(),event,List.of("A7"));
        // Deliberately construct an invalid live state to verify the audit detects it.
        db.update("UPDATE event_seats SET current_reservation_id=NULL WHERE event_id=? AND seat_id='A7'",event);
        var second=service.hold(buyers.get(1),UUID.randomUUID(),event,List.of("A7"));
        try (var stream=getClass().getResourceAsStream("/audit/reservation_audit.sql")) {
            String sql=new String(Objects.requireNonNull(stream).readAllBytes(),java.nio.charset.StandardCharsets.UTF_8);
            var violations=db.queryForList(sql);
            assertThat(violations).extracting(row->row.get("violation")).contains("MULTIPLE_LIVE_CLAIMS","LIVE_POINTER_MISMATCH");
        } finally {
            // Never clear the second buyer's pointer while repairing the deliberately invalid state.
            service.cancel(buyers.get(0),UUID.randomUUID(),first.reservationId());
        }
        assertThat(db.queryForObject("SELECT current_reservation_id FROM event_seats WHERE event_id=? AND seat_id='A7'",UUID.class,event)).isEqualTo(second.reservationId());
    }
}

