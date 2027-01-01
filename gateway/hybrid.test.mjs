import {test} from 'node:test';
import assert from 'node:assert/strict';
import {readFileSync} from 'node:fs';
import vm from 'node:vm';

test('Live shares only after mute, binds receipt, suppresses duplicate and closing sends',async()=>{
  let open;
  const track={enabled:true,stop(){}};
  const sent=[], native=[];
  const events={readyState:'open',send:x=>sent.push(JSON.parse(x)),close(){}};
  const port={postMessage:x=>native.push(JSON.parse(x).kind)};
  class Peer {
    iceGatheringState='complete';
    localDescription={sdp:'test'};
    createDataChannel(){return events}
    addTrack(){} createOffer(){} setLocalDescription(){} close(){}
  }
  const sandbox={window:{addEventListener:(_,f)=>open=f},RTCPeerConnection:Peer,Audio:class {},
    navigator:{mediaDevices:{getUserMedia:async()=>({getAudioTracks:()=>[track],getTracks:()=>[track]})}},
    setTimeout:()=>1,clearTimeout(){},crypto};
  vm.runInNewContext(readFileSync(new URL('../app/src/main/assets/rtc.js',import.meta.url),'utf8'),sandbox);
  open({data:'daybook',ports:[port]});
  await new Promise(r=>setImmediate(r));
  const command=kind=>port.onmessage({data:JSON.stringify({kind,text:'測試摘錄'})});
  const emit=(type,client_event_id)=>events.onmessage({data:JSON.stringify({type,client_event_id})});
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
