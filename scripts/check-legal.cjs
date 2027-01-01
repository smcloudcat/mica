const fs=require('node:fs');const path=require('node:path');const project=path.resolve(__dirname,'..');const build=path.join(project,'resources','licenses');fs.mkdirSync(build,{recursive:true});
const manifestPath=name=>name==='csv-parse'?path.join(project,'node_modules/csv-parse/package.json'):require.resolve(`${name}/package.json`,{paths:[project]});
for(const [name,expected]of Object.entries({electron:'MIT','electron-builder':'MIT','csv-parse':'MIT','js-yaml':'MIT',react:'MIT','react-dom':'MIT','lucide-react':'ISC',typescript:'Apache-2.0',vite:'MIT'})){try{const file=manifestPath(name);const manifest=JSON.parse(fs.readFileSync(file,'utf8'));if(manifest.license!==expected)throw new Error(`expected ${expected}, got ${manifest.license}`);process.stdout.write(`VERIFIED ${name}@${manifest.version} ${manifest.license}\n`)}catch(error){process.stderr.write(`ERROR ${name}: ${error.message}\n`);process.exitCode=1}}
for(const name of ['LICENSE','LICENSES.chromium.html','version']){const source=path.join(project,'node_modules/electron/dist',name);if(fs.existsSync(source)){fs.copyFileSync(source,path.join(build,name));process.stdout.write(`COPIED ${name}\n`)}else{process.stdout.write(`PENDING Windows build to provide Chromium notice: ${name}\n`)}}
for(const name of ['react','react-dom','lucide-react','js-yaml','csv-parse']){try{const file=manifestPath(name);const dir=path.dirname(file);for(const candidate of ['LICENSE','LICENSE.md','LICENSE.txt'])if(fs.existsSync(path.join(dir,candidate))){fs.copyFileSync(path.join(dir,candidate),path.join(build,`${name}-${candidate.replaceAll('.','-')}`));break}}catch{}}
const qrDir=path.join(project,'node_modules','qrcode.react');
const qr=JSON.parse(fs.readFileSync(path.join(qrDir,'package.json'),'utf8'));
const qrNotice=fs.readFileSync(path.join(project,'THIRD_PARTY_NOTICES.md'),'utf8');
if(qr.license!=='ISC'||qr.version!==require('../package.json').dependencies['qrcode.react']||
   !qrNotice.replaceAll('\r\n','\n').includes(fs.readFileSync(path.join(qrDir,'LICENSE'),'utf8').replaceAll('\r\n','\n').trim())||
   !qrNotice.includes('Copyright (c) Project Nayuki.')) throw Error('QR dependency or notice mismatch');
console.log(`VERIFIED qrcode.react@${qr.version} ISC / QR Code Generator MIT`);
if(process.exitCode)process.exit(process.exitCode);
