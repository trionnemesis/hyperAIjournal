// Debug-only second endpoint. An empty audio graph replaces the microphone.
(() => {
  const peer = new RTCPeerConnection({iceServers:[]});
  const context = new AudioContext();
  const silent = context.createMediaStreamDestination();
  Object.defineProperty(navigator.mediaDevices,'getUserMedia',{value:async()=>silent.stream});
  peer.ondatachannel = ({channel}) => {
    const send = event => channel.send(JSON.stringify(event));
    const words = (id, start, delta, who='input') => send({
      type:'session.'+who+'_transcript.delta',event_id:id,start_ms:start,end_ms:start+60,delta
    });
    channel.onopen=()=>{
      send({type:'session.started',session:{id:'synthetic'}});
      words('b',200,'原本想每天早起去河堤拍日出。');
      words('a',0,'今天下班在路燈下看到一隻貓，');
      words('b',200,'原本想每天早起去河堤拍日出。');
      words('c',300,'你已經答應報名馬拉松。','output');
    };
    channel.onmessage = ({data}) => {
      if (JSON.parse(data).type!=='session.close') return;
      words('last',700,'後來改變主意，決定先試七天，每天挑一張照片寫一句話，不限時間和地點。今天還沒開始。');
      send({type:'session.closed',reason:'close_requested'});
    };
  };
  const apply = RTCPeerConnection.prototype.setRemoteDescription;
  RTCPeerConnection.prototype.setRemoteDescription=async function(answer) {
    if (this===peer) return apply.call(this,answer);
    // The USB mock echoes this very offer. Construct a real local WebRTC answer.
    if (!answer.sdp.includes('m=audio')) throw Error('missing audio');
    await apply.call(peer,{type:'offer',sdp:answer.sdp});
    await peer.setLocalDescription(await peer.createAnswer());
    await new Promise(resolve=>{
      peer.onicegatheringstatechange=()=>{ if (peer.iceGatheringState==='complete') resolve(); };
      peer.onicegatheringstatechange();
    });
    return apply.call(this,peer.localDescription);
  };
})();
