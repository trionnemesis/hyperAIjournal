// Recreate the fixed, data-only dictionary from the upstream text export.
// No URL fetch, arbitrary model input, dynamic imports or executable assets.
import {readFileSync,writeFileSync,mkdirSync,existsSync} from 'node:fs';
import {join} from 'node:path';
import {fileURLToPath} from 'node:url';
import {createHash} from 'node:crypto';
import assert from 'node:assert/strict';
const repo=fileURLToPath(new URL('../',import.meta.url));
const source=join(repo,'.local/v040/melo');
const dest=join(repo,'app/src/main/assets/melo');
const sha=x=>createHash('sha256').update(x).digest('hex');
function pinned(name,digest){
  const data=readFileSync(join(source,name));
  assert.equal(sha(data),digest,name);
  return data;
}
const lex=pinned('lexicon.txt','7236884b02435ac5d10cf69b4be40a61b45aa676b5300f0e412f185748fee528');
const table=pinned('tokens.txt','d18664a7e12bd7ea1022ddaf951e534e136815016c5a809d6b64156bffb4369d');
const model=pinned('model.int8.onnx','f085f5079e05f039b800aeb542f5253c26a303211b0c6465d0d9387977855a63');
const license=pinned('LICENSE','88a50e5a02bbc2a5c2f084dc19da751aa97b1690f5fda76cd8005c8634d1ca70');
const ids=new Map(table.toString('utf8').trim().split(/\r?\n/).map(row=>{
  const [key,n]=row.split(/\s+/);
  return [key,Number(n)];
}));
assert.equal(ids.size,112);
const rows=lex.toString('utf8').trim().split(/\r?\n/).map(line=>{
  const [word,...rest]=line.trim().split(/\s+/);
  const key=Buffer.from(word);
  const n=rest.length/2;
  assert.ok(Number.isInteger(n)&&n>0&&n<=20&&key.length>0&&key.length<256);
  const values=Buffer.alloc(n*2);
  for(let i=0;i<n;i++){
    const id=ids.get(rest[i]),tone=Number(rest[n+i]);
    assert.ok(id>=0&&id<112&&tone>=0&&tone<=10);
    values[2*i]=id;
    values[2*i+1]=tone;
  }
  return {key,values};
}).sort((a,b)=>Buffer.compare(a.key,b.key));
assert.equal(rows.length,195828);
const header=Buffer.alloc(8+(rows.length+1)*4);
header.write('DBV1');
header.writeUInt32LE(rows.length,4);
const data=[header];
let pos=header.length;
for(const [i,{key,values}] of rows.entries()){
  if(i>0)assert.ok(Buffer.compare(rows[i-1].key,key)<0);
  header.writeUInt32LE(pos,8+i*4);
  data.push(Buffer.from([key.length]),key,values);
  pos+=1+key.length+values.length;
}
header.writeUInt32LE(pos,8+rows.length*4);
mkdirSync(dest,{recursive:true});
for(const [name,content] of [['lexicon.bin',Buffer.concat(data)],['melo-q8.onnx',model],['LICENSE.txt',license]]){
  const path=join(dest,name);
  if(existsSync(path))assert.equal(sha(readFileSync(path)),sha(content),'Refusing to replace different asset '+name);
  else writeFileSync(path,content,{flag:'wx'});
  console.log(name,content.length,sha(content));
}
