import {gatewayDecision} from './decision-pilot.mjs';
import {sessions,instructions} from './live-policy.mjs';

const encoder=new TextEncoder();
const rsa={name:'RSASSA-PKCS1-v1_5',hash:'SHA-256'};
const hex=bytes=>Array.from(bytes,n=>n.toString(16).padStart(2,'0')).join('');
const random=()=>hex(crypto.getRandomValues(new Uint8Array(24)));
const hash=async text=>hex(new Uint8Array(await crypto.subtle.digest('SHA-256',encoder.encode(text))));
const from64=s=>Uint8Array.from(atob(s.replaceAll('-','+').replaceAll('_','/')),c=>c.charCodeAt(0));
const publicKey=spki=>crypto.subtle.importKey('spki',from64(spki),rsa,false,['verify']);
const validHash=value=>typeof value==='string' && /^[0-9a-f]{64}$/.test(value);
function equal(a,b){
  if(!validHash(a)||!validHash(b))return false;
  if(crypto.subtle.timingSafeEqual)return crypto.subtle.timingSafeEqual(encoder.encode(a),encoder.encode(b));
  // Node test runtime.
  let mask=0;
  for(let i=0;i<a.length;i++)mask|=a.charCodeAt(i)^b.charCodeAt(i);
  return mask===0;
}
function send(status,data={}){
  return Response.json(data,{status,headers:{'Cache-Control':'no-store','X-Content-Type-Options':'nosniff'}});
}
const fields=(v,...names)=>v && typeof v==='object' && !Array.isArray(v) &&
  Object.keys(v).length===names.length && names.every(k=>Object.hasOwn(v,k));
async function bounded(stream,max){
  const reader=stream.getReader();
  const bytes=new Uint8Array(max);
  let pos=0;
  while(true){
    const {done,value}=await reader.read();
    if(done)break;
    if(pos+value.length>max){await reader.cancel();throw new RangeError()}
    bytes.set(value,pos);
    pos+=value.length;
  }
  return JSON.parse(new TextDecoder('utf-8',{fatal:true}).decode(bytes.subarray(0,pos)));
}
function settings(env){
  if(!env.OPENAI_API_KEY || !env.PAIR_SETUP)return;
  try{
    const p=JSON.parse(env.PAIR_SETUP);
    if(/^[a-f0-9]{32}$/.test(p.epoch) && validHash(p.sum) && Number.isSafeInteger(p.until))return p;
  }catch{}
}
function isOffer(s){
  if(typeof s!=='string'||s.length>65536||!/^v=0\r?\n/.test(s)||/[^\r\n\t -~]/.test(s))return false;
  const media=s.split(/\r?\n/).filter(l=>l.startsWith('m='));
  return media.length===2 && media.some(l=>l.startsWith('m=audio ')) &&
    media.some(l=>l.startsWith('m=application ')) && !/\r(?!\n)/.test(s);
}
async function call(url,body,signal,env,upstream,expected){
  const response=await upstream(url,{method:'POST',redirect:'manual',signal,
    headers:{Authorization:'Bearer '+env.OPENAI_API_KEY,'Content-Type':'application/json'},
    body:JSON.stringify(body)});
  if(response.status!==expected){await response.body?.cancel();throw Error('upstream')}
  return bounded(response.body,131072);
}

