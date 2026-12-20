import http from 'k6/http';

export const base = __ENV.BASE_URL || 'http://127.0.0.1:8080';
const password = 'seatsync-benchmark-local';
const json = { 'Content-Type': 'application/json' };

function requireStatus(response, expected, operation) {
  if (response.status !== expected) throw new Error(`${operation} failed with HTTP ${response.status}`);
  return response;
}
function token(jar) {
  const response = requireStatus(http.get(`${base}/api/auth/csrf`, { jar }), 200, 'CSRF bootstrap');
  return response.json();
}
function writeHeaders(csrf, key) {
  const result = { ...json, [csrf.headerName]: csrf.token };
  if (key) result['Idempotency-Key'] = key;
  return result;
}
function login(email, userPassword, createBuyer = false) {
  const jar = new http.CookieJar(); let csrf = token(jar);
  if (createBuyer) requireStatus(http.post(`${base}/api/auth/register`, JSON.stringify({ email, password: userPassword }), { jar, headers: writeHeaders(csrf) }), 201, 'buyer registration');
  requireStatus(http.post(`${base}/api/auth/login`, JSON.stringify({ email, password: userPassword }), { jar, headers: writeHeaders(csrf) }), 200, 'login');
  csrf = token(jar);
  const cookies = jar.cookiesForURL(base);
  if (!cookies.JSESSIONID || !cookies.JSESSIONID[0]) throw new Error('Login did not return a session cookie');
  return { session: cookies.JSESSIONID[0], csrf };
}
export function params(user, route, key) {
  return { cookies: { JSESSIONID: { value: user.session, replace: true } }, headers: writeHeaders(user.csrf, key), tags: { name: route }, timeout: '20s' };
}
export function prepare(count) {
  if (__ENV.SEATSYNC_DISPOSABLE !== 'YES' || !/^http:\/\/(127\.0\.0\.1|localhost):\d+$/.test(base))
    throw new Error('Use a disposable local database and set SEATSYNC_DISPOSABLE=YES; BASE_URL must be local HTTP.');
  const organizer = login(__ENV.ORGANIZER_EMAIL || 'organizer1@seatsync.local', __ENV.ORGANIZER_PASSWORD || 'seatsync-local-demo');
  const title = `Load fixture ${crypto.randomUUID()}`;
  const eventResponse = requireStatus(http.post(`${base}/api/organizer/events`, JSON.stringify({title,venue:'Load Test',startsAt:new Date(Date.now()+30*86400000).toISOString(),rows:10,seatsPerRow:10}), params(organizer,'setup_create')),201,'create event');
  const event = eventResponse.json('id');
  console.log(`Load fixture event ID: ${event}`);
  requireStatus(http.post(`${base}/api/organizer/events/${event}/publish`,null,params(organizer,'setup_publish')),200,'publish event');
  const users=[];
  for(let i=0;i<count;i++) users.push(login(`load-${crypto.randomUUID()}@seatsync.local`,password,true));
  return { event, users };
}
export function seatFor(index) { const n=index%100; return `${String.fromCharCode(65+Math.floor(n/10))}${n%10+1}`; }
