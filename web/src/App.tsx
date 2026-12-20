import { useEffect, useMemo, useRef, useState } from 'react';
import type { ButtonHTMLAttributes, FormEvent, ReactNode } from 'react';
import { QueryClient, QueryClientProvider, useQuery, useQueryClient } from '@tanstack/react-query';
import { ApiError, command, message, request, signIn, signOut, type CommandResult, type Event, type EventCategory, type Identity, type OrganizerEvent, type Reservation, type SeatMap } from './api';
import './style.css';
import { Artwork } from './Artwork';

const client = new QueryClient({ defaultOptions: { queries: { retry: false, refetchOnWindowFocus: true, staleTime: 1500 } } });
const date = (s: string) => new Intl.DateTimeFormat(undefined, { weekday:'short', month:'short', day:'numeric', year:'numeric', hour:'numeric', minute:'2-digit' }).format(new Date(s));
const go = (path:string) => { window.location.hash = path; };
const categories: EventCategory[] = ['Music','Comedy','Theatre','Talks','Other'];
function useRoute() {
  const [route,setRoute]=useState(location.hash.slice(1)||'/');
  useEffect(()=>{const listener=()=>setRoute(location.hash.slice(1)||'/');addEventListener('hashchange',listener);return()=>removeEventListener('hashchange',listener);},[]);
  return route;
}
function ErrorMessage({error}:{error:unknown}) { return error ? <div className="notice error" role="alert">{message(error)}</div> : null; }
function Button({children,className='',...props}:ButtonHTMLAttributes<HTMLButtonElement>) {return <button className={'button '+className} {...props}>{children}</button>;}
function Brand(){return <a className="brand" href="#/" aria-label="SeatSync home"><span className="brand-mark" aria-hidden="true"><span/><span/><span/><span/></span>seat<span>sync</span><span className="brand-dot">.</span></a>;}
function Pill({state}:{state:string}) {return <span className={'pill '+state.toLowerCase()}>{state.charAt(0)+state.slice(1).toLowerCase()}</span>;}
function Availability({count}:{count:number}) {return <span className={'availability'+(count===0?' sold-out':'')}><span className="status-dot"/>{count?count+' seats available':'Sold out'}</span>;}
function Skeleton({className=''}:{className?:string}) {return <div className={'skeleton '+className} aria-hidden="true"/>;}
function App(){
  const route=useRoute();const query=useQueryClient();
  const me=useQuery({queryKey:['me'],queryFn:()=>request<Identity>('/api/me'),retry:false});
  const user=me.data||null;
  const [auth,setAuth]=useState(false);const [authMode,setAuthMode]=useState<'login'|'register'>('login');
  const [logoutError,setLogoutError]=useState<unknown>(null);
  useEffect(()=>{window.scrollTo(0,0);},[route]);
  async function logout(){try{await signOut();query.clear();setLogoutError(null);go('/');}catch(e){setLogoutError(e);}}
  const openAuth=()=>{setAuthMode('login');setAuth(true);};
  let page:ReactNode;
  if(route.startsWith('/events/'))page=<SeatPage key={route} id={route.split('/')[2]} user={user} openAuth={openAuth}/>;
  else if(route.startsWith('/reservation/'))page=<ReservationPage key={route} id={route.split('/')[2]} user={user} openAuth={openAuth}/>;
  else if(route==='/reservations')page=<MyReservations user={user} openAuth={openAuth}/>;
  else if(route==='/organizer')page=<Organizer user={user} openAuth={openAuth}/>;
  else page=<Discover/>;
  if(me.isPending && (route.startsWith('/reservation/') || route==='/reservations' || route==='/organizer')) page=<div className="page-wrap"><Skeleton className="page-skeleton"/></div>;
  return <div className="app">
    <header className="topbar"><div className="topbar-inner"><Brand/><nav aria-label="Main navigation">
      <a href="#/" aria-current={route==='/'?'page':undefined}>Discover</a>
      {user?.role==='BUYER'&&<a href="#/reservations" aria-current={route==='/reservations'?'page':undefined}>My tickets</a>}
      {user?.role==='ORGANIZER'&&<a href="#/organizer" aria-current={route==='/organizer'?'page':undefined}>Organizer</a>}
    </nav><div className="account">{user?<><span className="account-name" title={user.email}>{user.email}</span><button className="text-button" onClick={logout}>Sign out</button></>:<Button className="secondary sign-in" onClick={openAuth}>Sign in <span aria-hidden="true">→</span></Button>}</div></div></header>
    <main><ErrorMessage error={logoutError}/><div key={route} className="page-enter">{page}</div></main>
    <footer><Brand/><span>© {new Date().getFullYear()} SeatSync</span><a href="#/">Discover events</a></footer>
    {auth&&<AuthModal mode={authMode} setMode={setAuthMode} close={()=>setAuth(false)} onSuccess={u=>{query.setQueryData(['me'],u);setAuth(false);}}/>}
  </div>;
}
function AuthModal({mode,setMode,close,onSuccess}:{mode:'login'|'register';setMode:(m:'login'|'register')=>void;close:()=>void;onSuccess:(u:Identity)=>void}){
  const [email,setEmail]=useState('');const [password,setPassword]=useState('');const [busy,setBusy]=useState(false);const [error,setError]=useState<unknown>(null);
  const dialog=useRef<HTMLDialogElement>(null);
  useEffect(()=>{const el=dialog.current;el?.showModal();return()=>el?.close();},[]);
  function dismiss(){const el=dialog.current;if(!el)return;el.classList.add('closing');if(window.matchMedia('(prefers-reduced-motion: reduce)').matches){close();return;}setTimeout(close,150);}
  async function submit(e:FormEvent){e.preventDefault();setBusy(true);setError(null);try{if(mode==='register')await request('/api/auth/register',{method:'POST',body:JSON.stringify({email,password})});onSuccess(await signIn(email,password));}catch(e){setError(e);}finally{setBusy(false);}}
  return <dialog ref={dialog} className="modal" aria-labelledby="auth-title" onCancel={e=>{e.preventDefault();dismiss();}} onClick={e=>{if(e.target===e.currentTarget)dismiss();}}>
    <section className="modal-inner"><button className="close" onClick={dismiss} aria-label="Close">×</button><h2 id="auth-title">{mode==='login'?'Sign in':'Create an account'}</h2>
      <form onSubmit={submit}><label>Email address<input autoFocus type="email" required autoComplete="email" value={email} onChange={e=>setEmail(e.target.value)} placeholder="you@example.com"/></label>
      <label>Password<input type="password" required minLength={8} autoComplete={mode==='login'?'current-password':'new-password'} value={password} onChange={e=>setPassword(e.target.value)} placeholder="At least 8 characters"/></label>
      <ErrorMessage error={error}/><Button disabled={busy} className="primary full">{busy?'Please wait…':mode==='login'?'Sign in':'Create account'}</Button></form>
      <p className="auth-switch">{mode==='login'?'New to SeatSync? ':'Already have an account? '}<button className="inline-link" onClick={()=>{setMode(mode==='login'?'register':'login');setError(null);}}>{mode==='login'?'Create an account':'Sign in'}</button></p>
    </section></dialog>;
}
function Discover(){
  const events=useQuery({queryKey:['events'],queryFn:()=>request<Event[]>('/api/events'),refetchInterval:3000,refetchIntervalInBackground:false});
  const [search,setSearch]=useState('');const [category,setCategory]=useState<'All events'|EventCategory>('All events');
  const featured=events.data?.find(e=>e.artworkKey==='after-hours')||events.data?.[0];
  const filtered=(events.data||[]).filter(e=>(category==='All events'||e.category===category)&&[e.title,e.venue,e.category].some(v=>v?.toLowerCase().includes(search.trim().toLowerCase())));
  return <div className="discover">
    <section className="hero"><div className="hero-copy"><h1>Find your next <em>experience.</em></h1><p>Discover live music, theatre, comedy and more. Choose your seats and reserve your spot.</p><Button className="primary hero-button" onClick={()=>document.getElementById('events')?.scrollIntoView({behavior:window.matchMedia('(prefers-reduced-motion: reduce)').matches?'instant':'smooth'})}>Explore events <span aria-hidden="true">↓</span></Button></div>
      {featured?<a className="featured" href={'#/events/'+featured.id}><Artwork artworkKey={featured.artworkKey} category={featured.category} className="feature-art"/><div className="feature-details"><div><span className="feature-category">Featured · {featured.category||'Event'}</span><h2>{featured.title}</h2><p>{date(featured.startsAt)} · {featured.venue}</p></div><span className="circle-arrow" aria-hidden="true">↗</span></div></a>:events.isPending?<Skeleton className="feature-art"/>:null}
    </section>
    <section id="events" className="section events-section"><div className="section-heading"><h2>Upcoming events</h2><label className="search-field"><span className="search-icon" aria-hidden="true"/><span className="sr-only">Search events</span><input type="search" placeholder="Search events or venues" value={search} onChange={e=>setSearch(e.target.value)}/></label></div>
      <div className="filters" aria-label="Filter by category">{(['All events',...categories.filter(c=>c!=='Other'||events.data?.some(e=>e.category==='Other'))] as const).map(c=><button key={c} className={category===c?'filter active':'filter'} aria-pressed={category===c} onClick={()=>setCategory(c)}>{c}</button>)}</div>
      <ErrorMessage error={events.error}/>
      {events.isPending?<div className="event-grid" aria-label="Loading events">{[0,1,2].map(i=><Skeleton key={i} className="card-skeleton"/>)}</div>:filtered.length?<div className="event-grid">{filtered.map(event=><a className="event-card" href={'#/events/'+event.id} key={event.id}><Artwork artworkKey={event.artworkKey} category={event.category} className="event-cover"/><div className="event-content"><div className="event-meta"><span>{event.category||'Event'}</span><span>{date(event.startsAt)}</span></div><div className="event-title-row"><h3>{event.title}</h3></div><p className="event-venue">{event.venue}</p>{event.description&&<p className="event-description">{event.description}</p>}<div className="event-bottom"><Availability count={event.freeCount}/><span>View event →</span></div></div></a>)}</div>:!events.error&&<div className="empty-box"><h3>{events.data?.length?'No matching events':'No upcoming events'}</h3>{!!events.data?.length&&<Button className="secondary" onClick={()=>{setSearch('');setCategory('All events');}}>Clear filters</Button>}</div>}
    </section>
  </div>;
}
function Legend(){return <div className="legend">{[['free','Available'],['selected','Selected'],['held','Held'],['booked','Booked'],['blocked','Blocked']].map(([state,label])=><span key={state}><i className={'legend-seat '+state}/>{label}</span>)}</div>;}
function SeatPage({id,user,openAuth}:{id:string;user:Identity|null;openAuth:()=>void}){
  const cacheKey='seatsync:selection:'+id;const [selected,setSelected]=useState<string[]>(()=>{try{return JSON.parse(sessionStorage.getItem(cacheKey)||'[]');}catch{return [];}});
  const [busy,setBusy]=useState(false);const [error,setError]=useState<unknown>(null);const [announcement,setAnnouncement]=useState('');const qc=useQueryClient();
  useEffect(()=>{sessionStorage.setItem(cacheKey,JSON.stringify(selected));},[cacheKey,selected]);
  const map=useQuery({queryKey:['seats',id],queryFn:()=>request<SeatMap>('/api/events/'+id+'/seats'),refetchInterval:3000,refetchIntervalInBackground:false});
  const groups=useMemo(()=>{const rows=new Map<string,SeatMap['seats']>();for(const seat of map.data?.seats||[]){const row=seat.label.match(/^[^0-9]+/)?.[0]||'Seats';rows.set(row,[...(rows.get(row)||[]),seat]);}for(const seats of rows.values())seats.sort((a,b)=>a.label.localeCompare(b.label,undefined,{numeric:true}));return [...rows];},[map.data]);
  function toggle(seat:string){setError(null);setAnnouncement('');setSelected(old=>old.includes(seat)?old.filter(x=>x!==seat):old.length<6?[...old,seat]:old);}
  async function hold(){if(!user){openAuth();return;}if(user.role!=='BUYER'){setError(new Error('Sign in as a buyer to reserve seats.'));return;}setBusy(true);setError(null);try{const result=await command<CommandResult>(user.id,'/api/events/'+id+'/holds','POST',{seatIds:[...selected].sort()});if(result.reservationId){sessionStorage.removeItem(cacheKey);await qc.invalidateQueries({queryKey:['seats',id]});go('/reservation/'+result.reservationId);}}catch(e){if(e instanceof ApiError&&e.code==='SEAT_UNAVAILABLE'){const lost=new Set((map.data?.seats||[]).filter(s=>e.seats.includes(s.label)).map(s=>s.id));setSelected(old=>old.filter(s=>!lost.has(s)));setAnnouncement(e.seats.join(', ')+' '+(e.seats.length===1?'is':'are')+' no longer available. Your other selections are still here.');qc.invalidateQueries({queryKey:['seats',id]});}else setError(e);}finally{setBusy(false);}}
  if(map.isPending)return <div className="page-wrap"><Skeleton className="page-skeleton"/></div>;
  if(!map.data)return <div className="page-wrap"><ErrorMessage error={map.error}/><a href="#/" className="inline-link">← All events</a></div>;
  const event=map.data;
  return <div className="page-wrap"><a className="back-link" href="#/">← All events</a>
    <div className="page-heading event-heading"><Artwork artworkKey={event.artworkKey} category={event.category} className="heading-art"/><div className="heading-text"><span className="category-text">{event.category}</span><h1>{event.title}</h1><p>{date(event.startsAt)} · {event.venue}</p>{event.description&&<p className="event-intro">{event.description}</p>}</div><Availability count={event.counts.FREE}/></div>
    <div className="booking-layout"><section className="seat-panel"><div className="panel-top"><h2>Choose your seats</h2><span className="helper">Up to 6 seats</span></div>
      <div className="stage"><div>Stage</div></div>
      {event.counts.FREE===0&&<div className="notice">This event is currently sold out.</div>}
      <div className="seat-scroll"><div className="seat-grid">{groups.map(([row,seats])=><div className="seat-row" key={row}><span className="row-label">{row}</span>{seats.map(seat=>{const isSelected=selected.includes(seat.id);return <button key={seat.id} className={'seat '+seat.state.toLowerCase()+(isSelected?' selected':'')} onClick={()=>toggle(seat.id)} disabled={busy||(!isSelected&&(seat.state!=='FREE'||selected.length>=6))} aria-label={seat.label+', '+(isSelected?'selected':seat.state.toLowerCase())} aria-pressed={isSelected} title={seat.label+' - '+seat.state.toLowerCase()}>{seat.label.replace(/^[^0-9]+/,'')||seat.label}</button>;})}<span className="row-label">{row}</span></div>)}</div></div>
      <Legend/>{announcement&&<div className="notice" role="status">{announcement}</div>}
    </section><aside className="summary-card"><h2>Your selection</h2><div className="summary-rule"/><div className="summary-label">Selected seats <strong>{selected.length} / 6</strong></div>
      {selected.length?<div className="selected-list">{selected.map(s=><span key={s}>{event.seats.find(x=>x.id===s)?.label||s}<button disabled={busy} onClick={()=>toggle(s)} aria-label={'Remove '+s}>×</button></span>)}</div>:<div className="selection-empty">No seats selected</div>}
      <div className="summary-rule"/><div className="summary-detail"><span>Reservation</span><strong>5-minute hold</strong></div><ErrorMessage error={error}/><Button className="primary full" disabled={!selected.length||busy} onClick={hold}>{busy?'Holding seats…':user?'Continue to checkout':'Sign in to continue'} <span aria-hidden="true">→</span></Button><small>Your hold starts when you continue to checkout.</small>
    </aside></div></div>;
}
function ReservationPage({id,user,openAuth}:{id:string;user:Identity|null;openAuth:()=>void}){
  const qc=useQueryClient();const [busy,setBusy]=useState(false);const [error,setError]=useState<unknown>(null);const [tick,setTick]=useState(Date.now());const checked=useRef('');
  const reservation=useQuery({queryKey:['reservation',id],queryFn:()=>request<Reservation>('/api/reservations/'+id),enabled:!!user,refetchInterval:3000,refetchIntervalInBackground:false});
  useEffect(()=>{const timer=setInterval(()=>setTick(Date.now()),1000);return()=>clearInterval(timer);},[]);
  const offset=reservation.data?Date.parse(reservation.data.serverTime)-reservation.dataUpdatedAt:0;
  const remaining=reservation.data?Math.max(0,Math.ceil((Date.parse(reservation.data.expiresAt)-(tick+offset))/1000)):0;
  useEffect(()=>{if(reservation.data?.state==='HELD'&&remaining===0&&checked.current!==reservation.data.expiresAt){checked.current=reservation.data.expiresAt;reservation.refetch();}},[remaining,reservation.data?.state,reservation.data?.expiresAt]);
  async function transition(action:'confirm'|'cancel'){if(!user)return;setBusy(true);setError(null);try{await command(user.id,'/api/reservations/'+id+'/'+action,'POST');await Promise.all([qc.invalidateQueries({queryKey:['reservation',id]}),qc.invalidateQueries({queryKey:['my-reservations']}),qc.invalidateQueries({queryKey:['seats']}),qc.invalidateQueries({queryKey:['events']})]);}catch(e){setError(e);await qc.invalidateQueries({queryKey:['reservation',id]});}finally{setBusy(false);}}
  if(!user)return <div className="page-wrap"><div className="empty-box"><h2>Sign in to see your booking</h2><Button className="primary" onClick={openAuth}>Sign in</Button></div></div>;
  if(reservation.isPending)return <div className="page-wrap"><Skeleton className="page-skeleton"/></div>;
  if(!reservation.data)return <div className="page-wrap"><ErrorMessage error={reservation.error}/><a className="back-link" href="#/reservations">← My tickets</a></div>;
  const r=reservation.data;const active=r.state==='HELD'&&remaining>0;
  return <div className="page-wrap narrow"><a className="back-link" href="#/reservations">← My tickets</a><div className="checkout-heading"><h1>{r.state==='CONFIRMED'?'Booking confirmed':r.state==='HELD'?'Complete your reservation':r.state==='CANCELLED'?'Booking cancelled':'Reservation expired'}</h1>{r.state==='HELD'&&<p>Confirm your booking before the hold expires.</p>}</div>
    <div className={'ticket-card'+(r.state!=='HELD'?' ticket-final':'')} key={r.state}><div className="ticket-main"><div className="ticket-top"><Artwork artworkKey={r.artworkKey} category={r.category} className="ticket-art"/><div className="ticket-event-info"><span className="category-text">{r.category}</span><h2>{r.eventTitle}</h2><p>{date(r.startsAt)}<br/>{r.venue}</p></div>{r.state!=='HELD'&&<Pill state={r.state}/>}</div><div className="ticket-divider"/><div className="ticket-fields"><div><span>Seats</span><strong>{r.seats.join(', ')}</strong></div><div><span>Booking reference</span><strong className="reference">{r.id}</strong></div></div></div>
      {r.state==='HELD'&&<div className={'ticket-side '+(remaining<60?'urgent':'')}><Pill state={r.state}/><span>Hold expires in</span><strong className="timer">{String(Math.floor(remaining/60)).padStart(2,'0')}:{String(remaining%60).padStart(2,'0')}</strong></div>}
    </div><ErrorMessage error={error}/><div className="checkout-actions">{active&&<Button className="primary" disabled={busy} onClick={()=>transition('confirm')}>{busy?'Working…':'Confirm booking'} <span aria-hidden="true">→</span></Button>}{(active||r.state==='CONFIRMED')&&<Button className="secondary" disabled={busy} onClick={()=>transition('cancel')}>Cancel {r.state==='HELD'?'hold':'booking'}</Button>}<a className="inline-link" href={'#/events/'+r.eventId}>Back to seating chart →</a></div>
  </div>;
}
function MyReservations({user,openAuth}:{user:Identity|null;openAuth:()=>void}){
  const q=useQuery({queryKey:['my-reservations'],queryFn:()=>request<Reservation[]>('/api/me/reservations'),enabled:!!user,refetchInterval:3000,refetchIntervalInBackground:false});
  const upcoming=(q.data||[]).filter(r=>['HELD','CONFIRMED'].includes(r.state)&&Date.parse(r.startsAt)>Date.parse(r.serverTime));
  const history=(q.data||[]).filter(r=>!upcoming.includes(r));
  function list(title:string,items:Reservation[]){return items.length>0&&<section className="ticket-list-section"><h2>{title}</h2><div className="reservation-list">{items.map(r=><a href={'#/reservation/'+r.id} className="reservation-row" key={r.id}><Artwork artworkKey={r.artworkKey} category={r.category} className="reservation-art"/><div className="reservation-info"><span className="category-text">{date(r.startsAt)}</span><h3>{r.eventTitle}</h3><p>{r.venue} · Seats {r.seats.join(', ')}</p></div><Pill state={r.state}/><span className="circle-arrow" aria-hidden="true">↗</span></a>)}</div></section>;}
  return <div className="page-wrap"><div className="page-heading"><h1>My tickets</h1></div>{!user?<div className="empty-box"><h3>Sign in to view your tickets</h3><Button className="primary" onClick={openAuth}>Sign in</Button></div>:<><ErrorMessage error={q.error}/>{q.isPending?<Skeleton className="page-skeleton"/>:q.data?.length?<>{list('Upcoming',upcoming)}{list('History',history)}</>:!q.error&&<div className="empty-box"><h3>No reservations yet</h3><a href="#/" className="button primary">Explore events →</a></div>}</>}</div>;
}
type EventForm={title:string;venue:string;startsAt:string;rows:number;seatsPerRow:number;category:EventCategory;description:string};
const initialForm=():EventForm=>({title:'',venue:'',startsAt:'',rows:4,seatsPerRow:10,category:'Music',description:''});
function Organizer({user,openAuth}:{user:Identity|null;openAuth:()=>void}){
  const qc=useQueryClient();const [form,setForm]=useState<EventForm>(initialForm);const [editing,setEditing]=useState<string|null>(null);const [selected,setSelected]=useState<string|null>(null);const [chosen,setChosen]=useState<string[]>([]);const [busy,setBusy]=useState(false);const [error,setError]=useState<unknown>(null);const [notice,setNotice]=useState('');
  const events=useQuery({queryKey:['organizer-events'],queryFn:()=>request<OrganizerEvent[]>('/api/organizer/events'),enabled:user?.role==='ORGANIZER',refetchInterval:3000,refetchIntervalInBackground:false});
  const current=events.data?.find(e=>e.id===selected);
  const seatMap=useQuery({queryKey:['seats',selected],queryFn:()=>request<SeatMap>('/api/events/'+selected+'/seats'),enabled:!!selected&&current?.status==='PUBLISHED'&&Date.parse(current.startsAt)>Date.now(),refetchInterval:3000,refetchIntervalInBackground:false});
  const bookings=useQuery({queryKey:['organizer-reservations',selected],queryFn:()=>request<Reservation[]>('/api/organizer/events/'+selected+'/reservations'),enabled:!!selected,refetchInterval:3000,refetchIntervalInBackground:false});
  if(!user)return <div className="page-wrap"><div className="empty-box"><h3>Organizer sign in</h3><Button className="primary" onClick={openAuth}>Sign in</Button></div></div>;
  if(user.role!=='ORGANIZER')return <div className="page-wrap"><div className="notice error">Organizer access required.</div></div>;
  const actor=user.id;
  async function save(e:FormEvent){e.preventDefault();setBusy(true);setError(null);setNotice('');try{const payload={...form,startsAt:new Date(form.startsAt).toISOString()};const result=await request<{id:string}>(editing?'/api/organizer/events/'+editing:'/api/organizer/events',{method:editing?'PATCH':'POST',body:JSON.stringify(payload)});await qc.invalidateQueries({queryKey:['organizer-events']});setSelected(result.id);setEditing(null);setForm(initialForm());setNotice('Draft saved.');}catch(e){setError(e);}finally{setBusy(false);}}
  async function publish(id:string){setBusy(true);setError(null);try{await request('/api/organizer/events/'+id+'/publish',{method:'POST'});await Promise.all([qc.invalidateQueries({queryKey:['organizer-events']}),qc.invalidateQueries({queryKey:['events']})]);setNotice('Event published.');}catch(e){setError(e);}finally{setBusy(false);}}
  async function block(blocked:boolean){if(!selected)return;setBusy(true);setError(null);try{await command(actor,'/api/organizer/events/'+selected+'/seats','PATCH',{seatIds:[...chosen].sort(),blocked});setChosen([]);await Promise.all([qc.invalidateQueries({queryKey:['seats',selected]}),qc.invalidateQueries({queryKey:['organizer-events']}),qc.invalidateQueries({queryKey:['events']})]);setNotice(blocked?'Seats blocked.':'Seats unblocked.');}catch(e){setError(e);await qc.invalidateQueries({queryKey:['seats',selected]});}finally{setBusy(false);}}
  function edit(event:OrganizerEvent){const t=new Date(event.startsAt);const local=new Date(t.getTime()-t.getTimezoneOffset()*60000).toISOString().slice(0,16);setForm({title:event.title,venue:event.venue,startsAt:local,rows:event.rows,seatsPerRow:event.seatsPerRow,category:event.category||'Other',description:event.description||''});setEditing(event.id);document.getElementById('event-form')?.scrollIntoView({behavior:window.matchMedia('(prefers-reduced-motion: reduce)').matches?'instant':'smooth'});}
  const records=events.data||[];
  const stats=[['Published events',records.filter(e=>e.status==='PUBLISHED').length],['Confirmed bookings',records.reduce((n,e)=>n+(e.confirmedCount||0),0)],['Available seats',records.reduce((n,e)=>n+(e.freeCount||0),0)]] as const;
  return <div className="page-wrap"><div className="page-heading"><h1>Organizer dashboard</h1></div><ErrorMessage error={error}/><ErrorMessage error={events.error}/>{notice&&<div className="notice" role="status">{notice}</div>}
    <div className="stats-grid">{stats.map(([label,value])=><div className="stat-card" key={label}><span>{label}</span><strong>{events.isPending?'—':value}</strong></div>)}</div>
    <div className="organizer-layout"><section className="organizer-panel" id="event-form"><div className="panel-top"><h2>{editing?'Edit draft':'Create an event'}</h2>{editing&&<button className="text-button" onClick={()=>{setEditing(null);setForm(initialForm());}}>Cancel</button>}</div>
      <form className="event-form" onSubmit={save}><label>Event name<input required maxLength={200} value={form.title} onChange={e=>setForm({...form,title:e.target.value})}/></label><label>Venue<input required maxLength={200} value={form.venue} onChange={e=>setForm({...form,venue:e.target.value})}/></label><label>Category<select value={form.category} onChange={e=>setForm({...form,category:e.target.value as EventCategory})}>{categories.map(c=><option key={c}>{c}</option>)}</select></label><label>Description<textarea maxLength={1000} rows={3} value={form.description} onChange={e=>setForm({...form,description:e.target.value})}/></label><label>Start date & time<input required type="datetime-local" value={form.startsAt} onChange={e=>setForm({...form,startsAt:e.target.value})}/></label><div className="form-pair"><label>Rows<input type="number" required min={1} max={26} value={form.rows} onChange={e=>setForm({...form,rows:Number(e.target.value)})}/></label><label>Seats per row<input type="number" required min={1} max={100} value={form.seatsPerRow} onChange={e=>setForm({...form,seatsPerRow:Number(e.target.value)})}/></label></div><p className="form-hint">{form.rows*form.seatsPerRow} seats · maximum 1,000</p><Button className="primary full" disabled={busy||form.rows*form.seatsPerRow>1000}>{busy?'Saving…':editing?'Save changes':'Create draft'}</Button></form>
    </section><section className="organizer-main"><div className="panel-top"><h2>Events</h2><span className="helper">{records.length} events</span></div>
      {events.isPending?<Skeleton className="page-skeleton"/>:records.length?<div className="organizer-events">{records.map(event=><div className={'organizer-event'+(selected===event.id?' is-active':'')} key={event.id}><button className="event-select" aria-pressed={selected===event.id} onClick={()=>{setSelected(event.id);setChosen([]);setError(null);setNotice('');}}><Artwork artworkKey={event.artworkKey} category={event.category} className="organizer-art"/><span className="event-select-text"><strong>{event.title}</strong><small>{date(event.startsAt)} · {event.venue}</small><small>{event.seatCount} seats</small></span><Pill state={event.status}/></button><div className="event-actions">{event.status==='DRAFT'?<><button className="inline-link" onClick={()=>edit(event)}>Edit draft</button><button className="inline-link" disabled={busy} onClick={()=>publish(event.id)}>Publish →</button></>:Date.parse(event.startsAt)>Date.now()&&<a className="inline-link" href={'#/events/'+event.id}>View event ↗</a>}</div></div>)}</div>:!events.error&&<div className="empty-box small">No events yet</div>}
      {current&&<section className="organizer-detail"><h2>{current.title}</h2>{current.status==='DRAFT'?<p>Publish this draft to open reservations.</p>:Date.parse(current.startsAt)<=Date.now()?<p>This event has ended.</p>:<><h3>Manage seats</h3><ErrorMessage error={seatMap.error}/><div className="manage-seats">{seatMap.data?.seats.map(s=><button key={s.id} className={'seat '+s.state.toLowerCase()+(chosen.includes(s.id)?' selected':'')} disabled={busy||s.state==='BOOKED'||s.state==='HELD'} onClick={()=>setChosen(old=>old.includes(s.id)?old.filter(x=>x!==s.id):[...old,s.id])} aria-label={s.label+', '+s.state.toLowerCase()} aria-pressed={chosen.includes(s.id)}>{s.label}</button>)}</div><Legend/><div className="organizer-buttons"><Button className="secondary" disabled={!chosen.length||busy} onClick={()=>block(true)}>Block selected</Button><Button className="secondary" disabled={!chosen.length||busy} onClick={()=>block(false)}>Unblock selected</Button></div></>}
        <div className="summary-rule"/><h3>Reservations</h3><ErrorMessage error={bookings.error}/>{bookings.isPending?<Skeleton className="row-skeleton"/>:bookings.data?.length?<div className="table-scroll"><table><thead><tr><th>Reference</th><th>Seats</th><th>Status</th></tr></thead><tbody>{bookings.data.map(r=><tr key={r.id}><td title={r.id}>{r.id.slice(0,8)}</td><td>{r.seats.join(', ')}</td><td><Pill state={r.state}/></td></tr>)}</tbody></table></div>:!bookings.error&&<p>No reservations yet.</p>}
      </section>}
    </section></div></div>;
}
export default function Root(){return <QueryClientProvider client={client}><App/></QueryClientProvider>;}

