// Model revision 220fccc064f49a904d0db9500e4d7e50a9da2490. No network access here.
import {readFileSync,writeFileSync,mkdirSync,existsSync} from 'node:fs'
import {join} from 'node:path'
import {fileURLToPath} from 'node:url'
import {createHash} from 'node:crypto'
import assert from 'node:assert/strict'
const repo=fileURLToPath(new URL('../',import.meta.url))
const source=join(repo,'.local/v040/zipformer')
const dest=join(repo,'app/src/main/assets/zipformer')
const sha=bytes=>createHash('sha256').update(bytes).digest('hex')
const assets={
  "model.int8.onnx": "32e5f17cc9a77d480f8d94bda97b7cc7a40965b6651b35385813f561a74129c8",
  "tokens.txt": "6fed8c6c248516f38e7faa19404b57413e8ce259f1cbc1fa4aebc86eac32fdfd",
  "LICENSE.txt": "cfc7749b96f63bd31c3c42b5c471bf756814053e847c10f3eb003417bc523d30"
}
mkdirSync(dest,{recursive:true})
for(const [name,pin] of Object.entries(assets)){
  const content=readFileSync(join(source,name))
  assert.equal(sha(content),pin,name)
  const path=join(dest,name)
  if(existsSync(path))assert.equal(sha(readFileSync(path)),pin,'Different file: '+name)
  else writeFileSync(path,content,{flag:'wx'})
  console.log(name,content.length,pin)
}
