package com.seatsync;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.sql.Timestamp;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ThreadLocalRandom;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.dao.CannotAcquireLockException;
import org.springframework.dao.DeadlockLoserDataAccessException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionTemplate;

/** Database-only booking commands. Callers must authenticate the actor before invoking these methods. */
@Service
public class ReservationService {
    public record Result(int status, String code, UUID reservationId, List<String> seats, Instant serverTime, Instant expiresAt) {}
    private record Event(String status, Instant startsAt, UUID organizer) {}
    private record Reservation(UUID event, UUID buyer, String state, Instant expires) {}
    private final JdbcTemplate db;
    private final TransactionTemplate tx;
    private final ObjectMapper json;
    private final Duration ttl;

    public ReservationService(JdbcTemplate db, TransactionTemplate tx, ObjectMapper json,
                              @Value("${seatsync.hold-duration:PT5M}") Duration ttl) {
        if (ttl.isZero() || ttl.isNegative()) throw new IllegalArgumentException("Hold duration must be positive");
        this.db = db; this.tx = tx; this.json = json; this.ttl = ttl;
    }

    public Result hold(UUID actor, UUID key, UUID event, List<String> requested) {
        if (actor == null || key == null || event == null || requested == null || requested.isEmpty() || requested.size() > 6
                || requested.stream().anyMatch(s -> s == null || s.isBlank()) || requested.stream().distinct().count() != requested.size())
            return result(400, "INVALID_REQUEST", null, List.of(), null, null);
        List<String> seats = requested.stream().sorted().toList();
        return command(actor, key, "hold|" + event + "|" + seats.stream().map(s -> s.length() + ":" + s).reduce("", String::concat), () -> {
            Integer buyers = db.queryForObject("SELECT count(*) FROM users WHERE id=? AND role='BUYER'", Integer.class, actor);
            if (buyers == 0) return result(403, "FORBIDDEN", null, List.of(), null, null);
            List<String> locked = lockSeats(event, seats);
            Instant now = now();
            Event e = event(event);
            if (e == null || !e.status.equals("PUBLISHED") || !now.isBefore(e.startsAt)) return result(409, "EVENT_UNAVAILABLE", null, seats, now, null);
            if (locked.size() != seats.size()) return result(400, "INVALID_SEATS", null, seats, now, null);
            List<String> unavailable = db.query("""
                SELECT s.display_label FROM event_seats s LEFT JOIN reservations r ON r.id=s.current_reservation_id
                WHERE s.event_id=? AND s.seat_id IN (%s) AND (s.blocked OR r.state='CONFIRMED' OR (r.state='HELD' AND r.expires_at>?))
                ORDER BY s.seat_id
                """.formatted(placeholders(seats.size())), (rs, n) -> rs.getString(1), args(event, seats, Timestamp.from(now)));
            if (!unavailable.isEmpty()) return result(409, "SEAT_UNAVAILABLE", null, unavailable, now, null);
            UUID id = UUID.randomUUID();
            Instant expiry = now.plus(ttl).isBefore(e.startsAt) ? now.plus(ttl) : e.startsAt;
            db.update("INSERT INTO reservations(id,event_id,buyer_id,state,created_at,expires_at) VALUES (?,?,?,'HELD',?,?)", id,event,actor,Timestamp.from(now),Timestamp.from(expiry));
            for (String seat : seats) db.update("INSERT INTO reservation_items(event_id,reservation_id,seat_id) VALUES (?,?,?)",event,id,seat);
            for (String seat : seats) db.update("UPDATE event_seats SET current_reservation_id=? WHERE event_id=? AND seat_id=?",id,event,seat);
            return result(201, "HELD", id, seats, now, expiry);
        });
    }

    public Result confirm(UUID actor, UUID key, UUID id) { return transition(actor,key,id,"confirm"); }
    public Result cancel(UUID actor, UUID key, UUID id) { return transition(actor,key,id,"cancel"); }

    private Result transition(UUID actor, UUID key, UUID id, String action) {
        if (actor == null || key == null || id == null) return result(400,"INVALID_REQUEST",null,List.of(),null,null);
        return command(actor,key,action + "|" + id,() -> change(actor,id,action));
    }

