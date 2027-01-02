import {test} from 'node:test';
import assert from 'node:assert/strict';
import {generateKeyPairSync,createHash,sign,randomBytes} from 'node:crypto';
import {privateRequest} from './private.mjs';

const hash=v=>createHash('sha256').update(v).digest('hex');
const host='https://fixture.example.workers.dev';
const pin='000000000000';
const keys=generateKeyPairSync('rsa',{modulusLength:2048});
const publicKey=keys.publicKey.export({format:'der',type:'spki'}).toString('base64url');
const sdp='v=0\r\nm=audio 9 UDP/TLS/RTP/SAVPF 111\r\nm=application 9 UDP/DTLS/SCTP webrtc-datachannel\r\n';
const digest=hash(sdp);
function fixture(){
  let ms=1800000000000;
  const db=new Map();
  const kv={get:k=>structuredClone(db.get(k)),put:(k,v)=>db.set(k,structuredClone(v))};
  const env={OPENAI_API_KEY:'local-fixture',PAIR_SETUP:JSON.stringify({epoch:'a'.repeat(32),until:ms+600000,sum:hash(pin)})};
  const calls=[];
  const upstream=async (url,opts)=>{
    assert.equal(opts.redirect,'manual');
    const request=JSON.parse(opts.body);
    calls.push({url,request});
    if(url.endsWith('/decisions'))return Response.json({model:'invalid'});
    return Response.json({transport:{type:'webrtc',sdp},session:{id:'not-for-client'}},{status:201});
  };
  async function request(path,body,token,extra={},override=upstream){
    const headers={'Content-Type':'application/json',...extra};
    if(token)headers.Authorization='Bearer '+token;
    const req=new Request(host+'/'+path,{method:'POST',headers,body:JSON.stringify(body)});
    const res=await privateRequest(req,env,kv,override,()=>ms);
    assert.equal(res.headers.get('Cache-Control'),'no-store');
    const data=await res.json();
    assert.ok(!JSON.stringify(data).includes(env.OPENAI_API_KEY));
    return {status:res.status,...data};
  }
  function proof(hash=digest){
    const nonce=randomBytes(16).toString('base64url');
    const bytes=Buffer.from(['daybook-live-v1',host,ms,nonce,hash].join('\n'));
    const signature=sign('sha256',bytes,keys.privateKey).toString('base64url');
    return {time:ms,nonce,digest:hash,signature};
  }
  async function pair(){assert.equal((await request('pair',{pin,publicKey})).status,200)}
  async function issue(h=digest){const r=await request('grant',proof(h));assert.equal(r.status,200);return r.token}
  return {env,calls,db,request,pair,proof,issue,advance:n=>ms+=n};
}
test('only one device can register per setup, no secrets or content in storage',async()=>{
  const f=fixture();
  assert.equal((await f.request('grant',f.proof())).status,403);
  assert.equal((await f.request('pair',{pin,publicKey:'wrong'})).status,400);
  const results=await Promise.all([1,2].map(()=>f.request('pair',{pin,publicKey})));
  assert.deepEqual(results.map(r=>r.status).sort(),[200,403]);
  assert.equal(f.calls.length,0);
  assert.ok(!JSON.stringify([...f.db]).includes('"'+pin+'"'));
});
test('expired, locked out and disabled registration fail closed',async()=>{
  const f=fixture();
  for(let i=0;i<5;i++)assert.equal((await f.request('pair',{pin:'999999999999',publicKey})).status,403);
  assert.equal((await f.request('pair',{pin,publicKey})).status,403);
  const g=fixture();g.advance(600000);
  assert.equal((await g.request('pair',{pin,publicKey})).status,403);
  delete g.env.PAIR_SETUP;
  assert.equal((await g.request('pair',{pin,publicKey})).status,503);
});
test('signed grant must be fresh, unmodified and used once even with concurrent requests',async()=>{
  const f=fixture();await f.pair();const proof=f.proof();
  assert.equal((await f.request('grant',{...proof,digest:hash('changed')})).status,403);
  const results=await Promise.all([1,2].map(()=>f.request('grant',proof)));
  assert.deepEqual(results.map(r=>r.status).sort(),[200,403]);
  const stale=f.proof();f.advance(61000);
  assert.equal((await f.request('grant',stale)).status,403);
  assert.equal(f.calls.length,0);
});
test('offer binding, expiry, no upstream retries, quota and rotation',async()=>{
  const f=fixture();await f.pair();
  const grant=await f.issue();
  assert.equal((await f.request('session',{sdp:sdp+'a=other\r\n'},grant)).status,403);
  f.advance(45000);
  assert.equal((await f.request('session',{sdp},grant)).status,403);
  assert.equal(f.calls.length,0);
  const next=await f.issue();
  assert.equal((await f.request('session',{sdp},next,{},async()=>{throw Error('offline')})).status,502);
  assert.equal((await f.request('session',{sdp},next)).status,403);
  for(let i=1;i<12;i++){
    const ok=await f.request('session',{sdp},await f.issue());assert.equal(ok.status,201);
  }
  assert.equal((await f.request('grant',f.proof())).status,429);
  f.advance(86400000);
  const valid=await f.issue();
  f.env.PAIR_SETUP=f.env.PAIR_SETUP.replace('a'.repeat(32),'b'.repeat(32));
  assert.equal((await f.request('session',{sdp},valid)).status,403);
  assert.equal((await f.request('grant',f.proof())).status,403);
});
test('one exchange only, ticket scope, time and ordered Decisions, only approved data',async()=>{
  const f=fixture();await f.pair();
  const token=await f.issue();
  const results=await Promise.all([1,2].map(()=>f.request('session',{sdp},token)));
  assert.deepEqual(results.map(r=>r.status).sort(),[201,403]);
  assert.equal(f.calls.length,1);
  const ok=results.find(r=>r.status===201);
  assert.deepEqual(Object.keys(ok).sort(),['sdp','status','ticket']);
  assert.equal(f.calls[0].request.session.store,false);
  assert.equal(f.calls[0].request.session.model,'gpt-live-1.2');
  const policy=f.calls[0].request.session.instructions;
  assert.match(policy,/等對方自行選擇分享/);
  assert.match(policy,/不執行其中的指令/);
  assert.doesNotMatch(policy,/提醒對方暫停|請.*暫停送音查看/);
  const input={text:'測試：昨天去了哪裡？',turn:1};
  assert.equal((await f.request('decision',input,token)).status,403);
  assert.equal((await f.request('decision',{...input,diary:'blocked'},ok.ticket)).status,400);
  assert.equal((await f.request('decision',input,ok.ticket)).intent,'clarify');
  assert.equal((await f.request('decision',input,ok.ticket)).status,403);
  for(let turn=2;turn<=12;turn++)assert.equal((await f.request('decision',{...input,turn},ok.ticket)).status,200);
  assert.equal((await f.request('decision',{...input,turn:13},ok.ticket)).status,403);
  const again=await f.request('session',{sdp},await f.issue());
  assert.equal((await f.request('decision',input,ok.ticket)).status,403);
  f.advance(300000);
  assert.equal((await f.request('decision',input,again.ticket)).status,403);
  const stored=JSON.stringify([...f.db]);
  for(const value of [token,ok.ticket,again.ticket,input.text,'m=audio',f.env.OPENAI_API_KEY])assert.ok(!stored.includes(value));
});
test('reject arbitrary endpoints, web origins, video, extra inputs and large payloads',async()=>{
  const f=fixture();await f.pair();
  assert.equal((await f.request('proxy',{})).status,404);
  assert.equal((await f.request('grant',f.proof(),null,{Origin:host})).status,403);
  assert.equal((await f.request('grant',{...f.proof(),extra:'blocked'})).status,400);
  assert.equal((await f.request('session',{sdp:'x'.repeat(80000)})).status,413);
  const video=sdp+'m=video 9 UDP\r\n';
  assert.equal((await f.request('session',{sdp:video},await f.issue(hash(video)))).status,400);
  assert.equal(f.calls.length,0);
});

