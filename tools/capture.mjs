// Read-only fixture capture: version, set_api_schema, start_listening, then logs every event for DURATION seconds.
import fs from 'node:fs';
const [url, outDir, dur] = process.argv.slice(2);
const ws = new WebSocket(url);
const ev = fs.createWriteStream(`${outDir}/events.jsonl`);
ws.onmessage = (m) => {
  const d = JSON.parse(m.data);
  if (d.type === 'version') { fs.writeFileSync(`${outDir}/version.json`, JSON.stringify(d, null, 2)); ws.send(JSON.stringify({messageId:'schema',command:'set_api_schema',schemaVersion:44})); }
  else if (d.messageId === 'schema') { fs.writeFileSync(`${outDir}/set_api_schema.json`, JSON.stringify(d, null, 2)); ws.send(JSON.stringify({messageId:'listen',command:'start_listening'})); }
  else if (d.messageId === 'listen') { fs.writeFileSync(`${outDir}/start_listening.json`, JSON.stringify(d, null, 2)); console.log('state captured'); }
  else { ev.write(JSON.stringify({at:new Date().toISOString(), ...d})+'\n'); }
};
ws.onclose = () => { console.log('closed'); process.exit(0); };
setTimeout(() => { ev.end(); ws.close(); }, Number(dur) * 1000);
