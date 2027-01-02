import { test } from 'node:test';
import { strict as assert } from 'node:assert';
import { makeGateway } from './server.mjs';
import { startInteractive } from './interactive.mjs';
import { Readable, Writable } from 'node:stream';
import { once } from 'node:events';

const sdp = 'v=0\r\nm=audio 9 UDP/TLS/RTP/SAVPF 111\r\nm=application 9 UDP/DTLS/SCTP webrtc-datachannel\r\n';
const testCode = '00000000'; // Test fixture, never a live pairing code.
async function fixture(t, options = {}) {
  const calls = [];
  let time = 1;
  const server = makeGateway({ code:testCode, now:()=>time, apiKey:'TEST_ONLY',
    upstream:async (url, req)=>{
      calls.push({url,req});
      return Response.json({session:{id:'test',instructions:'hidden'},transport:{type:'webrtc',sdp:'answer'}},{status:201});
    }, ...options });
  await new Promise(resolve => server.listen(0, '127.0.0.1', resolve));
  t.after(()=>server.close());
  const local = 'http://127.0.0.1:'+server.address().port;
  const post = (body={sdp},code=testCode,headers={}) => fetch(local+'/session', {method:'POST',
    headers:{'content-type':'application/json','x-daybook-pair':code,...headers},body:JSON.stringify(body)});
  return {post,calls,local,server,tick: ms=>time+=ms};
}

test('single audio-only Live session with no history and no stored recording',async t=>{
  const {post,calls} = await fixture(t);
  const r = await post();
  assert.equal(r.status,201);
  assert.deepEqual(await r.json(), {sdp:'answer'});
  assert.equal(calls[0].url,'https://api.openai.com/v1/live/sessions');
  const data=JSON.parse(calls[0].req.body);
  assert.equal(data.session.model,'gpt-live-1.2');
  assert.equal(data.session.store,false);
  assert.deepEqual(data.session.delegation,{type:'client'});
  assert.deepEqual(data.transport,{type:'webrtc',sdp});
  assert.equal(data.session.input,undefined);
  assert.equal((await post()).status,403);
  assert.equal(calls.length,1);
});
test('no key fails closed without network',async t=>{
  const {post,calls}=await fixture(t,{apiKey:''});
  assert.equal((await post()).status,503);
  assert.equal(calls.length,0);
});
test('reject browser origins, invalid pairing, remote Host, video, arbitrary fields and large requests',async t=>{
  const {post,calls}=await fixture(t);
  assert.equal((await post(undefined,'12345678')).status,403);
  assert.equal((await post(undefined,undefined,{origin:'https://example.org'})).status,403);
  assert.equal((await post(undefined,undefined,{'sec-fetch-site':'cross-site'})).status,403);
  assert.equal((await post({sdp:sdp+'m=video 9\r\n'})).status,400);
  assert.equal((await post({sdp, model:'change'})).status,400);
  assert.equal((await post({sdp:'invalid'})).status,400);
  assert.equal((await post({sdp:sdp+'a'.repeat(70000)})).status,413);
  assert.equal(calls.length,0);
});
test('pairing expires and failed attempts are bounded',async t=>{
  const {post,calls,tick}=await fixture(t);
  tick(301000);
  assert.equal((await post()).status,403);
  const second=await fixture(t);
  for(let i=0;i<5;i++) await second.post(undefined,'invalid');
  assert.equal((await second.post()).status,403);
  assert.equal(second.calls.length+calls.length,0);
});
test('no upstream error text is reflected to a phone, no automatic billing retry',async t=>{
  const {post}=await fixture(t,{upstream:async()=>new Response('sensitive content',{status:401})});
  const r=await post();
  assert.equal(r.status,502);
  assert.ok(!(await r.text()).includes('sensitive'));
  assert.equal((await post()).status,403);
});
test('racing two starts can create only one upstream request',async t=>{
  const {post,calls}=await fixture(t);
  const status=(await Promise.all([post(),post()])).map(r=>r.status).sort();
  assert.deepEqual(status,[201,403]);
  assert.equal(calls.length,1);
});

const placeholder = 'sk-' + 'INVALID_TEST_PLACEHOLDER';
async function windowFixture(t, input, answer) {
  let output = '', calls = 0;
  const pipe = new Writable({write(chunk,_enc,done){ output += chunk.toString('utf8'); done(); }});
  const service = await startInteractive(Readable.from([Buffer.from(input)]), pipe, 0, async () => {
    calls++;
    if (!answer) throw Error('offline test');
    return answer();
  });
  if (service) t.after(() => service.close());
  async function pair() {
    const match = /^PAIR ([0-9]{8})\n$/.exec(output);
    assert.ok(match !== null);
    const closed = once(service,'close');
    const reply = await fetch('http://127.0.0.1:'+service.address().port+'/session',{
      method:'POST',headers:{'content-type':'application/json','x-daybook-pair':match[1]},
      body:JSON.stringify({sdp})
    });
    await reply.arrayBuffer();
    await closed;
    assert.equal(calls,1);
    assert.equal(service.listening,false);
    assert.equal(output.includes(input),false);
    return {status:reply.status, messages:output.slice(match[0].length)};
  }
  return {service, pair, output, calls};
}

