-- psql variable event_id must be set to the fixture event UUID printed by k6.
WITH snapshot AS (SELECT clock_timestamp() AS t),
live_items AS (
  SELECT i.event_id,i.seat_id,r.id,r.state FROM reservation_items i
  JOIN reservations r ON r.event_id=i.event_id AND r.id=i.reservation_id CROSS JOIN snapshot
  WHERE i.event_id=:'event_id'::uuid AND (r.state='CONFIRMED' OR (r.state='HELD' AND r.expires_at>snapshot.t))
)
SELECT (SELECT count(*) FROM event_seats WHERE event_id=:'event_id'::uuid) AS total_seats,
       count(*) FILTER (WHERE state='CONFIRMED') AS confirmed_items,
       count(DISTINCT seat_id) FILTER (WHERE state='CONFIRMED') AS distinct_confirmed_seats,
       count(*) AS live_items,
       count(DISTINCT seat_id) AS distinct_live_seats
FROM live_items;
