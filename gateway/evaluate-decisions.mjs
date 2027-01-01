// Opt-in, bounded evaluation. This command cannot take a transcript or a URL argument.
import {pathToFileURL} from 'node:url';
import {createDecisionTurn,scenarios,diagnose} from './decision-pilot.mjs';

export async function evaluateFixed(key,request){
  if(typeof key!=='string'||!/^sk-[a-zA-Z0-9_-]{15,}$/.test(key)||key.length>512 || typeof request!=='function')
    return {status:'missing_credentials',calls:0,results:[]};
  let calls=0;
  const results=[],counts={};
  for(const [index,[text,expected]] of scenarios.entries()){
    let state='no_response';
    const decision=createDecisionTurn(async(url,payload,signal)=>{
      if(++calls>12 || url!=='https://api.openai.com/v1/decisions')throw Error();
      const r=await request(url,{method:'POST',redirect:'error',cache:'no-store',signal,
        headers:{'Content-Type':'application/json',Authorization:'Bearer '+key},
        body:JSON.stringify(payload)});
      if(r.status!==200){
        state=[401,403,429].includes(r.status)?'http_'+r.status:'http_failure';
        await r.body?.cancel();
        throw Error();
      }
      state='bad_json';
      const reader=r.body.getReader();
      const chunks=[];
      let bytes=0;
      for(;;){
        const {done,value}=await reader.read();
        if(done)break;
        if((bytes+=value.byteLength)>32768){await reader.cancel();throw Error()}
        chunks.push(value);
      }
      const data=JSON.parse(Buffer.concat(chunks).toString('utf8'));
      state=diagnose(data);
      return data;
    },5000,undefined,reason=>{
      if(reason==='timeout'||state==='no_response')state=reason;
    });
    const q={mode:'approvedText',foreground:true,session:'fixed-eval',turn:index+1,revision:1,text};
    if(!decision.approve(q))return {status:'invalid_case',calls,results};
    const start=performance.now();
    const suggestion=await decision.suggest(q);
    counts[state]=(counts[state]??0)+1;
    if(state==='low_confidence'||state==='low_probability')continue;
    if(state!=='accepted')return {status:state,calls,results,counts};
    results.push({id:index,expected,suggestion,ms:Math.round(performance.now()-start)});
  }
  return {status:'complete',calls,results,counts};
}
if(process.argv[1] && import.meta.url===pathToFileURL(process.argv[1]).href){
  if(process.argv.length!==3||process.argv[2]!=='--send-12-fixed-cases'){
    console.log('Offline. No cases sent.');
  }else{
    const output=await evaluateFixed(process.env.OPENAI_API_KEY,fetch);
    console.log(JSON.stringify(output));
    if(output.status!=='complete')process.exitCode=1;
  }
}
