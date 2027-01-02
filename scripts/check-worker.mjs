// Requires the bundled worker from Wrangler --dry-run and a local Miniflare installation.
import {createRequire} from 'node:module';
import {createHash,generateKeyPairSync,randomBytes,sign} from 'node:crypto';
import assert from 'node:assert/strict';
const {Miniflare,Response,convertV4MiniflareOptions}=createRequire(import.meta.url)('miniflare');
const hash=s=>createHash('sha256').update(s).digest('hex');
const pin='000000000000';
const origin='https://fixture.example.workers.dev';
const sdp='v=0\r\nm=audio 9 UDP 111\r\nm=application 9 UDP webrtc-datachannel\r\n';
let calls=0,decisions=0;
const mf=new Miniflare(convertV4MiniflareOptions({
  host:'127.0.0.1',workers:[{name:'fixture',modules:true,scriptPath:'gateway/.local/worker-build/worker.js',compatibilityDate:'2026-12-01',
  durableObjects:{OWNER:{className:'JournalOwner',useSQLite:true}},
  bindings:{OPENAI_API_KEY:'offline-fixture',PAIR_SETUP:JSON.stringify({epoch:'1'.repeat(32),sum:hash(pin),until:Date.now()+60000})},
  outboundService:async req=>{
    if(req.url==='https://api.openai.com/v1/decisions'){
      const body=await req.json();
      assert.equal(body.model,'gpt-6-luna');
      assert.equal(body.input[0].content[0].text,'昨天做了什麼？');
      decisions++;
      if(decisions===2)return new Response('untrusted failure',{status:429});
      const probabilities=['listen','recall','draft','clarify','none'].map(value=>({value,probability:value==='recall'?1:0}));
      return Response.json({model:body.model,answers:[{type:'choice',name:'intent',choice:'recall',confidence:1,probabilities}]});
    }
    assert.equal(req.url,'https://api.openai.com/v1/live/sessions');
    assert.equal((await req.json()).transport.sdp,sdp);
    calls++;
    return Response.json({transport:{type:'webrtc',sdp}},{status:201});
  }
}]}));
const post=async(path,body,token)=>{
  const headers={'content-type':'application/json'};
  if(token)headers.authorization='Bearer '+token;
  const r=await mf.dispatchFetch(origin+'/'+path,{method:'POST',headers,body:JSON.stringify(body)});
  return {status:r.status,...await r.json()};
};
try{
  const keys=generateKeyPairSync('rsa',{modulusLength:2048});
  const publicKey=keys.publicKey.export({format:'der',type:'spki'}).toString('base64url');
  const pair=await post('pair',{pin,publicKey});
  assert.equal(pair.status,200,'registration');
  const time=Date.now(),nonce=randomBytes(16).toString('base64url'),digest=hash(sdp);
  const signature=sign('sha256',Buffer.from(['daybook-live-v1',origin,time,nonce,digest].join('\n')),keys.privateKey).toString('base64url');
  const grant=await post('grant',{time,nonce,digest,signature});
  assert.equal(grant.status,200,'signed request');
  const results=await Promise.all([1,2,3].map(()=>post('session',{sdp},grant.token)));
  assert.deepEqual(results.map(r=>r.status).sort(),[201,403,403]);
  assert.equal(calls,1);
  const ticket=results.find(r=>r.status===201).ticket;
  const decision={turn:1,text:'昨天做了什麼？'};
  const classification=await post('decision',decision,ticket);
  assert.deepEqual(classification,{status:200,intent:'recall',diagnostic:'accepted'});
  assert.equal((await post('decision',decision,ticket)).status,403);
  assert.deepEqual(await post('decision',{...decision,turn:2},ticket),
    {status:200,intent:'clarify',diagnostic:'http_429'});
  assert.equal(decisions,2);
  console.log('PASS · workerd SQLite, signed grant, 3 requests / 1 mock Live call, Decisions accepted once, replay rejected, 429 isolated');
}finally{await mf.dispose()}
