// Sends one node.set_value and records the raw reply plus the node's events for a few seconds.
// WRITES TO A DEVICE: run only with the network owner's approval.
//   node tools/set_value_capture.mjs ws://host:3000 <nodeId> '<valueId json>' '<value json>' <out.json>
import fs from 'node:fs';
const [url, nodeId, valueId, value, out] = process.argv.slice(2);
const ws = new WebSocket(url); const log = { request: null, reply: null, events: [] };
ws.onmessage = (m) => {
  const d = JSON.parse(m.data);
  if (d.type === 'version') ws.send(JSON.stringify({messageId:'s',command:'set_api_schema',schemaVersion:44}));
  else if (d.messageId === 's') ws.send(JSON.stringify({messageId:'l',command:'start_listening'}));
  else if (d.messageId === 'l') {
    log.request = {messageId:'set',command:'node.set_value',nodeId:Number(nodeId),valueId:JSON.parse(valueId),value:JSON.parse(value)};
    ws.send(JSON.stringify(log.request));
  } else if (d.messageId === 'set') log.reply = d;
  else if (d.type === 'event' && d.event.nodeId === Number(nodeId)) log.events.push(d.event);
};
setTimeout(() => { fs.writeFileSync(out, JSON.stringify(log, null, 2)); console.log(JSON.stringify(log.reply), '|', log.events.map(e => e.event + (e.args?.propertyName ? ' ' + e.args.propertyName + '=' + JSON.stringify(e.args.newValue) : '')).join(', ')); ws.close(); process.exit(0); }, 4000);
