import http from 'k6/http';
import { sleep } from 'k6';
import { Counter, Trend } from 'k6/metrics';
import exec from 'k6/execution';
import { base, params, prepare, seatFor } from './common.js';

const vus=Number(__ENV.VUS || 10);
if(![10,50,100].includes(vus)) throw new Error('VUS must be 10, 50, or 100');
const routeLatency={browse:new Trend('browse_success_latency',true),hold:new Trend('hold_success_latency',true),conflict:new Trend('hold_conflict_latency',true),confirm:new Trend('confirm_success_latency',true),cancel:new Trend('cancel_success_latency',true),other:new Trend('unexpected_latency',true)};
const unexpected=new Counter('unexpected_outcomes'); const conflicts=new Counter('expected_conflicts'); const expirations=new Counter('expirations'); const retries=new Counter('retries'); const latency=new Trend('operation_latency',true);
export const options={summaryTrendStats:['count','avg','min','med','max','p(50)','p(95)','p(99)'],setupTimeout:'15m',scenarios:{mixed:{executor:'constant-vus',vus,duration:'60s'}},thresholds:{unexpected_outcomes:['count==0']}};
export function setup(){return prepare(vus);}
function record(res,route){latency.add(res.timings.duration,{route,outcome:String(res.status)});const key=route==='hold' && res.status===409 ? 'conflict' : ((route==='hold' ? res.status===201 : res.status===200) ? route : 'other');routeLatency[key].add(res.timings.duration);}
export default function(data){
 const user=data.users[exec.vu.idInTest-1]; const index=(exec.vu.idInTest-1+exec.vu.iterationInScenario)%100; const seat=seatFor(index);
 const browse=http.get(`${base}/api/events/${data.event}/seats`,params(user,'browse'));record(browse,'browse');if(browse.status!==200){unexpected.add(1);return;}
 const p=params(user,'hold',crypto.randomUUID());p.responseCallback=http.expectedStatuses(201,409);
 const held=http.post(`${base}/api/events/${data.event}/holds`,JSON.stringify({seatIds:[seat]}),p);record(held,'hold');
 if(held.status===409 && held.json('code')==='SEAT_UNAVAILABLE'){conflicts.add(1);sleep(0.1);return;}
 if(held.status!==201){unexpected.add(1);return;}
 const id=held.json('reservationId');const confirmed=http.post(`${base}/api/reservations/${id}/confirm`,null,params(user,'confirm',crypto.randomUUID()));record(confirmed,'confirm');
 if(confirmed.status===410){expirations.add(1);return;}
 if(confirmed.status!==200){unexpected.add(1);return;}
 const cancelled=http.post(`${base}/api/reservations/${id}/cancel`,null,params(user,'cancel',crypto.randomUUID()));record(cancelled,'cancel');if(cancelled.status!==200)unexpected.add(1);
 unexpected.add(0);conflicts.add(0);expirations.add(0);retries.add(0);sleep(0.1);
}
