"""From repository root, run with Python 3 -I -B -S on Windows. Only the named MockMvc suite."""
from pathlib import Path
import subprocess as sp,sys,time,os,re,socket,uuid,xml.etree.ElementTree as ET
src=Path.cwd()
assert __debug__ and (src/'platform-server/src/test/java/com/bdp/server/AiCandidateR136IT.java').is_file()
jdk,mv,cache=map(Path,sys.argv[1:4])
methods=['AiCandidateR136IT']+sys.argv[4:]
work=src/'target'/('qa'+uuid.uuid4().hex[:6])
gate=work/'gate'
for p in [gate,work/'home',work/'tmp',work/'classes',work/'m2']:p.mkdir(parents=True)
env={k:os.environ[k] for k in ['SystemRoot','WINDIR','COMSPEC','SystemDrive'] if k in os.environ}
env.update({'PATH':str(jdk/'bin')+';'+str(Path(sys.executable).parent)+r';C:\Windows\System32;C:\Windows','PATHEXT':'.COM;.EXE;.BAT;.CMD','JAVA_HOME':str(jdk),'QA_GATE':str(gate),
            'TEMP':str(work/'tmp'),'TMP':str(work/'tmp'),'PYTHONDONTWRITEBYTECODE':'1','PYTHONNOUSERSITE':'1','BDP_PYTHON_EXECUTABLE':sys.executable,'OMP_NUM_THREADS':'1','SERVER_ADDRESS':'127.0.0.1','SERVER_PORT':'0',
            'SPRING_CONFIG_LOCATION':'optional:classpath:/','SPRING_DATASOURCE_URL':'jdbc:h2:mem:r136_'+uuid.uuid4().hex+';MODE=MySQL;DATABASE_TO_LOWER=TRUE;DB_CLOSE_DELAY=-1',
            'SPRING_DATASOURCE_USERNAME':'sa','SPRING_DATASOURCE_PASSWORD':'','SPRING_DATASOURCE_DRIVERCLASSNAME':'org.h2.Driver',
            'BDP_SCHEDULER_ENABLED':'false','BDP_OPS_BACKGROUNDPROBE_ENABLED':'false','BDP_SEED_COMPONENTS_ENABLED':'false'})
