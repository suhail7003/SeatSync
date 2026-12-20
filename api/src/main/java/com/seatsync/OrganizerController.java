package com.seatsync;

import java.sql.Timestamp;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.springframework.http.ResponseEntity;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.core.Authentication;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.web.bind.annotation.*;

@RestController
@RequestMapping("/api/organizer/events")
class OrganizerController {
    record EventInput(String title,String venue,Instant startsAt,Integer rows,Integer seatsPerRow,String category,String description) {}
    record SeatInput(List<String> seatIds,Boolean blocked) {}
    private final JdbcTemplate db; private final TransactionTemplate tx; private final ReservationService service; private final BookingController booking;
    OrganizerController(JdbcTemplate db,TransactionTemplate tx,ReservationService service,BookingController booking) {this.db=db;this.tx=tx;this.service=service;this.booking=booking;}
    @GetMapping List<Map<String,Object>> events(Authentication auth) {
        UUID actor=BookingController.actor(auth); requireOrganizer(actor);
        return db.queryForList("""
            WITH snapshot AS (SELECT clock_timestamp() AS t)
            SELECT e.id,e.title,e.venue,e.starts_at AS "startsAt",e.status,e.category,e.description,e.artwork_key AS "artworkKey",
                   count(DISTINCT s.row_label) AS "rows", COALESCE(max(s.seat_number),0) AS "seatsPerRow",
                   count(s.seat_id) AS "seatCount",
                   count(s.seat_id) FILTER (WHERE e.status='PUBLISHED' AND e.starts_at>snapshot.t AND NOT s.blocked AND NOT COALESCE(r.state='CONFIRMED' OR (r.state='HELD' AND r.expires_at>snapshot.t),false)) AS "freeCount",
                   (SELECT count(*) FROM reservations b WHERE b.event_id=e.id AND b.state='CONFIRMED') AS "confirmedCount"
            FROM events e CROSS JOIN snapshot LEFT JOIN event_seats s ON s.event_id=e.id LEFT JOIN reservations r ON r.id=s.current_reservation_id
            WHERE e.organizer_id=? GROUP BY e.id,snapshot.t ORDER BY e.starts_at DESC,e.id
            """,actor);
    }
    @PostMapping ResponseEntity<?> create(@RequestBody EventInput input,Authentication auth) {
        UUID actor=BookingController.actor(auth); requireOrganizer(actor); validate(input); UUID id=UUID.randomUUID();
        tx.executeWithoutResult(s->{
            db.update("INSERT INTO events(id,organizer_id,title,venue,starts_at,status,category,description) VALUES (?,?,?,?,?,'DRAFT',?,?)",id,actor,input.title().trim(),input.venue().trim(),Timestamp.from(input.startsAt()),input.category()==null?"Other":input.category(),input.description()==null?"":input.description().trim());
            grid(id,input.rows(),input.seatsPerRow());
        });
        return ResponseEntity.status(201).body(Map.of("id",id,"status","DRAFT"));
    }
    @PatchMapping("/{id}") Map<String,Object> update(@PathVariable UUID id,@RequestBody EventInput input,Authentication auth) {
        UUID actor=BookingController.actor(auth); requireOrganizer(actor); validate(input);
        tx.executeWithoutResult(s->{
            lockDraft(id,actor);
            db.update("UPDATE events SET title=?,venue=?,starts_at=?,category=COALESCE(?,category),description=COALESCE(?,description) WHERE id=?",input.title().trim(),input.venue().trim(),Timestamp.from(input.startsAt()),input.category(),input.description()==null?null:input.description().trim(),id);
            db.update("DELETE FROM event_seats WHERE event_id=?",id); grid(id,input.rows(),input.seatsPerRow());
        });
        return Map.of("id",id,"status","DRAFT");
    }
    @PostMapping("/{id}/publish") Map<String,Object> publish(@PathVariable UUID id,Authentication auth) {
        UUID actor=BookingController.actor(auth);requireOrganizer(actor);
        tx.executeWithoutResult(s->{lockDraft(id,actor); int count=db.queryForObject("SELECT count(*) FROM event_seats WHERE event_id=?",Integer.class,id); if(count==0) throw new ApiException(400,"INVALID_LAYOUT","Add seats before publishing."); db.update("UPDATE events SET status='PUBLISHED' WHERE id=?",id);});
        return Map.of("id",id,"status","PUBLISHED");
    }
    @PatchMapping("/{id}/seats") ResponseEntity<?> block(@PathVariable UUID id,@RequestHeader("Idempotency-Key") UUID key,@RequestBody SeatInput input,Authentication auth) {
        UUID actor=BookingController.actor(auth); requireOrganizer(actor);
        if(input.blocked()==null) throw new ApiException(400,"INVALID_REQUEST","Provide the blocked state.");
        return BookingController.response(service.setBlocked(actor,key,id,input.seatIds(),input.blocked()),key);
    }
    @GetMapping("/{id}/reservations") List<Map<String,Object>> list(@PathVariable UUID id,@RequestParam(defaultValue="50") int limit,@RequestParam(defaultValue="0") int offset,Authentication auth) {
        UUID actor=BookingController.actor(auth); requireOrganizer(actor); if(limit<1||limit>100||offset<0) throw new ApiException(400,"INVALID_REQUEST","Invalid pagination.");
        Integer count=db.queryForObject("SELECT count(*) FROM events WHERE id=? AND organizer_id=?",Integer.class,id,actor); if(count==0) throw new ApiException(404,"NOT_FOUND","Event not found.");
        return booking.reservationRows("r.event_id=?",id,limit,offset);
    }
    private void requireOrganizer(UUID actor) { Integer count=db.queryForObject("SELECT count(*) FROM users WHERE id=? AND role='ORGANIZER'",Integer.class,actor); if(count==0) throw new ApiException(403,"FORBIDDEN","Organizer access required."); }
    private void validate(EventInput i) {
        if(i.title()==null||i.title().isBlank()||i.title().length()>200||i.venue()==null||i.venue().isBlank()||i.venue().length()>200||i.startsAt()==null||i.rows()==null||i.seatsPerRow()==null||i.rows()<1||i.rows()>26||i.seatsPerRow()<1||i.seatsPerRow()>100||i.rows()*i.seatsPerRow()>1000)
            throw new ApiException(400,"INVALID_EVENT","Provide valid event details and a layout of up to 1,000 seats.");
        if((i.category()!=null && !List.of("Music","Comedy","Theatre","Talks","Other").contains(i.category())) || (i.description()!=null && i.description().length()>1000))
            throw new ApiException(400,"INVALID_EVENT","Provide a valid category and a description of up to 1,000 characters.");
        Boolean future=db.queryForObject("SELECT ?::timestamptz > clock_timestamp()",Boolean.class,Timestamp.from(i.startsAt())); if(!Boolean.TRUE.equals(future)) throw new ApiException(400,"INVALID_EVENT","Event start must be in the future.");
    }
    private void lockDraft(UUID id,UUID actor) {
        List<Map<String,Object>> rows=db.queryForList("SELECT organizer_id,status,starts_at FROM events WHERE id=? FOR UPDATE",id);
        if(rows.isEmpty()||!rows.get(0).get("organizer_id").equals(actor)) throw new ApiException(404,"NOT_FOUND","Event not found.");
        if(!rows.get(0).get("status").equals("DRAFT")) throw new ApiException(409,"EVENT_PUBLISHED","Published events cannot be edited.");
        Boolean future=db.queryForObject("SELECT starts_at>clock_timestamp() FROM events WHERE id=?",Boolean.class,id); if(!Boolean.TRUE.equals(future)) throw new ApiException(409,"EVENT_STARTED","Event must start in the future.");
    }
    private void grid(UUID id,int rows,int columns) {
        for(int row=0;row<rows;row++) for(int col=1;col<=columns;col++) { String letter=Character.toString('A'+row); String seat=letter+col; db.update("INSERT INTO event_seats(event_id,seat_id,row_label,seat_number,display_label) VALUES (?,?,?,?,?)",id,seat,letter,col,seat); }
    }
}

