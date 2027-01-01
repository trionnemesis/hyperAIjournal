// Child process of Live-Input.ps1. Private pipes only. No key in arguments or files.
import { randomInt } from 'node:crypto';
import { makeGateway } from './server.mjs';
import { once } from 'node:events';
import { pathToFileURL } from 'node:url';

export async function startInteractive(input, output, port=47521, request=fetch) {
  if (input.isTTY || output.isTTY) return;
  const chunks = [];
  let n = 0;
  let key;
  try {
    for await (const block of input) {
      if ((n+=block.length)>2048) {
        block.fill(0);
        output.write('FORMAT\n');
        return;
      }
      chunks.push(block);
    }
    const bytes = Buffer.concat(chunks);
    try { key=bytes.toString('utf8').trim(); }
    finally { bytes.fill(0); }
  } finally {
    chunks.forEach(b=>b.fill(0));
  }
  if (!/^sk-[a-zA-Z0-9_-]{15,}$/.test(key)) { output.write('FORMAT\n'); return; }
  const code = String(randomInt(10000000,100000000));
  let status = 'NO_RESPONSE';
  const service = makeGateway({apiKey:key, code, upstream:async (url,options)=>{
    if(url==='https://api.openai.com/v1/decisions') {
      const reply=await request(url,options);

      return reply;
    }
    output.write('REQUEST\n');
    if (url!=='https://api.openai.com/v1/live/sessions') throw Error();
    const reply = await request(url,options);
    if (reply.status!==201) status = 'HTTP_'+reply.status;
    return reply;
  }});
  service.on('diagnostic',code=>output.write('DECISION_'+code.toUpperCase()+'\n'));
  let hybrid=false;
  service.once('hybrid',()=>{hybrid=true;clearTimeout(expiry)});
  service.once('paired',localStatus=>{
    if(hybrid){
      output.write('HYBRID\n');
      setTimeout(()=>{output.write('EXPIRED\n'); service.close()},300000).unref();
      return;
    }
    output.write(localStatus===201 ? 'HTTP_201\n' : status+'\n');
    service.close();
  });
  service.listen(port,'127.0.0.1');
  await once(service,'listening');
  output.write('PAIR '+code+'\n');
  const expiry=setTimeout(()=>{output.write('EXPIRED\n'); service.close();},300000);
  expiry.unref();
  service.once('close',()=>clearTimeout(expiry));
  return service;
}

if (process.argv[1] && import.meta.url===pathToFileURL(process.argv[1]).href) {
  startInteractive(process.stdin,process.stdout).catch(()=>{
    process.stdout.write('UNAVAILABLE\n');
    process.exitCode=1;
  });
}