    private Result change(UUID actor, UUID id, String action) {
        Reservation initial = reservation(id, false);
        if (initial == null) return result(404,"NOT_FOUND",null,List.of(),null,null);
        List<String> seats = db.query("SELECT seat_id FROM reservation_items WHERE reservation_id=? ORDER BY seat_id", (rs,n)->rs.getString(1),id);
        lockSeats(initial.event, seats);
        Reservation r = reservation(id, true);
        Instant now = now();
        Event e = event(r.event);
        if (!action.equals("expire") && !r.buyer.equals(actor) && !(action.equals("cancel") && e.organizer.equals(actor)))
            return result(403,"FORBIDDEN",null,List.of(),now,null);
        if (action.equals("expire")) {
            if (r.state.equals("HELD") && !now.isBefore(r.expires)) {
                db.update("UPDATE reservations SET state='EXPIRED' WHERE id=?",id);
                clear(id,r.event);
                return result(200,"EXPIRED",id,seats,now,r.expires);
            }
            return result(200,r.state,id,seats,now,r.expires);
        }
        if (action.equals("confirm")) {
            if (r.state.equals("CONFIRMED")) return result(200,"CONFIRMED",id,seats,now,r.expires);
            if (r.state.equals("EXPIRED") || (r.state.equals("HELD") && !now.isBefore(r.expires))) {
                if (r.state.equals("HELD")) { db.update("UPDATE reservations SET state='EXPIRED' WHERE id=?",id); clear(id,r.event); }
                return result(410,"HOLD_EXPIRED",id,seats,now,r.expires);
            }
            if (!r.state.equals("HELD") || !now.isBefore(e.startsAt)) return result(409,"INVALID_STATE",id,seats,now,r.expires);
            Integer count = db.queryForObject("SELECT count(*) FROM event_seats WHERE event_id=? AND current_reservation_id=?",Integer.class,r.event,id);
            if (count != seats.size()) return result(409,"SEAT_UNAVAILABLE",id,seats,now,r.expires);
            db.update("UPDATE reservations SET state='CONFIRMED', confirmed_at=? WHERE id=?",Timestamp.from(now),id);
            return result(200,"CONFIRMED",id,seats,now,r.expires);
        }
        if (r.state.equals("CANCELLED")) return result(200,"CANCELLED",id,seats,now,r.expires);
        if (!now.isBefore(e.startsAt)) return result(409,"EVENT_STARTED",id,seats,now,r.expires);
        if (r.state.equals("EXPIRED") || (r.state.equals("HELD") && !now.isBefore(r.expires))) {
            if (r.state.equals("HELD")) { db.update("UPDATE reservations SET state='EXPIRED' WHERE id=?",id); clear(id,r.event); }
            return result(410,"HOLD_EXPIRED",id,seats,now,r.expires);
        }
        if (!r.state.equals("HELD") && !r.state.equals("CONFIRMED")) return result(409,"INVALID_STATE",id,seats,now,r.expires);
        db.update("UPDATE reservations SET state='CANCELLED', cancelled_at=? WHERE id=?",Timestamp.from(now),id);
        clear(id,r.event);
        return result(200,"CANCELLED",id,seats,now,r.expires);
    }

    public Result setBlocked(UUID actor, UUID key, UUID event, List<String> requested, boolean blocked) {
        if (actor == null || key == null || event == null || requested == null || requested.isEmpty() || requested.size() > 500
            || requested.stream().anyMatch(s -> s == null || s.isBlank()) || requested.stream().distinct().count() != requested.size())
            return result(400,"INVALID_REQUEST",null,List.of(),null,null);
        List<String> seats=requested.stream().sorted().toList();
        return command(actor,key,"block|"+event+"|"+blocked+"|"+seats.stream().map(s -> s.length()+":"+s).reduce("",String::concat),()->{
            List<String> locked=lockSeats(event,seats);
            Instant time=now(); Event e=event(event);
            if(e==null) return result(404,"NOT_FOUND",null,List.of(),time,null);
            if(!e.organizer.equals(actor)) return result(403,"FORBIDDEN",null,List.of(),time,null);
            if(!e.status.equals("PUBLISHED")) return result(409,"EVENT_UNAVAILABLE",null,List.of(),time,null);
            if(!time.isBefore(e.startsAt)) return result(409,"EVENT_STARTED",null,List.of(),time,null);
            if(locked.size()!=seats.size()) return result(400,"INVALID_SEATS",null,List.of(),time,null);
            List<String> occupied=db.query("""
                SELECT s.display_label FROM event_seats s JOIN reservations r ON r.id=s.current_reservation_id
                WHERE s.event_id=? AND s.seat_id IN (%s) AND (r.state='CONFIRMED' OR (r.state='HELD' AND r.expires_at>?)) ORDER BY s.seat_id
                """.formatted(placeholders(seats.size())),(rs,n)->rs.getString(1),args(event,seats,Timestamp.from(time)));
            if(!occupied.isEmpty()) return result(409,"SEAT_UNAVAILABLE",null,occupied,time,null);
            for(String seat:seats) db.update("UPDATE event_seats SET current_reservation_id=NULL,blocked=? WHERE event_id=? AND seat_id=?",blocked,event,seat);
            return result(200,blocked ? "BLOCKED" : "UNBLOCKED",null,seats,time,null);
        });
    }
    /** Safe to run concurrently on multiple instances; candidates are discovered without locks. */
    public int expireBatch(int limit) {
        if (limit < 1 || limit > 1000) throw new IllegalArgumentException("Invalid batch size");
        List<UUID> ids = db.query("SELECT id FROM reservations WHERE state='HELD' AND expires_at<=clock_timestamp() ORDER BY expires_at LIMIT ?",(rs,n)->rs.getObject(1,UUID.class),limit);
        for (UUID id : ids) retry(() -> tx.execute(status -> change(null,id,"expire")));
        return ids.size();
    }

