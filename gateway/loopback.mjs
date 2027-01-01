// One local exchange for LoopbackActivity. No API key, no external host.
import {makeGateway} from './server.mjs';
const server = makeGateway({apiKey:'LOCAL_TEST_ONLY',code:'00000000',
  upstream: async(_url,req)=>{
    const offer=JSON.parse(req.body);
    console.log('Received synthetic SDP request via USB.');
    return Response.json({session:{id:'fixture'},transport:offer.transport},{status:201});
  }
});
server.on('paired',()=>server.close());
server.listen(47521,'127.0.0.1',()=>{
  console.log('USB loopback ready');
  setTimeout(()=>server.close(),60000).unref();
});
