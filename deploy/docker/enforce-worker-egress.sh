#!/bin/sh
# ==============================================================================
# BDP Isolated Worker Host Firewall Enforcement (deploy/docker/enforce-worker-egress.sh)
#
# Enforces OpenSpec v2.6 R3 dual-chain Netfilter default-deny egress policy
# matching ONLY the isolated worker static IP (-s 172.28.240.10/32):
#   1. DOCKER-USER (FORWARD chain):
#      - ACCEPT ESTABLISHED,RELATED responses to bdp-server (-d 172.28.240.2/32)
#      - Explicit DROP to cloud IMDS (-d 169.254.169.254/32)
#      - ACCEPT explicit DNS resolvers (udp/tcp --dport 53) from BDP_WORKER_DNS_IPS
#      - ACCEPT explicit offline storage cidr:proto:port entries from BDP_OFFLINE_STORAGE_CIDRS
#      - Default DROP all remaining forwarded traffic from -s 172.28.240.10/32
#   2. Host INPUT chain (closes the host-local-port gap bypassed by DOCKER-USER):
#      - Only when BDP_HOST_OFFLINE_STORAGE_PORTS is explicitly non-empty:
#        ACCEPT ESTABLISHED,RELATED and ACCEPT only those explicit TCP ports
#      - Default DROP all host-bound packets from -s 172.28.240.10/32
#
# NOTE: Rules match ONLY the single worker host address; they NEVER restrict
# bdp-server's dispatch address or the shared /24 bridge prefix.
#
# Usage:
#   sudo BDP_OFFLINE_STORAGE_CIDRS="10.20.30.10/32:tcp:9030,10.20.30.10/32:tcp:8030" \
#        BDP_WORKER_DNS_IPS="10.0.0.2/32" \
#        ./enforce-worker-egress.sh --apply
#   sudo ./enforce-worker-egress.sh --verify
#   sudo ./enforce-worker-egress.sh --cleanup
# ==============================================================================
set -eu

IPTABLES_BIN="${IPTABLES_BIN:-iptables}"
RULE_TAG="bdp-worker-egress"

usage() {
    cat <<'EOF'
Usage: enforce-worker-egress.sh [--apply | --cleanup | --remove | --verify | --help]

Environment Variables (for --apply):
  BDP_OFFLINE_STORAGE_CIDRS      Required comma-separated cidr:proto:port entries
                                 (e.g. "10.20.30.10/32:tcp:9030,10.20.30.11/32:tcp:8040,10.20.40.0/24:tcp:2181")
  BDP_WORKER_DNS_IPS             Optional comma-separated DNS resolver CIDRs/IPs
                                 (e.g. "10.0.0.2/32,10.0.0.3/32")
  BDP_HOST_OFFLINE_STORAGE_PORTS Optional comma-separated host-local TCP ports ONLY when
                                 authorized offline storage runs directly on the Docker host
                                 (empty by default -> ALL host local ports are DROPPED)
EOF
}

set -f
WORKER_IP=172.28.240.10/32
export LC_ALL=C

fail() {
    echo "[ERROR] $*" >&2
    exit 1
}

ipt() {
    "$IPTABLES_BIN" "$@"
}

preflight() {
    command -v awk >/dev/null || fail "awk is required"
    command -v "$IPTABLES_BIN" >/dev/null || fail "iptables executable not found"
    case "${BDP_SKIP_ROOT_CHECK:-0}" in
        0)
            [ "$(id -u)" = 0 ] || fail "Root privileges required"
            command -v flock >/dev/null || fail "flock is required"
            # Serialize discovery, staging, activation and retirement across invocations.
            exec 9>/run/bdp-worker-egress.lock
            flock -n 9 || fail "Another firewall update is in progress"
            ;;
        1) [ "$IPTABLES_BIN" != iptables ] || fail "Root check bypass requires a test binary" ;;
        *) fail "Invalid root check option" ;;
    esac
}

