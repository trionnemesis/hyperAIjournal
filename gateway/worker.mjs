import {DurableObject} from 'cloudflare:workers';
import {privateRequest} from './private.mjs';

export class JournalOwner extends DurableObject {
  async fetch(request) {
    return privateRequest(request, this.env, this.ctx.storage.kv);
  }
}

export default {
  async fetch(request,env) {
    if(request.method!=='POST' || !['/pair','/grant','/session','/decision'].includes(new URL(request.url).pathname))
      return new Response(null,{status:404,headers:{'Cache-Control':'no-store'}});
    try{
      return await env.OWNER.getByName('single-owner').fetch(request);
    }catch{
      return Response.json({},{status:503,headers:{'Cache-Control':'no-store'}});
    }
  }
};
