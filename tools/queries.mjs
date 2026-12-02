// Read-only queries: get_value, get_value_timestamp, and a node_not_found error.
import fs from 'node:fs';
const [url, outDir] = process.argv.slice(2);
const vid = {commandClass:113, endpoint:0, property:'Water Alarm', propertyKey:'Sensor status'};
const q = [
  ['get_value', {command:'node.get_value', nodeId:22, valueId:vid}],
  ['get_value_timestamp', {command:'node.get_value_timestamp', nodeId:22, valueId:vid}],
  ['error_node_not_found', {command:'node.get_value', nodeId:999, valueId:vid}],
];
const ws = new WebSocket(url); const out = {};
ws.onmessage = (m) => {
  const d = JSON.parse(m.data);
  if (d.type === 'version') ws.send(JSON.stringify({messageId:'schema',command:'set_api_schema',schemaVersion:44}));
  else if (d.messageId === 'schema') q.forEach(([id, c]) => ws.send(JSON.stringify({messageId:id, ...c})));
  else if (d.type === 'result') { out[d.messageId] = d; fs.writeFileSync(`${outDir}/${d.messageId}.json`, JSON.stringify(d, null, 2));
    if (Object.keys(out).length === q.length) { console.log(JSON.stringify(out)); ws.close(); process.exit(0); } }
};
setTimeout(() => { console.log('timeout', JSON.stringify(out)); process.exit(1); }, 15000);
