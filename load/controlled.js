import http from 'k6/http';
import { sleep } from 'k6';
import { Counter, Trend } from 'k6/metrics';
import exec from 'k6/execution';
import { base, params, prepare, seatFor } from './common.js';

const scenario=__ENV.SCENARIO || 'hot';
if(!['hot','spread'].includes(scenario)) throw new Error('SCENARIO must be hot or spread');
const count=scenario==='hot'?100:500;
const expectedWins=scenario==='hot'?1:100;
const holdSuccessLatency=new Trend('hold_success_latency',true); const holdConflictLatency=new Trend('hold_conflict_latency',true); const confirmSuccessLatency=new Trend('confirm_success_latency',true);
const success=new Counter('booking_success'); const conflict=new Counter('booking_conflict'); const confirmed=new Counter('booking_confirmed'); const unexpected=new Counter('unexpected_outcomes'); const late=new Counter('late_starts'); const latency=new Trend('operation_latency',true);
export const options={summaryTrendStats:['count','avg','min','med','max','p(50)','p(95)','p(99)'],setupTimeout:'15m',scenarios:{controlled:{executor:'per-vu-iterations',vus:count,iterations:1,maxDuration:'4m'}},thresholds:{booking_success:[`count==${expectedWins}`],booking_conflict:[`count==${count-expectedWins}`],unexpected_outcomes:['count==0'],late_starts:['count==0'],...(scenario==='spread'?{booking_confirmed:['count==100']}:{})}};
export function setup(){const data=prepare(count);return {...data,startAt:Date.now()+30000};}
export default function(data){
 const index=exec.vu.idInTest-1; const user=data.users[index]; if(!user){unexpected.add(1);return;}
 const remaining=data.startAt-Date.now(); if(remaining>0) sleep(remaining/1000);
 const isLate=Date.now()-data.startAt>2000;late.add(isLate?1:0);
 const seat=scenario==='hot'?'A1':seatFor(index);
 const p=params(user,'hold',crypto.randomUUID()); p.responseCallback=http.expectedStatuses(201,409);
 const res=http.post(`${base}/api/events/${data.event}/holds`,JSON.stringify({seatIds:[seat]}),p);
 latency.add(res.timings.duration,{route:'hold',outcome:String(res.status)});
 if(res.status===201){
   success.add(1); holdSuccessLatency.add(res.timings.duration);
   if(scenario==='spread'){
     const id=res.json('reservationId'); const confirmation=http.post(`${base}/api/reservations/${id}/confirm`,null,params(user,'confirm',crypto.randomUUID()));
     latency.add(confirmation.timings.duration,{route:'confirm',outcome:String(confirmation.status)});
     if(confirmation.status===200 && confirmation.json('state')==='CONFIRMED') { confirmed.add(1); confirmSuccessLatency.add(confirmation.timings.duration); } else unexpected.add(1);
   }
 }else if(res.status===409 && res.json('code')==='SEAT_UNAVAILABLE') { conflict.add(1); holdConflictLatency.add(res.timings.duration); } else unexpected.add(1);
 success.add(0);conflict.add(0);confirmed.add(0);unexpected.add(0);
}