validate_config() {
    # Validate the entire input before even querying Netfilter. No partial parses,
    # octal forms, host bits in network prefixes, wildcards or empty list entries.
    awk '
    function port(x) { return x ~ /^[1-9][0-9]*$/ && length(x)<=5 && x+0<=65535 }
    function target(s,   a,b,n,p,i,address) {
        n=split(s,a,"/")
        if (n<1 || n>2 || (n==2 && (a[2] !~ /^[1-9][0-9]*$/ || a[2]+0>32))) return 0
        p=(n==2 ? a[2]+0 : 32)
        if (split(a[1],b,/[.]/)!=4 || a[1]=="0.0.0.0" || a[1]=="169.254.169.254") return 0
        address=0
        for (i=1;i<=4;i++) {
            if (b[i] !~ /^(0|[1-9][0-9]*)$/ || b[i]+0>255) return 0
            address=address*256+b[i]
        }
        return address % (2^(32-p)) == 0
    }
    BEGIN {
        storage=ENVIRON["BDP_OFFLINE_STORAGE_CIDRS"]
        dns=ENVIRON["BDP_WORKER_DNS_IPS"]
        ports=ENVIRON["BDP_HOST_OFFLINE_STORAGE_PORTS"]
        if (storage=="" || (storage dns ports) ~ /[[:space:]]/) exit 1
        n=split(storage,items,",")
        for (i=1;i<=n;i++) {
            if (split(items[i],fields,":")!=3 || !target(fields[1]) ||
                fields[2] !~ /^(tcp|udp)$/ || !port(fields[3])) exit 1
        }
        n=split(dns,items,",")
        for (i=1;i<=n;i++) if (!target(items[i])) exit 1
        n=split(ports,items,",")
        for (i=1;i<=n;i++) if (!port(items[i])) exit 1
    }' || fail "Invalid storage, DNS, IPv4 CIDR, protocol or port list"
}

snapshot_rules() {
    snapshot=$(ipt -S) || fail "Unable to read filter table"
}

require_parents() {
    # Docker must actually route FORWARD through DOCKER-USER. Never manufacture
    # an unreferenced chain and report that it protects the worker.
    printf '%s\n' "$snapshot" | awk '
        $1=="-N" && $2=="DOCKER-USER" { docker=1 }
        $1=="-A" && $2=="FORWARD" && $3=="-j" && $4=="DOCKER-USER" { forward=1 }
        $1=="-P" && $2=="INPUT" { input=1 }
        END { exit !(docker && forward && input) }
    ' || fail "Required Docker FORWARD hook or host INPUT chain missing"
}