for k in ['USERPROFILE','HOME','APPDATA','LOCALAPPDATA']:env[k]=str(work/'home')
(work/'settings.xml').write_text('<settings><offline>true</offline></settings>')
alias=socket.gethostname()
assert re.fullmatch(r'[\w.\-]+',alias)
(work/'hosts').write_text('127.0.0.1 localhost '+alias+'\n')
opts=dict(cwd=src,env=env,stdout=sp.PIPE,stderr=sp.STDOUT,creationflags=sp.BELOW_NORMAL_PRIORITY_CLASS)
(work/'LocalFence.java').write_text("""
import java.io.*;
import java.security.Permission;
@SuppressWarnings("removal")
public class LocalFence extends SecurityManager {
    final File gate=new File(System.getenv("QA_GATE"));
    public void checkPermission(Permission ignored) {}
    public void checkPermission(Permission ignored,Object context) {}
    public void checkRead(String path) {
        if(new File(path).getName().equalsIgnoreCase(".env")) throw new SecurityException();
    }
    private void reject() {
        try { File.createTempFile("blocked-", ".tmp", gate); } catch (IOException ex) {throw new AssertionError(ex);}
        throw new SecurityException("No network in MockMvc");
    }
    public void checkConnect(String host,int port){if(port!=-1)reject();}
    public void checkConnect(String host,int port,Object context){checkConnect(host,port);}
    public void checkListen(int port){reject();}
    public void checkAccept(String host,int port){reject();}
    public void checkMulticast(java.net.InetAddress addr){reject();}
    public static void main(String[] args) {
        if (!(System.getSecurityManager() instanceof LocalFence)) throw new AssertionError();
        try {System.getSecurityManager().checkConnect("localhost",1); throw new AssertionError();}
        catch(SecurityException expected){}
    }
}
""")
assert sp.run([jdk/'bin/javac.exe','-J-XX:ActiveProcessorCount=2','-d',work/'classes',work/'LocalFence.java'],**opts).returncode==0
env['JAVA_TOOL_OPTIONS']=' '.join(['-Xbootclasspath/a:'+str(work/'classes'),'-Djava.security.manager=LocalFence','-Duser.home='+str(work/'home'),'-Djava.io.tmpdir='+str(work/'tmp'),'-Djava.net.preferIPv4Stack=true','-Djdk.net.hosts.file='+str(work/'hosts'),'-XX:ActiveProcessorCount=2','-Xmx850m','-XX:+UseSerialGC','-XX:TieredStopAtLevel=1','-Dfile.encoding=UTF-8','-Djava.awt.headless=true','-XX:-UsePerfData'])
assert sp.run([jdk/'bin/java.exe','LocalFence'],**opts).returncode==0
assert len(list(gate.glob('blocked-*')))==1
print('fence self-check OK; work',work.name,flush=True)
args=[jdk/'bin/java.exe','-classpath',next((mv/'boot').glob('plexus-classworlds-*.jar')),'-Dclassworlds.conf='+str(mv/'bin/m2.conf'),'-Dmaven.home='+str(mv),'-Dmaven.multiModuleProjectDirectory='+str(src),'org.codehaus.plexus.classworlds.launcher.Launcher','-B','-o','-ntp','-gs',work/'settings.xml','-s',work/'settings.xml','-Dmaven.repo.local='+str(work/'m2'),'-Dmaven.repo.local.tail='+str(cache),'-Dmaven.repo.local.tail.ignoreAvailability=true','-pl','platform-server','-am','-DforkCount=1','-DreuseForks=false','-Dsurefire.failIfNoSpecifiedTests=false','-Dtest='+','.join(methods),'test']
start=time.monotonic()
# Exercise only the MockMvc methods from the random-port security suite.
# Use a separate temporary class, leaving the real suite and its assertions intact.
auth=src/'platform-server/src/test/java/com/bdp/server/R136AuthMockIT.java'
use_auth=any(m.startswith('R136AuthMockIT#') for m in methods)
if use_auth:
    original=auth.with_name('PlatformSecurityRbacAndWorkloadIntegrationTest.java').read_text(encoding='utf-8')
    adapter=original.replace('PlatformSecurityRbacAndWorkloadIntegrationTest','R136AuthMockIT').replace(
        'SpringBootTest.WebEnvironment.RANDOM_PORT','SpringBootTest.WebEnvironment.MOCK').replace('@LocalServerPort int port;', 'int port;')
    with auth.open('x',encoding='utf-8') as out:out.write(adapter)
try:
    run=sp.run(args,**opts)
finally:
    if use_auth:auth.unlink()
denied=len(list(gate.glob('blocked-*')))-1
print('Maven',run.returncode,'seconds',round(time.monotonic()-start,1),'blocked connections/listens',denied)
assert not denied
xml=src/'platform-server/target/surefire-reports/TEST-com.bdp.server.AiCandidateR136IT.xml'
if not xml.exists() or xml.stat().st_mtime < (work/'settings.xml').stat().st_mtime:
    for line in run.stdout.decode('utf-8','replace').splitlines():
        if '[ERROR]' in line and ('.java:' in line or 'Tests run:' in line or 'Failures:' in line): print(line[:220])
    sys.exit('No new test results')
root=ET.parse(xml).getroot()
for case in root.findall('testcase'):
    issue=next((t for t in case if t.tag in ('failure','error','skipped')),None)
    print(case.get('name'),issue.tag if issue is not None else 'PASS')
    if issue is not None:
        print(issue.get('type'),re.findall(r'AiCandidateR136IT\.java:(\d+)',issue.text or ''))
    for m in re.findall(r'R136 [^\r\n]+',case.findtext('system-out') or ''):print(m[:180])
print({k:root.get(k) for k in ['tests','failures','errors','skipped']})
for path in src.glob('platform-*/target/surefire-reports/TEST-*.xml'):
    if path.stat().st_mtime >= (work/'settings.xml').stat().st_mtime and path!=xml:
        suite=ET.parse(path).getroot()
        print(path.stem,{k:suite.get(k) for k in ['tests','failures','errors','skipped']})
        for case in suite.findall('testcase'):
            if case.find('error') is not None or case.find('failure') is not None:print('FAILED',case.get('name'))
sys.exit(run.returncode)
