import {evaluateFixed} from './evaluate-decisions.mjs';
if(process.argv[2]==='--fixed-only' && !process.stdin.isTTY){
  const parts=[];
  let n=0;
  for await(const part of process.stdin){
    if((n+=part.length)>2048)process.exit(1);
    parts.push(part);
  }
  const bytes=Buffer.concat(parts);
  parts.forEach(x=>x.fill(0));
  try{
    const run=evaluateFixed(bytes.toString('utf8').trim(),fetch);
    bytes.fill(0);
    const result=await run;
    const correct=result.results.filter(x=>x.expected===x.suggestion).length;
    console.log([result.status,result.calls,correct,result.results.length,
      result.counts?.low_confidence??0,result.counts?.low_probability??0].join(' '));
  }catch{console.log('failed 0 0 0 0 0')}
}
