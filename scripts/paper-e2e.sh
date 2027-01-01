#!/usr/bin/env bash
# Start a disposable Paper server and smoke-test SamplesEssentials.
# Usage: paper-e2e.sh <SamplesEssentials.jar> <paper-server.jar>
# Optional environment:
#   E2E_EXTRA_PLUGINS=/path/to/via/jars
#   E2E_PLAYER_SCRIPT=/path/to/paper-player-e2e.mjs
set -euo pipefail

if [[ $# -ne 2 ]]; then
    echo "Usage: $0 <SamplesEssentials.jar> <paper-server.jar>" >&2
    exit 2
fi

PLUGIN_JAR=$(realpath "$1")
PAPER_JAR=$(realpath "$2")
WORK_DIR=$(mktemp -d "${TMPDIR:-/tmp}/samplesessentials-e2e.XXXXXX")
RESULT_DIR=${E2E_RESULTS_DIR:-}
if [[ -n "$RESULT_DIR" ]]; then
    mkdir -p "$RESULT_DIR"
fi
LOG="$WORK_DIR/paper.log"
PLAYER_LOG="$WORK_DIR/player.log"
SERVER_PID=""

cleanup() {
    local status=$?
    trap - EXIT
    if [[ -n "$SERVER_PID" ]] && kill -0 "$SERVER_PID" 2>/dev/null; then
        kill "$SERVER_PID" 2>/dev/null || true
        wait "$SERVER_PID" 2>/dev/null || true
    fi
    if [[ -n "$RESULT_DIR" ]]; then
        if [[ -f "$LOG" ]]; then
            cp "$LOG" "$RESULT_DIR/paper.log" || true
        fi
        if [[ -f "$PLAYER_LOG" ]]; then
            cp "$PLAYER_LOG" "$RESULT_DIR/player.log" || true
        fi
    fi
    rm -rf "$WORK_DIR" || true
    exit "$status"
}
trap cleanup EXIT

mkdir -p "$WORK_DIR/plugins"
cp "$PLUGIN_JAR" "$WORK_DIR/plugins/"
if [[ -n ${E2E_EXTRA_PLUGINS:-} ]]; then
    if [[ ! -d "$E2E_EXTRA_PLUGINS" ]]; then
        echo "E2E_EXTRA_PLUGINS is not a directory: $E2E_EXTRA_PLUGINS" >&2
        exit 2
    fi
    while IFS= read -r -d '' jar; do
        cp "$jar" "$WORK_DIR/plugins/"
    done < <(find "$E2E_EXTRA_PLUGINS" -maxdepth 1 -type f -name '*.jar' -print0)
fi
# This is a disposable CI server, never a production server directory.
printf 'eula=true\n' > "$WORK_DIR/eula.txt"
cat > "$WORK_DIR/server.properties" <<'EOF'
online-mode=false
server-port=25565
level-name=world
generate-structures=false
spawn-monsters=false
spawn-animals=false
max-tick-time=-1
EOF

# A read/write FIFO keeps the console open without a terminal or tmux dependency.
mkfifo "$WORK_DIR/console.in"
exec 3<>"$WORK_DIR/console.in"
(
    cd "$WORK_DIR"
    exec java -jar "$PAPER_JAR" nogui
) <&3 >"$LOG" 2>&1 &
SERVER_PID=$!

wait_for_log() {
    local pattern=$1
    local attempt
    for ((attempt = 0; attempt < 90; attempt++)); do
        if grep -Eq "$pattern" "$LOG" 2>/dev/null; then
            return 0
        fi
        if ! kill -0 "$SERVER_PID" 2>/dev/null; then
            return 1
        fi
        sleep 2
    done
    return 1
}

if ! wait_for_log 'Done \('; then
    echo "Paper did not reach Done; see ${RESULT_DIR:-$WORK_DIR}/paper.log" >&2
    exit 1
fi
if ! wait_for_log 'SamplesEssentials .* enabled'; then
    echo "SamplesEssentials did not enable; see ${RESULT_DIR:-$WORK_DIR}/paper.log" >&2
    exit 1
fi

printf 'samplese version\n' >&3
if ! wait_for_log 'Version .*1\.0\.0'; then
    echo "samplese version did not answer; see ${RESULT_DIR:-$WORK_DIR}/paper.log" >&2
    exit 1
fi
printf 'samplese status\n' >&3
if ! wait_for_log 'Modules:'; then
    echo "samplese status did not answer; see ${RESULT_DIR:-$WORK_DIR}/paper.log" >&2
    exit 1
fi

if [[ -n ${E2E_PLAYER_SCRIPT:-} ]]; then
    if [[ ! -f "$E2E_PLAYER_SCRIPT" ]]; then
        echo "Player E2E script not found: $E2E_PLAYER_SCRIPT" >&2
        exit 2
    fi
    # /samplese is an admin command. Grant only this disposable offline test
    # account the existing permission before the bot joins; do not weaken the
    # plugin's command permissions for normal players.
    E2E_USERNAME=${E2E_USERNAME:-E2EBot}
    printf 'op %s\n' "$E2E_USERNAME" >&3
    sleep 1
    echo "Starting real player and inventory smoke test"
    if ! E2E_USERNAME="$E2E_USERNAME" node "$E2E_PLAYER_SCRIPT" >"$PLAYER_LOG" 2>&1; then
        cat "$PLAYER_LOG" >&2
        echo "Player E2E failed; see ${RESULT_DIR:-$WORK_DIR}/player.log" >&2
        exit 1
    fi
    cat "$PLAYER_LOG"
fi

printf 'stop\n' >&3
for ((attempt = 0; attempt < 30; attempt++)); do
    if ! kill -0 "$SERVER_PID" 2>/dev/null; then
        break
    fi
    sleep 2
done
if kill -0 "$SERVER_PID" 2>/dev/null; then
    echo "Paper did not stop after the console stop command" >&2
    exit 1
fi
wait "$SERVER_PID" || true
SERVER_PID=""

# Keep logs available to the workflow artifact even on a successful run.
if [[ -n "$RESULT_DIR" ]]; then
    cp "$LOG" "$RESULT_DIR/paper.log"
    if [[ -f "$PLAYER_LOG" ]]; then
        cp "$PLAYER_LOG" "$RESULT_DIR/player.log"
    fi
fi
if [[ -n ${E2E_PLAYER_SCRIPT:-} ]]; then
    echo "Paper console and player smoke tests passed; logs: ${RESULT_DIR:-$WORK_DIR}"
else
    echo "Paper console smoke test passed; log: ${RESULT_DIR:-$LOG}"
fi
