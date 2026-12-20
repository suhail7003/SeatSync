export type Identity = { id: string; email: string; role: 'BUYER' | 'ORGANIZER' };
export type EventCategory = 'Music' | 'Comedy' | 'Theatre' | 'Talks' | 'Other';
export type EventContent = { category: EventCategory; description: string; artworkKey: string };
export type Event = EventContent & { id: string; title: string; venue: string; startsAt: string; freeCount: number; serverTime: string };
export type Seat = { id: string; label: string; state: 'FREE' | 'HELD' | 'BOOKED' | 'BLOCKED' };
export type SeatMap = EventContent & { eventId: string; title: string; venue: string; startsAt: string; serverTime: string; seats: Seat[]; counts: Record<Seat['state'], number> };
export type Reservation = Pick<EventContent, 'category' | 'artworkKey'> & { id: string; eventId: string; eventTitle: string; venue: string; startsAt: string; state: 'HELD' | 'CONFIRMED' | 'CANCELLED' | 'EXPIRED'; seats: string[]; serverTime: string; expiresAt: string; confirmedAt: string | null; buyerId: string };
export type OrganizerEvent = EventContent & { seatCount: number; freeCount: number; confirmedCount: number; id: string; title: string; venue: string; startsAt: string; status: 'DRAFT' | 'PUBLISHED'; rows: number; seatsPerRow: number };
export type CommandResult = { reservationId: string | null; state: string; seats: string[]; serverTime: string; expiresAt: string };
export class ApiError extends Error {
  status: number; code: string; seats: string[];
  constructor(status: number, data: { code?: string; message?: string; seats?: string[] }) { super(data.message || 'Something went wrong. Please try again.'); this.status = status; this.code = data.code || 'UNKNOWN'; this.seats = data.seats || []; }
}
let csrf: { token: string; headerName: string } | null = null;
async function getToken() { if (!csrf) csrf = await request<{token: string; headerName: string}>('/api/auth/csrf'); return csrf; }
export async function request<T>(path: string, init: RequestInit = {}): Promise<T> {
  const headers = new Headers(init.headers);
  if (init.body) headers.set('Content-Type', 'application/json');
  if (init.method && !['GET', 'HEAD'].includes(init.method)) { const token = await getToken(); headers.set(token.headerName, token.token); }
  const response = await fetch(path, { ...init, headers, credentials: 'same-origin' });
  const data = response.status === 204 ? null : await response.json().catch(() => null);
  if (!response.ok) throw new ApiError(response.status, data || {});
  return data as T;
}
export async function signIn(email: string, password: string) {
  const user = await request<Identity>('/api/auth/login', { method: 'POST', body: JSON.stringify({ email, password }) }); csrf = null; return user;
}
export async function signOut() { await request('/api/auth/logout', { method: 'POST' }); csrf = null; }
export async function command<T>(actor: string, path: string, method: 'POST' | 'PATCH', body?: unknown): Promise<T> {
  const signature = `seatsync:intent:${actor}:${method}:${path}:${JSON.stringify(body ?? null)}`;
  let key = sessionStorage.getItem(signature);
  if (!key) { key = crypto.randomUUID(); sessionStorage.setItem(signature, key); }
  try {
    const result = await request<T>(path, { method, headers: { 'Idempotency-Key': key }, ...(body === undefined ? {} : { body: JSON.stringify(body) }) });
    sessionStorage.removeItem(signature); return result;
  } catch (e) {
    // A definitive response ends the intent; network failures and retryable server errors keep the key.
    if (e instanceof ApiError && e.status < 500) sessionStorage.removeItem(signature);
    throw e;
  }
}
export function message(error: unknown) { return error instanceof Error ? error.message : 'Something went wrong. Please try again.'; }

