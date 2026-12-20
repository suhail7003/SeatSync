package com.seatsync;

import java.sql.Timestamp;
import java.time.Instant;
import java.util.*;
import org.springframework.http.ResponseEntity;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.*;

@RestController
@RequestMapping("/api")
class BookingController {
    record HoldRequest(List<String> seatIds) {}
    private final JdbcTemplate db;
    private final ReservationService reservations;
    BookingController(JdbcTemplate db,ReservationService reservations) { this.db=db; this.reservations=reservations; }
    @GetMapping("/events") List<Map<String,Object>> events() {
        return db.queryForList("""
            WITH snapshot AS (SELECT clock_timestamp() AS t)
            SELECT e.id,e.title,e.venue,e.category,e.description,e.artwork_key AS "artworkKey",e.starts_at AS "startsAt",snapshot.t AS "serverTime",
              COUNT(s.seat_id) FILTER (WHERE NOT s.blocked AND NOT COALESCE(r.state='CONFIRMED' OR (r.state='HELD' AND r.expires_at>snapshot.t),false)) AS "freeCount"
            FROM events e CROSS JOIN snapshot LEFT JOIN event_seats s ON s.event_id=e.id LEFT JOIN reservations r ON r.id=s.current_reservation_id
            WHERE e.status='PUBLISHED' AND e.starts_at>snapshot.t GROUP BY e.id,snapshot.t ORDER BY e.starts_at,e.id
            """);
    }
    @GetMapping("/events/{event}/seats") Map<String,Object> seats(@PathVariable UUID event) {
        List<Map<String,Object>> rows=db.queryForList("""
            WITH snapshot AS (SELECT clock_timestamp() AS t)
            SELECT e.id AS event_id,e.title,e.venue,e.category,e.description,e.artwork_key,e.starts_at,snapshot.t AS server_time,s.seat_id,s.display_label,
              CASE WHEN s.blocked THEN 'BLOCKED' WHEN r.state='CONFIRMED' THEN 'BOOKED'
                   WHEN r.state='HELD' AND r.expires_at>snapshot.t THEN 'HELD' ELSE 'FREE' END AS seat_state
            FROM events e CROSS JOIN snapshot LEFT JOIN event_seats s ON s.event_id=e.id
            LEFT JOIN reservations r ON r.id=s.current_reservation_id
            WHERE e.id=? AND e.status='PUBLISHED' AND e.starts_at>snapshot.t ORDER BY s.seat_id
            """,event);
        if(rows.isEmpty()) throw new ApiException(404,"NOT_FOUND","Event not found.");
        Map<String,Object> first=rows.get(0); List<Map<String,Object>> seats=new ArrayList<>();
        Map<String,Integer> counts=new LinkedHashMap<>(); for(String state:List.of("FREE","HELD","BOOKED","BLOCKED")) counts.put(state,0);
        for(Map<String,Object> row:rows) if(row.get("seat_id")!=null) {
            String state=(String)row.get("seat_state"); counts.put(state,counts.get(state)+1);
            seats.add(Map.of("id",row.get("seat_id"),"label",row.get("display_label"),"state",state));
        }
        return Map.of("eventId",event,"title",first.get("title"),"venue",first.get("venue"),"startsAt",first.get("starts_at"),"serverTime",first.get("server_time"),"seats",seats,"counts",counts,"category",first.get("category"),"description",first.get("description"),"artworkKey",first.get("artwork_key"));
    }
    @PostMapping("/events/{event}/holds") ResponseEntity<?> hold(@PathVariable UUID event,@RequestHeader("Idempotency-Key") UUID key,@RequestBody HoldRequest body,Authentication auth) {
        return response(reservations.hold(actor(auth),key,event,body.seatIds()),key);
    }
    @PostMapping("/reservations/{id}/confirm") ResponseEntity<?> confirm(@PathVariable UUID id,@RequestHeader("Idempotency-Key") UUID key,Authentication auth) { return response(reservations.confirm(actor(auth),key,id),key); }
    @PostMapping("/reservations/{id}/cancel") ResponseEntity<?> cancel(@PathVariable UUID id,@RequestHeader("Idempotency-Key") UUID key,Authentication auth) { return response(reservations.cancel(actor(auth),key,id),key); }
    @GetMapping("/me/reservations") List<Map<String,Object>> mine(Authentication auth) { return reservationRows("r.buyer_id=?",actor(auth),100,0); }
    @GetMapping("/reservations/{id}") Map<String,Object> one(@PathVariable UUID id,Authentication auth) {
        List<Map<String,Object>> rows=reservationRows("r.id=? AND (r.buyer_id=? OR e.organizer_id=?)",new Object[]{id,actor(auth),actor(auth)},1,0);
        if(rows.isEmpty()) throw new ApiException(404,"NOT_FOUND","Reservation not found."); return rows.get(0);
    }
    List<Map<String,Object>> reservationRows(String condition,UUID value,int limit,int offset) { return reservationRows(condition,new Object[]{value},limit,offset); }
    List<Map<String,Object>> reservationRows(String condition,Object[] values,int limit,int offset) {
        ArrayList<Object> args=new ArrayList<>(List.of(values)); args.add(limit); args.add(offset);
        return db.query("""
            WITH snapshot AS (SELECT clock_timestamp() AS t)
            SELECT r.id,r.event_id,e.title,e.venue,e.starts_at,r.buyer_id,
                   CASE WHEN r.state='HELD' AND r.expires_at<=snapshot.t THEN 'EXPIRED' ELSE r.state END AS effective_state,
                   r.created_at,r.expires_at,r.confirmed_at,r.cancelled_at,snapshot.t,
                   array_agg(i.seat_id ORDER BY i.seat_id) AS seats, e.category, e.artwork_key
            FROM reservations r JOIN events e ON e.id=r.event_id JOIN reservation_items i ON i.reservation_id=r.id CROSS JOIN snapshot
            WHERE %s GROUP BY r.id,e.id,snapshot.t ORDER BY r.created_at DESC,r.id LIMIT ? OFFSET ?
            """.formatted(condition),(rs,n)-> {
                Map<String,Object> m=new LinkedHashMap<>(); m.put("id",rs.getObject(1));m.put("eventId",rs.getObject(2));m.put("eventTitle",rs.getString(3));m.put("venue",rs.getString(4));
                m.put("startsAt",rs.getTimestamp(5));m.put("buyerId",rs.getObject(6));m.put("state",rs.getString(7));m.put("createdAt",rs.getTimestamp(8));m.put("expiresAt",rs.getTimestamp(9));
                m.put("confirmedAt",rs.getTimestamp(10));m.put("cancelledAt",rs.getTimestamp(11));m.put("serverTime",rs.getTimestamp(12));m.put("seats",Arrays.asList((String[])rs.getArray(13).getArray())); m.put("category",rs.getString(14));m.put("artworkKey",rs.getString(15)); return m;
            },args.toArray());
    }
    static UUID actor(Authentication authentication) { return (UUID)authentication.getPrincipal(); }
    static ResponseEntity<?> response(ReservationService.Result result,UUID key) {
        if(result.status()>=400) return ResponseEntity.status(result.status()).body(Map.of("code",result.code(),"message",message(result.code()),"requestId",key.toString(),"seats",result.seats()));
        Map<String,Object> body=new LinkedHashMap<>(); body.put("code",result.code()); body.put("state",result.code()); body.put("reservationId",result.reservationId()); body.put("seats",result.seats()); body.put("serverTime",result.serverTime()); body.put("expiresAt",result.expiresAt());
        return ResponseEntity.status(result.status()).body(body);
    }
    private static String message(String code) { return switch(code) {
        case "SEAT_UNAVAILABLE" -> "One or more seats are unavailable."; case "HOLD_EXPIRED" -> "This hold has expired.";
        case "KEY_REUSED" -> "This request key was already used for another action."; case "FORBIDDEN" -> "You cannot perform this action.";
        case "RETRYABLE" -> "Please retry the request."; default -> "The request could not be completed."; };
    }
}