// Synchronous reads and writes run together in one SQLite-backed Durable Object.
// After every external await, reload current state before consuming any capability.
export async function privateRequest(request,env,kv,upstream=fetch,clock=Date.now){
  const url=new URL(request.url);
  const path=url.pathname;
  if(request.method!=='POST'||url.search||!['/pair','/grant','/session','/decision'].includes(path))return send(404);
  if(url.protocol!=='https:'||request.headers.has('origin')||request.headers.has('sec-fetch-site'))return send(403);
  if(request.headers.get('content-type')!=='application/json'||request.headers.has('content-encoding'))return send(415);
  const setup=settings(env);
  if(!setup)return send(503);
  const limit=path==='/session'?73728:2048;
  if(Number(request.headers.get('content-length'))>limit)return send(413);
  let body;
  try{body=await bounded(request.body,limit)}catch(e){return send(e instanceof RangeError?413:400)}
  const read=()=>{
    const s=kv.get('owner');
    return s?.epoch===setup.epoch?s:{epoch:setup.epoch,attempts:0,seen:[],count:0,day:-1};
  };
  const write=s=>kv.put('owner',s);
  const day=()=>Math.floor(clock()/86400000);
  if(path==='/pair'){
    if(!fields(body,'pin','publicKey')||typeof body.pin!=='string'||!/^\d{12}$/.test(body.pin)||
      typeof body.publicKey!=='string'||!/^[a-zA-Z0-9_-]{380,420}$/.test(body.publicKey))return send(400);
    const sum=await hash(body.pin);
    let key;
    try{key=await publicKey(body.publicKey)}catch{return send(400)}
    if(key.algorithm.modulusLength!==2048)return send(400);
    const s=read();
    if(s.publicKey||s.attempts>=5||clock()>=setup.until)return send(403);
    if(!equal(sum,setup.sum)){s.attempts++;write(s);return send(403)}
    s.publicKey=body.publicKey;
    write(s);
    return send(200,{registered:true});
  }
  const registered=read().publicKey;
  if(!registered)return send(403);
  if(path==='/grant'){
    if(!fields(body,'time','nonce','digest','signature')||!Number.isSafeInteger(body.time)||
       typeof body.nonce!=='string'||!/^[A-Za-z0-9_-]{22}$/.test(body.nonce)||!validHash(body.digest)||
       typeof body.signature!=='string'||!/^[A-Za-z0-9_-]{342}$/.test(body.signature))return send(400);
    if(Math.abs(clock()-body.time)>60000)return send(403);
    const bytes=encoder.encode(['daybook-live-v1',url.origin,body.time,body.nonce,body.digest].join('\n'));
    const valid=await crypto.subtle.verify(rsa,await publicKey(registered),from64(body.signature),bytes);
    if(!valid)return send(403);
    const token=random(),sum=await hash(token);
    const s=read(),now=clock();
    if(registered!==s.publicKey||Math.abs(now-body.time)>60000)return send(403);
    s.seen=s.seen.filter(o=>o.until>=now);
    if(s.seen.some(o=>o.nonce===body.nonce))return send(403);
    if(s.seen.length>=24 || (s.day===day() && s.count>=12))return send(429);
    s.seen.push({nonce:body.nonce,until:body.time+60000});
    s.grant={sum,digest:body.digest,until:now+45000};
    write(s);
    return send(200,{token,expiresIn:45});
  }
  const bearer=/^Bearer ([a-f0-9]{48})$/.exec(request.headers.get('authorization')||'');
  if(!bearer)return send(403);
  const sum=await hash(bearer[1]);
  if(path==='/session'){
    if(!fields(body,'sdp')||!isOffer(body.sdp))return send(400);
    const digest=await hash(body.sdp);
    const s=read(),g=s.grant;
    if(!g||clock()>=g.until||!equal(g.sum,sum)||!equal(g.digest,digest))return send(403);
    if(s.day!==day()){s.day=day();s.count=0}
    if(s.count>=12)return send(429);
    delete s.grant;
    delete s.decision;
    s.count++;
    s.latest=sum;
    write(s);
    try{
      const result=await call(sessions,{
        session:{model:'gpt-live-1.2',store:false,instructions,delegation:{type:'client'}},
        transport:{type:'webrtc',sdp:body.sdp}
      },AbortSignal.timeout(15000),env,upstream,201);
      if(result.transport?.type!=='webrtc'||typeof result.transport.sdp!=='string'||
         !result.transport.sdp.startsWith('v=0')||result.transport.sdp.length>65536)return send(502);
      const ticket=random(),ticketHash=await hash(ticket);
      const fresh=read();
      if(!equal(fresh.latest,sum))return send(409);
      fresh.decision={sum:ticketHash,until:clock()+300000,left:12,turn:0};
      write(fresh);
      return send(201,{sdp:result.transport.sdp,ticket});
    }catch{return send(502)}
  }
  if(!fields(body,'turn','text'))return send(400);
  const s=read(),t=s.decision;
  if(!t||!equal(t.sum,sum)||clock()>=t.until||t.left<=0||body.turn<=t.turn)return send(403);
  const q={session:'private',foreground:true,mode:'approvedText',turn:body.turn,revision:1,text:body.text};
  const route=gatewayDecision((url,payload,signal)=>upstream(url,{
    method:'POST',redirect:'manual',signal,
    headers:{Authorization:'Bearer '+env.OPENAI_API_KEY,'Content-Type':'application/json'},
    body:JSON.stringify(payload)
  }));
  if(!route.approve(q))return send(400);
  t.left--;t.turn=body.turn;write(s);
  const result=await route.suggest(q,()=>{
    const current=read().decision;
    return current && equal(current.sum,sum) && current.turn===q.turn && clock()<current.until;
  });
  return send(200,result);
}
