#!/bin/bash
set -euo pipefail
[[ $UID != 0 && $$ == 1 && $PWD == "$ROOT"/run.* && $HOME == "$PWD" ]]
mount --bind "$PWD/tmp" /tmp
mount -t tmpfs -o nodev,nosuid,noexec,mode=700,size=48m tmpfs "$PWD/keys"
ip link set lo up
exec setpriv --no-new-privs --inh-caps=-all --ambient-caps=-all --bounding-set=-all bash -euo pipefail <<'INSIDE'
[[ $$ == 1 && $(ip -o link | wc -l) == 1 && -z $(ip route show default) ]]
grep -q '^CapEff:.*0000000000000000$' /proc/self/status
ip -br addr
grep Cpus_allowed_list /proc/self/status
date -u
export TMPDIR=/tmp PIP_CONFIG_FILE=/dev/null PIP_NO_INDEX=1 PIP_DISABLE_PIP_VERSION_CHECK=1
export PYTHONDONTWRITEBYTECODE=1 COLUMNS=120 LINES=40
# Build only from verified local distributions. No pip downloads or user config.
pip3 wheel --no-build-isolation --no-cache-dir --no-deps --require-hashes --no-index \
    -q --find-links "$ROOT" -r "$L/deps.txt" --wheel-dir wheels
python3 -m venv --without-pip venv
pip3 --python venv/bin/python install --no-index --no-cache-dir --no-deps -q wheels/*.whl
pip3 --python venv/bin/python check
tar xzf "$ROOT/apache-hive-4.2.1-bin.tar.gz" apache-hive-4.2.1-bin/{lib,scripts}
tar xzf "$ROOT/hadoop-3.4.1.tar.gz" hadoop-3.4.1/bin hadoop-3.4.1/share/hadoop/{common,hdfs,mapreduce,yarn}
tar xzf "$ROOT/apache-tez-0.10.5-bin.tar.gz"
tar xzf "$ROOT/jdk.tar.gz"
export JAVA_HOME="$PWD/jdk-21.0.13.1+2" HADOOP_HOME="$PWD/hadoop-3.4.1"
export HIVE_HOME="$PWD/apache-hive-4.2.1-bin" TEZ_HOME="$PWD/apache-tez-0.10.5-bin"
export PATH="$JAVA_HOME/bin:/usr/bin:/bin" TMPDIR=/tmp HIVE_CONF_DIR="$PWD/keys"
java -XX:ActiveProcessorCount=2 -Xmx96m -version
h="$HADOOP_HOME/share/hadoop"
export CP="$PWD/keys:$PWD/classes:$HIVE_HOME/lib/*:$h/common/*:$h/common/lib/*:$h/hdfs/*:$h/hdfs/lib/*:$h/mapreduce/*:$h/yarn/*:$h/yarn/lib/*:$TEZ_HOME/*:$TEZ_HOME/lib/*"
javac -J-XX:ActiveProcessorCount=2 -J-Xmx192m -proc:none -cp "$CP" -d classes "$L/Account71.java"
echo "127.0.0.1 localhost $(hostname)" > keys/hosts
cd keys
for ca in hs2-ca worker-ca; do
    openssl req -x509 -newkey rsa:2048 -nodes -days 1 -subj "/CN=$ca-71" \
        -addext basicConstraints=critical,CA:TRUE -keyout "$ca.key" -out "$ca.crt" 2>/dev/null
done
for peer in hs2 worker client; do
    ca=worker-ca
    if [[ $peer == hs2 ]]; then ca=hs2-ca; fi
    if [[ $peer == client ]]; then
        echo extendedKeyUsage=clientAuth > ext
    else
        printf 'extendedKeyUsage=serverAuth\nsubjectAltName=IP:127.0.0.1,DNS:localhost\n' > ext
    fi
    echo basicConstraints=critical,CA:FALSE >> ext
    openssl req -newkey rsa:2048 -nodes -subj "/CN=$peer-71" \
        -keyout "$peer.key" -out "$peer.csr" 2>/dev/null
    openssl x509 -req -days 1 -in "$peer.csr" -CA "$ca.crt" -CAkey "$ca.key" \
        -CAcreateserial -extfile ext -out "$peer.crt"
done
cd ..
"$PWD/venv/bin/python" -I -B -u "$L/verify.py" &
client=$!
peak=0
while kill -0 "$client" 2>/dev/null; do
    rss=$(ps -e -o rss= | awk '{s+=$1} END{print s}')
    if ((rss > peak)); then peak=$rss; fi
    if ((peak > 2306867)); then echo "RSS guard $peak KiB"; exit 1; fi
    ss -H -ltn | awk '$4 !~ /^127[.]0[.]0[.]1:(19371|18471)$/ {exit 1}'
    sleep .35
done
wait "$client"
echo "Peak sampled namespace RSS $peak KiB"
[[ -z $(ss -H -ltn) && -z $(find state -name 'attempt-*' -print -quit) ]]
echo "No TCP listener or attempt directory"
date -u
INSIDE