    private Result command(UUID actor, UUID key, String fingerprint, java.util.function.Supplier<Result> work) {
        return retry(() -> tx.execute(status -> {
            int inserted = db.update("INSERT INTO request_keys(actor_id,key,fingerprint) VALUES (?,?,?) ON CONFLICT DO NOTHING",actor,key,fingerprint);
            if (inserted == 0) {
                Map<String,Object> row = db.queryForMap("SELECT fingerprint,response_body::text AS body FROM request_keys WHERE actor_id=? AND key=?",actor,key);
                if (!fingerprint.equals(row.get("fingerprint"))) return result(409,"KEY_REUSED",null,List.of(),null,null);
                try { return json.readValue((String)row.get("body"),Result.class); } catch (JsonProcessingException ex) { throw new IllegalStateException(ex); }
            }
            Result result = work.get();
            try { db.update("UPDATE request_keys SET response_status=?,response_body=CAST(? AS jsonb) WHERE actor_id=? AND key=?",result.status,json.writeValueAsString(result),actor,key); }
            catch (JsonProcessingException ex) { throw new IllegalStateException(ex); }
            return result;
        }));
    }
    private Result retry(java.util.function.Supplier<Result> work) {
        for (int attempt=0;;attempt++) {
            try { return work.get(); }
            catch (CannotAcquireLockException | DeadlockLoserDataAccessException ex) {
                if (attempt == 2) return result(503,"RETRYABLE",null,List.of(),null,null);
                try { Thread.sleep(ThreadLocalRandom.current().nextLong(10,51)); } catch (InterruptedException interrupted) { Thread.currentThread().interrupt(); throw new IllegalStateException(interrupted); }
            }
        }
    }
    private List<String> lockSeats(UUID event,List<String> seats) {
        if (seats.isEmpty()) return List.of();
        return db.query("SELECT seat_id FROM event_seats WHERE event_id=? AND seat_id IN (%s) ORDER BY seat_id FOR UPDATE".formatted(placeholders(seats.size())),(rs,n)->rs.getString(1),args(event,seats));
    }
    private void clear(UUID id,UUID event) { db.update("UPDATE event_seats SET current_reservation_id=NULL WHERE event_id=? AND current_reservation_id=?",event,id); }
    private Instant now() { return db.queryForObject("SELECT clock_timestamp()",Timestamp.class).toInstant(); }
    private Event event(UUID id) { return db.query("SELECT status,starts_at,organizer_id FROM events WHERE id=?",rs -> rs.next() ? new Event(rs.getString(1),rs.getTimestamp(2).toInstant(),rs.getObject(3,UUID.class)) : null,id); }
    private Reservation reservation(UUID id,boolean lock) { return db.query("SELECT event_id,buyer_id,state,expires_at FROM reservations WHERE id=?" + (lock ? " FOR UPDATE" : ""),rs -> rs.next() ? new Reservation(rs.getObject(1,UUID.class),rs.getObject(2,UUID.class),rs.getString(3),rs.getTimestamp(4).toInstant()) : null,id); }
    private static Result result(int status,String code,UUID id,List<String> seats,Instant now,Instant expiry) { return new Result(status,code,id,seats,now,expiry); }
    private static String placeholders(int count) { return String.join(",",java.util.Collections.nCopies(count,"?")); }
    private static Object[] args(UUID event,List<String> seats,Object... tail) { List<Object> result = new ArrayList<>(); result.add(event); result.addAll(seats); result.addAll(List.of(tail)); return result.toArray(); }
}
