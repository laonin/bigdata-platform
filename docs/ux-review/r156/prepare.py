import os
from pathlib import Path
base=Path(os.environ['R'])/'docs/ux-review'
E=Path(os.environ['E'])
here=Path('lab')
def read(p):return p.read_text(encoding='utf-8')
def write(p,t):p.write_text(t,encoding='utf-8')
f=base/'lab-hbase44'
for p in f.glob('*.java'):
    text=read(p)
    if p.name=='Explorer44.java':
        text=text.replace('    public static void main',read(E/'hbase.inc')+'\n    public static void main').replace('regression(service,sql);','regression(service,sql);\n                acceptance(fixture,sql,service,factory);')
    write(here/p.name,text)
text='set -eu\n'+read(f/'run.sh').split("<<'LAB'\n",1)[1].rsplit('\nLAB',1)[0]
text=text.replace('-Xmx896m','-Xmx640m').replace('jar44 org/apache/kafka kafka-clients 3.7.0','jar44 org/apache/kafka kafka-clients 3.8.0\njar44 com/github/ben-manes/caffeine caffeine 3.1.8\njar44 org/springframework spring-jdbc 6.1.14')
text=text.replace('sources=(\n','sources=(\n "$R"/flink-dynamic-runtime/src/main/java/com/bdp/flink/{control/StorageIdentity,lookup/HBaseConnectionPool,lookup/HBaseLookupProvider,sink/HBaseFeatureSink}.java\n')
text=text.replace('mkdir -p deps/com/bdp/explorer/cluster','mkdir -p deps/com/bdp/explorer/cluster\nfor mod in platform-common platform-cluster platform-datasource platform-feature-center; do cp -r "$R/$mod/target/classes/com/bdp/"* deps/com/bdp/; done')
text=text.replace("python3 -I -B - <<'PY'", "jar44 com/h2database h2 2.2.224\npython3 -I -B - <<'PY'")
text=text.replace('cp44="$cp44:$f"','cp "$f" "$PWD/deps/$2-$3.jar"\n  cp44="$cp44:$PWD/deps/$2-$3.jar"')
write(here/'run.sh',text)
write(Path('execute.sh'),text)
