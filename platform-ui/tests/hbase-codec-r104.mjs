import assert from 'node:assert/strict';
import {execFileSync} from 'node:child_process';
import {mkdirSync,mkdtempSync} from 'node:fs';
import {join,delimiter} from 'node:path';
import {fileURLToPath} from 'node:url';
import {binaryKeyHex} from '../src/pages/explorer/hbaseDisplay.ts';

// Only explicit local JDK and jar paths. Do not load Maven settings or application resources.
const jdk=process.argv[2] || process.env.JAVA_HOME || '/opt/jdk-17';
const repo=process.argv[3] || process.env.M2_REPO || '/opt/maven/repo';
const root=fileURLToPath(new URL('../../',import.meta.url));
const tmp=join(root,'target/r104');
mkdirSync(tmp,{recursive:true});
const dir=mkdtempSync(join(tmp,'codec-'));
const jars=[join(repo,'org/apache/hbase/hbase-shaded-client/2.6.2/hbase-shaded-client-2.6.2.jar'),
  join(repo,'org/slf4j/slf4j-api/2.0.16/slf4j-api-2.0.16.jar')].join(delimiter);
const opts={cwd:dir,encoding:'utf8',windowsHide:true,env:{
  SystemRoot:process.env.SystemRoot,TEMP:dir,TMP:dir,PATH:join(jdk,'bin')}};
const src=join(root,'platform-data-explorer/src/main/java/com/bdp/explorer/hbase');
execFileSync(join(jdk,'bin/javac.exe'),['-J-XX:ActiveProcessorCount=2','-proc:none','-encoding','UTF-8',
  '-cp',jars,'-d',dir,join(root,'platform-common/src/main/java/com/bdp/common/exception/BdpException.java'),
  join(src,'HBaseExplorerDtos.java'),join(src,'HBaseCellCodec.java'),join(root,'platform-ui/tests/HBaseCodecR104.java')],opts);
const output=execFileSync(join(jdk,'bin/java.exe'),['-XX:ActiveProcessorCount=2','-Xmx96m',
  '-Dfile.encoding=UTF-8','-Duser.home='+dir,'-cp',dir+delimiter+jars,'HBaseCodecR104'],opts);
const [all,binary,text,empty,truncated]=output.split(/\r?\n/).map(line=>line.split('\t'));
assert.deepEqual(all.slice(0,3),['true','false','256']);
assert.equal(binaryKeyHex(all[3],all[0]==='true'),Array.from({length:256},(_,i)=>
  i.toString(16).padStart(2,'0').toUpperCase()).join(' '));
assert.deepEqual(binary.slice(0,3),['true','false','3']);
assert.equal(binaryKeyHex(binary[3],true),'61 00 FF');
assert.equal(binary[3],text[3]);
assert.equal(text[0],'false');
assert.equal(binaryKeyHex(text[3],text[0]==='true'),undefined);
assert.deepEqual(empty,['false','false','0','']);
assert.deepEqual(truncated.slice(0,3),['true','true','65537']);
assert.equal(binaryKeyHex(truncated[3],true),undefined);
console.log('HBaseCellCodec + display: 256 byte values, same display/different types, empty and truncated cells passed');
