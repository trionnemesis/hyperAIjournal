import {test} from 'node:test';
import assert from 'node:assert/strict';
import {gatewayDecision,createDecisionTurn, routeFor, scenarios} from './decision-pilot.mjs';

const phrase='上週的跑步距離有什麼變化？';
const turn={mode:'approvedText',session:'test',turn:1,revision:1,text:phrase,foreground:true};
const types=['listen','recall','draft','clarify','none'];
function reply(choice='recall',confidence=.96){
  return {model:'gpt-6-luna',answers:[{type:'choice',name:'intent',choice,confidence,
    probabilities:types.map(value=>({value,probability:value===choice?confidence:(1-confidence)/4}))}]};
}
const make=(run,ms=100)=>createDecisionTurn(run,ms);
test('SYS-01 no authority in local, raw, empty or hidden turns',async()=>{
  let sent=0;
  for(const o of [{mode:'local'},{mode:'live'},{foreground:false},{text:' '},{text:'私'.repeat(241)},{turn:0},{text:'a\nb'}]){
    const p=make(()=>{sent++});
    assert.equal(p.approve({...turn,...o}),false);
    assert.equal(await p.suggest(turn),'none');
  }
  assert.equal(sent,0);
});
test('SYS-01 no approval, changed text, scope, session, revision or background invalidates consent',async()=>{
  let calls=0;
  for(const override of [{mode:'live'},{session:'other'},{turn:2},{revision:2},{text:phrase+'a'},{foreground:false}]){
    const d=make(()=>{calls++});
    assert.equal(await d.suggest(turn),'none');
    assert.ok(d.approve(turn));
    assert.equal(await d.suggest({...turn,...override}),'none');
    assert.equal(await d.suggest(turn),'none');
  }
  assert.equal(calls,0);
});
test('SYS-02 only one permitted sentence, fixed destination and 5 UI suggestions',async()=>{
  let r;
  const d=make(async (url,body)=>{r={url,body};return reply()});
  const sensitive={...turn,notes:'forbidden',path:'hidden',audio:'blocked'};
  assert.ok(d.approve(sensitive));
  assert.deepEqual(await Promise.all([d.suggest(sensitive),d.suggest(sensitive)]),['recall','none']);
  assert.equal(r.url,'https://api.openai.com/v1/decisions');
  assert.deepEqual(Object.keys(r.body).sort(),['input','model','questions']);
  assert.equal(r.body.model,'gpt-6-luna');
  assert.deepEqual(r.body.input,[{role:'user',content:[{type:'input_text',text:phrase}]}]);
  assert.equal(r.body.questions.length,1);
  assert.equal(r.body.questions[0].type,'choice');
  assert.equal(r.body.questions[0].name,'intent');
  assert.deepEqual(r.body.questions[0].choices.map(c=>c.value),types);
  assert.ok(r.body.questions[0].choices.every(c=>c.description.length>5));
  assert.doesNotMatch(JSON.stringify(r),/forbidden|hidden|blocked/);
});
test('SYS-02 fixed labelled cases test dispatch only, no accuracy claim',async()=>{
  assert.equal(scenarios.length,12);
  for(const [text,expected] of scenarios){
    const d=make(async()=>reply(expected));
    const q={...turn,text};
    assert.ok(d.approve(q));
    assert.equal(await d.suggest(q),expected);
  }
});
test('SYS-03 refusal, ambiguous or malformed answer cannot select a tool',()=>{
  const good=reply();
  const a=good.answers[0];
  for(const body of [null,{},reply('upload'),reply('recall',.7),reply('recall',NaN),reply('recall',2),
    {answers:[a,a]}, {...good,model:'other'},...[
      {type:'refusal'},{name:'other'},{choice:'listen'},{probabilities:[]},{confidence:1.2},
      {probabilities:[...a.probabilities,a.probabilities[0]]},
      {probabilities:types.map(value=>({value,probability:0.5}))}
    ].map(change=>({...good,answers:[{...a,...change}]}))])assert.equal(routeFor(body),'clarify');
});
test('SYS-03 timeout, cancel, replacement and failures never retry',async()=>{
  for(const kind of ['timeout','cancel','replace','fail']){
    let calls=0;
    const d=make(async(_url,_body,signal)=>{
      calls++;
      if(kind==='fail')throw new Error('untrusted');
      await new Promise(resolve=>signal.addEventListener('abort',resolve,{once:true}));
      return reply();
    },15);
    d.approve(turn);
    const pending=d.suggest(turn);
    if(kind==='cancel')d.cancel();
    if(kind==='replace')d.approve({...turn,revision:2});
    assert.ok(['none','clarify'].includes(await pending));
    assert.equal(await d.suggest(turn),'none');
    assert.equal(calls,1);
  }
});