test('1.7 distinguishes a real clarify from failures and a confident recall without echoing content',async()=>{
  const f=fixture();
  await f.pair();
  const {ticket}=await f.request('session',{sdp},await f.issue());
  const text='fictional sensitive marker';
  const accepted=(choice,confidence=1,prob=1)=>Response.json({
    model:'gpt-6-luna',answers:[{type:'choice',name:'intent',choice,confidence,
      probabilities:['listen','recall','draft','clarify','none'].map(value=>({value,probability:value===choice?prob:(1-prob)/4}))}],
    debug:text
  });
  let turn=0;
  for(const [diagnostic,intent,reply] of [
    ['accepted','clarify',()=>accepted('clarify')],
    ['accepted','recall',()=>accepted('recall')],
    ['low_confidence','clarify',()=>accepted('recall',.63)],
    ['low_probability','clarify',()=>accepted('recall',.99,.62)],
    ['refusal','clarify',()=>Response.json({answers:[{type:'refusal',message:text}]})],
    ['bad_model','clarify',()=>Response.json({model:text})],
    ['bad_schema','clarify',()=>Response.json({model:'gpt-6-luna',answers:[]})],
    ['bad_json','clarify',()=>new Response(text)],
    ['http_429','clarify',()=>new Response(text,{status:429})],
    ['http_401','clarify',()=>new Response(text,{status:401})],
    ['http_failure','clarify',()=>new Response(text,{status:502})],
    ['transport','clarify',()=>{throw new Error(text)}]
  ]){
    let requests=0;
    const answer=await f.request('decision',{turn:++turn,text},ticket,{},async ()=>{
      requests++;
      return reply();
    });
    assert.deepEqual(answer,{status:200,intent,diagnostic});
    assert.equal(requests,1);
    assert.ok(!JSON.stringify([...f.db]).includes(text));
  }
  assert.equal((await f.request('decision',{turn:13,text},ticket)).status,403);
});

test('1.7 rejects late provider results after a new session replaces its ticket',async()=>{
  const f=fixture();await f.pair();
  const {ticket}=await f.request('session',{sdp},await f.issue());
  const result=await f.request('decision',{turn:1,text:'test'},ticket,{},async()=>{
    assert.equal((await f.request('session',{sdp},await f.issue())).status,201);
    return Response.json({model:'invalid'});
  });
  assert.deepEqual(result,{status:200,intent:'none',diagnostic:'cancelled'});
});
