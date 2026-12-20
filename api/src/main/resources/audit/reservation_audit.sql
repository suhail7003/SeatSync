-- A single statement and one database time make this audit internally consistent.
-- Zero rows means no detected violations. Run only against the intended database.
WITH snapshot AS (SELECT clock_timestamp() AS t),
live AS (
  SELECT i.event_id, i.seat_id, r.id AS reservation_id
  FROM reservation_items i JOIN reservations r ON r.event_id=i.event_id AND r.id=i.reservation_id CROSS JOIN snapshot
  WHERE r.state='CONFIRMED' OR (r.state='HELD' AND r.expires_at>snapshot.t)
),
claims AS (
  SELECT event_id,seat_id,count(*) AS n FROM live GROUP BY event_id,seat_id
),
seat_states AS (
  SELECT s.event_id,s.seat_id,s.blocked,r.state,r.expires_at,snapshot.t
  FROM event_seats s LEFT JOIN reservations r ON r.id=s.current_reservation_id CROSS JOIN snapshot
),
violations AS (
  SELECT 'MULTIPLE_LIVE_CLAIMS'::text AS violation,event_id,seat_id,NULL::uuid AS reservation_id FROM claims WHERE n>1
  UNION ALL
  SELECT 'LIVE_POINTER_MISMATCH',l.event_id,l.seat_id,l.reservation_id FROM live l
    JOIN event_seats s ON s.event_id=l.event_id AND s.seat_id=l.seat_id
    WHERE s.current_reservation_id IS DISTINCT FROM l.reservation_id
  UNION ALL
  SELECT 'BLOCKED_LIVE_SEAT',l.event_id,l.seat_id,l.reservation_id FROM live l
    JOIN event_seats s ON s.event_id=l.event_id AND s.seat_id=l.seat_id WHERE s.blocked
  UNION ALL
  SELECT 'RESERVATION_WITHOUT_ITEMS',r.event_id,NULL::text,r.id FROM reservations r
    WHERE NOT EXISTS (SELECT 1 FROM reservation_items i WHERE i.event_id=r.event_id AND i.reservation_id=r.id)
  UNION ALL
  SELECT 'CAPACITY_MISMATCH',s.event_id,NULL::text,NULL::uuid FROM seat_states s
    GROUP BY s.event_id HAVING count(*) <>
       count(*) FILTER (WHERE s.blocked)
     + count(*) FILTER (WHERE NOT s.blocked AND s.state='CONFIRMED')
     + count(*) FILTER (WHERE NOT s.blocked AND s.state='HELD' AND s.expires_at>s.t)
     + count(*) FILTER (WHERE NOT s.blocked AND NOT COALESCE(s.state='CONFIRMED' OR (s.state='HELD' AND s.expires_at>s.t),false))
)
SELECT * FROM violations ORDER BY violation,event_id,seat_id,reservation_id;
