import {test} from 'node:test';
import assert from 'node:assert/strict';
import {readFileSync} from 'node:fs';
import vm from 'node:vm';

async function fixture(){
  let open;
  const track={enabled:true,stop(){}};
  const sent=[], native=[], frames=[], timers=new Map();
  const events={readyState:'open',send:x=>sent.push(JSON.parse(x)),close(){}};
  const port={postMessage:x=>{frames.push(JSON.parse(x));native.push(frames.at(-1).kind)}};
  class Peer {
    iceGatheringState='complete';
    localDescription={sdp:'test'};
    createDataChannel(){return events}
    addTrack(){} createOffer(){} setLocalDescription(){} close(){}
  }
  const sandbox={window:{addEventListener:(_,f)=>open=f},RTCPeerConnection:Peer,Audio:class {},
    navigator:{mediaDevices:{getUserMedia:async()=>({getAudioTracks:()=>[track],getTracks:()=>[track]})}},
    setTimeout(fn,ms){timers.set(ms,fn);return ms},clearTimeout(ms){timers.delete(ms)},crypto};
  vm.runInNewContext(readFileSync(new URL('../app/src/main/assets/rtc.js',import.meta.url),'utf8'),sandbox);
  open({data:'daybook',ports:[port]});
  await new Promise(r=>setImmediate(r));
  let next=0;
  const command=(kind,text='測試摘錄',sequence=++next)=>port.onmessage({data:JSON.stringify({kind,text,sequence})});
  const emit=(type,client_event_id)=>events.onmessage({data:JSON.stringify({type,client_event_id})});
  const fire=ms=>{const fn=timers.get(ms);assert.ok(fn);timers.delete(ms);fn()};
  return {command,emit,native,sent,track,fire,frames};
}

test('Paused review requires mute, binds receipt, suppresses duplicate and closing sends',async()=>{
  const {command,emit,native,sent,track}=await fixture();
  emit('session.started');
  await command('share');
  assert.equal(sent.length,0);
  await command('pause');
  assert.equal(track.enabled,false);
  assert.equal(native.at(-1),'paused');
  await command('share');await command('share');
  assert.equal(sent.length,1);
  assert.equal(sent[0].type,'session.thinking.append');
  assert.deepEqual(Object.keys(sent[0]).sort(),['content','delegation_id','event_id','type']);
  assert.ok(sent[0].content.endsWith(JSON.stringify('測試摘錄')));
  assert.equal(sent[0].content.split('測試摘錄').length,2);
  assert.equal(sent[0].delegation_id,null);
  emit('session.thinking.appended','wrong');
  assert.equal(native.at(-1),'pending');
  emit('session.thinking.appended',sent[0].event_id);
  assert.equal(native.at(-1),'shared');
  await command('resume');
  assert.equal(track.enabled,true);
  await command('stop');await command('share');
  assert.equal(track.enabled,false);
  assert.equal(sent.length,2);
});

test('Inline consent is mode-specific and never toggles the microphone',async()=>{
  const {command,emit,native,sent,track}=await fixture();
  await command('shareLive');
  emit('session.started');
  emit('session.input_transcript.delta');
  emit('session.output_transcript.delta');
  for(const s of ['','  ','a'.repeat(121),'a\nb','a\u200bb','a\u2028b',123])await command('shareLive',s);
  await command('recommend');
  assert.equal(sent.length,0);
  await command('shareLive');
  await command('shareLive');
  assert.equal(track.enabled,true);
  assert.equal(sent.length,1);
  assert.equal(sent[0].type,'session.thinking.append');
  assert.ok(sent[0].content.endsWith(JSON.stringify('測試摘錄')));
  emit('session.thinking.appended','wrong');
  assert.equal(native.at(-1),'pending');
  emit('session.thinking.appended',sent[0].event_id);
  assert.equal(native.at(-1),'shared');
  await command('pause');
  await command('shareLive');
  assert.equal(track.enabled,false);
  assert.equal(sent.length,1);
  await command('resume');
  await command('stop');
  await command('shareLive');
  assert.equal(sent.length,2);
  assert.equal(sent[1].type,'session.close');
  assert.equal(track.enabled,false);
});

test('Native delivery IDs stay local and cannot be replayed or acknowledged out of order',async()=>{
  const {command,emit,sent,frames,fire}=await fixture();
  emit('session.started');
  for(const seq of [0,-1,null,false,0.5,'7',Number.MAX_SAFE_INTEGER+1]){
    await command('shareLive','invalid',seq);
  }
  assert.equal(sent.length,0);
  await command('shareLive','one',17);
  assert.deepEqual(frames.at(-1),{kind:'pending',sequence:17});
  assert.deepEqual(Object.keys(sent[0]).sort(),['content','delegation_id','event_id','type']);
  fire(8000);
  assert.deepEqual(frames.at(-1),{kind:'unconfirmed',sequence:17});
  await command('shareLive','duplicate',17);
  await command('shareLive','stale',16);
  assert.equal(sent.length,1);
  await command('pause');
  await command('share','two',18);
  emit('session.thinking.appended',sent[0].event_id);
  assert.deepEqual(frames.at(-1),{kind:'pending',sequence:18});
  emit('session.thinking.appended',sent[1].event_id);
  assert.deepEqual(frames.at(-1),{kind:'shared',sequence:18});
  await command('share','duplicate',18);
  assert.equal(sent.length,2);
});

test('No retry on timeout and stale receipts cannot approve the next item',async()=>{
  const {command,emit,native,sent,track,fire}=await fixture();
  emit('session.started');
  await command('shareLive','第一筆');
  fire(8000);
  assert.equal(native.at(-1),'unconfirmed');
  emit('session.thinking.appended',sent[0].event_id);
  assert.equal(native.at(-1),'unconfirmed');
  assert.equal(sent.length,1);
  await command('shareLive','第二筆');
  assert.equal(sent.length,2);
  assert.notEqual(sent[0].event_id,sent[1].event_id);
  assert.ok(!sent[1].content.includes('第一筆'));
  emit('session.thinking.appended',sent[0].event_id);
  assert.equal(native.at(-1),'pending');
  emit('session.thinking.appended',sent[1].event_id);
  assert.equal(native.at(-1),'shared');
  assert.equal(track.enabled,true);
});