test('masked entry rejects malformed and oversized input without creating a server',async t=>{
  for (const input of ['BAD_TEST_INPUT',placeholder.repeat(100)]) {
    const probe=await windowFixture(t,input);
    assert.equal(probe.service,undefined);
    assert.equal(probe.calls,0);
    assert.ok(probe.output==='FORMAT\n');
  }
});

test('one validated SDP answer ends pairing with a status only',async t=>{
  const {pair}=await windowFixture(t,placeholder,()=>Response.json({
    transport:{type:'webrtc',sdp:'mock answer'},session:{id:'not returned'}
  },{status:201}));
  assert.deepEqual(await pair(),{status:201,messages:'REQUEST\nHTTP_201\n'});
});

test('malformed 201, rejection and failed transport cannot announce success or reveal error text',async t=>{
  for (const [answer,expected] of [
    [()=>Response.json({error:'private test data'},{status:201}),'NO_RESPONSE'],
    [()=>new Response('private test data',{status:401}),'HTTP_401'],
    [null,'NO_RESPONSE']
  ]) {
    const {pair}=await windowFixture(t,placeholder,answer);
    assert.deepEqual(await pair(),{status:502,messages:'REQUEST\n'+expected+'\n'});
  }
});

test('hybrid ticket is scoped, expires and cannot replay',async t=>{
  const {local,post,calls,tick}=await fixture(t);
  const {ticket}=await (await post(undefined,undefined,{'x-daybook-hybrid':'1'})).json();
  assert.equal(ticket?.length,48);
  const ask=(key=ticket,turn=1)=>fetch(local+'/decision',{method:'POST',
    headers:{'content-type':'application/json','x-daybook-ticket':key},
    body:JSON.stringify({text:'上週跑步',turn})});
  assert.equal((await ask('wrong')).status,403);
  assert.equal((await ask()).status,200);
  assert.equal(calls[1].url,'https://api.openai.com/v1/decisions');
  assert.equal((await ask()).status,403);
  tick(300001);
  assert.equal((await ask(ticket,2)).status,403);
  assert.equal(calls.length,2);
});

test('interactive hybrid retains pairing for classification only and logs no question',async t=>{
  let log='';
  const out=new Writable({write(chunk,_,cb){log+=chunk.toString();cb()}});
  const text='上週看了哪一場球賽？';
  const service=await startInteractive(Readable.from([Buffer.from(placeholder)]),out,0,async(url,options)=>{
    if(url.endsWith('/sessions'))return Response.json({transport:{type:'webrtc',sdp:'test'}},{status:201});
    assert.equal(url,'https://api.openai.com/v1/decisions');
    assert.equal(JSON.parse(options.body).input[0].content[0].text,text);
    return Response.json({model:'gpt-6-luna',answers:[{name:'intent',type:'choice',choice:'recall',confidence:.96,
      probabilities:['listen','recall','draft','clarify','none'].map(value=>({value,probability:value==='recall'?.96:.01}))}]});
  });
  t.after(()=>service.close());
  const send=(path,headers,data)=>fetch('http://127.0.0.1:'+service.address().port+path,{
    method:'POST',headers:{'content-type':'application/json',...headers},body:JSON.stringify(data)});
  const headers={'x-daybook-hybrid':'1','x-daybook-pair':log.trim().slice(5)};
  const {ticket}=await (await send('/session',headers,{sdp})).json();
  assert.equal((await send('/session',headers,{sdp})).status,403);
  const response=await send('/decision',{'x-daybook-ticket':ticket},{turn:1,text});
  assert.deepEqual(await response.json(),{intent:'recall',diagnostic:'accepted'});
  assert.ok(/^PAIR \d{8}\nREQUEST\nHYBRID\nDECISION_ACCEPTED\n$/.test(log));
});

test('Live diagnostic refuses untrusted error detail and records only a fixed reason',async t=>{
  for(const [why,respond] of [
    ['bad_json',()=>new Response('private')],
    ['http_429',()=>new Response('private',{status:429})],
    ['refusal',()=>Response.json({answers:[{type:'refusal',message:'private'}]})],
    ['transport',()=>{throw Error('private')}]
  ]){
    const {post,server,local}=await fixture(t,{upstream:async url=>url.endsWith('/sessions')?
      Response.json({transport:{type:'webrtc',sdp:'answer'}},{status:201}):respond()});
    const {ticket}=await (await post(undefined,undefined,{'x-daybook-hybrid':'1'})).json();
    const codes=[];
    server.on('diagnostic',code=>codes.push(code));
    const response=await fetch(local+'/decision',{method:'POST',
      headers:{'content-type':'application/json','x-daybook-ticket':ticket},
      body:JSON.stringify({turn:1,text:'private'})});
    assert.deepEqual(await response.json(),{intent:'clarify',diagnostic:why});
    assert.deepEqual(codes,[why]);
  }
});