test('SYS-01 one-use consent expires after 30 seconds',async()=>{
  let now=0,calls=0;
  const d=createDecisionTurn(()=>{calls++},100,()=>now);
  d.approve(turn);now=30000;
  assert.equal(await d.suggest(turn),'none');
  assert.equal(calls,0);
});
test('SYS-03 uncooperative transport times out even when it ignores abort',async()=>{
  const d=make(()=>new Promise(()=>{}),12);
  d.approve(turn);
  assert.equal(await d.suggest(turn),'none');
});
import {evaluateFixed} from './evaluate-decisions.mjs';
test('SYS-02 fixed-only adapter validates destination, bounds attempts and excludes payloads from report',async()=>{
  const reqs=[];
  const output=await evaluateFixed('sk-'+'x'.repeat(20),async (url,r)=>{
    reqs.push([url,r.redirect,JSON.parse(r.body).input[0].content[0].text]);
    return Response.json(reply(scenarios[reqs.length-1][1]));
  });
  assert.equal(output.calls,12);
  assert.equal(output.status,'complete');
  assert.equal(output.results.length,12);
  assert.ok(output.results.every(x=>x.suggestion===x.expected));
  assert.deepEqual(reqs,scenarios.map(([s])=>['https://api.openai.com/v1/decisions','error',s]));
  assert.doesNotMatch(JSON.stringify(output),/sk-|上週/);
});
test('SYS-03 no credentials, HTTP errors, bad JSON, excess or refusal stop the run',async()=>{
  let attempts=0;
  assert.equal((await evaluateFixed(undefined,()=>{attempts++})).calls,0);
  for(const r of [new Response('',{status:403}),new Response('',{status:429}),Response.json({}),new Response('x'),new Response('x'.repeat(33000)),Response.json({answers:[{type:'refusal'}]})]){
    const out=await evaluateFixed('sk-'+'x'.repeat(20),async()=>{attempts++;return r});
    assert.equal(out.calls,1);
    assert.notEqual(out.status,'complete');
  }
  assert.equal(attempts,6);
});

test('SYS-03 ignore in-place changes during flight, even if caller forgets cancellation',async()=>{
  for(const delta of [{text:'改口，請取消'},{revision:2},{foreground:false},{session:'new'}]){
    const q={...turn};
    const d=make(async()=>{Object.assign(q,delta);return reply()});
    d.approve(q);
    assert.equal(await d.suggest(q),'none');
  }
});
test('SYS-03 whole decision deadline is enforced even when the event loop was blocked',async()=>{
  let now=1;
  const d=createDecisionTurn(async()=>{now+=1501;return reply()},1500,()=>now);
  d.approve(turn);
  assert.equal(await d.suggest(turn),'none');
});

import {diagnose} from './decision-pilot.mjs';
test('anonymous reasons separate confidence, mass, refusal, malformed values',()=>{
  const low=reply('recall',.7);
  assert.equal(diagnose(low),'low_confidence');
  low.answers[0].confidence=.95;
  assert.equal(diagnose(low),'low_probability');
  low.answers[0].probabilities[1].probability=0;
  assert.equal(diagnose(low),'bad_distribution');
  assert.equal(diagnose({answers:[{type:'refusal'}]}),'refusal');
  assert.equal(diagnose(reply('recall',.8)),'accepted');
  assert.equal(diagnose({model:'private'}),'bad_model');
});
test('fixed corpus separates abstention from accuracy without retrying',async()=>{
  const out=await evaluateFixed('sk-'+'x'.repeat(20),async()=>Response.json(reply('recall',.4)));
  assert.equal(out.calls,12);
  assert.equal(out.results.length,0);
  assert.equal(out.counts.low_confidence,12);
});

test('1.7 freezes one outcome, including timeout with a frozen platform clock and untrusted replies',async()=>{
  for(const [diagnostic,handler] of [
    ['timeout',()=>new Promise(()=>{})],
    ['bad_json',()=>new Response('x'.repeat(131073))],
    ['http_403',()=>new Response('sensitive',{status:403})],
    ['bad_distribution',()=>{const data=reply();data.answers[0].probabilities=[];return Response.json(data)}],
    ['accepted',()=>Response.json(reply('recall'))]
  ]){
    let count=0;
    const d=gatewayDecision(()=>{count++;return handler()},diagnostic==='timeout'?8:1000,()=>0);
    assert.ok(d.approve(turn));
    assert.deepEqual(await d.suggest(turn,()=>true),{
      intent:diagnostic==='timeout'?'none':diagnostic==='accepted'?'recall':'clarify',diagnostic
    });
    assert.deepEqual(await d.suggest(turn,()=>true),{intent:'none',diagnostic:'cancelled'});
    assert.equal(count,1);
  }
});
