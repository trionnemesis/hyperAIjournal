// Explicit download step. No private data, credentials or automatic application downloads.
import {createHash} from 'node:crypto';
import {existsSync,mkdirSync,readFileSync,writeFileSync} from 'node:fs';
import {dirname,join} from 'node:path';
import {fileURLToPath} from 'node:url';
import assert from 'node:assert/strict';
const root=fileURLToPath(new URL('../',import.meta.url));
const zip='csukuangfj/sherpa-onnx-zipformer-ctc-small-zh-int8-2025-07-16/resolve/220fccc064f49a904d0db9500e4d7e50a9da2490';
const melo='csukuangfj/vits-melo-tts-zh_en/resolve/a0d5c6a264c0ef92d70d8661d8cc502d79627cd6';
const bge='Xenova/bge-small-zh-v1.5/resolve/75c43b069aac4d136ba6bc1122f995fedcfd2781/onnx';
async function get(repo,file,output,expected){
  const dest=join(root,output);
  let data;
  if(existsSync(dest))data=readFileSync(dest);
  else if(file==='LICENSE.txt' || file==='LICENSE'){
    const sub=file==='LICENSE.txt'?'zipformer':'melo';
    data=readFileSync(join(root,'app/src/main/assets',sub,'LICENSE.txt'));
  }
  else{
    const response=await fetch('https://huggingface.co/'+repo+'/'+file,{signal:AbortSignal.timeout(180000)});
    if(!response.ok)throw Error(file+' HTTP '+response.status);
    const parts=[];let size=0;
    for await(const chunk of response.body){
      size+=chunk.length;
      if(size>100000000)throw Error('Unexpected asset size');
      parts.push(chunk);
    }
    data=Buffer.concat(parts);
  }
  assert.equal(createHash('sha256').update(data).digest('hex'),expected,output);
  if(!existsSync(dest)){mkdirSync(dirname(dest),{recursive:true});writeFileSync(dest,data,{flag:'wx'})}
  console.log('verified',output);
}
await get(bge,'model_quantized.onnx','app/src/main/assets/bge/bge-q8.onnx','15b717c382bcb518ba457b93ea6850ede7f4f1cd8937454aa06972366cd19bcc');
for(const [file,hash] of Object.entries({
  'model.int8.onnx':'32e5f17cc9a77d480f8d94bda97b7cc7a40965b6651b35385813f561a74129c8',
  'tokens.txt':'6fed8c6c248516f38e7faa19404b57413e8ce259f1cbc1fa4aebc86eac32fdfd',
  'LICENSE.txt':'cfc7749b96f63bd31c3c42b5c471bf756814053e847c10f3eb003417bc523d30'
}))await get(zip,file,'.local/v040/zipformer/'+file,hash);
for(const [file,hash] of Object.entries({
  'model.int8.onnx':'f085f5079e05f039b800aeb542f5253c26a303211b0c6465d0d9387977855a63',
  'lexicon.txt':'7236884b02435ac5d10cf69b4be40a61b45aa676b5300f0e412f185748fee528',
  'tokens.txt':'d18664a7e12bd7ea1022ddaf951e534e136815016c5a809d6b64156bffb4369d',
  'LICENSE':'88a50e5a02bbc2a5c2f084dc19da751aa97b1690f5fda76cd8005c8634d1ca70'
}))await get(melo,file,'.local/v040/melo/'+file,hash);
await import('./prepare-zipformer.mjs');
await import('./prepare-melo.mjs');