# Use whole rule specifications from the pre-update snapshot, never stale line
# numbers. Only worker-tagged rules are owned, including the old inline format.
retire_snapshot() {
    retired=$(printf '%s\n' "$snapshot" | awk -v src="$WORKER_IP" -v tag="$RULE_TAG:" '
        $1=="-A" && ($2=="DOCKER-USER" || $2=="INPUT") && $3=="-s" && $4==src {
            gsub(/"/,"")
            for (i=5;i<NF;i++) if ($i=="--comment" && index($(i+1),tag)==1) {
                $1="-D"; print; break
            }
        }
    ')
    while IFS= read -r rule; do
        [ -n "$rule" ] || continue
        # Globbing is disabled and shell syntax is never evaluated.
        # shellcheck disable=SC2086
        ipt $rule
    done <<EOF
$retired
EOF
    chains=$(printf '%s\n' "$snapshot" | awk -v tag="$RULE_TAG:" -v src="$WORKER_IP" '
        $1=="-A" && $2 ~ /^BDP_WKR_(FWD|IN)_[0-9]+$/ {
            gsub(/"/,"")
            if ($3=="-s" && $4==src && index($0,"--comment " tag)) managed[$2]=1
            else foreign[$2]=1
        }
        END { for (name in managed) if (!foreign[name]) print name }
    ')
    for chain in $chains; do
        drop_detached "$chain"
    done
}

drop_detached() {
    current=$(ipt -S) || return 1
    printf '%s\n' "$current" | awk -v chain="$1" '
        $1=="-A" { for (i=3;i<NF;i++) if (($i=="-j" || $i=="-g") && $(i+1)==chain) exit 1 }
    ' || return 1
    ipt -F "$1" && ipt -X "$1"
}

jump() {
    operation="$1"
    parent="$2"
    child="$3"
    if [ "$operation" = -I ]; then
        set -- -I "$parent" 1
    else
        set -- -D "$parent"
    fi
    ipt "$@" -s "$WORKER_IP" -m comment --comment "$RULE_TAG:dispatch" -j "$child"
}

rollback() {
    rc=$?
    trap - EXIT HUP INT TERM
    set +e
    if [ "$in_live" = 1 ]; then jump -D INPUT "$in_chain" || rc=1; fi
    if [ "$fwd_live" = 1 ]; then jump -D DOCKER-USER "$fwd_chain" || rc=1; fi
    if [ "$in_created" = 1 ]; then drop_detached "$in_chain" || rc=1; fi
    if [ "$fwd_created" = 1 ]; then drop_detached "$fwd_chain" || rc=1; fi
    echo "[ERROR] Worker policy staging failed. Previous rules retained." >&2
    exit "$rc"
}

build_chains() {
    ipt -N "$fwd_chain"
    fwd_created=1
    ipt -N "$in_chain"
    in_created=1
    ipt -A "$fwd_chain" -s "$WORKER_IP" -d 172.28.240.2/32 \
        -m conntrack --ctstate ESTABLISHED,RELATED -m comment --comment "$RULE_TAG:server-dispatch-established" -j ACCEPT
    ipt -A "$fwd_chain" -s "$WORKER_IP" -d 169.254.169.254/32 -m comment --comment "$RULE_TAG:drop-imds" -j DROP

    old_ifs=$IFS
    IFS=,
    for dns in ${BDP_WORKER_DNS_IPS:-}; do
        for protocol in udp tcp; do
            ipt -A "$fwd_chain" -s "$WORKER_IP" -d "$dns" -p "$protocol" --dport 53 \
                -m comment --comment "$RULE_TAG:allow-dns-$protocol" -j ACCEPT
        done
    done
    for entry in $BDP_OFFLINE_STORAGE_CIDRS; do
        destination=${entry%%:*}
        rest=${entry#*:}
        ipt -A "$fwd_chain" -s "$WORKER_IP" -d "$destination" -p "${rest%:*}" --dport "${rest#*:}" \
            -m comment --comment "$RULE_TAG:allow-offline-storage" -j ACCEPT
    done
    ipt -A "$fwd_chain" -s "$WORKER_IP" -m comment --comment "$RULE_TAG:default-drop-forward" -j DROP

    if [ -n "${BDP_HOST_OFFLINE_STORAGE_PORTS:-}" ]; then
        ipt -A "$in_chain" -s "$WORKER_IP" -m conntrack --ctstate ESTABLISHED,RELATED \
            -m comment --comment "$RULE_TAG:host-storage-established" -j ACCEPT
        for port in $BDP_HOST_OFFLINE_STORAGE_PORTS; do
            ipt -A "$in_chain" -s "$WORKER_IP" -p tcp --dport "$port" \
                -m comment --comment "$RULE_TAG:allow-host-storage-port" -j ACCEPT
        done
    fi
    IFS=$old_ifs
    ipt -A "$in_chain" -s "$WORKER_IP" -m comment --comment "$RULE_TAG:default-drop-input" -j DROP
}

verify_rules() {
    current=$(ipt -S) || fail "Cannot read activated rules"
    printf '%s\n' "$current" | awk -v src="$WORKER_IP" -v tag="$RULE_TAG" -v f="${1:-}" -v h="${2:-}" '
        $1=="-A" {
            gsub(/"/,"")
            if (($2=="DOCKER-USER" || $2=="INPUT") && !first[$2]++) {
                if (NF!=10 || $3!="-s" || $4!=src || $7!="--comment" || $8!=tag ":dispatch" || $9!="-j") exit 1
                head[$2]=$NF
            }
            if ($2 ~ /^BDP_WKR_(FWD|IN)_[0-9]+$/) {
                if ($3!="-s" || $4!=src) bad[$2]=1
                tail[$2]=$0
                if ($5=="-d" && $6=="169.254.169.254/32" && $NF=="DROP") imds[$2]=1
            }
        }
        END {
            fw=head["DOCKER-USER"]; host=head["INPUT"]
            if (fw !~ /^BDP_WKR_FWD_[0-9]+$/ || host !~ /^BDP_WKR_IN_[0-9]+$/ ||
                (f!="" && fw!=f) || (h!="" && host!=h) || bad[fw] || bad[host] || !imds[fw] ||
                tail[fw]!="-A " fw " -s " src " -m comment --comment " tag ":default-drop-forward -j DROP" ||
                tail[host]!="-A " host " -s " src " -m comment --comment " tag ":default-drop-input -j DROP") exit 1
        }
    ' || fail "Missing worker jump, IMDS block or terminal DROP"
}

apply_rules() {
    validate_config
    snapshot_rules
    require_parents
    generation=$$
    while printf '%s\n' "$snapshot" | awk -v g="$generation" '
        $1=="-N" && ($2=="BDP_WKR_FWD_" g || $2=="BDP_WKR_IN_" g) {found=1}
        END {exit !found}
    '; do generation=$((generation + 1)); done
    fwd_chain="BDP_WKR_FWD_$generation"
    in_chain="BDP_WKR_IN_$generation"
    fwd_created=0 in_created=0 fwd_live=0 in_live=0
    trap rollback EXIT
    trap 'exit 1' HUP INT TERM
    build_chains
    jump -I DOCKER-USER "$fwd_chain"
    fwd_live=1
    jump -I INPUT "$in_chain"
    in_live=1
    verify_rules "$fwd_chain" "$in_chain"
    # Commit point. Failures retiring stale rules must never unwind the new protection.
    trap - EXIT HUP INT TERM
    retire_snapshot
    echo "[OK] Activated worker policy generation $generation"
}

[ "$#" -le 1 ] || fail "Expected one mode"
case "${1:---help}" in
    --apply|apply) preflight; apply_rules ;;
    --cleanup|--remove|remove) preflight; snapshot_rules; retire_snapshot ;;
    --verify|verify) preflight; snapshot_rules; require_parents; verify_rules; echo "[OK] Worker isolation verified" ;;
    --help|-h) usage ;;
    *) fail "Unknown mode" ;;
esac
